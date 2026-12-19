#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace codec {

// Decodes a RIFF .at9 file (ATRAC9, e.g. the music of a Vita theme) into interleaved 16-bit PCM.
// At most max_seconds of audio are produced. Returns false when the file is not valid ATRAC9.
bool decode_at9_file(const std::string &path, std::vector<int16_t> &pcm, int &sample_rate, int &channels, int max_seconds);

} // namespace codec
