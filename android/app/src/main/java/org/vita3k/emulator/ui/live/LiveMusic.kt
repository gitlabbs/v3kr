package org.vita3k.emulator.ui.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vita3k.emulator.NativeLib
import java.io.File

/** Background music of a Vita theme (ATRAC9 .at9, decoded natively), looped while the home screen is visible. */
object LiveMusic {
    private const val PREFS = "live_theme"
    private var track: AudioTrack? = null

    /** Set when the PKGj store is started from the home screen: the theme music goes on playing there. */
    @Volatile
    var keepForStore = false

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("music", false)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("music", on).apply()
    }

    @Synchronized
    fun stop() {
        track?.let {
            runCatching { it.stop() }
            it.release()
        }
        track = null
    }

    /** Decodes and starts [file]; returns false when it cannot be played. Blocking: call off the main thread. */
    fun start(file: File): Boolean {
        val data = runCatching { NativeLib.decodeAt9(file.absolutePath) }.getOrNull() ?: return false
        if (data.size < 4) return false
        val channels = data[0].toInt()
        val rate = data[1].toInt() * 100
        val samples = data.size - 2
        val pcm = data.copyOfRange(2, data.size)
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val created = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(mask)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples * 2)
                .build()
        }.getOrNull() ?: return false
        created.write(pcm, 0, samples)
        created.setLoopPoints(0, samples / channels, -1)
        created.setVolume(0.6f)
        synchronized(this) {
            stop()
            track = created
        }
        return runCatching { created.play() }.isSuccess
    }
}

/**
 * Plays [bgm] while this is in the composition, the screen is visible and [enabled]; returns whether
 * the app is in the foreground (used to stop on leaving).
 */
@Composable
fun LiveMusicEffect(bgm: File?, enabled: Boolean) {
    val context = LocalContext.current
    var foreground by remember { mutableStateOf(true) }
    DisposableEffect(context) {
        val owner = context as? LifecycleOwner
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !LiveMusic.keepForStore) foreground = false
            if (event == Lifecycle.Event.ON_START) { foreground = true; LiveMusic.keepForStore = false }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(bgm, enabled, foreground) {
        if (bgm != null && enabled && foreground && bgm.isFile) {
            withContext(Dispatchers.Default) { LiveMusic.start(bgm) }
        } else {
            LiveMusic.stop()
        }
    }
    DisposableEffect(Unit) { onDispose { LiveMusic.stop() } }
}
