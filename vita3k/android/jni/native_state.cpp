// Vita3R: experimental game state snapshot (save states, phase 0): debug entry points
#include "android_state.h"
#include "jni_string.h"

#include <app/functions.h>
#include <emuenv/state.h>
#include <io/state.h>
#include <kernel/snapshot.h>
#include <kernel/state.h>

#include <jni.h>

#include <string>

namespace {

EmuEnvState *running_emu() {
    auto *emuenv = get_emuenv();
    auto *controller = get_app_session_controller();
    if (!emuenv || !controller || !controller->has_active_session() || emuenv->io.title_id.empty())
        return nullptr;
    return emuenv;
}

} // namespace

extern "C" {

// takes the snapshot and returns the report text (a snapshot that failed leaves the previous one in place)
JNIEXPORT jstring JNICALL
Java_org_vita3k_emulator_NativeLib_stateDebugSnapshot(JNIEnv *env, jclass) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return new_jstring_utf8(env, "Игра не запущена");
    return new_jstring_utf8(env, kernel_snapshot::take(emuenv->kernel, emuenv->mem).report);
}

// puts the held snapshot back into the running game and returns the report text
JNIEXPORT jstring JNICALL
Java_org_vita3k_emulator_NativeLib_stateDebugRestore(JNIEnv *env, jclass) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return new_jstring_utf8(env, "Игра не запущена");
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
