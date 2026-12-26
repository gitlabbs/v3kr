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

#include <cheat/scan_match.h>

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <optional>
#include <thread>
#include <vector>

struct MemState;

namespace cheat {

struct ScanParams {
    ScanType type = ScanType::s32;
    ScanMode mode = ScanMode::exact;
    uint64_t value = 0; //!< raw bits of the value, for the modes that take one
    uint64_t upper = 0; //!< raw bits of the upper bound of `between`
    ScanPattern pattern; //!< the pattern of `ScanType::bytes`
    bool aligned = true; //!< only addresses that are a multiple of the value size
    uint32_t first_address = 0; //!< scan from here, 0 for the start of the memory
    uint32_t last_address = 0; //!< up to here (excluded), 0 for the end of the memory
};

enum class ScanState : uint8_t {
    idle, //!< nothing scanned yet
    running,
    done,
    cancelled, //!< the previous results are kept
    failed, //!< see `ScanError`
};

enum class ScanError : uint8_t {
    none,
    busy, //!< a scan is already running
    bad_request, //!< a mode that does not fit the scan, or no value
    no_previous_scan, //!< the narrowing modes need a first scan
    snapshot_too_large, //!< "unknown value" needs more memory than the limit
};

struct ScanHit {
    uint32_t address = 0;
    uint64_t value = 0; //!< value now, only for what `valid` tells has been read
    uint64_t previous = 0; //!< value at the previous scan
    bool valid = false; //!< false when the address is no longer mapped
};

// Scans the memory of the game for values and narrows the addresses down as the value changes in game.
// A scan runs on a worker thread, the state, progress and results can be read meanwhile from any thread.
class MemoryScanner {
public:
    // The longest pattern a scan accepts, in bytes.
    static constexpr size_t max_pattern_bytes = 1024;
    // A scan keeping more addresses than this stops there and sets `truncated`.
    static constexpr size_t max_results = 4'000'000;
    // The "unknown value" scan keeps a copy of the memory, past this many bytes it fails.
    static constexpr size_t max_snapshot_bytes = size_t(384) << 20;
    // Results of earlier steps kept for `undo`.
    static constexpr size_t max_history = 3;

    MemoryScanner() = default;
    MemoryScanner(const MemoryScanner &) = delete;
    MemoryScanner &operator=(const MemoryScanner &) = delete;
    ~MemoryScanner();

    // Scans everything, the previous results move to the history.
    ScanError start_first(MemState &mem, ScanParams params);
    // Keeps the addresses that still match the `mode` (and value), for the narrowing modes and the plain ones alike.
    ScanError start_next(MemState &mem, ScanMode mode, uint64_t value = 0, uint64_t upper = 0);

    void cancel();
    // Waits until the worker has finished (it is done when this returns).
    void wait();

    ScanState state() const {
        return m_state.load(std::memory_order_acquire);
    }
    ScanError error() const {
        return m_error.load(std::memory_order_acquire);
    }
    // 0 to 1000.
    uint32_t progress_permille() const {
        return m_progress.load(std::memory_order_relaxed);
    }
    bool running() const {
        return state() == ScanState::running;
    }

    // Everything below describes the last finished scan.
    bool has_results() const;
    // True when the last scan was "unknown value": the memory is remembered, the addresses will be known after the next step.
    bool has_snapshot() const;
    size_t result_count() const;
    bool truncated() const;
    ScanType type() const;
    uint32_t value_size() const;
    // `count` results from `offset`, with the value they hold now.
    std::vector<ScanHit> page(MemState &mem, size_t offset, size_t count) const;
    std::vector<uint32_t> addresses(size_t offset, size_t count) const;

    bool can_undo() const;
    bool undo();
    void clear();

private:
    struct ResultSet {
        ScanType type = ScanType::s32;
        uint32_t size = 4;
        std::vector<uint32_t> address;
        std::vector<uint64_t> previous;
        bool truncated = false;
        bool searched = false;
        // "Unknown value": every allocated page copied, the addresses come at the next step.
        struct Chunk {
            uint32_t base = 0;
            std::vector<uint8_t> data;
        };
        // Shared, so that copying a result set does not copy the memory.
        std::shared_ptr<const std::vector<Chunk>> snapshot;
        bool aligned = true;
        ScanPattern pattern; //!< kept for the narrowing steps of a pattern scan
    };

    ScanError begin();
    void run_first(MemState *mem, ScanParams params);
    void run_next(MemState *mem, ScanMode mode, uint64_t value, uint64_t upper);
    void finish(ResultSet &&result);
    void join_worker();

    mutable std::mutex m_mutex;
    ResultSet m_current;
    std::deque<ResultSet> m_history;

    std::thread m_worker;
    std::atomic<ScanState> m_state{ ScanState::idle };
    std::atomic<ScanError> m_error{ ScanError::none };
    std::atomic<uint32_t> m_progress{ 0 };
    std::atomic<bool> m_cancel{ false };
};

// Value of the memory at `address` as raw bits.
std::optional<uint64_t> read_scan_value(MemState &mem, uint32_t address, ScanType type, size_t pattern_size = 0);
bool write_scan_value(MemState &mem, uint32_t address, ScanType type, uint64_t bits);
// Copies up to `size` bytes starting at `address`, stops at the first page that is not mapped, and tells how many it got.
size_t read_scan_bytes(MemState &mem, uint32_t address, uint8_t *out, size_t size);
bool write_scan_bytes(MemState &mem, uint32_t address, const uint8_t *data, size_t size);

} // namespace cheat
