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

#pragma once

// Value matching and text parsing of the memory scanner. Only the standard library is used here so that the logic can be tested alone.

#include <algorithm>
#include <bit>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace cheat {

enum class ScanType : uint8_t {
    u8,
    s8,
    u16,
    s16,
    u32,
    s32,
    s64,
    f32,
    f64,
    bytes, //!< a byte pattern, a text or the bytes of a hexadecimal string
};

enum class ScanMode : uint8_t {
    exact, //!< equal to the value
    not_equal,
    greater, //!< greater than the value
    less,
    between, //!< from the value to the upper value, both included
    unknown, //!< no value, remember everything (first scan only)
    // The modes below compare against the value seen by the previous scan.
    changed,
    unchanged,
    increased,
    decreased,
    increased_by, //!< grew by exactly the value
    decreased_by,
};

inline bool scan_type_is_float(ScanType type) {
    return type == ScanType::f32 || type == ScanType::f64;
}

inline bool scan_type_is_signed(ScanType type) {
    return type == ScanType::s8 || type == ScanType::s16 || type == ScanType::s32 || type == ScanType::s64;
}

// Size in bytes of one value, `pattern_size` is the length of the pattern for `ScanType::bytes`.
inline uint32_t scan_type_bytes(ScanType type, size_t pattern_size = 0) {
    switch (type) {
    case ScanType::u8:
    case ScanType::s8: return 1;
    case ScanType::u16:
    case ScanType::s16: return 2;
    case ScanType::u32:
    case ScanType::s32:
    case ScanType::f32: return 4;
    case ScanType::s64:
    case ScanType::f64: return 8;
    case ScanType::bytes: return static_cast<uint32_t>(pattern_size);
    }
    return 4;
}

inline bool scan_mode_needs_previous(ScanMode mode) {
    return mode >= ScanMode::changed;
}

// Modes that make sense for a first scan.
inline bool scan_mode_is_first(ScanMode mode) {
    return mode <= ScanMode::unknown;
}

inline bool scan_mode_needs_value(ScanMode mode) {
    return mode != ScanMode::unknown && mode != ScanMode::changed && mode != ScanMode::unchanged
        && mode != ScanMode::increased && mode != ScanMode::decreased;
}

// Little endian load of up to 8 bytes.
inline uint64_t scan_load(const uint8_t *data, uint32_t size) {
    uint64_t value = 0;
    std::memcpy(&value, data, std::min<uint32_t>(size, 8));
    return value;
}

inline uint64_t scan_mask(ScanType type) {
    const uint32_t size = scan_type_bytes(type, 8);
    return (size >= 8) ? ~uint64_t(0) : ((uint64_t(1) << (size * 8)) - 1);
}

namespace detail {

struct Num {
    bool is_float = false;
    int64_t i = 0;
    double d = 0;
};

inline Num to_num(ScanType type, uint64_t bits) {
    Num n;
    switch (type) {
    case ScanType::u8: n.i = static_cast<uint8_t>(bits); break;
    case ScanType::s8: n.i = static_cast<int8_t>(bits); break;
    case ScanType::u16: n.i = static_cast<uint16_t>(bits); break;
    case ScanType::s16: n.i = static_cast<int16_t>(bits); break;
    case ScanType::u32: n.i = static_cast<uint32_t>(bits); break;
    case ScanType::s32: n.i = static_cast<int32_t>(bits); break;
    case ScanType::s64: n.i = static_cast<int64_t>(bits); break;
    case ScanType::f32:
        n.is_float = true;
        n.d = std::bit_cast<float>(static_cast<uint32_t>(bits));
        break;
    case ScanType::f64:
        n.is_float = true;
        n.d = std::bit_cast<double>(bits);
        break;
    default: n.i = static_cast<int64_t>(bits); break;
    }
    return n;
}

// Games rarely hold exactly the decimal that was typed, so floats compare with a small tolerance.
inline bool float_equal(double x, double y) {
    if (!std::isfinite(x) || !std::isfinite(y))
        return x == y;
    return std::fabs(x - y) <= std::max(1e-5, std::fabs(y) * 1e-5);
}

template <typename T>
bool less_than(T x, T y) {
    return x < y;
}

} // namespace detail

// `cur` and `prev` are the raw bits now and at the previous scan, `a` and `b` the typed value and the upper bound.
inline bool scan_eval(ScanType type, ScanMode mode, uint64_t cur, uint64_t prev, uint64_t a, uint64_t b) {
    const uint64_t mask = scan_mask(type);
    cur &= mask;
    prev &= mask;

    if (mode == ScanMode::unknown)
        return true;
    // Raw bits decide "changed", a float that moved by less than the tolerance still counts.
    if (mode == ScanMode::changed)
        return cur != prev;
    if (mode == ScanMode::unchanged)
        return cur == prev;

    const detail::Num c = detail::to_num(type, cur);
    const detail::Num p = detail::to_num(type, prev);
    const detail::Num x = detail::to_num(type, a);
    const detail::Num y = detail::to_num(type, b);

    if (c.is_float) {
        const double delta = c.d - p.d;
        switch (mode) {
        case ScanMode::exact: return detail::float_equal(c.d, x.d);
        case ScanMode::not_equal: return !detail::float_equal(c.d, x.d);
        case ScanMode::greater: return c.d > x.d;
        case ScanMode::less: return c.d < x.d;
        case ScanMode::between: return c.d >= x.d && c.d <= y.d;
        case ScanMode::increased: return c.d > p.d;
        case ScanMode::decreased: return c.d < p.d;
        case ScanMode::increased_by: return detail::float_equal(delta, x.d);
        case ScanMode::decreased_by: return detail::float_equal(-delta, x.d);
        default: return false;
        }
    }

    // Wrapping arithmetic for the difference so that a 64 bit value near the limits stays defined.
    const auto delta = static_cast<int64_t>(static_cast<uint64_t>(c.i) - static_cast<uint64_t>(p.i));
    switch (mode) {
    case ScanMode::exact: return c.i == x.i;
    case ScanMode::not_equal: return c.i != x.i;
    case ScanMode::greater: return c.i > x.i;
    case ScanMode::less: return c.i < x.i;
    case ScanMode::between: return c.i >= x.i && c.i <= y.i;
    case ScanMode::increased: return c.i > p.i;
    case ScanMode::decreased: return c.i < p.i;
    case ScanMode::increased_by: return c.i > p.i && delta == x.i;
    case ScanMode::decreased_by: return c.i < p.i && static_cast<int64_t>(0 - static_cast<uint64_t>(delta)) == x.i;
    default: return false;
    }
}

inline std::string scan_trim(std::string_view text) {
    size_t begin = 0;
    size_t end = text.size();
    while (begin < end && std::isspace(static_cast<unsigned char>(text[begin])))
        ++begin;
    while (end > begin && std::isspace(static_cast<unsigned char>(text[end - 1])))
        --end;
    return std::string(text.substr(begin, end - begin));
}

// Raw bits of `text` read as `type`: decimal or `0x` hexadecimal for the integers, a decimal number for the floats.
// Either the signed or the unsigned reading of the bits is accepted for an integer, whichever type is picked.
inline std::optional<uint64_t> parse_scan_value(std::string_view text, ScanType type) {
    const std::string trimmed = scan_trim(text);
    if (trimmed.empty() || type == ScanType::bytes)
        return std::nullopt;

    if (scan_type_is_float(type)) {
        std::string normalized = trimmed;
        std::replace(normalized.begin(), normalized.end(), ',', '.');
        char *end = nullptr;
        if (type == ScanType::f32) {
            const float value = std::strtof(normalized.c_str(), &end);
            if (end != normalized.c_str() + normalized.size())
                return std::nullopt;
            return static_cast<uint64_t>(std::bit_cast<uint32_t>(value));
        }
        const double value = std::strtod(normalized.c_str(), &end);
        if (end != normalized.c_str() + normalized.size())
            return std::nullopt;
        return std::bit_cast<uint64_t>(value);
    }

    std::string_view digits = trimmed;
    const bool negative = digits.starts_with('-');
    if (negative || digits.starts_with('+'))
        digits.remove_prefix(1);
    int base = 10;
    if (digits.starts_with("0x") || digits.starts_with("0X")) {
        digits.remove_prefix(2);
        base = 16;
    }
    if (digits.empty())
        return std::nullopt;

    uint64_t magnitude = 0;
    for (const char c : digits) {
        int digit;
        if (c >= '0' && c <= '9')
            digit = c - '0';
        else if (base == 16 && c >= 'a' && c <= 'f')
            digit = c - 'a' + 10;
        else if (base == 16 && c >= 'A' && c <= 'F')
            digit = c - 'A' + 10;
        else
            return std::nullopt;
        if (magnitude > (UINT64_MAX - static_cast<uint64_t>(digit)) / static_cast<uint64_t>(base))
            return std::nullopt;
        magnitude = magnitude * static_cast<uint64_t>(base) + static_cast<uint64_t>(digit);
    }

    const uint32_t bits = scan_type_bytes(type) * 8;
    if (bits < 64) {
        if (negative ? (magnitude > (uint64_t(1) << (bits - 1))) : (magnitude > ((uint64_t(1) << bits) - 1)))
            return std::nullopt;
    } else if (negative && magnitude > (uint64_t(1) << 63)) {
        return std::nullopt;
    }

    const uint64_t value = negative ? (0 - magnitude) : magnitude;
    return value & scan_mask(type);
}

inline std::string format_scan_value(uint64_t bits, ScanType type) {
    char buffer[64];
    switch (type) {
    case ScanType::s8: return std::to_string(static_cast<int8_t>(bits));
    case ScanType::s16: return std::to_string(static_cast<int16_t>(bits));
    case ScanType::s32: return std::to_string(static_cast<int32_t>(bits));
    case ScanType::s64: return std::to_string(static_cast<int64_t>(bits));
    case ScanType::f32: {
        const float value = std::bit_cast<float>(static_cast<uint32_t>(bits));
        if (!std::isfinite(value))
            return std::isnan(value) ? "nan" : (value < 0 ? "-inf" : "inf");
        // The shortest text that reads back as the same float.
        for (int precision = 6; precision <= 9; ++precision) {
            std::snprintf(buffer, sizeof(buffer), "%.*g", precision, static_cast<double>(value));
            if (std::strtof(buffer, nullptr) == value)
                break;
        }
        return buffer;
    }
    case ScanType::f64: {
        const double value = std::bit_cast<double>(bits);
        if (!std::isfinite(value))
            return std::isnan(value) ? "nan" : (value < 0 ? "-inf" : "inf");
        for (int precision = 15; precision <= 17; ++precision) {
            std::snprintf(buffer, sizeof(buffer), "%.*g", precision, value);
            if (std::strtod(buffer, nullptr) == value)
                break;
        }
        return buffer;
    }
    default: return std::to_string(bits & scan_mask(type));
    }
}

enum class PatternKind : uint8_t {
    ascii, //!< one byte per character
    utf16, //!< two bytes per character, little endian, as the game strings of the Vita
    hex, //!< bytes written as hexadecimal, `?` stands for any byte (an `AA ?? CC` pattern)
};

// A search pattern: the bytes and which of them count, `mask` is empty when all of them do.
struct ScanPattern {
    std::vector<uint8_t> bytes;
    std::vector<uint8_t> mask; //!< 0xFF = must match, 0x00 = any
};

inline std::optional<ScanPattern> make_scan_pattern(std::string_view text, PatternKind kind) {
    ScanPattern pattern;
    if (kind == PatternKind::hex) {
        bool any_wildcard = false;
        int high = -1;
        bool wildcard_half = false;
        const auto nibble = [](char c) -> int {
            if (c >= '0' && c <= '9')
                return c - '0';
            if (c >= 'a' && c <= 'f')
                return c - 'a' + 10;
            if (c >= 'A' && c <= 'F')
                return c - 'A' + 10;
            return -1;
        };
        for (const char c : text) {
            if (std::isspace(static_cast<unsigned char>(c)))
                continue;
            const bool wild = (c == '?' || c == '*');
            const int v = wild ? 0 : nibble(c);
            if (!wild && v < 0)
                return std::nullopt;
            if (high < 0) {
                high = v;
                wildcard_half = wild;
            } else {
                // Half a wildcard makes the whole byte a wildcard.
                const bool whole_wild = wild || wildcard_half;
                pattern.bytes.push_back(static_cast<uint8_t>(whole_wild ? 0 : (high << 4 | v)));
                pattern.mask.push_back(whole_wild ? 0x00 : 0xFF);
                any_wildcard = any_wildcard || whole_wild;
                high = -1;
            }
        }
        if (high >= 0 || pattern.bytes.empty())
            return std::nullopt;
        if (!any_wildcard)
            pattern.mask.clear();
        return pattern;
    }

    // Text goes in as UTF-8 and is turned into one or two bytes per code point.
    std::vector<uint32_t> code_points;
    for (size_t i = 0; i < text.size();) {
        const auto c = static_cast<unsigned char>(text[i]);
        uint32_t cp;
        size_t len;
        if (c < 0x80) {
            cp = c;
            len = 1;
        } else if ((c >> 5) == 0x6) {
            cp = c & 0x1F;
            len = 2;
        } else if ((c >> 4) == 0xE) {
            cp = c & 0x0F;
            len = 3;
        } else if ((c >> 3) == 0x1E) {
            cp = c & 0x07;
            len = 4;
        } else {
            return std::nullopt;
        }
        if (i + len > text.size())
            return std::nullopt;
        for (size_t k = 1; k < len; ++k) {
            const auto cc = static_cast<unsigned char>(text[i + k]);
            if ((cc >> 6) != 0x2)
                return std::nullopt;
            cp = (cp << 6) | (cc & 0x3F);
        }
        code_points.push_back(cp);
        i += len;
    }
    if (code_points.empty())
        return std::nullopt;

    for (const uint32_t cp : code_points) {
        if (kind == PatternKind::ascii) {
            // A character that does not fit in a byte falls back to its UTF-8 bytes.
            if (cp < 0x100) {
                pattern.bytes.push_back(static_cast<uint8_t>(cp));
            } else {
                std::string utf8;
                if (cp < 0x800) {
                    utf8 += static_cast<char>(0xC0 | (cp >> 6));
                    utf8 += static_cast<char>(0x80 | (cp & 0x3F));
                } else if (cp < 0x10000) {
                    utf8 += static_cast<char>(0xE0 | (cp >> 12));
                    utf8 += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
                    utf8 += static_cast<char>(0x80 | (cp & 0x3F));
                } else {
                    utf8 += static_cast<char>(0xF0 | (cp >> 18));
                    utf8 += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
                    utf8 += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
                    utf8 += static_cast<char>(0x80 | (cp & 0x3F));
                }
                pattern.bytes.insert(pattern.bytes.end(), utf8.begin(), utf8.end());
            }
        } else {
            const auto push16 = [&](uint32_t unit) {
                pattern.bytes.push_back(static_cast<uint8_t>(unit & 0xFF));
                pattern.bytes.push_back(static_cast<uint8_t>(unit >> 8));
            };
            if (cp >= 0x10000) {
                const uint32_t v = cp - 0x10000;
                push16(0xD800 + (v >> 10));
                push16(0xDC00 + (v & 0x3FF));
            } else {
                push16(cp);
            }
        }
    }
    return pattern;
}

// True when `data` (at least `pattern.bytes.size()` bytes) is what the pattern describes.
inline bool scan_pattern_matches(const ScanPattern &pattern, const uint8_t *data) {
    const size_t size = pattern.bytes.size();
    if (pattern.mask.empty())
        return std::memcmp(data, pattern.bytes.data(), size) == 0;
    for (size_t i = 0; i < size; ++i) {
        if ((data[i] & pattern.mask[i]) != (pattern.bytes[i] & pattern.mask[i]))
            return false;
    }
    return true;
}

} // namespace cheat
