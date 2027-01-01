// Vita3R: experimental game state snapshot (save states, phase 0): debug entry points
#include "android_state.h"
#include "jni_string.h"

#include <app/functions.h>
#include <emuenv/state.h>
#include <io/state.h>
#include <kernel/snapshot.h>
#include <kernel/state.h>

#include <jni.h>

#include <gxm/state.h>
#include <ngs/state.h>
#include <ngs/system.h>
#include <kernel/thread/thread_state.h>

#include <chrono>
#include <string>
#include <thread>

namespace {

EmuEnvState *running_emu() {
    auto *emuenv = get_emuenv();
    auto *controller = get_app_session_controller();
    if (!emuenv || !controller || !controller->has_active_session() || emuenv->io.title_id.empty())
        return nullptr;
    return emuenv;
}

// waits (at most 1.5 s) until the display queue is empty and its callback thread is idle
} // namespace

void gxm_install_snapshot_hooks(EmuEnvState &emuenv);
std::vector<std::pair<uint32_t, uint32_t>> gxm_snapshot_exclusions();

namespace {

uint32_t memspace_bytes(const MempoolObject &o) {
    uint32_t total = 0;
    for (const auto &b : o.allocator.blocks)
        total += b.size;
    return total;
}

void install_quiesce_hook(EmuEnvState *emuenv) {
    gxm_install_snapshot_hooks(*emuenv);
    kernel_snapshot::set_exclude_hook([emuenv]() {
        std::vector<std::pair<uint32_t, uint32_t>> out = gxm_snapshot_exclusions();
        for (const ngs::System *sys : emuenv->ngs.systems) {
            if (!sys)
                continue;
            out.emplace_back(sys->memspace.address(), memspace_bytes(*sys));
            for (const ngs::Rack *rack : sys->racks) {
                if (rack)
                    out.emplace_back(rack->memspace.address(), memspace_bytes(*rack));
            }
        }
        return out;
    });
    kernel_snapshot::set_quiesce_hook([emuenv]() {
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(1500);
        while (std::chrono::steady_clock::now() < deadline) {
            bool idle = emuenv->gxm.display_queue.size() == 0;
            if (idle) {
                const ThreadStatePtr t = emuenv->kernel.get_thread(emuenv->gxm.display_queue_thread);
                if (t) {
                    const std::lock_guard<std::mutex> lock(t->mutex);
                    idle = t->status == ThreadStatus::dormant;
                }
            }
            if (idle)
                return;
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }
    });
}

} // namespace

extern "C" {

// takes the snapshot and returns the report text (a snapshot that failed leaves the previous one in place)
JNIEXPORT jstring JNICALL
Java_org_vita3k_emulator_NativeLib_stateDebugSnapshot(JNIEnv *env, jclass) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return new_jstring_utf8(env, "Игра не запущена");
    install_quiesce_hook(emuenv);
    return new_jstring_utf8(env, kernel_snapshot::take(emuenv->kernel, emuenv->mem).report);
}

// puts the held snapshot back into the running game and returns the report text
JNIEXPORT jstring JNICALL
Java_org_vita3k_emulator_NativeLib_stateDebugRestore(JNIEnv *env, jclass) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return new_jstring_utf8(env, "Игра не запущена");
    install_quiesce_hook(emuenv);
    return new_jstring_utf8(env, kernel_snapshot::restore(emuenv->kernel, emuenv->mem).report);
}

JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_stateDebugHas(JNIEnv *, jclass) {
    return kernel_snapshot::has_snapshot() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_vita3k_emulator_NativeLib_stateDebugDiscard(JNIEnv *, jclass) {
    kernel_snapshot::discard();
}

} // extern "C"
