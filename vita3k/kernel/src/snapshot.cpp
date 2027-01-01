// Vita3R: experimental game state snapshot (save states, phase 0), see snapshot.h
#include <kernel/snapshot.h>

#include <cpu/functions.h>
#include <kernel/state.h>
#include <kernel/sync_primitives.h>
#include <nids/functions.h>
#include <kernel/thread/thread_state.h>
#include <mem/functions.h>
#include <mem/ptr.h>
#include <mem/state.h>
#include <util/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <functional>
#include <cstring>
#include <map>
#include <set>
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

// one allocation of the guest address space (what alloc/free work with)
struct MemBlock {
    uint32_t page = 0;
    uint32_t pages = 0;
    std::string name;
    bool operator<(const MemBlock &o) const { return page < o.page; }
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
    bool has_ctx = false;
    uint32_t entry = 0;
    int priority = 0;
    int32_t affinity = 0;
    int stack_size = 0;
    uint32_t stack_addr = 0;
    uint32_t tls_addr = 0;
    bool rewind = false; //!< waiting inside an import stub: the call can be issued again from the svc
    CPUContext ctx;
    std::string verdict;
};

struct RwState {
    int32_t lock_count = 0;
    SceUID writer = 0;
    std::map<SceUID, int32_t> read_holds;
};

struct SemaDesc {
    std::string name;
    uint32_t attr = 0;
    int init_val = 0, max = 0;
};

struct MutexDesc {
    std::string name;
    uint32_t attr = 0;
    int init_count = 0;
    uint32_t workarea = 0;
};

struct Objects {
    bool valid = false;
    std::map<SceUID, SemaDesc> sema_desc;
    std::map<SceUID, MutexDesc> mutex_desc, lwmutex_desc;
    std::map<SceUID, int> sema, evf;
    std::map<SceUID, std::pair<int, SceUID>> mutex, lwmutex; //!< lock count, owner
    std::map<SceUID, RwState> rw;
    std::map<SceUID, uint32_t> event_pattern;
    std::set<SceUID> condvars, lwcondvars, timers, msgpipes;
};

struct Held {
    std::vector<Chunk> chunks;
    std::vector<MemBlock> blocks;
    std::vector<ThreadRecord> threads;
    Objects objects;
    std::shared_ptr<void> host_state;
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

uint32_t total_pages(const MemState &mem) {
    return static_cast<uint32_t>(std::min<size_t>(mem.allocator.max_offset, 0x100000000ull / page_size));
}

bool page_allocated(const MemState &mem, uint32_t page) {
    return mem.allocator.free_slot_count(page, page + 1) == 0;
}


// The renderer's guest thread can sit inside sceGxmDisplayQueueAddEntry waiting for the display-queue thread to take an entry.
// Stopping everybody at once then deadlocks (the queue thread parks first, the renderer thread never leaves the call).
// So: stop everything except the display-queue thread, and stop that one last.
std::mutex quiesce_mutex;
HostHooks host_hooks;
std::function<std::vector<std::pair<uint32_t, uint32_t>>()> exclude_hook;
std::function<void()> quiesce_hook;

int stop_world_ordered(KernelState &kernel, std::chrono::milliseconds budget) {
    ThreadStatePtr queue_thread;
    {
        const std::lock_guard<std::mutex> lock(kernel.mutex);
        for (const auto &entry : kernel.threads) {
            if (entry.second && entry.second->name == "SceGxmDisplayQueue") {
                queue_thread = entry.second;
                break;
            }
        }
    }
    int not_parked = kernel.stop_world(queue_thread ? queue_thread->id : 0, budget);
    // the guest threads that feed the queue are parked now: let the queue thread finish the frame it is in the middle of,
    // so that it is idle (dormant) when it is stopped and no display callback is cut in half
    {
        std::function<void()> hook;
        {
            const std::lock_guard<std::mutex> lock(quiesce_mutex);
            hook = quiesce_hook;
        }
        if (hook)
            hook();
    }
    if (queue_thread) {
        if (!kernel.stop_world_add(queue_thread, budget))
            ++not_parked;
    }
    return not_parked;
}

std::vector<MemBlock> collect_blocks(MemState &mem) {
    std::vector<MemBlock> out;
    const std::lock_guard<std::mutex> lock(mem.generation_mutex);
    const uint32_t total = total_pages(mem);
    for (uint32_t page = 1; page < total; ++page) {
        const AllocMemPage &entry = mem.alloc_table[page];
        if (!entry.allocated)
            continue;
        MemBlock block;
        block.page = page;
        block.pages = entry.size;
        const auto name = mem.page_name_map.find(static_cast<int>(page));
        if (name != mem.page_name_map.end())
            block.name = name->second;
        out.push_back(std::move(block));
    }
    return out;
}

// the threads that stayed in "run" after a world stop: what they are doing and in which call
std::string unparked_report(KernelState &kernel) {
    std::vector<ThreadStatePtr> all;
    {
        const std::lock_guard<std::mutex> lock(kernel.mutex);
        for (const auto &entry : kernel.threads) {
            if (entry.second)
                all.push_back(entry.second);
        }
    }
    std::string out;
    for (const auto &t : all) {
        const std::lock_guard<std::mutex> tl(t->mutex);
        if (t->status != ThreadStatus::run)
            continue;
        const char *import = import_name(t->last_import_nid);
        out += fmt::format("\n  '{}' ({}): в вызове HLE={}, последний вызов {} (NID 0x{:08X}), lr вызова 0x{:08X}; {}", t->name, t->id,
            t->inside_hle() ? "да" : "нет", import ? import : "?", t->last_import_nid, t->last_import_lr, t->describe_suspend_state());
    }
    return out;
}

template <typename Table>
std::vector<typename Table::mapped_type> list_objects(KernelState &kernel, Table &table) {
    std::vector<typename Table::mapped_type> out;
    const std::lock_guard<std::mutex> lock(kernel.mutex);
    for (auto &entry : table)
        out.push_back(entry.second);
    return out;
}

template <typename Table>
std::set<SceUID> uids_of(KernelState &kernel, Table &table) {
    std::set<SceUID> out;
    const std::lock_guard<std::mutex> lock(kernel.mutex);
    for (auto &entry : table)
        out.insert(entry.first);
    return out;
}

void capture_objects(KernelState &kernel, Objects &o) {
    for (const auto &x : list_objects(kernel, kernel.semaphores)) {
        const std::lock_guard<std::mutex> lock(x->mutex);
        o.sema[x->uid] = x->val;
        o.sema_desc[x->uid] = { x->name, x->attr, x->init_val, x->max };
    }
    for (const auto &x : list_objects(kernel, kernel.eventflags)) {
        const std::lock_guard<std::mutex> lock(x->mutex);
        o.evf[x->uid] = x->flags;
    }
    for (const auto &x : list_objects(kernel, kernel.mutexes)) {
        const std::lock_guard<std::mutex> lock(x->mutex);
        o.mutex[x->uid] = { x->lock_count, x->owner_id };
        o.mutex_desc[x->uid] = { x->name, x->attr, x->init_count, x->workarea.address() };
    }
    for (const auto &x : list_objects(kernel, kernel.lwmutexes)) {
        const std::lock_guard<std::mutex> lock(x->mutex);
        o.lwmutex[x->uid] = { x->lock_count, x->owner_id };
        o.lwmutex_desc[x->uid] = { x->name, x->attr, x->init_count, x->workarea.address() };
    }
    for (const auto &x : list_objects(kernel, kernel.rwlocks)) {
        const std::lock_guard<std::mutex> lock(x->mutex);
        RwState st;
        st.lock_count = x->lock_count;
        st.writer = x->writer ? x->writer->id : 0;
        st.read_holds = x->read_holds;
        o.rw[x->uid] = std::move(st);
    }
    for (const auto &x : list_objects(kernel, kernel.simple_events)) {
        const std::lock_guard<std::mutex> lock(x->mutex);
        o.event_pattern[x->uid] = x->pattern;
    }
    o.condvars = uids_of(kernel, kernel.condvars);
    o.lwcondvars = uids_of(kernel, kernel.lwcondvars);
    o.timers = uids_of(kernel, kernel.timers);
    o.msgpipes = uids_of(kernel, kernel.msgpipes);
    o.valid = true;
}

std::string missing_ids(const std::set<SceUID> &now, const std::set<SceUID> &saved, const char *what) {
    std::string out;
    for (const SceUID uid : saved) {
        if (!now.count(uid))
            out += fmt::format(" {}#{}", what, uid);
    }
    return out;
}

template <typename Map>
std::set<SceUID> keys_of(const Map &m) {
    std::set<SceUID> out;
    for (const auto &e : m)
        out.insert(e.first);
    return out;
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
    not_parked = stop_world_ordered(kernel, std::chrono::milliseconds(800));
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
            rec.entry = t->entry_point;
            rec.priority = t->priority;
            rec.affinity = t->affinity_mask;
            rec.stack_size = t->stack_size;
            rec.stack_addr = t->stack.get();
            rec.tls_addr = t->tls.get();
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
                    const char *import = import_name(rec.last_import_nid);
                    const std::string what = !rec.wait_kind.empty() ? rec.wait_kind : std::string(import ? import : "?");
                    if (t->cpu) {
                        rec.ctx = save_context(*t->cpu);
                        rec.has_ctx = true;
                        uint32_t stub[2] = {};
                        if (rec.pc >= 8 && !(rec.ctx.cpsr & 0x20) && debug_safe_copy_guest(mem, rec.pc - 4, stub, sizeof(stub)) && stub[0] == 0xEF000000u && stub[1] == 0xE1A0F00Eu)
                            rec.rewind = true;
                    }
                    if (rec.rewind) {
                        rec.verdict = "ждёт: " + what + " (вызов можно выполнить заново)";
                    } else {
                        rec.restorable = false;
                        rec.verdict = fmt::format("ждёт: {}, но это не заглушка импорта - заново вызвать нельзя (NID 0x{:08X})", what, rec.last_import_nid);
                    }
                } else if (t->status == ThreadStatus::suspend) {
                    if (t->cpu) {
                        rec.ctx = save_context(*t->cpu);
                        rec.has_ctx = true;
                    }
                    if (rec.inside_hle) {
                        rec.restorable = false;
                        rec.verdict = "остановлен внутри вызова HLE";
                    } else {
                        rec.verdict = "остановлен в коде игры";
                    }
                } else {
                    rec.verdict = "не запущен";
                }
            }
            fresh.threads.push_back(std::move(rec));
        }
    }

    for (const auto &t : stuck)
        blocked_details += "\n" + t->log_stack_traceback();

    if (not_parked == 0 || attempts >= 8)
        break;
    kernel.resume_world();
    std::this_thread::sleep_for(std::chrono::milliseconds(120 + 40 * attempts));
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

    if (not_parked == 0 && !too_large) {
        capture_objects(kernel, fresh.objects);
        {
            HostHooks hh;
            {
                const std::lock_guard<std::mutex> hl(quiesce_mutex);
                hh = host_hooks;
            }
            if (hh.capture)
                fresh.host_state = hh.capture();
        }
        fresh.blocks = collect_blocks(mem);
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

Summary restore(KernelState &kernel, MemState &mem) {
    Summary out;
    if (busy.exchange(true)) {
        out.report = "Снимок или загрузка уже выполняется";
        return out;
    }
    struct Release {
        ~Release() { busy.store(false); }
    } release;
    const std::lock_guard<std::mutex> held_lock(held_mutex);
    if (!held.objects.valid || held.chunks.empty()) {
        out.report = "Загрузка снимка: сначала сделайте снимок";
        return out;
    }
    const auto start = std::chrono::steady_clock::now();
    const auto ms = [](auto a, auto b) { return std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count(); };

    // Watchdog: a load that hangs must never keep the game stopped. After 20 s it logs the stage and resumes the world.
    static const char *const stage_names[] = { "остановка потоков", "проверки", "прерывание ожиданий", "возврат памяти", "возврат объектов ядра", "возврат регистров", "возобновление" };
    std::atomic<int> stage{ 0 };
    std::atomic<bool> timed_out{ false };
    std::mutex wd_mutex;
    std::condition_variable wd_cv;
    bool wd_done = false;
    std::thread watchdog([&] {
        std::unique_lock<std::mutex> lk(wd_mutex);
        if (!wd_cv.wait_for(lk, std::chrono::seconds(20), [&] { return wd_done; })) {
            timed_out.store(true);
            LOG_ERROR("[STATE] загрузка зависла на этапе '{}' - мир принудительно возобновляется", stage_names[stage.load()]);
            kernel.resume_world();
        }
    });
    struct WatchdogJoin {
        std::mutex &m;
        std::condition_variable &cv;
        bool &done;
        std::thread &t;
        ~WatchdogJoin() {
            {
                const std::lock_guard<std::mutex> lk(m);
                done = true;
            }
            cv.notify_all();
            t.join();
        }
    } watchdog_join{ wd_mutex, wd_cv, wd_done, watchdog };
    const auto enter = [&](int st) {
        stage.store(st);
        LOG_INFO("[STATE] загрузка: этап '{}' ({} мс)", stage_names[st], ms(start, std::chrono::steady_clock::now()));
    };
    enter(0);

    int not_parked = 0;
    int attempts = 0;
    std::string unparked;
    for (;;) {
        ++attempts;
        not_parked = stop_world_ordered(kernel, std::chrono::milliseconds(800));
        if (not_parked == 0 || attempts >= 8)
            break;
        unparked = unparked_report(kernel);
        kernel.resume_world();
        std::this_thread::sleep_for(std::chrono::milliseconds(120 + 40 * attempts));
    }
    if (not_parked != 0)
        unparked = unparked_report(kernel);
    const auto stopped = std::chrono::steady_clock::now();

    const auto refuse = [&](const std::string &why, bool changed) {
        kernel.resume_world();
        out.ok = false;
        out.report = fmt::format("Загрузка снимка (эксперимент): НЕ выполнена\nПричина: {}\n{}", why,
            changed ? "Игра могла быть затронута: ожидания потоков были прерваны." : "Память и регистры не изменялись.");
        LOG_WARN("[STATE] {}", out.report);
        return out;
    };

    enter(1);
    if (not_parked != 0)
        return refuse(fmt::format("{} поток(ов) не остановились за {} попыток:{}", not_parked, attempts, unparked), false);

    // ---- can this snapshot still be put back? (nothing is changed here) ----
    std::map<SceUID, ThreadStatePtr> now;
    {
        const std::lock_guard<std::mutex> lock(kernel.mutex);
        for (const auto &entry : kernel.threads) {
            if (entry.second)
                now[entry.first] = entry.second;
        }
    }
    std::set<SceUID> saved_ids;
    std::vector<const ThreadRecord *> to_recreate;
    for (const auto &rec : held.threads) {
        saved_ids.insert(rec.id);
        if (!now.count(rec.id)) {
            if (!rec.stack_addr || !rec.tls_addr)
                return refuse(fmt::format("поток '{}' ({}) уже завершён, а его стек в снимке не записан", rec.name, rec.id), false);
            to_recreate.push_back(&rec);
        }
    }
    std::vector<ThreadStatePtr> to_delete;
    for (const auto &entry : now) {
        if (!saved_ids.count(entry.first))
            to_delete.push_back(entry.second);
    }
    for (const auto &rec : held.threads) {
        if (!now.count(rec.id)) {
            if (rec.status != static_cast<int>(ThreadStatus::dormant) && (!rec.restorable || !rec.has_ctx))
                return refuse(fmt::format("поток '{}' ({}) нельзя вернуть: {}", rec.name, rec.id, rec.verdict), false);
            continue;
        }
        if (rec.status == static_cast<int>(ThreadStatus::dormant)) {
            const auto &t = now[rec.id];
            const std::lock_guard<std::mutex> tl(t->mutex);
            if (t->status != ThreadStatus::dormant)
                return refuse(fmt::format("поток '{}' ({}) был неактивен, а теперь запущен", rec.name, rec.id), false);
        } else if (!rec.restorable || !rec.has_ctx) {
            return refuse(fmt::format("поток '{}' ({}) нельзя вернуть: {}", rec.name, rec.id, rec.verdict), false);
        }
    }
    {
        const Objects &o = held.objects;
        std::string gone;
        // semaphores, mutexes and lw mutexes deleted since the snapshot are made again later
        gone += "";
        gone += missing_ids(uids_of(kernel, kernel.eventflags), keys_of(o.evf), "флаг");
        gone += missing_ids(uids_of(kernel, kernel.rwlocks), keys_of(o.rw), "rwlock");
        gone += missing_ids(uids_of(kernel, kernel.simple_events), keys_of(o.event_pattern), "событие");
        gone += missing_ids(uids_of(kernel, kernel.condvars), o.condvars, "условная");
        gone += missing_ids(uids_of(kernel, kernel.lwcondvars), o.lwcondvars, "lw-условная");
        gone += missing_ids(uids_of(kernel, kernel.timers), o.timers, "таймер");
        gone += missing_ids(uids_of(kernel, kernel.msgpipes), o.msgpipes, "msgpipe");
        if (!gone.empty())
            return refuse("после снимка удалены объекты ядра:" + gone, false);
    }
    HostHooks hooks;
    {
        const std::lock_guard<std::mutex> hl(quiesce_mutex);
        hooks = host_hooks;
    }
    if (hooks.validate && held.host_state) {
        const std::string why = hooks.validate(held.host_state);
        if (!why.empty())
            return refuse(why, false);
    }
    // ---- end every wait; the woken threads run back to the loop and park again ----
    enter(2);
    std::string stuck;
    bool parked = false;
    const auto wake_deadline = std::chrono::steady_clock::now() + std::chrono::seconds(4);
    for (int round = 0;; ++round) {
        stuck.clear();
        for (const auto &rec : held.threads) {
            if (rec.status == static_cast<int>(ThreadStatus::dormant) || !now.count(rec.id))
                continue;
            const auto &t = now[rec.id];
            std::unique_lock<std::mutex> tl(t->mutex, std::try_to_lock);
            if (!tl.owns_lock() || t->status != ThreadStatus::suspend || t->inside_hle())
                stuck += fmt::format(" {}({}){}", rec.name, rec.id, tl.owns_lock() ? "" : "[занят]");
        }
        if (stuck.empty()) {
            parked = true;
            break;
        }
        if (std::chrono::steady_clock::now() > wake_deadline || timed_out.load())
            break;
        int busy_objects = 0;
        abort_all_waits(kernel, &busy_objects);
        if (busy_objects)
            LOG_INFO("[STATE] загрузка: объектов ядра занято (пропущено): {}", busy_objects);
        if (round >= 1) {
            // waits that are not on a kernel object (audio output, delay): wake them directly
            for (const auto &rec : held.threads) {
                if (!now.count(rec.id))
                    continue;
                const auto &t = now[rec.id];
                std::unique_lock<std::mutex> tl(t->mutex, std::try_to_lock);
                if (tl.owns_lock() && t->status == ThreadStatus::wait)
                    t->update_status(ThreadStatus::run, ThreadStatus::wait);
            }
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(30));
    }
    if (!parked)
        return refuse("потоки не вернулись из ожиданий:" + stuck, true);
    const auto woken = std::chrono::steady_clock::now();

    // ---- put everything back ----
    if (timed_out.load())
        return refuse("загрузка зависла и была прервана сторожевым таймером", true);
    // threads made since the snapshot do not exist in it: remove them (their stacks and TLS go with them) before memory is put back
    size_t threads_deleted = 0;
    if (!to_delete.empty()) {
        for (const auto &t : to_delete)
            t->exit_delete(false);
        const auto del_deadline = std::chrono::steady_clock::now() + std::chrono::seconds(3);
        std::string left;
        for (;;) {
            left.clear();
            {
                const std::lock_guard<std::mutex> lock(kernel.mutex);
                for (const auto &t : to_delete) {
                    if (kernel.threads.count(t->id))
                        left += fmt::format(" {}({})", t->name, t->id);
                }
            }
            if (left.empty() || std::chrono::steady_clock::now() > del_deadline || timed_out.load())
                break;
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        if (!left.empty())
            return refuse("новые потоки не удалились:" + left, true);
        threads_deleted = to_delete.size();
        for (const auto &t : to_delete)
            LOG_INFO("[STATE] загрузка: удалён поток, созданный после снимка: '{}' ({})", t->name, t->id);
    }
    enter(3);
    // the blocks of the snapshot must all exist again: allocate what was freed since
    size_t blocks_freed = 0, blocks_made = 0;
    {
        const std::vector<MemBlock> current = collect_blocks(mem);
        const auto same = [](const std::vector<MemBlock> &list, const MemBlock &b) {
            const auto it = std::lower_bound(list.begin(), list.end(), b);
            return it != list.end() && it->page == b.page && it->pages == b.pages;
        };
        // Blocks allocated since the snapshot stay (the host side may still use them); only those that sit where a
        // block of the snapshot has to come back are freed.
        std::vector<MemBlock> to_make;
        for (const auto &b : held.blocks) {
            if (!same(current, b))
                to_make.push_back(b);
        }
        for (const auto &b : to_make) {
            for (const auto &c : current) {
                if (c.page < b.page + b.pages && b.page < c.page + c.pages && !same(held.blocks, c)) {
                    LOG_INFO("[STATE] загрузка: освобождён мешающий блок 0x{:08X} ({} стр., '{}')", c.page * page_size, c.pages, c.name);
                    free(mem, c.page * page_size);
                    ++blocks_freed;
                }
            }
        }
        for (const auto &b : to_make) {
            LOG_INFO("[STATE] загрузка: блок 0x{:08X} ({} стр., '{}') выделяется заново", b.page * page_size, b.pages, b.name);
            if (!try_alloc_at(mem, b.page * page_size, b.pages * page_size, b.name.c_str()))
                LOG_ERROR("[STATE] загрузка: не удалось заново выделить 0x{:08X} ({} стр.)", b.page * page_size, b.pages);
            ++blocks_made;
        }
        size_t extra = 0;
        for (const auto &c : current) {
            if (!same(held.blocks, c))
                ++extra;
        }
        LOG_INFO("[STATE] загрузка: блоков, созданных после снимка и оставленных как есть: {}", extra - blocks_freed);
    }
    uint64_t restored_bytes = 0;
    // host objects (C++ vectors, pointers) live inside some guest blocks, e.g. the NGS systems and racks: putting old bytes
    // over them leaves dangling host pointers, so these pages keep their current content
    std::vector<std::pair<uint32_t, uint32_t>> excluded;
    {
        std::function<std::vector<std::pair<uint32_t, uint32_t>>()> hook;
        {
            const std::lock_guard<std::mutex> lock(quiesce_mutex);
            hook = exclude_hook;
        }
        if (hook)
            excluded = hook();
    }
    uint64_t bytes_kept = 0;
    if (hooks.before && held.host_state)
        hooks.before(held.host_state);
    {
        const std::lock_guard<std::mutex> lock(mem.generation_mutex);
        for (const auto &chunk : held.chunks) {
            const uint32_t first = chunk.base / page_size;
            const uint32_t count = static_cast<uint32_t>(chunk.data.size() / page_size);
            for (uint32_t i = 0; i < count; ++i) {
                const uint64_t lo = uint64_t(first + i) * page_size, hi = lo + page_size;
                // the parts of this page that hold host objects keep their current bytes
                std::vector<std::pair<uint64_t, uint64_t>> holes;
                for (const auto &r : excluded) {
                    const uint64_t a = std::max<uint64_t>(lo, r.first), b = std::min<uint64_t>(hi, uint64_t(r.first) + r.second);
                    if (a < b)
                        holes.emplace_back(a, b);
                }
                uint8_t *const dst = Ptr<uint8_t>((first + i) * page_size).get(mem);
                const uint8_t *const src = chunk.data.data() + size_t(i) * page_size;
                if (holes.empty()) {
                    std::memcpy(dst, src, page_size);
                    continue;
                }
                std::sort(holes.begin(), holes.end());
                uint64_t pos = lo;
                for (const auto &h : holes) {
                    if (h.first > pos)
                        std::memcpy(dst + (pos - lo), src + (pos - lo), h.first - pos);
                    bytes_kept += h.second - h.first;
                    pos = std::max(pos, h.second);
                }
                if (pos < hi)
                    std::memcpy(dst + (pos - lo), src + (pos - lo), hi - pos);
            }
            restored_bytes += chunk.data.size();
        }
    }
    if (hooks.after && held.host_state)
        hooks.after(held.host_state);
    if (bytes_kept)
        LOG_INFO("[STATE] загрузка: байт памяти оставлено без возврата (объекты хоста внутри): {} в {} областях", bytes_kept, excluded.size());
    const auto memory_done = std::chrono::steady_clock::now();

    // kernel objects deleted since the snapshot come back with their old uids (their state is restored in the next stage)
    size_t objects_made = 0;
    {
        const Objects &o = held.objects;
        const std::set<SceUID> have_sema = uids_of(kernel, kernel.semaphores);
        for (const auto &[uid, d] : o.sema_desc) {
            if (!have_sema.count(uid)) {
                semaphore_recreate(kernel, uid, d.name.c_str(), d.attr, d.init_val, d.max);
                ++objects_made;
            }
        }
        const std::set<SceUID> have_mutex = uids_of(kernel, kernel.mutexes);
        for (const auto &[uid, d] : o.mutex_desc) {
            if (!have_mutex.count(uid)) {
                mutex_recreate(kernel, uid, d.name.c_str(), d.attr, d.init_count, Ptr<SceKernelLwMutexWork>(d.workarea), SyncWeight::Heavy);
                ++objects_made;
            }
        }
        const std::set<SceUID> have_lw = uids_of(kernel, kernel.lwmutexes);
        for (const auto &[uid, d] : o.lwmutex_desc) {
            if (!have_lw.count(uid)) {
                mutex_recreate(kernel, uid, d.name.c_str(), d.attr, d.init_count, Ptr<SceKernelLwMutexWork>(d.workarea), SyncWeight::Light);
                ++objects_made;
            }
        }
        if (objects_made)
            LOG_INFO("[STATE] загрузка: воссоздано объектов ядра (семафоры/мьютексы): {}", objects_made);
    }

    // threads that finished since the snapshot are made again on their restored stacks
    std::vector<ThreadStatePtr> revived;
    for (const ThreadRecord *rec : to_recreate) {
        const ThreadStatePtr t = kernel.recreate_thread(mem, rec->id, rec->name.c_str(), Ptr<const void>(rec->entry), rec->priority, rec->affinity, rec->stack_size, rec->stack_addr, rec->tls_addr);
        if (!t) {
            LOG_ERROR("[STATE] загрузка: не удалось воссоздать поток '{}' ({})", rec->name, rec->id);
            continue;
        }
        now[rec->id] = t;
        LOG_INFO("[STATE] загрузка: воссоздан поток '{}' ({})", rec->name, rec->id);
        if (rec->status != static_cast<int>(ThreadStatus::dormant))
            revived.push_back(t);
    }
    enter(4);
    size_t objects_restored = 0;
    {
        const Objects &o = held.objects;
        for (const auto &x : list_objects(kernel, kernel.semaphores)) {
            const auto it = o.sema.find(x->uid);
            if (it == o.sema.end())
                continue;
            const std::lock_guard<std::mutex> lock(x->mutex);
            x->val = it->second;
            ++objects_restored;
        }
        for (const auto &x : list_objects(kernel, kernel.eventflags)) {
            const auto it = o.evf.find(x->uid);
            if (it == o.evf.end())
                continue;
            const std::lock_guard<std::mutex> lock(x->mutex);
            x->flags = it->second;
            ++objects_restored;
        }
        const auto restore_mutexes = [&](auto &table, const std::map<SceUID, std::pair<int, SceUID>> &saved) {
            for (const auto &x : list_objects(kernel, table)) {
                const auto it = saved.find(x->uid);
                if (it == saved.end())
                    continue;
                const auto owner = it->second.second ? now.find(it->second.second) : now.end();
                const std::lock_guard<std::mutex> lock(x->mutex);
                x->lock_count = it->second.first;
                x->owner_id = it->second.second;
                x->owner = owner != now.end() ? owner->second : nullptr;
                ++objects_restored;
            }
        };
        restore_mutexes(kernel.mutexes, o.mutex);
        restore_mutexes(kernel.lwmutexes, o.lwmutex);
        for (const auto &x : list_objects(kernel, kernel.rwlocks)) {
            const auto it = o.rw.find(x->uid);
            if (it == o.rw.end())
                continue;
            const auto writer = it->second.writer ? now.find(it->second.writer) : now.end();
            const std::lock_guard<std::mutex> lock(x->mutex);
            x->lock_count = it->second.lock_count;
            x->writer = writer != now.end() ? writer->second : nullptr;
            x->read_holds = it->second.read_holds;
            ++objects_restored;
        }
        for (const auto &x : list_objects(kernel, kernel.simple_events)) {
            const auto it = o.event_pattern.find(x->uid);
            if (it == o.event_pattern.end())
                continue;
            const std::lock_guard<std::mutex> lock(x->mutex);
            x->pattern = it->second;
            ++objects_restored;
        }
    }

    enter(5);
    size_t contexts = 0, rewound = 0;
    for (const auto &rec : held.threads) {
        if (rec.status == static_cast<int>(ThreadStatus::dormant) || !rec.has_ctx || !now.count(rec.id))
            continue;
        const auto &t = now[rec.id];
        CPUContext ctx = rec.ctx;
        if (rec.status == static_cast<int>(ThreadStatus::wait)) {
            ctx.cpu_registers[15] -= 4; // back onto the svc of the import stub: the call is issued again
            ++rewound;
        }
        if (rec.status == static_cast<int>(ThreadStatus::wait) && rec.wait_kind == "cond")
            t->restore_cond_reentry.store(true);
        const std::lock_guard<std::mutex> tl(t->mutex);
        load_context(*t->cpu, ctx);
        clear_exclusive(*t->cpu);
        ++contexts;
    }

    enter(6);
    kernel.resume_world();
    for (const auto &t : revived)
        t->resume(); // made again above: it starts from the context that was put into it
    const auto done = std::chrono::steady_clock::now();

    out.ok = true;
    out.report = fmt::format(
        "Загрузка снимка (эксперимент): выполнена\n"
        "Остановка {} мс (попыток {}), прерывание ожиданий {} мс, память {} МБ за {} мс, всего {} мс\n"
        "Потоков возвращено: {}, из них ожидавших (вызов повторён): {}\n"
        "Объектов ядра с возвращённым состоянием: {}\n"
        "Блоков памяти: освобождено {}, выделено заново {}\n"
        "Потоков: удалено новых {}, воссоздано {}; объектов ядра воссоздано {}",
        ms(start, stopped), attempts, ms(stopped, woken), restored_bytes >> 20, ms(woken, memory_done), ms(start, done),
        contexts, rewound, objects_restored, blocks_freed, blocks_made, threads_deleted, to_recreate.size(), objects_made);
    LOG_INFO("[STATE] {}", out.report);
    return out;
}

void set_host_hooks(HostHooks hooks) {
    const std::lock_guard<std::mutex> lock(quiesce_mutex);
    host_hooks = std::move(hooks);
}

void set_exclude_hook(std::function<std::vector<std::pair<uint32_t, uint32_t>>()> hook) {
    const std::lock_guard<std::mutex> lock(quiesce_mutex);
    exclude_hook = std::move(hook);
}

void set_quiesce_hook(std::function<void()> hook) {
    const std::lock_guard<std::mutex> lock(quiesce_mutex);
    quiesce_hook = std::move(hook);
}

bool has_snapshot() {
    const std::lock_guard<std::mutex> lock(held_mutex);
    return held.objects.valid && !held.chunks.empty();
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
