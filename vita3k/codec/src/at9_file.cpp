#include <codec/at9_file.h>

extern "C" {
#include <libatrac9.h>
#include <structures.h>
}

#include <error_codes.h>

#include <algorithm>
#include <cstdio>
#include <cstring>

namespace codec {

static uint32_t rd32(const uint8_t *p) {
    return p[0] | (p[1] << 8) | (p[2] << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

bool decode_at9_file(const std::string &path, std::vector<int16_t> &pcm, int &sample_rate, int &channels, int max_seconds) {
    FILE *f = fopen(path.c_str(), "rb");
    if (!f)
        return false;
    fseek(f, 0, SEEK_END);
    const long size = ftell(f);
    fseek(f, 0, SEEK_SET);
    constexpr long max_file = 24L * 1024 * 1024;
    constexpr size_t padding = 4096; // the bit reader reads ahead of the frame
    if (size < 64 || size > max_file) {
        fclose(f);
        return false;
    }
    std::vector<uint8_t> file(static_cast<size_t>(size) + padding, 0);
    const size_t got = fread(file.data(), 1, static_cast<size_t>(size), f);
    fclose(f);
    if (got != static_cast<size_t>(size))
        return false;
    if (memcmp(file.data(), "RIFF", 4) != 0 || memcmp(file.data() + 8, "WAVE", 4) != 0)
        return false;

    const uint8_t *config = nullptr;
    uint32_t block_align = 0;
    size_t data_off = 0, data_len = 0;
    size_t pos = 12;
    while (pos + 8 <= static_cast<size_t>(size)) {
        const uint8_t *ck = file.data() + pos;
        const size_t len = rd32(ck + 4);
        const size_t body = pos + 8;
        if (memcmp(ck, "fmt ", 4) == 0 && len >= 52 && body + 52 <= static_cast<size_t>(size)) {
            block_align = file[body + 12] | (file[body + 13] << 8);
            config = file.data() + body + 44; // WAVEFORMATEX(18) + valid bits, mask, GUID, version
        } else if (memcmp(ck, "data", 4) == 0) {
            data_off = body;
            data_len = std::min(len, static_cast<size_t>(size) - body);
            break;
        }
        pos = body + len + (len & 1);
    }
    if (!config || !block_align || !data_off)
        return false;

    void *handle = Atrac9GetHandle();
    if (!handle)
        return false;
    uint8_t cfg[4];
    memcpy(cfg, config, 4);
    if (Atrac9InitDecoder(handle, cfg) != At9Status::ERR_SUCCESS) {
        Atrac9ReleaseHandle(handle);
        return false;
    }
    Atrac9CodecInfo info;
    Atrac9GetCodecInfo(handle, &info);
    if (info.channels < 1 || info.channels > 2 || info.frameSamples <= 0) {
        Atrac9ReleaseHandle(handle);
        return false;
    }
    sample_rate = info.samplingRate;
    channels = info.channels;
    const size_t max_samples = static_cast<size_t>(std::max(1, max_seconds)) * sample_rate * channels;
    const size_t frame_len = static_cast<size_t>(info.frameSamples) * info.channels;
    pcm.clear();
    pcm.reserve(std::min(max_samples, data_len / block_align * info.framesInSuperframe * frame_len));
    std::vector<int16_t> frame(frame_len);

    for (size_t sf = 0; sf + block_align <= data_len && pcm.size() < max_samples; sf += block_align) {
        const uint8_t *p = file.data() + data_off + sf;
        for (int i = 0; i < info.framesInSuperframe; ++i) {
            int used = 0;
            if (Atrac9Decode(handle, p, frame.data(), &used) != At9Status::ERR_SUCCESS || used <= 0) {
                sf = data_len; // corrupt data: keep what was decoded so far
                break;
            }
            p += used;
            pcm.insert(pcm.end(), frame.begin(), frame.end());
        }
    }
    Atrac9ReleaseHandle(handle);
    return !pcm.empty();
}

} // namespace codec
