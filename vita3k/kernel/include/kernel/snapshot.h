// Vita3R: experimental game state snapshot (save states, phase 0).
// Takes a copy of the guest memory, the thread contexts and a summary of the kernel objects while the world is stopped,
// and reports what would stand in the way of restoring it. Nothing is restored yet.
#pragma once

#include <functional>
#include <memory>
#include <string>
#include <utility>
#include <vector>

#include <cstdint>
#include <string>

struct KernelState;
struct MemState;

namespace kernel_snapshot {

struct Summary {
    bool ok = false; //!< the snapshot is held in memory
    std::string report;
};

// Must not be called from a guest thread.
Summary take(KernelState &kernel, MemState &mem);
// Loads the held snapshot into the running game (same run): stops the world, ends all waits, puts back memory, kernel object
// state and thread contexts, resumes. Refuses (and changes nothing) if the game changed too much since the snapshot.
Summary restore(KernelState &kernel, MemState &mem);
// called with every guest thread except the display-queue one parked; should wait until that thread is idle
// Host-side state that lives next to guest memory (the GXM shader programs and patchers hold shared_ptr/std::map members
// inside guest blocks). The owner captures it with the world stopped and puts it back around the memory restore.
struct HostHooks {
    std::function<std::shared_ptr<void>()> capture; //!< at snapshot time
    std::function<std::string(const std::shared_ptr<void> &)> validate; //!< empty = can be restored, otherwise the reason it cannot
    std::function<void(const std::shared_ptr<void> &)> before; //!< current host objects are torn down before the memory goes back
    std::function<void(const std::shared_ptr<void> &)> after; //!< host objects of the snapshot are built again on the restored memory
};
void set_host_hooks(HostHooks hooks);

// address ranges (start, size) that hold host objects and must not be overwritten when memory is restored
void set_exclude_hook(std::function<std::vector<std::pair<uint32_t, uint32_t>>()> hook);
void set_quiesce_hook(std::function<void()> hook);
bool has_snapshot();
void discard();
uint64_t held_bytes();

} // namespace kernel_snapshot
