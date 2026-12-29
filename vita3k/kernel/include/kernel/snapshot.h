// Vita3R: experimental game state snapshot (save states, phase 0).
// Takes a copy of the guest memory, the thread contexts and a summary of the kernel objects while the world is stopped,
// and reports what would stand in the way of restoring it. Nothing is restored yet.
#pragma once

#include <functional>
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
// address ranges (start, size) that hold host objects and must not be overwritten when memory is restored
void set_exclude_hook(std::function<std::vector<std::pair<uint32_t, uint32_t>>()> hook);
void set_quiesce_hook(std::function<void()> hook);
bool has_snapshot();
void discard();
uint64_t held_bytes();

} // namespace kernel_snapshot
