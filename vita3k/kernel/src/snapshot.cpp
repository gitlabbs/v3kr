// Vita3R: experimental game state snapshot (save states, phase 0), see snapshot.h
#include <kernel/snapshot.h>

#include <cpu/functions.h>
#include <kernel/state.h>
#include <nids/functions.h>
#include <kernel/thread/thread_state.h>
#include <mem/ptr.h>
#include <mem/state.h>
#include <util/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include <fmt/format.h>

namespace kernel_snapshot {

namespace {

constexpr uint32_t page_size = 4096;
constexpr size_t max_held_bytes = size_t(640) << 20;

struct Chunk {
    uint32_t base = 0;
    std::vector<uint8_t> data;
};

struct ThreadRecord {
    SceUID id = 0;
    std::string name;
    int status = 0;
    std::string wait_kind;
    SceUID wait_uid = 0;
    uint32_t last_import_nid = 0;
    bool inside_hle = false;
    uint32_t pc = 0;
    uint32_t sp = 0;
    uint32_t lr = 0;
    bool restorable = true;
    std::string verdict;
};

struct Held {
    std::vector<Chunk> chunks;
    std::vector<ThreadRecord> threads;
    uint64_t bytes = 0;
};

std::mutex held_mutex;
Held held;
std::atomic<bool> busy{ false };

const char *status_name(ThreadStatus status) {
    switch (status) {
    case ThreadStatus::run: return "run";
    case ThreadStatus::suspend: return "suspend";
    case ThreadStatus::wait: return "wait";
    case ThreadStatus::dormant: return "dormant";
    default: return "other";
    }
}

bool known_wait_kind(const std::string &kind) {
    return kind == "sema" || kind == "evf" || kind == "mutex" || kind == "cond" || kind == "event" || kind == "rwlock";
}

uint32_t total_pages(const MemState &mem) {
    return static_cast<uint32_t>(std::min<size_t>(mem.allocator.max_offset, 0x100000000ull / page_size));
}

bool page_allocated(const MemState &mem, uint32_t page) {
    return mem.allocator.free_slot_count(page, page + 1) == 0;
}

} // namespace

Summary take(KernelState &kernel, MemState &mem) {
    Summary out;
    if (busy.exchange(true)) {
        out.report = "Снимок уже выполняется";
        return out;
    }
    const auto start = std::chrono::steady_clock::now();
    Held fresh;

    // a thread can be inside a host call that waits for another guest thread (which is parked by the stop): try several times
    int not_parked = 0;
    int attempts = 0;
    std::chrono::steady_clock::time_point stopped;
    std::string blocked_details;
    for (;;) {
    ++attempts;
    fresh.threads.clear();
    not_parked = kernel.stop_world(0, std::chrono::milliseconds(400));
    stopped = std::chrono::steady_clock::now();
    blocked_details.clear();
    std::vector<ThreadStatePtr> stuck;

    // ---- threads ----
    {
        const std::lock_guard<std::mutex> lock(kernel.mutex);
        for (const auto &entry : kernel.threads) {
            const auto &t = entry.second;
            if (!t)
                continue;
            ThreadRecord rec;
            rec.id = t->id;
            rec.name = t->name;
            rec.last_import_nid = t->last_import_nid;
            rec.inside_hle = t->inside_hle();
            {
                const std::lock_guard<std::mutex> tl(t->mutex);
                rec.status = static_cast<int>(t->status);
                if (t->wait_prim_kind)
                    rec.wait_kind = t->wait_prim_kind;
                rec.wait_uid = t->wait_prim_uid;
                if (t->cpu) {
                    rec.pc = read_pc(*t->cpu);
                    rec.sp = read_sp(*t->cpu);
                    rec.lr = read_lr(*t->cpu);
                }
                if (t->status == ThreadStatus::run) {
                    rec.restorable = false;
                    const char *import = import_name(rec.last_import_nid);
                    rec.verdict = fmt::format("не остановился: в вызове HLE={}, последний вызов {} (NID 0x{:08X}), lr вызова 0x{:08X}, r0-r3={:X} {:X} {:X} {:X}; {}",
                        rec.inside_hle ? "да" : "нет", import ? import : "?", rec.last_import_nid, t->last_import_lr,
                        read_reg(*t->cpu, 0), read_reg(*t->cpu, 1), read_reg(*t->cpu, 2), read_reg(*t->cpu, 3), t->describe_suspend_state());
                    stuck.push_back(t); // traceback later: it takes kernel.mutex (find_module_by_addr), which is held here
                } else if (t->status == ThreadStatus::wait) {
                    if (known_wait_kind(rec.wait_kind)) {
                        rec.verdict = "ждёт: " + rec.wait_kind + " (перезапуск вызова возможен)";
                    } else {
                        rec.restorable = false;
                        rec.verdict = fmt::format("ждёт неизвестным способом (последний вызов NID 0x{:08X}, вид '{}')", rec.last_import_nid, rec.wait_kind);
                    }
                } else if (t->status == ThreadStatus::suspend) {
                    rec.verdict = rec.inside_hle ? "остановлен внутри вызова HLE" : "остановлен в коде игры";
                } else {
                    rec.verdict = "не запущен";
                }
            }
            fresh.threads.push_back(std::move(rec));
        }
    }

    for (const auto &t : stuck)
        blocked_details += "\n" + t->log_stack_traceback();

    if (not_parked == 0 || attempts >= 4)
        break;
    kernel.resume_world();
    std::this_thread::sleep_for(std::chrono::milliseconds(250));
    }

    // ---- memory ----
    uint64_t allocated_pages = 0;
    bool too_large = false;
    if (not_parked == 0) {
        const uint32_t total = total_pages(mem);
        const std::lock_guard<std::mutex> lock(mem.generation_mutex);
        for (uint32_t page = 1; page < total;) {
            if ((page % 32 == 0) && (page + 32 <= total) && mem.allocator.free_slot_count(page, page + 32) == 32) {
                page += 32;
                continue;
            }
            if (!page_allocated(mem, page)) {
                ++page;
                continue;
            }
            uint32_t run_end = page;
            while (run_end < total && (run_end - page) < 256 && page_allocated(mem, run_end))
                ++run_end;
            const uint32_t pages = run_end - page;
            allocated_pages += pages;
            if (!too_large && fresh.bytes + uint64_t(pages) * page_size > max_held_bytes)
                too_large = true;
            if (!too_large) {
                Chunk chunk;
                chunk.base = page * page_size;
                chunk.data.resize(size_t(pages) * page_size);
                for (uint32_t i = 0; i < pages; ++i)
                    std::memcpy(chunk.data.data() + size_t(i) * page_size, Ptr<uint8_t>((page + i) * page_size).get(mem), page_size);
                fresh.bytes += chunk.data.size();
                fresh.chunks.push_back(std::move(chunk));
            }
            page = run_end;
        }
    }

    kernel.resume_world();
    const auto done = std::chrono::steady_clock::now();

    // ---- kernel objects (counts) ----
    size_t sema = 0, mtx = 0, lwmtx = 0, evf = 0, cond = 0, lwcond = 0, tmr = 0, evt = 0, rw = 0, pipe = 0, cb = 0, modules = 0;
    {
        const std::lock_guard<std::mutex> lock(kernel.mutex);
        sema = kernel.semaphores.size();
        mtx = kernel.mutexes.size();
        lwmtx = kernel.lwmutexes.size();
        evf = kernel.eventflags.size();
        cond = kernel.condvars.size();
        lwcond = kernel.lwcondvars.size();
        tmr = kernel.timers.size();
        evt = kernel.simple_events.size();
        rw = kernel.rwlocks.size();
        pipe = kernel.msgpipes.size();
        cb = kernel.callbacks.size();
        modules = kernel.loaded_modules.size();
    }

    size_t blockers = 0;
    std::string lines;
    for (const auto &rec : fresh.threads) {
        if (!rec.restorable)
            ++blockers;
        lines += fmt::format("\n  [{}] {} ({}) pc=0x{:08X} sp=0x{:08X}: {}", status_name(static_cast<ThreadStatus>(rec.status)), rec.name, rec.id, rec.pc, rec.sp, rec.verdict);
    }

    const auto ms = [](auto a, auto b) { return std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count(); };
    out.ok = (not_parked == 0) && !too_large;
    out.report = fmt::format(
        "Снимок состояния (эксперимент): {}\n"
        "Остановка потоков: {} мс, попыток {}, не остановилось: {}\n"
        "Память: {} МБ выделено, скопировано {} МБ{}; копирование {} мс\n"
        "Потоков: {}, из них мешают восстановлению: {}\n"
        "Объекты: семафоры {}, мьютексы {} (lw {}), флаги {}, условные {} (lw {}), таймеры {}, события {}, rwlock {}, msgpipe {}, колбэки {}, модули {}\n"
        "Потоки:{}{}",
        out.ok ? "удался" : "НЕ удался", ms(start, stopped), attempts, not_parked,
        allocated_pages * page_size >> 20, fresh.bytes >> 20, too_large ? " (превышен предел 640 МБ)" : "", ms(stopped, done),
        fresh.threads.size(), blockers,
        sema, mtx, lwmtx, evf, cond, lwcond, tmr, evt, rw, pipe, cb, modules, lines, blocked_details);
    LOG_INFO("[STATE] {}", out.report);

    if (out.ok) {
        const std::lock_guard<std::mutex> lock(held_mutex);
        held = std::move(fresh);
    }
    busy.store(false);
    return out;
}

void discard() {
    const std::lock_guard<std::mutex> lock(held_mutex);
    held = Held{};
}

uint64_t held_bytes() {
    const std::lock_guard<std::mutex> lock(held_mutex);
    return held.bytes;
}

} // namespace kernel_snapshot
