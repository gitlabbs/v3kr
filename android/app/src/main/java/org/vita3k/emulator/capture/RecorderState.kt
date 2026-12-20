package org.vita3k.emulator.capture

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What the capture buttons of the game screen show: whether a recording runs and since when. */
object RecorderState {
    var recording by mutableStateOf(false)
    var startedAtMs by mutableLongStateOf(0L)
    var clean by mutableStateOf(false)

    fun begin(cleanMode: Boolean) {
        clean = cleanMode
        startedAtMs = System.currentTimeMillis()
        recording = true
    }

    fun end() {
        recording = false
    }
}
