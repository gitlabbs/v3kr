// Vita3K emulator project
// Copyright (C) 2026 Vita3K team
//
// This program is free software; you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation; either version 2 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.
//
// You should have received a copy of the GNU General Public License along
// with this program; if not, write to the Free Software Foundation, Inc.,
// 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.

#include <audio/state.h>
#include <audio/tap.h>

#include <algorithm>
#include <chrono>
#include <map>

#include <audio/impl/cubeb_audio.h>
#include <audio/impl/sdl_audio.h>

#include <util/log.h>

#include <cassert>
#include <cstring>

bool AudioState::init(const std::string &adapter_name) {
    set_backend(adapter_name);
    if (!adapter)
        return false;

    return true;
}

void AudioState::stop_all_ports() {
    {
        const std::lock_guard<std::mutex> lock(mutex);
        for (auto &[_, port] : out_ports) {
            port->stopping = true;
        }
    }
    if (adapter)
        adapter->wake_all_ports();
}

void AudioState::deinit() {
    stop_all_ports();

    const std::lock_guard<std::mutex> lock(mutex);

    out_ports.clear();

    if (in_port.running) {
        SDL_DestroyAudioStream(static_cast<SDL_AudioStream *>(in_port.id));
        in_port.id = nullptr;
        in_port.running = false;
        in_port.len_bytes = 0;
    }
}

void AudioState::set_backend(const std::string &adapter_name) {
    if (adapter_name == this->audio_backend)
        return;

    // first delete all ports then delete the backend
    out_ports.clear();
    adapter.reset();
    if (adapter_name == "SDL") {
        adapter = std::make_unique<SDLAudioAdapter>(*this);
    } else if (adapter_name == "Cubeb") {
        adapter = std::make_unique<CubebAudioAdapter>(*this);
    } else {
        LOG_ERROR("Unknown audio adapter {}", adapter_name);
        return;
    }
    this->audio_backend = adapter_name;

    // lock the mutex to make sure nothing happens until the initialisation is done
    const std::lock_guard<std::mutex> lock(mutex);
    if (!adapter->init()) {
        adapter.reset();
    }
}

AudioOutPortPtr AudioState::open_port(int nb_channels, int freq, int nb_sample) {
    // Guard against a dead backend or a failed port open instead of crashing.
    if (!adapter)
        return nullptr;

    AudioOutPortPtr port = adapter->open_port(nb_channels, freq, nb_sample);
    if (!port)
        return nullptr;

    set_volume(*port, port->volume);
    return port;
}

namespace audio_tap {
struct PortBuffer {
    int rate = 0;
    std::vector<int16_t> data;
    std::chrono::steady_clock::time_point last_feed;
};

static std::mutex tap_mutex;
static std::map<const void *, PortBuffer> tap_ports;
static std::atomic<bool> tap_active{ false };
static int tap_rate = 0;

void start() {
    std::lock_guard lock(tap_mutex);
    tap_ports.clear();
    tap_rate = 0;
    tap_active = true;
}

void stop() {
    tap_active = false;
    std::lock_guard lock(tap_mutex);
    tap_ports.clear();
}

bool active() {
    return tap_active.load();
}

void feed(const void *port, int freq, int channels, const void *data, int bytes) {
    if (!tap_active || !data || bytes <= 0 || freq <= 0 || channels < 1 || channels > 2)
        return;
    std::lock_guard lock(tap_mutex);
    // the first port fixes the sample rate; ports at another rate are left out (no resampler here)
    if (tap_rate == 0)
        tap_rate = freq;
    if (freq != tap_rate)
        return;
    PortBuffer &buf = tap_ports[port];
    buf.rate = freq;
    buf.last_feed = std::chrono::steady_clock::now();
    const int16_t *in = static_cast<const int16_t *>(data);
    const int samples = bytes / 2;
    if (channels == 1) {
        for (int i = 0; i < samples; i++) {
            buf.data.push_back(in[i]);
            buf.data.push_back(in[i]);
        }
    } else {
        buf.data.insert(buf.data.end(), in, in + samples);
    }
    // keep at most two seconds per port
    const size_t limit = static_cast<size_t>(tap_rate) * 2 * 2;
    if (buf.data.size() > limit)
        buf.data.erase(buf.data.begin(), buf.data.begin() + (buf.data.size() - limit));
}

void info(int &rate, int &channels) {
    std::lock_guard lock(tap_mutex);
    rate = tap_rate;
    channels = tap_rate > 0 ? 2 : 0;
}

// all ports that play (main, background music, ...) are mixed together
int read(int16_t *out, int max_samples) {
    std::lock_guard lock(tap_mutex);
    const auto now = std::chrono::steady_clock::now();
    int n = 0;
    for (auto it = tap_ports.begin(); it != tap_ports.end();) {
        // a port that has not played for a while was closed
        if (it->second.data.empty() && now - it->second.last_feed > std::chrono::seconds(2)) {
            it = tap_ports.erase(it);
            continue;
        }
        n = std::max(n, static_cast<int>(std::min<size_t>(it->second.data.size(), static_cast<size_t>(max_samples))));
        ++it;
    }
    // whole stereo frames only
    n &= ~1;
    if (n <= 0)
        return 0;
    std::fill(out, out + n, static_cast<int16_t>(0));
    for (auto &[_, port] : tap_ports) {
        const int k = static_cast<int>(std::min<size_t>(port.data.size(), static_cast<size_t>(n)));
        for (int i = 0; i < k; i++) {
            const int mixed = static_cast<int>(out[i]) + port.data[i];
            out[i] = static_cast<int16_t>(std::clamp(mixed, -32768, 32767));
        }
        port.data.erase(port.data.begin(), port.data.begin() + k);
    }
    return n;
}
} // namespace audio_tap

void AudioState::audio_output(AudioOutPort &out_port, const void *buffer) {
    if (out_port.stopping)
        return;

    if (audio_tap::active() && out_port.len > 0) {
        const int channels = out_port.len_bytes > 0 ? out_port.len_bytes / (out_port.len * 2) : 2;
        audio_tap::feed(&out_port, out_port.freq, channels, buffer, out_port.len_bytes);
    }

    adapter->audio_output(out_port, buffer);
}

void AudioState::set_volume(AudioOutPort &out_port, float volume) {
    out_port.volume = volume;
    adapter->set_volume(out_port, volume * global_volume);
}

void AudioState::set_global_volume(float volume) {
    global_volume = volume;
    //  Update adapter volume for each port.
    const std::lock_guard lock(mutex);
    for (const auto &[_, port] : out_ports) {
        adapter->set_volume(*port, port->volume * volume);
    }
}

void AudioState::switch_state(const bool pause) {
    adapter->switch_state(pause);
}

int AudioState::get_rest_sample(AudioOutPort &out_port) {
    return adapter->get_rest_sample(out_port);
}

void AudioState::wake_all_ports() {
    const std::lock_guard<std::mutex> lock(mutex);
    for (auto &[_, port] : out_ports) {
        port->stopping = true;
    }
    if (adapter)
        adapter->wake_all_ports();
}