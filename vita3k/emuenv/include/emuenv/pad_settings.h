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

#include <config/state.h>
#include <emuenv/state.h>

#include <vector>

// The gamepad settings the input code must read. They are the global ones from the config unless a game profile
// has been loaded (app::refresh_pad_settings), so the global config is never overwritten by a profile.
inline const std::vector<short> &pad_binds(const EmuEnvState &emuenv) {
    return emuenv.pad.valid.load(std::memory_order_acquire) ? emuenv.pad.binds : emuenv.cfg.controller_binds;
}

inline const std::vector<short> &pad_axis_binds(const EmuEnvState &emuenv) {
    return emuenv.pad.valid.load(std::memory_order_acquire) ? emuenv.pad.axis_binds : emuenv.cfg.controller_axis_binds;
}

inline float pad_analog_multiplier(const EmuEnvState &emuenv) {
    return emuenv.pad.valid.load(std::memory_order_acquire) ? emuenv.pad.analog_multiplier.load(std::memory_order_relaxed)
                                                              : emuenv.cfg.controller_analog_multiplier;
}

inline bool pad_swap_triggers(const EmuEnvState &emuenv) {
    return emuenv.pad.valid.load(std::memory_order_acquire) ? emuenv.pad.swap_triggers.load(std::memory_order_relaxed)
                                                              : emuenv.cfg.controller_swap_triggers;
}
