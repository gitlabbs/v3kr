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

#include <cheat/cheat.h>
#include <cheat/scan_match.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <vector>

struct MemState;

namespace cheat {

enum class FreezeMode : uint8_t {
    off,
    exact, //!< the value is written back on every frame
    at_least, //!< only raised when it falls below the value
    at_most, //!< only lowered when it goes above the value
};

// An address (or a chain of pointers leading to one) the user keeps an eye on.
struct WatchEntry {
    uint32_t id = 0;
    std::string name;
    // The address itself, or the address of the first pointer when `offsets` is not empty.
    uint32_t address = 0;
    // Pointer chain: the 32 bit value at `address` plus `offsets[0]` is the next address to read, and so on.
    // The last step gives the address of the value.
    std::vector<uint32_t> offsets;
    ScanType type = ScanType::s32;
    uint32_t bytes_size = 0; //!< length of a `ScanType::bytes` value
    FreezeMode freeze = FreezeMode::off;
    uint64_t freeze_value = 0; //!< raw bits to keep
    std::vector<uint8_t> freeze_bytes; //!< the bytes to keep for a `ScanType::bytes` value
};

// Where the value of the entry lives now, empty when a pointer of the chain cannot be read.
std::optional<uint32_t> resolve_watch_address(MemState &mem, const WatchEntry &entry);

// The list is read by the UI while the vblank thread applies the frozen values.
class WatchList {
public:
    static constexpr size_t max_entries = 512;

    // Returns the id of the new entry, 0 when the list is full.
    uint32_t add(WatchEntry entry);
    bool remove(uint32_t id);
    bool rename(uint32_t id, const std::string &name);
    bool set_freeze(uint32_t id, FreezeMode mode, uint64_t value, const std::vector<uint8_t> &bytes = {});
    void clear();

    std::vector<WatchEntry> entries() const;
    std::optional<WatchEntry> find(uint32_t id) const;
    size_t frozen_count() const;

    // Writes the frozen values, runs on every vblank.
    void apply(MemState &mem);

    // The mismatch between the frozen value and the memory at the last `apply`, for the UI to show a value that keeps changing.
    uint64_t writes_done() const {
        return m_writes.load(std::memory_order_relaxed);
    }

private:
    mutable std::mutex m_mutex;
    std::vector<WatchEntry> m_entries;
    uint32_t m_next_id = 1;
    std::atomic<uint64_t> m_writes{ 0 };
};

// A cheat (turned on at boot) that keeps `entry` at its frozen value, as FinalCheat/VitaCheat codes.
// Falls back to the current value of the memory when the entry has none, empty lines when the value is not readable.
Cheat make_cheat_from_watch(const WatchEntry &entry, uint64_t value, const std::vector<uint8_t> &bytes = {});

// `$3` pointer write codes writing `bits` of `size` 1, 2 or 4 bytes at the end of the chain.
std::vector<CodeLine> make_pointer_write_codes(uint32_t base, const std::vector<uint32_t> &offsets, CodeWidth width, uint32_t bits);

struct PointerHit {
    uint32_t address = 0; //!< where the pointer is stored
    uint32_t value = 0; //!< what it holds
    uint32_t offset = 0; //!< target - value
};

// Finds the places holding a 32 bit value from `target - max_offset` up to `target`, nearest pointers first.
// `cancel` may be null. Stops after `limit` hits.
std::vector<PointerHit> find_pointers(MemState &mem, uint32_t target, uint32_t max_offset, size_t limit, const std::atomic<bool> *cancel = nullptr);

} // namespace cheat
