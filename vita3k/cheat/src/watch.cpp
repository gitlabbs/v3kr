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

#include <cheat/scan.h>
#include <cheat/watch.h>

#include <algorithm>

namespace cheat {

namespace {

constexpr size_t max_chain = 5; // the longest chain a `$3` code can hold

uint32_t value_size(const WatchEntry &entry) {
    return scan_type_bytes(entry.type, entry.bytes_size);
}

} // namespace

std::optional<uint32_t> resolve_watch_address(MemState &mem, const WatchEntry &entry) {
    uint32_t address = entry.address;
    for (const uint32_t offset : entry.offsets) {
        const auto pointer = read_scan_value(mem, address, ScanType::u32);
        if (!pointer)
            return std::nullopt;
        address = static_cast<uint32_t>(*pointer) + offset;
    }
    return address;
}

uint32_t WatchList::add(WatchEntry entry) {
    const std::lock_guard<std::mutex> lock(m_mutex);
    if (m_entries.size() >= max_entries || entry.offsets.size() > max_chain)
        return 0;
    entry.id = m_next_id++;
    m_entries.push_back(std::move(entry));
    return m_entries.back().id;
}

bool WatchList::remove(uint32_t id) {
    const std::lock_guard<std::mutex> lock(m_mutex);
    const auto it = std::find_if(m_entries.begin(), m_entries.end(), [id](const WatchEntry &e) { return e.id == id; });
    if (it == m_entries.end())
        return false;
    m_entries.erase(it);
    return true;
}

bool WatchList::rename(uint32_t id, const std::string &name) {
    const std::lock_guard<std::mutex> lock(m_mutex);
    for (auto &entry : m_entries) {
        if (entry.id == id) {
            entry.name = name;
            return true;
        }
    }
    return false;
}

bool WatchList::set_freeze(uint32_t id, FreezeMode mode, uint64_t value, const std::vector<uint8_t> &bytes) {
    const std::lock_guard<std::mutex> lock(m_mutex);
    for (auto &entry : m_entries) {
        if (entry.id != id)
            continue;
        // A pattern can only be held exactly.
        if (entry.type == ScanType::bytes && (mode == FreezeMode::at_least || mode == FreezeMode::at_most))
            return false;
        entry.freeze = mode;
        entry.freeze_value = value;
        if (entry.type == ScanType::bytes)
            entry.freeze_bytes = bytes;
        return true;
    }
    return false;
}

void WatchList::clear() {
    const std::lock_guard<std::mutex> lock(m_mutex);
    m_entries.clear();
}

std::vector<WatchEntry> WatchList::entries() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return m_entries;
}

std::optional<WatchEntry> WatchList::find(uint32_t id) const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    for (const auto &entry : m_entries) {
        if (entry.id == id)
            return entry;
    }
    return std::nullopt;
}

size_t WatchList::frozen_count() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return static_cast<size_t>(std::count_if(m_entries.begin(), m_entries.end(), [](const WatchEntry &e) { return e.freeze != FreezeMode::off; }));
}

void WatchList::apply(MemState &mem) {
    // Copy what is frozen so that the list is not locked while the memory is written.
    std::vector<WatchEntry> frozen;
    {
        const std::lock_guard<std::mutex> lock(m_mutex);
        for (const auto &entry : m_entries) {
            if (entry.freeze != FreezeMode::off)
                frozen.push_back(entry);
        }
    }

    for (const auto &entry : frozen) {
        const auto address = resolve_watch_address(mem, entry);
        if (!address)
            continue;

        if (entry.type == ScanType::bytes) {
            const size_t size = entry.freeze_bytes.size();
            if (size == 0 || size > 4096)
                continue;
            std::vector<uint8_t> now(size);
            if (read_scan_bytes(mem, *address, now.data(), size) != size)
                continue;
            if (now != entry.freeze_bytes && write_scan_bytes(mem, *address, entry.freeze_bytes.data(), size))
                m_writes.fetch_add(1, std::memory_order_relaxed);
            continue;
        }

        const auto current = read_scan_value(mem, *address, entry.type);
        if (!current)
            continue;

        bool write = false;
        switch (entry.freeze) {
        case FreezeMode::exact: write = (*current & scan_mask(entry.type)) != (entry.freeze_value & scan_mask(entry.type)); break;
        case FreezeMode::at_least: write = scan_eval(entry.type, ScanMode::less, *current, 0, entry.freeze_value, 0); break;
        case FreezeMode::at_most: write = scan_eval(entry.type, ScanMode::greater, *current, 0, entry.freeze_value, 0); break;
        case FreezeMode::off: break;
        }
        if (write && write_scan_value(mem, *address, entry.type, entry.freeze_value))
            m_writes.fetch_add(1, std::memory_order_relaxed);
    }
}

std::vector<CodeLine> make_pointer_write_codes(uint32_t base, const std::vector<uint32_t> &offsets, CodeWidth width, uint32_t bits) {
    std::vector<CodeLine> lines;
    if (offsets.empty() || offsets.size() > max_chain)
        return lines;

    // Head: `$3W<level> <base> <first offset>`, then one line per further offset and the closing `$3300 0 <value>`.
    CodeLine head;
    head.control = static_cast<uint16_t>((uint32_t(CodeType::pointer_write) << 12) | (uint32_t(width) << 8) | offsets.size());
    head.first = base;
    head.second = offsets.front();
    lines.push_back(head);

    for (size_t i = 1; i < offsets.size(); ++i) {
        CodeLine step;
        step.control = 0x3300;
        step.first = 0;
        step.second = offsets[i];
        lines.push_back(step);
    }

    CodeLine closing;
    closing.control = 0x3300;
    closing.first = 0;
    closing.second = bits;
    lines.push_back(closing);
    return lines;
}

Cheat make_cheat_from_watch(const WatchEntry &entry, uint64_t value, const std::vector<uint8_t> &bytes) {
    Cheat cheat;
    cheat.name = entry.name.empty() ? "Cheat" : entry.name;
    cheat.enabled_on_boot = true;
    cheat.enabled = true;

    std::vector<uint8_t> data = bytes;
    if (entry.type != ScanType::bytes) {
        const uint32_t size = value_size(entry);
        for (uint32_t i = 0; i < size; ++i)
            data.push_back(static_cast<uint8_t>(value >> (i * 8)));
    }

    // The bytes go out as 32 bit words (and a tail of 16 and 8 bit ones), each one a code of its own.
    size_t done = 0;
    while (done < data.size()) {
        const size_t left = data.size() - done;
        const uint32_t chunk = (left >= 4) ? 4 : (left >= 2 ? 2 : 1);
        uint32_t bits = 0;
        for (uint32_t i = 0; i < chunk; ++i)
            bits |= uint32_t(data[done + i]) << (i * 8);

        const CodeWidth width = (chunk == 4) ? CodeWidth::bits32 : (chunk == 2 ? CodeWidth::bits16 : CodeWidth::bits8);
        if (entry.offsets.empty()) {
            CodeLine line;
            line.control = static_cast<uint16_t>((uint32_t(CodeType::write) << 12) | (uint32_t(width) << 8));
            line.first = entry.address + static_cast<uint32_t>(done);
            line.second = bits;
            cheat.lines.push_back(line);
        } else {
            std::vector<uint32_t> offsets = entry.offsets;
            offsets.back() += static_cast<uint32_t>(done);
            const auto codes = make_pointer_write_codes(entry.address, offsets, width, bits);
            cheat.lines.insert(cheat.lines.end(), codes.begin(), codes.end());
        }
        done += chunk;
    }
    return cheat;
}

} // namespace cheat
