// Tap on the guest audio output used by the clean video capture of the Android app.
#pragma once

#include <cstdint>

namespace audio_tap {
void start();
void stop();
bool active();
// called with every buffer a guest audio port plays (S16LE, interleaved)
void feed(const void *port, int freq, int channels, const void *data, int bytes);
// sample rate and channel count of the captured stream (0 until a buffer arrived)
void info(int &rate, int &channels);
// moves up to max_samples interleaved samples out, returns how many
int read(int16_t *out, int max_samples);
} // namespace audio_tap
