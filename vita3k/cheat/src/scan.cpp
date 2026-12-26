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

#include <mem/functions.h>
#include <mem/ptr.h>
#include <mem/state.h>

#include <algorithm>
#include <cstring>
#include <new>

namespace cheat {

namespace {

constexpr uint32_t page_size = 4096;
// Pages copied and scanned at once, at most 1 MiB of memory is held while the lock is taken.
constexpr uint32_t chunk_pages = 256;
constexpr uint32_t first_valid_address = 0x10000;
constexpr size_t locked_batch = 512;

uint32_t total_pages(const MemState &mem) {
    return static_cast<uint32_t>(std::min<size_t>(mem.allocator.max_offset, 0x100000000ull / page_size));
}

bool page_allocated(const MemState &mem, uint32_t page) {
    return mem.allocator.free_slot_count(page, page + 1) == 0;
}

struct PageRange {
    uint32_t first = 1; // page 0 is never handed out
    uint32_t last = 0;
};

PageRange make_range(const MemState &mem, const ScanParams &params) {
    PageRange range;
    const uint32_t total = total_pages(mem);
    range.first = std::max<uint32_t>(1, params.first_address / page_size);
    range.last = total;
    if (params.last_address != 0) {
        const uint64_t end_page = (uint64_t(params.last_address) + page_size - 1) / page_size;
        range.last = static_cast<uint32_t>(std::min<uint64_t>(total, end_page));
    }
    return range;
}

uint32_t count_allocated(const MemState &mem, const PageRange &range) {
    uint32_t count = 0;
    for (uint32_t page = range.first; page < range.last;) {
        if ((page % 32 == 0) && (page + 32 <= range.last) && mem.allocator.free_slot_count(page, page + 32) == 32) {
            page += 32;
            continue;
        }
        if (page_allocated(mem, page))
            ++count;
        ++page;
    }
    return count;
}

// Calls `fn(base, data, main_size, data_size)` for the allocated memory, one run of at most `chunk_pages` pages at a time.
// `data` holds `data_size` bytes: the `main_size` of the run and the page after it when that is allocated too, so that a value
// or pattern straddling the end of the run is still seen. Returns false when `fn` or the cancellation stopped the walk.
template <typename Fn>
bool for_each_chunk(MemState &mem, const PageRange &range, const std::atomic<bool> &cancel, std::atomic<uint32_t> &progress, uint32_t allocated_total, Fn &&fn) {
    std::vector<uint8_t> buffer;
    const uint32_t total = total_pages(mem);
    uint32_t done = 0;

    for (uint32_t page = range.first; page < range.last;) {
        if (cancel.load(std::memory_order_relaxed))
            return false;
        if ((page % 32 == 0) && (page + 32 <= range.last) && mem.allocator.free_slot_count(page, page + 32) == 32) {
            page += 32;
            continue;
        }
        if (!page_allocated(mem, page)) {
            ++page;
            continue;
        }

        uint32_t run_end = page;
        while (run_end < range.last && (run_end - page) < chunk_pages && page_allocated(mem, run_end))
            ++run_end;
        const uint32_t main_pages = run_end - page;
        const uint32_t data_pages = main_pages + ((run_end < total && page_allocated(mem, run_end)) ? 1 : 0);

        buffer.resize(size_t(data_pages) * page_size);
        {
            const std::lock_guard<std::mutex> lock(mem.generation_mutex);
            for (uint32_t i = 0; i < data_pages; ++i)
                std::memcpy(buffer.data() + size_t(i) * page_size, Ptr<uint8_t>((page + i) * page_size).get(mem), page_size);
        }

        if (!fn(page * page_size, buffer.data(), main_pages * page_size, data_pages * page_size))
            return false;

        done += main_pages;
        if (allocated_total != 0)
            progress.store(static_cast<uint32_t>(uint64_t(done) * 1000 / allocated_total), std::memory_order_relaxed);
        page = run_end;
    }
    return true;
}

uint32_t step_of(ScanType type, uint32_t size, bool aligned) {
    if (type == ScanType::bytes || !aligned)
        return 1;
    // Eight byte values are only four byte aligned on the Vita.
    return std::min<uint32_t>(size, 4);
}

// Value at `address` read while the lock is held.
bool read_locked(MemState &mem, uint32_t address, uint32_t size, uint8_t *out) {
    if ((address < first_valid_address) || !is_valid_addr_range(mem, address, address + size))
        return false;
    for (uint32_t i = 0; i < size; ++i)
        out[i] = *Ptr<uint8_t>(address + i).get(mem);
    return true;
}

} // namespace

MemoryScanner::~MemoryScanner() {
    m_cancel.store(true);
    join_worker();
}

void MemoryScanner::join_worker() {
    if (m_worker.joinable())
        m_worker.join();
}

ScanError MemoryScanner::begin() {
    if (running())
        return ScanError::busy;
    join_worker();
    m_progress.store(0);
    m_cancel.store(false);
    m_error.store(ScanError::none);
    m_state.store(ScanState::running, std::memory_order_release);
    return ScanError::none;
}

ScanError MemoryScanner::start_first(MemState &mem, ScanParams params) {
    if (running())
        return ScanError::busy;

    const bool is_pattern = params.type == ScanType::bytes;
    if (!scan_mode_is_first(params.mode) || (is_pattern && (params.mode != ScanMode::exact || params.pattern.bytes.empty() || params.pattern.bytes.size() > max_pattern_bytes)))
        return ScanError::bad_request;

    if (const ScanError error = begin(); error != ScanError::none)
        return error;
    m_worker = std::thread([this, &mem, params = std::move(params)]() mutable { run_first(&mem, std::move(params)); });
    return ScanError::none;
}

ScanError MemoryScanner::start_next(MemState &mem, ScanMode mode, uint64_t value, uint64_t upper) {
    if (running())
        return ScanError::busy;
    {
        const std::lock_guard<std::mutex> lock(m_mutex);
        if (!m_current.searched)
            return ScanError::no_previous_scan;
        // A pattern only keeps its first eight bytes as the previous value.
        if (m_current.type == ScanType::bytes
            && mode != ScanMode::exact && mode != ScanMode::not_equal && mode != ScanMode::changed && mode != ScanMode::unchanged)
            return ScanError::bad_request;
    }

    if (const ScanError error = begin(); error != ScanError::none)
        return error;
    m_worker = std::thread([this, &mem, mode, value, upper] { run_next(&mem, mode, value, upper); });
    return ScanError::none;
}

void MemoryScanner::cancel() {
    m_cancel.store(true);
}

void MemoryScanner::wait() {
    join_worker();
}

void MemoryScanner::finish(ResultSet &&result) {
    const std::lock_guard<std::mutex> lock(m_mutex);
    // A copy of the whole memory is not worth keeping for undo, only a list of addresses is.
    if (m_current.searched && !m_current.snapshot) {
        m_history.push_back(std::move(m_current));
        while (m_history.size() > max_history)
            m_history.pop_front();
    }
    m_current = std::move(result);
    m_progress.store(1000);
    m_state.store(ScanState::done, std::memory_order_release);
}

void MemoryScanner::run_first(MemState *mem, ScanParams params) {
    ResultSet result;
    result.type = params.type;
    result.aligned = params.aligned;
    result.searched = true;
    result.size = scan_type_bytes(params.type, params.pattern.bytes.size());
    const uint32_t size = result.size;
    const uint32_t step = step_of(params.type, size, params.aligned);

    const PageRange range = make_range(*mem, params);
    const uint32_t allocated = count_allocated(*mem, range);

    if (params.mode == ScanMode::unknown && size_t(allocated) * page_size > max_snapshot_bytes) {
        m_error.store(ScanError::snapshot_too_large);
        m_state.store(ScanState::failed, std::memory_order_release);
        return;
    }

    if (params.type == ScanType::bytes)
        result.pattern = params.pattern;

    std::vector<ResultSet::Chunk> snapshot;
    bool ok = true;
    try {
        ok = for_each_chunk(*mem, range, m_cancel, m_progress, allocated, [&](uint32_t base, const uint8_t *data, uint32_t main_size, uint32_t data_size) {
            if (params.mode == ScanMode::unknown) {
                snapshot.push_back({ base, std::vector<uint8_t>(data, data + main_size) });
                return true;
            }

            for (uint32_t offset = 0; offset < main_size; offset += step) {
                if (offset + size > data_size)
                    break;

                bool hit;
                uint64_t current = scan_load(data + offset, size);
                if (params.type == ScanType::bytes)
                    hit = scan_pattern_matches(params.pattern, data + offset);
                else
                    hit = scan_eval(params.type, params.mode, current, current, params.value, params.upper);
                if (!hit)
                    continue;

                if (result.address.size() >= max_results) {
                    result.truncated = true;
                    return false;
                }
                result.address.push_back(base + offset);
                result.previous.push_back(current);
            }
            return true;
        });
    } catch (const std::bad_alloc &) {
        m_error.store(ScanError::snapshot_too_large);
        m_state.store(ScanState::failed, std::memory_order_release);
        return;
    }

    // Stopping at the limit is a normal end, a cancellation is not.
    if (!ok && !result.truncated) {
        m_state.store(ScanState::cancelled, std::memory_order_release);
        return;
    }
    if (params.mode == ScanMode::unknown)
        result.snapshot = std::make_shared<const std::vector<ResultSet::Chunk>>(std::move(snapshot));
    finish(std::move(result));
}

void MemoryScanner::run_next(MemState *mem, ScanMode mode, uint64_t value, uint64_t upper) {
    // The worker owns a copy of what it narrows down, the visible results stay valid until the new ones replace them.
    ResultSet source;
    {
        const std::lock_guard<std::mutex> lock(m_mutex);
        source = m_current;
    }

    ResultSet result;
    result.type = source.type;
    result.size = source.size;
    result.aligned = source.aligned;
    result.pattern = source.pattern;
    result.searched = true;
    const ScanType type = source.type;
    const uint32_t size = source.size;
    const uint32_t step = step_of(type, size, source.aligned);

    const auto fail = [&](ScanError error) {
        m_error.store(error);
        m_state.store(ScanState::failed, std::memory_order_release);
    };
    const auto cancelled = [&] {
        m_state.store(ScanState::cancelled, std::memory_order_release);
    };

    // `bytes` points at the current memory of the candidate, at least `size` bytes of it.
    const auto judge = [&](uint64_t current, uint64_t previous, const uint8_t *bytes) {
        if (type == ScanType::bytes) {
            const bool matches = scan_pattern_matches(source.pattern, bytes);
            switch (mode) {
            case ScanMode::exact: return matches;
            case ScanMode::not_equal: return !matches;
            default: return scan_eval(ScanType::s64, mode, current, previous, 0, 0);
            }
        }
        return scan_eval(type, mode, current, previous, value, upper);
    };

    const auto add_hit = [&](uint32_t address, uint64_t current) {
        if (result.address.size() >= max_results) {
            result.truncated = true;
            return false;
        }
        result.address.push_back(address);
        result.previous.push_back(current);
        return true;
    };

    if (source.snapshot) {
        const auto &snapshot = *source.snapshot;

        if (mode == ScanMode::unknown) {
            // Remember the memory again, as the new reference.
            ScanParams params;
            params.type = type;
            params.aligned = source.aligned;
            const PageRange range = make_range(*mem, params);
            const uint32_t allocated = count_allocated(*mem, range);
            if (size_t(allocated) * page_size > max_snapshot_bytes)
                return fail(ScanError::snapshot_too_large);

            std::vector<ResultSet::Chunk> fresh;
            try {
                const bool ok = for_each_chunk(*mem, range, m_cancel, m_progress, allocated, [&](uint32_t base, const uint8_t *data, uint32_t main_size, uint32_t) {
                    fresh.push_back({ base, std::vector<uint8_t>(data, data + main_size) });
                    return true;
                });
                if (!ok)
                    return cancelled();
            } catch (const std::bad_alloc &) {
                return fail(ScanError::snapshot_too_large);
            }
            result.snapshot = std::make_shared<const std::vector<ResultSet::Chunk>>(std::move(fresh));
            return finish(std::move(result));
        }

        size_t all = 0;
        for (const auto &chunk : snapshot)
            all += chunk.data.size();
        size_t done = 0;

        std::vector<uint8_t> now;
        for (const auto &chunk : snapshot) {
            if (m_cancel.load(std::memory_order_relaxed))
                return cancelled();

            const auto length = static_cast<uint32_t>(chunk.data.size());
            now.assign(size_t(length) + page_size, 0);
            std::vector<bool> page_ok(length / page_size + 1, false);
            {
                const std::lock_guard<std::mutex> lock(mem->generation_mutex);
                for (uint32_t i = 0; i * page_size < length; ++i) {
                    const uint32_t page = chunk.base / page_size + i;
                    if (!page_allocated(*mem, page))
                        continue;
                    std::memcpy(now.data() + size_t(i) * page_size, Ptr<uint8_t>(page * page_size).get(*mem), page_size);
                    page_ok[i] = true;
                }
            }

            bool stop = false;
            for (uint32_t offset = 0; offset + size <= length; offset += step) {
                // A page that disappeared since the snapshot cannot be compared.
                if (!page_ok[offset / page_size] || !page_ok[(offset + size - 1) / page_size])
                    continue;
                const uint64_t current = scan_load(now.data() + offset, size);
                const uint64_t previous = scan_load(chunk.data.data() + offset, size);
                if (!judge(current, previous, now.data() + offset))
                    continue;
                if (!add_hit(chunk.base + offset, current)) {
                    stop = true;
                    break;
                }
            }
            done += length;
            m_progress.store(static_cast<uint32_t>(uint64_t(done) * 1000 / std::max<size_t>(all, 1)), std::memory_order_relaxed);
            if (stop)
                break;
        }
        return finish(std::move(result));
    }

    // Narrow down a list of addresses, in batches so that the lock is not held for long.
    const size_t count = source.address.size();
    std::vector<uint8_t> batch;
    std::vector<bool> readable;
    for (size_t begin = 0; begin < count; begin += locked_batch) {
        if (m_cancel.load(std::memory_order_relaxed))
            return cancelled();

        const size_t end = std::min(count, begin + locked_batch);
        batch.assign((end - begin) * size, 0);
        readable.assign(end - begin, false);
        {
            const std::lock_guard<std::mutex> lock(mem->generation_mutex);
            for (size_t i = begin; i < end; ++i)
                readable[i - begin] = read_locked(*mem, source.address[i], size, batch.data() + (i - begin) * size);
        }

        bool stop = false;
        for (size_t i = begin; i < end; ++i) {
            if (!readable[i - begin])
                continue;
            const uint8_t *bytes = batch.data() + (i - begin) * size;
            const uint64_t current = scan_load(bytes, std::min<uint32_t>(size, 8));
            if (!judge(current, source.previous[i], bytes))
                continue;
            if (!add_hit(source.address[i], current)) {
                stop = true;
                break;
            }
        }
        m_progress.store(static_cast<uint32_t>(uint64_t(end) * 1000 / std::max<size_t>(count, 1)), std::memory_order_relaxed);
        if (stop)
            break;
    }
    finish(std::move(result));
}

bool MemoryScanner::has_results() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return m_current.searched;
}

bool MemoryScanner::has_snapshot() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return m_current.snapshot && !m_current.snapshot->empty();
}

size_t MemoryScanner::result_count() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return m_current.address.size();
}

bool MemoryScanner::truncated() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return m_current.truncated;
}

ScanType MemoryScanner::type() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return m_current.type;
}

uint32_t MemoryScanner::value_size() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return m_current.size;
}

std::vector<uint32_t> MemoryScanner::addresses(size_t offset, size_t count) const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    std::vector<uint32_t> out;
    if (offset >= m_current.address.size())
        return out;
    const size_t end = std::min(m_current.address.size(), offset + count);
    out.assign(m_current.address.begin() + static_cast<std::ptrdiff_t>(offset), m_current.address.begin() + static_cast<std::ptrdiff_t>(end));
    return out;
}

std::vector<ScanHit> MemoryScanner::page(MemState &mem, size_t offset, size_t count) const {
    std::vector<ScanHit> out;
    std::vector<uint64_t> previous;
    uint32_t size;
    {
        const std::lock_guard<std::mutex> lock(m_mutex);
        if (offset >= m_current.address.size())
            return out;
        const size_t end = std::min(m_current.address.size(), offset + count);
        size = std::min<uint32_t>(m_current.size, 8);
        for (size_t i = offset; i < end; ++i) {
            ScanHit hit;
            hit.address = m_current.address[i];
            hit.previous = m_current.previous[i];
            out.push_back(hit);
        }
    }

    const std::lock_guard<std::mutex> lock(mem.generation_mutex);
    for (auto &hit : out) {
        uint8_t bytes[8] = {};
        hit.valid = read_locked(mem, hit.address, size, bytes);
        if (hit.valid)
            hit.value = scan_load(bytes, size);
    }
    return out;
}

bool MemoryScanner::can_undo() const {
    const std::lock_guard<std::mutex> lock(m_mutex);
    return !m_history.empty() && !running();
}

bool MemoryScanner::undo() {
    const std::lock_guard<std::mutex> lock(m_mutex);
    if (m_history.empty() || running())
        return false;
    m_current = std::move(m_history.back());
    m_history.pop_back();
    return true;
}

void MemoryScanner::clear() {
    m_cancel.store(true);
    join_worker();
    const std::lock_guard<std::mutex> lock(m_mutex);
    m_current = ResultSet{};
    m_history.clear();
    m_state.store(ScanState::idle, std::memory_order_release);
    m_error.store(ScanError::none);
    m_progress.store(0);
}

std::optional<uint64_t> read_scan_value(MemState &mem, uint32_t address, ScanType type, size_t pattern_size) {
    const uint32_t size = std::min<uint32_t>(scan_type_bytes(type, pattern_size), 8);
    if (size == 0)
        return std::nullopt;
    uint8_t bytes[8] = {};
    const std::lock_guard<std::mutex> lock(mem.generation_mutex);
    if (!read_locked(mem, address, size, bytes))
        return std::nullopt;
    return scan_load(bytes, size);
}

bool write_scan_value(MemState &mem, uint32_t address, ScanType type, uint64_t bits) {
    if (type == ScanType::bytes)
        return false;
    const uint32_t size = scan_type_bytes(type);
    uint8_t bytes[8];
    for (uint32_t i = 0; i < size; ++i)
        bytes[i] = static_cast<uint8_t>(bits >> (i * 8));
    return write_scan_bytes(mem, address, bytes, size);
}

size_t read_scan_bytes(MemState &mem, uint32_t address, uint8_t *out, size_t size) {
    size_t got = 0;
    const std::lock_guard<std::mutex> lock(mem.generation_mutex);
    while (got < size) {
        const uint32_t current = address + static_cast<uint32_t>(got);
        if (current < address && got != 0)
            break; // wrapped around the end of the address space
        const uint32_t to_page_end = page_size - (current % page_size);
        const auto part = static_cast<uint32_t>(std::min<size_t>(size - got, to_page_end));
        if (!read_locked(mem, current, part, out + got))
            break;
        got += part;
    }
    return got;
}

bool write_scan_bytes(MemState &mem, uint32_t address, const uint8_t *data, size_t size) {
    const std::lock_guard<std::mutex> lock(mem.generation_mutex);
    if ((address < first_valid_address) || size == 0 || (uint64_t(address) + size > 0x100000000ull)
        || !is_valid_addr_range(mem, address, address + static_cast<uint32_t>(size)))
        return false;
    for (size_t i = 0; i < size; ++i)
        *Ptr<uint8_t>(address + static_cast<uint32_t>(i)).get(mem) = data[i];
    return true;
}

std::vector<PointerHit> find_pointers(MemState &mem, uint32_t target, uint32_t max_offset, size_t limit, const std::atomic<bool> *cancel) {
    std::vector<PointerHit> hits;
    if (limit == 0)
        return hits;

    PageRange range;
    range.first = 1;
    range.last = total_pages(mem);
    const std::atomic<bool> never{ false };
    std::atomic<uint32_t> progress{ 0 };
    // Collect more than asked for, the nearest ones are kept at the end.
    const size_t keep = limit * 8;

    for_each_chunk(mem, range, cancel ? *cancel : never, progress, 0, [&](uint32_t base, const uint8_t *data, uint32_t main_size, uint32_t data_size) {
        for (uint32_t offset = 0; offset + 4 <= main_size && offset + 4 <= data_size; offset += 4) {
            uint32_t value;
            std::memcpy(&value, data + offset, 4);
            if (value > target || (target - value) > max_offset || value < first_valid_address)
                continue;
            hits.push_back({ base + offset, value, target - value });
            if (hits.size() >= keep)
                return false;
        }
        return true;
    });

    std::sort(hits.begin(), hits.end(), [](const PointerHit &a, const PointerHit &b) {
        return a.offset != b.offset ? a.offset < b.offset : a.address < b.address;
    });
    if (hits.size() > limit)
        hits.resize(limit);
    return hits;
}

} // namespace cheat
