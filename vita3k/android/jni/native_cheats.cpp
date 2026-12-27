// Vita3K emulator project
// Copyright (C) 2026 Vita3K team
//
// This program is free software; you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation; either version 2 of the License, or
// (at your option) any later version.

// JNI of the memory search / cheats screen. Lists go over as arrays of tab separated strings, numbers as text, so that
// the Kotlin side never has to know how wide a value is.

#include "android_state.h"
#include "jni_string.h"

#include <app/functions.h>
#include <cheat/functions.h>
#include <cheat/scan.h>
#include <cheat/state.h>
#include <cheat/watch.h>
#include <config/config.h>
#include <config/functions.h>
#include <emuenv/state.h>
#include <io/state.h>
#include <kernel/state.h>
#include <util/fs.h>
#include <util/log.h>
#include <util/string_utils.h>

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <mutex>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <sstream>
#include <string>
#include <vector>

namespace {

// Result codes of the scan calls, 1 to 4 are `cheat::ScanError`.
constexpr jint scan_bad_value = 5;
constexpr jint scan_not_running = 6;

EmuEnvState *running_emu() {
    auto *emuenv = get_emuenv();
    auto *controller = get_app_session_controller();
    if (!emuenv || !controller || !controller->has_active_session() || emuenv->io.title_id.empty())
        return nullptr;
    return emuenv;
}

cheat::ScanType to_type(jint value) {
    return static_cast<cheat::ScanType>(std::clamp<jint>(value, 0, static_cast<jint>(cheat::ScanType::bytes)));
}

cheat::ScanMode to_mode(jint value) {
    return static_cast<cheat::ScanMode>(std::clamp<jint>(value, 0, static_cast<jint>(cheat::ScanMode::decreased_by)));
}

cheat::PatternKind to_kind(jint value) {
    return static_cast<cheat::PatternKind>(std::clamp<jint>(value, 0, static_cast<jint>(cheat::PatternKind::hex)));
}

std::string clean(std::string text) {
    std::replace_if(
        text.begin(), text.end(), [](char c) { return c == '\t' || c == '\n' || c == '\r'; }, ' ');
    return text;
}

std::string hex(uint64_t value) {
    char buffer[24];
    std::snprintf(buffer, sizeof(buffer), "%X", static_cast<unsigned>(value));
    return buffer;
}

// Text of a value as the user sees it: a number for the numeric types, the first bytes in hexadecimal for a pattern.
std::string describe(uint64_t bits, cheat::ScanType type, uint32_t size) {
    if (type != cheat::ScanType::bytes)
        return cheat::format_scan_value(bits, type);

    std::string text;
    // up to 64 bytes in full: the text is also fed back as the value to edit or freeze, which needs it complete
    for (uint32_t i = 0; i < std::min<uint32_t>(size, 64); ++i) {
        char buffer[8];
        std::snprintf(buffer, sizeof(buffer), "%s%02X", i ? " " : "", static_cast<unsigned>((bits >> (i * 8)) & 0xFF));
        text += buffer;
    }
    if (size > 64)
        text += " ...";
    return text;
}

jobjectArray make_string_array(JNIEnv *env, const std::vector<std::string> &items) {
    jclass string_class = env->FindClass("java/lang/String");
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(items.size()), string_class, nullptr);
    for (size_t i = 0; i < items.size(); ++i) {
        jstring text = new_jstring_utf8(env, items[i]);
        env->SetObjectArrayElement(array, static_cast<jsize>(i), text);
        env->DeleteLocalRef(text);
    }
    env->DeleteLocalRef(string_class);
    return array;
}

std::vector<uint32_t> parse_offsets(const std::string &text) {
    std::vector<uint32_t> offsets;
    std::stringstream stream(text);
    std::string part;
    while (std::getline(stream, part, ',')) {
        if (part.empty())
            continue;
        offsets.push_back(static_cast<uint32_t>(std::strtoul(part.c_str(), nullptr, 16)));
    }
    return offsets;
}

std::string join_offsets(const std::vector<uint32_t> &offsets) {
    std::string text;
    for (size_t i = 0; i < offsets.size(); ++i)
        text += (i ? "," : "") + hex(offsets[i]);
    return text;
}

// The watch list of a game is kept in <cheat folder>/<TITLE_ID>.watch (names, addresses, types, pointer chains), so that
// it is there at the next start. Frozen values are not kept: addresses of the heap can move, so they are turned on by hand.
fs::path watch_store_path(EmuEnvState &emuenv) {
    if (emuenv.io.title_id.empty())
        return {};
    return emuenv.cheat_path / (string_utils::toupper(emuenv.io.title_id) + ".watch");
}

void persist_watch(EmuEnvState &emuenv) {
    const fs::path path = watch_store_path(emuenv);
    if (path.empty())
        return;
    boost::system::error_code ec;
    const auto entries = emuenv.cheat.watch.entries();
    if (entries.empty()) {
        fs::remove(path, ec);
        return;
    }
    fs::create_directories(emuenv.cheat_path, ec);
    std::string text = "V3R-WATCH 1\n";
    for (const auto &entry : entries)
        text += clean(entry.name) + "\t" + hex(entry.address) + "\t" + std::to_string(static_cast<int>(entry.type)) + "\t"
            + std::to_string(entry.bytes_size) + "\t" + join_offsets(entry.offsets) + "\n";
    const fs::path temp = path.string() + ".tmp";
    {
        std::ofstream out(temp.string(), std::ios::binary | std::ios::trunc);
        out << text;
        if (!out)
            return;
    }
    fs::rename(temp, path, ec);
}

// Fills an empty list from the file of the game (an empty list never has a file, see persist_watch).
void restore_watch(EmuEnvState &emuenv) {
    const fs::path path = watch_store_path(emuenv);
    if (path.empty() || !emuenv.cheat.watch.entries().empty())
        return;
    std::ifstream in(path.string(), std::ios::binary);
    if (!in)
        return;
    std::string line;
    if (!std::getline(in, line) || line.rfind("V3R-WATCH 1", 0) != 0)
        return;
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r')
            line.pop_back();
        std::vector<std::string> parts;
        std::istringstream stream(line);
        std::string part;
        while (std::getline(stream, part, '\t'))
            parts.push_back(part);
        if (parts.size() < 4)
            continue;
        const long type = std::strtol(parts[2].c_str(), nullptr, 10);
        if (type < 0 || type > static_cast<long>(cheat::ScanType::bytes))
            continue;
        cheat::WatchEntry entry;
        entry.name = parts[0];
        entry.address = static_cast<uint32_t>(std::strtoul(parts[1].c_str(), nullptr, 16));
        entry.type = static_cast<cheat::ScanType>(type);
        entry.bytes_size = entry.type == cheat::ScanType::bytes ? static_cast<uint32_t>(std::clamp<long>(std::strtol(parts[3].c_str(), nullptr, 10), 1, 4096)) : 0;
        if (parts.size() > 4)
            entry.offsets = parse_offsets(parts[4]);
        if (emuenv.cheat.watch.add(std::move(entry)) == 0)
            break;
    }
}

cheat::JitInvalidate jit_invalidator(EmuEnvState &emuenv) {
    return [&emuenv](uint32_t address, size_t size) { emuenv.kernel.invalidate_jit_cache(address, size); };
}

// Parses the value of an entry: a number or, for patterns, the hexadecimal bytes.
bool parse_entry_value(const std::string &text, cheat::ScanType type, uint64_t &bits, std::vector<uint8_t> &bytes) {
    if (type == cheat::ScanType::bytes) {
        const auto pattern = cheat::make_scan_pattern(text, cheat::PatternKind::hex);
        if (!pattern || !pattern->mask.empty())
            return false;
        bytes = pattern->bytes;
        bits = 0;
        return true;
    }
    const auto parsed = cheat::parse_scan_value(text, type);
    if (!parsed)
        return false;
    bits = *parsed;
    return true;
}

} // namespace

extern "C" {

// ---- search ----

JNIEXPORT jint JNICALL
Java_org_vita3k_emulator_NativeLib_cheatScanStart(JNIEnv *env, jclass, jint type_id, jint mode_id, jstring value_str, jstring upper_str,
    jint pattern_kind, jboolean aligned, jlong first, jlong last) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return scan_not_running;

    cheat::ScanParams params;
    params.type = to_type(type_id);
    params.mode = to_mode(mode_id);
    params.aligned = (aligned == JNI_TRUE);
    params.first_address = static_cast<uint32_t>(std::max<jlong>(0, first));
    params.last_address = static_cast<uint32_t>(std::max<jlong>(0, last));

    const std::string value = value_str ? jstring_to_string(env, value_str) : std::string();
    const std::string upper = upper_str ? jstring_to_string(env, upper_str) : std::string();

    if (params.type == cheat::ScanType::bytes) {
        const auto pattern = cheat::make_scan_pattern(value, to_kind(pattern_kind));
        if (!pattern || pattern->bytes.size() > cheat::MemoryScanner::max_pattern_bytes)
            return scan_bad_value;
        params.pattern = *pattern;
        params.mode = cheat::ScanMode::exact;
    } else if (cheat::scan_mode_needs_value(params.mode)) {
        const auto parsed = cheat::parse_scan_value(value, params.type);
        if (!parsed)
            return scan_bad_value;
        params.value = *parsed;
        if (params.mode == cheat::ScanMode::between) {
            const auto bound = cheat::parse_scan_value(upper, params.type);
            if (!bound)
                return scan_bad_value;
            params.upper = *bound;
        }
    }

    return static_cast<jint>(emuenv->cheat.scanner.start_first(emuenv->mem, std::move(params)));
}

JNIEXPORT jint JNICALL
Java_org_vita3k_emulator_NativeLib_cheatScanNext(JNIEnv *env, jclass, jint mode_id, jstring value_str, jstring upper_str) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return scan_not_running;

    auto &scanner = emuenv->cheat.scanner;
    const auto mode = to_mode(mode_id);
    const auto type = scanner.type();
    const std::string value = value_str ? jstring_to_string(env, value_str) : std::string();
    const std::string upper = upper_str ? jstring_to_string(env, upper_str) : std::string();

    uint64_t bits = 0;
    uint64_t bound = 0;
    if (type != cheat::ScanType::bytes && cheat::scan_mode_needs_value(mode)) {
        const auto parsed = cheat::parse_scan_value(value, type);
        if (!parsed)
            return scan_bad_value;
        bits = *parsed;
        if (mode == cheat::ScanMode::between) {
            const auto second = cheat::parse_scan_value(upper, type);
            if (!second)
                return scan_bad_value;
            bound = *second;
        }
    }
    return static_cast<jint>(scanner.start_next(emuenv->mem, mode, bits, bound));
}

// [state, error, progress (0 to 1000), result count, truncated, has snapshot, can undo, type, value size]
JNIEXPORT jlongArray JNICALL
Java_org_vita3k_emulator_NativeLib_cheatScanStatus(JNIEnv *env, jclass) {
    jlong values[9] = {};
    if (auto *emuenv = running_emu()) {
        auto &scanner = emuenv->cheat.scanner;
        values[0] = static_cast<jlong>(scanner.state());
        values[1] = static_cast<jlong>(scanner.error());
        values[2] = scanner.progress_permille();
        values[3] = static_cast<jlong>(scanner.result_count());
        values[4] = scanner.truncated() ? 1 : 0;
        values[5] = scanner.has_snapshot() ? 1 : 0;
        values[6] = scanner.can_undo() ? 1 : 0;
        values[7] = static_cast<jlong>(scanner.type());
        values[8] = scanner.value_size();
    }
    jlongArray array = env->NewLongArray(9);
    env->SetLongArrayRegion(array, 0, 9, values);
    return array;
}

JNIEXPORT void JNICALL
Java_org_vita3k_emulator_NativeLib_cheatScanCancel(JNIEnv *, jclass) {
    if (auto *emuenv = running_emu())
        emuenv->cheat.scanner.cancel();
}

JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatScanUndo(JNIEnv *, jclass) {
    auto *emuenv = running_emu();
    return (emuenv && emuenv->cheat.scanner.undo()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_vita3k_emulator_NativeLib_cheatScanClear(JNIEnv *, jclass) {
    if (auto *emuenv = running_emu())
        emuenv->cheat.scanner.clear();
}

// Each line: address (hexadecimal) \t value now \t value at the previous scan \t 1 when the address can be read
JNIEXPORT jobjectArray JNICALL
Java_org_vita3k_emulator_NativeLib_cheatScanPage(JNIEnv *env, jclass, jint offset, jint count) {
    std::vector<std::string> lines;
    if (auto *emuenv = running_emu(); emuenv && offset >= 0 && count > 0) {
        auto &scanner = emuenv->cheat.scanner;
        const auto type = scanner.type();
        const auto size = scanner.value_size();
        for (const auto &hit : scanner.page(emuenv->mem, static_cast<size_t>(offset), static_cast<size_t>(std::min<jint>(count, 2000)))) {
            lines.push_back(hex(hit.address) + "\t" + (hit.valid ? describe(hit.value, type, size) : "?") + "\t"
                + describe(hit.previous, type, size) + "\t" + (hit.valid ? "1" : "0"));
        }
    }
    return make_string_array(env, lines);
}

// ---- reading and writing ----

JNIEXPORT jstring JNICALL
Java_org_vita3k_emulator_NativeLib_cheatReadValue(JNIEnv *env, jclass, jlong address, jint type_id, jint size) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return nullptr;
    const auto type = to_type(type_id);
    const auto bits = cheat::read_scan_value(emuenv->mem, static_cast<uint32_t>(address), type, static_cast<size_t>(std::max<jint>(size, 0)));
    if (!bits)
        return nullptr;
    return new_jstring_utf8(env, describe(*bits, type, static_cast<uint32_t>(std::max<jint>(size, 0))));
}

JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWriteValue(JNIEnv *env, jclass, jlong address, jint type_id, jstring text_str) {
    auto *emuenv = running_emu();
    if (!emuenv || !text_str)
        return JNI_FALSE;
    const auto type = to_type(type_id);
    uint64_t bits = 0;
    std::vector<uint8_t> bytes;
    if (!parse_entry_value(jstring_to_string(env, text_str), type, bits, bytes))
        return JNI_FALSE;
    if (type == cheat::ScanType::bytes)
        return cheat::write_scan_bytes(emuenv->mem, static_cast<uint32_t>(address), bytes.data(), bytes.size()) ? JNI_TRUE : JNI_FALSE;
    return cheat::write_scan_value(emuenv->mem, static_cast<uint32_t>(address), type, bits) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_org_vita3k_emulator_NativeLib_cheatReadBytes(JNIEnv *env, jclass, jlong address, jint size) {
    auto *emuenv = running_emu();
    if (!emuenv || size <= 0 || size > 65536)
        return nullptr;
    std::vector<uint8_t> data(static_cast<size_t>(size));
    const size_t got = cheat::read_scan_bytes(emuenv->mem, static_cast<uint32_t>(address), data.data(), data.size());
    jbyteArray array = env->NewByteArray(static_cast<jsize>(got));
    if (got != 0)
        env->SetByteArrayRegion(array, 0, static_cast<jsize>(got), reinterpret_cast<const jbyte *>(data.data()));
    return array;
}

JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWriteBytes(JNIEnv *env, jclass, jlong address, jbyteArray data_array) {
    auto *emuenv = running_emu();
    if (!emuenv || !data_array)
        return JNI_FALSE;
    const jsize size = env->GetArrayLength(data_array);
    if (size <= 0 || size > 4096)
        return JNI_FALSE;
    std::vector<uint8_t> data(static_cast<size_t>(size));
    env->GetByteArrayRegion(data_array, 0, size, reinterpret_cast<jbyte *>(data.data()));
    return cheat::write_scan_bytes(emuenv->mem, static_cast<uint32_t>(address), data.data(), data.size()) ? JNI_TRUE : JNI_FALSE;
}

// Each line: address \t value \t offset, the nearest pointers first. Takes a while, call it off the main thread.
JNIEXPORT jobjectArray JNICALL
Java_org_vita3k_emulator_NativeLib_cheatFindPointers(JNIEnv *env, jclass, jlong target, jint max_offset, jint limit) {
    std::vector<std::string> lines;
    if (auto *emuenv = running_emu()) {
        // one search at a time: a new request stops the running one (its caller has moved on) and then takes over
        static std::atomic<bool> cancel{ false };
        static std::mutex search_mutex;
        cancel.store(true);
        std::lock_guard<std::mutex> lock(search_mutex);
        cancel.store(false);
        const auto hits = cheat::find_pointers(emuenv->mem, static_cast<uint32_t>(target), static_cast<uint32_t>(std::max<jint>(max_offset, 0)),
            static_cast<size_t>(std::clamp<jint>(limit, 1, 500)), &cancel);
        for (const auto &hit : hits)
            lines.push_back(hex(hit.address) + "\t" + hex(hit.value) + "\t" + hex(hit.offset));
    }
    return make_string_array(env, lines);
}

// ---- watch list ----

// Each line: id \t name \t address \t type \t offsets \t freeze mode \t value size \t value now \t frozen value \t resolved address
JNIEXPORT jobjectArray JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWatchList(JNIEnv *env, jclass) {
    std::vector<std::string> lines;
    if (auto *emuenv = running_emu()) {
        restore_watch(*emuenv);
        for (const auto &entry : emuenv->cheat.watch.entries()) {
            const uint32_t size = cheat::scan_type_bytes(entry.type, entry.bytes_size);
            const auto address = cheat::resolve_watch_address(emuenv->mem, entry);
            std::string now = "?";
            if (address) {
                if (const auto bits = cheat::read_scan_value(emuenv->mem, *address, entry.type, entry.bytes_size))
                    now = describe(*bits, entry.type, size);
            }
            std::string frozen;
            if (entry.freeze != cheat::FreezeMode::off)
                frozen = entry.type == cheat::ScanType::bytes ? describe(cheat::scan_load(entry.freeze_bytes.data(), static_cast<uint32_t>(std::min<size_t>(entry.freeze_bytes.size(), 8))), entry.type, size)
                                                              : describe(entry.freeze_value, entry.type, size);
            lines.push_back(std::to_string(entry.id) + "\t" + clean(entry.name) + "\t" + hex(entry.address) + "\t" + std::to_string(static_cast<int>(entry.type)) + "\t"
                + join_offsets(entry.offsets) + "\t" + std::to_string(static_cast<int>(entry.freeze)) + "\t" + std::to_string(size) + "\t" + now + "\t" + frozen + "\t"
                + (address ? hex(*address) : std::string("?")));
        }
    }
    return make_string_array(env, lines);
}

// Returns the id of the new entry, 0 when it could not be added.
JNIEXPORT jint JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWatchAdd(JNIEnv *env, jclass, jlong address, jint type_id, jint size, jstring name_str, jstring offsets_str) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return 0;
    cheat::WatchEntry entry;
    entry.address = static_cast<uint32_t>(address);
    entry.type = to_type(type_id);
    entry.bytes_size = entry.type == cheat::ScanType::bytes ? static_cast<uint32_t>(std::clamp<jint>(size, 1, 4096)) : 0;
    entry.name = name_str ? jstring_to_string(env, name_str) : std::string();
    entry.offsets = offsets_str ? parse_offsets(jstring_to_string(env, offsets_str)) : std::vector<uint32_t>();
    const auto id = static_cast<jint>(emuenv->cheat.watch.add(std::move(entry)));
    if (id != 0)
        persist_watch(*emuenv);
    return id;
}

JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWatchRemove(JNIEnv *, jclass, jint id) {
    auto *emuenv = running_emu();
    if (!emuenv || !emuenv->cheat.watch.remove(static_cast<uint32_t>(id)))
        return JNI_FALSE;
    persist_watch(*emuenv);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWatchRename(JNIEnv *env, jclass, jint id, jstring name_str) {
    auto *emuenv = running_emu();
    if (!emuenv || !name_str)
        return JNI_FALSE;
    if (!emuenv->cheat.watch.rename(static_cast<uint32_t>(id), jstring_to_string(env, name_str)))
        return JNI_FALSE;
    persist_watch(*emuenv);
    return JNI_TRUE;
}

// mode: 0 off, 1 exact, 2 at least, 3 at most. The text is the value to keep, ignored when the mode is off.
JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWatchFreeze(JNIEnv *env, jclass, jint id, jint mode, jstring text_str) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return JNI_FALSE;
    const auto entry = emuenv->cheat.watch.find(static_cast<uint32_t>(id));
    if (!entry)
        return JNI_FALSE;

    uint64_t bits = 0;
    std::vector<uint8_t> bytes;
    const auto freeze = static_cast<cheat::FreezeMode>(std::clamp<jint>(mode, 0, 3));
    if (freeze != cheat::FreezeMode::off) {
        if (!text_str || !parse_entry_value(jstring_to_string(env, text_str), entry->type, bits, bytes))
            return JNI_FALSE;
    }
    return emuenv->cheat.watch.set_freeze(static_cast<uint32_t>(id), freeze, bits, bytes) ? JNI_TRUE : JNI_FALSE;
}

// Writes a value to an entry once, the pointer chain is followed.
JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWatchWrite(JNIEnv *env, jclass, jint id, jstring text_str) {
    auto *emuenv = running_emu();
    if (!emuenv || !text_str)
        return JNI_FALSE;
    const auto entry = emuenv->cheat.watch.find(static_cast<uint32_t>(id));
    if (!entry)
        return JNI_FALSE;
    const auto address = cheat::resolve_watch_address(emuenv->mem, *entry);
    if (!address)
        return JNI_FALSE;

    uint64_t bits = 0;
    std::vector<uint8_t> bytes;
    if (!parse_entry_value(jstring_to_string(env, text_str), entry->type, bits, bytes))
        return JNI_FALSE;
    if (entry->type == cheat::ScanType::bytes)
        return cheat::write_scan_bytes(emuenv->mem, *address, bytes.data(), bytes.size()) ? JNI_TRUE : JNI_FALSE;
    return cheat::write_scan_value(emuenv->mem, *address, entry->type, bits) ? JNI_TRUE : JNI_FALSE;
}

// Saves an entry as a cheat of the game (turned on at every start), with the value in `text` or the one it holds now.
JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatWatchSave(JNIEnv *env, jclass, jint id, jstring name_str, jstring text_str) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return JNI_FALSE;
    auto entry = emuenv->cheat.watch.find(static_cast<uint32_t>(id));
    if (!entry)
        return JNI_FALSE;

    uint64_t bits = 0;
    std::vector<uint8_t> bytes;
    const std::string text = text_str ? jstring_to_string(env, text_str) : std::string();
    if (!text.empty()) {
        if (!parse_entry_value(text, entry->type, bits, bytes))
            return JNI_FALSE;
    } else if (entry->freeze != cheat::FreezeMode::off) {
        bits = entry->freeze_value;
        bytes = entry->freeze_bytes;
    } else {
        const auto address = cheat::resolve_watch_address(emuenv->mem, *entry);
        if (!address)
            return JNI_FALSE;
        if (entry->type == cheat::ScanType::bytes) {
            bytes.resize(entry->bytes_size);
            if (cheat::read_scan_bytes(emuenv->mem, *address, bytes.data(), bytes.size()) != bytes.size())
                return JNI_FALSE;
        } else {
            const auto now = cheat::read_scan_value(emuenv->mem, *address, entry->type);
            if (!now)
                return JNI_FALSE;
            bits = *now;
        }
    }

    if (name_str)
        entry->name = jstring_to_string(env, name_str);
    const cheat::Cheat made = cheat::make_cheat_from_watch(*entry, bits, bytes);
    if (made.lines.empty())
        return JNI_FALSE;
    return cheat::add_cheat(emuenv->cheat, emuenv->cheat_path, emuenv->io.title_id, made, emuenv->mem, jit_invalidator(*emuenv)) ? JNI_TRUE : JNI_FALSE;
}

// ---- cheats of the game ----

// Each line: index \t name \t 1 when on \t 1 when the cheat is broken
JNIEXPORT jobjectArray JNICALL
Java_org_vita3k_emulator_NativeLib_cheatList(JNIEnv *env, jclass) {
    std::vector<std::string> lines;
    if (auto *emuenv = running_emu()) {
        const auto file = cheat::snapshot(emuenv->cheat);
        for (size_t i = 0; i < file.cheats.size(); ++i) {
            const auto &item = file.cheats[i];
            lines.push_back(std::to_string(i) + "\t" + clean(item.name) + "\t" + (item.enabled ? "1" : "0") + "\t" + (item.broken ? "1" : "0"));
        }
    }
    return make_string_array(env, lines);
}

JNIEXPORT void JNICALL
Java_org_vita3k_emulator_NativeLib_cheatSetEnabled(JNIEnv *, jclass, jint index, jboolean enabled) {
    if (auto *emuenv = running_emu(); emuenv && index >= 0)
        cheat::set_cheat_enabled(emuenv->cheat, static_cast<size_t>(index), enabled == JNI_TRUE, emuenv->mem, jit_invalidator(*emuenv));
}

JNIEXPORT void JNICALL
Java_org_vita3k_emulator_NativeLib_cheatSetAllEnabled(JNIEnv *, jclass, jboolean enabled) {
    if (auto *emuenv = running_emu())
        cheat::set_all_cheats_enabled(emuenv->cheat, enabled == JNI_TRUE, emuenv->mem, jit_invalidator(*emuenv));
}

// Saves what is on now, so that the cheats come back on at the next start.
JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatSaveState(JNIEnv *, jclass) {
    auto *emuenv = running_emu();
    return (emuenv && cheat::save(emuenv->cheat)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatReload(JNIEnv *, jclass) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return JNI_FALSE;
    return cheat::reload(emuenv->cheat, emuenv->cheat_path, emuenv->io.title_id, emuenv->mem, jit_invalidator(*emuenv)) ? JNI_TRUE : JNI_FALSE;
}

// Puts a cheat file (FinalCheat/VitaCheat .psv) in place for the game that is running. What the game had is kept as .bak.
// 0 = imported, 1 = no game running, 2 = the file cannot be read, 3 = the file holds no cheats.
JNIEXPORT jint JNICALL
Java_org_vita3k_emulator_NativeLib_cheatImportFile(JNIEnv *env, jclass, jstring path_str) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return 1;
    if (!path_str)
        return 2;

    const fs::path source(jstring_to_string(env, path_str));
    std::ifstream in(source.string(), std::ios::binary);
    if (!in)
        return 2;
    const std::string content((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    in.close();
    if (content.empty())
        return 2;

    const std::string title_id = emuenv->io.title_id;
    if (cheat::parse_cheat_file(source, title_id).cheats.empty())
        return 3;

    boost::system::error_code ec;
    fs::create_directories(emuenv->cheat_path, ec);
    const std::string title_upper = string_utils::toupper(title_id);
    const fs::path target = emuenv->cheat_path / (title_upper + ".psv");

    // Only a file of this game alone (TITLE.psv / TITLE.txt) is put aside; a database with the cheats of many games stays
    // where it is, as TITLE.psv is looked up before it.
    const fs::path existing = cheat::find_cheat_file(emuenv->cheat_path, title_id);
    fs::path backup;
    if (!existing.empty() && fs::exists(existing, ec) && string_utils::toupper(existing.stem().string()) == title_upper) {
        backup = existing;
        backup += ".bak";
        fs::remove(backup, ec);
        fs::rename(existing, backup, ec);
        if (ec)
            return 2;
    }
    const auto restore_backup = [&] {
        if (!backup.empty()) {
            boost::system::error_code ignored;
            fs::remove(target, ignored);
            fs::rename(backup, existing, ignored);
        }
    };

    {
        std::ofstream out(target.string(), std::ios::binary | std::ios::trunc);
        if (out)
            out.write(content.data(), static_cast<std::streamsize>(content.size()));
        if (!out || (out.close(), !out)) {
            restore_backup();
            return 2;
        }
    }

    cheat::reload(emuenv->cheat, emuenv->cheat_path, title_id, emuenv->mem, jit_invalidator(*emuenv));
    return 0;
}

// The text of the cheat file of the running game (to share it), null when there is none.
JNIEXPORT jstring JNICALL
Java_org_vita3k_emulator_NativeLib_cheatExportText(JNIEnv *env, jclass) {
    auto *emuenv = running_emu();
    if (!emuenv)
        return nullptr;
    fs::path path = cheat::snapshot(emuenv->cheat).path;
    if (path.empty())
        path = cheat::find_cheat_file(emuenv->cheat_path, emuenv->io.title_id);
    if (path.empty())
        return nullptr;
    std::ifstream in(path.string(), std::ios::binary);
    if (!in)
        return nullptr;
    const std::string content((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    if (content.empty())
        return nullptr;
    return new_jstring_utf8(env, content);
}

// The general switch of the cheats (the `enable-cheats` setting).
JNIEXPORT jboolean JNICALL
Java_org_vita3k_emulator_NativeLib_cheatGetGlobalEnabled(JNIEnv *, jclass) {
    auto *emuenv = get_emuenv();
    return (emuenv && emuenv->cfg.enable_cheats) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_vita3k_emulator_NativeLib_cheatSetGlobalEnabled(JNIEnv *, jclass, jboolean enabled) {
    auto *emuenv = get_emuenv();
    if (!emuenv)
        return;
    emuenv->cfg.enable_cheats = (enabled == JNI_TRUE);
    config::save_current_config(emuenv->cfg, emuenv->config_path, {});
    if (running_emu())
        cheat::set_enabled(emuenv->cheat, emuenv->cfg.enable_cheats, emuenv->mem, jit_invalidator(*emuenv));
}

} // extern "C"
