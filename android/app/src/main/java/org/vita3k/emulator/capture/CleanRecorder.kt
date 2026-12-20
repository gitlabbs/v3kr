package org.vita3k.emulator.capture

import android.graphics.Bitmap
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.ui.live.GalleryStore
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Clean recording: the game's own frames (no touch controls, no notifications) and the game's own audio,
 * both taken inside the emulator, written to ux0/data/vita3r/gallery/videos.
 */
object CleanRecorder {
    private const val W = 960
    private const val H = 544
    private const val FRAME_MS = 33L

    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile var lastFile: File? = null
        private set

    fun isRunning() = running

    fun start(onFinished: (File?) -> Unit) {
        if (running) return
        running = true
        RecorderState.begin(true)
        thread = Thread({
            var result: File? = null
            try {
                result = record()
            } catch (_: Throwable) {
            } finally {
                running = false
                RecorderState.end()
                runCatching { NativeLib.captureAudioStop() }
                onFinished(result)
            }
        }, "clean-recorder").also { it.start() }
    }

    fun stop() {
        running = false
    }

    private fun record(): File? {
        val dir = GalleryStore.videosDir().also { it.mkdirs() }
        val stamp = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "Vita3R_$stamp.mp4")

        NativeLib.captureAudioStart()
        // the game may not have played anything yet: give its audio a moment to show up
        var rate = 0
        var channels = 0
        val waitUntil = System.currentTimeMillis() + 1500
        while (running && System.currentTimeMillis() < waitUntil) {
            val info = NativeLib.captureAudioInfo()
            rate = info[0]
            channels = info[1]
            if (rate > 0) break
            Thread.sleep(50)
        }
        if (rate <= 0 || channels <= 0) {
            rate = 48000
            channels = 2
        }

        val rec = Mp4Recorder(file, W, H, rate, channels)
        rec.start()

        val audioThread = Thread({
            val pcm = ShortArray(4096)
            var writtenSamples = 0L // per channel
            while (running) {
                val n = NativeLib.captureAudioRead(pcm)
                val elapsedUs = (System.nanoTime() - rec.t0Nanos) / 1000
                if (n > 0) {
                    val frames = n / channels
                    // timeline of the audio follows the wall clock, never going backwards
                    val ptsUs = maxOf(writtenSamples * 1_000_000L / rate, elapsedUs - frames * 1_000_000L / rate)
                    rec.writeAudio(pcm, n, ptsUs)
                    writtenSamples = ptsUs * rate / 1_000_000L + frames
                } else {
                    // silence keeps the audio track running while the game plays nothing
                    val deficit = elapsedUs * rate / 1_000_000L - writtenSamples
                    if (deficit > rate / 30) {
                        val silentFrames = minOf(deficit, (rate / 10).toLong()).toInt()
                        val silence = ShortArray(silentFrames * channels)
                        rec.writeAudio(silence, silence.size, writtenSamples * 1_000_000L / rate)
                        writtenSamples += silentFrames
                    } else {
                        Thread.sleep(5)
                    }
                }
            }
        }, "clean-recorder-audio").also { it.start() }

        val bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val buffer = ByteBuffer.allocateDirect(W * H * 4)
        var next = System.currentTimeMillis()
        while (running) {
            val got = NativeLib.captureFrame(buffer, W, H)
            if (got) {
                buffer.rewind()
                bitmap.copyPixelsFromBuffer(buffer)
            }
            val canvas = runCatching { rec.inputSurface.lockHardwareCanvas() }.getOrNull()
            if (canvas != null) {
                canvas.drawBitmap(bitmap, 0f, 0f, null)
                rec.inputSurface.unlockCanvasAndPost(canvas)
            }
            next += FRAME_MS
            val sleep = next - System.currentTimeMillis()
            if (sleep > 0) Thread.sleep(sleep) else next = System.currentTimeMillis()
        }
        audioThread.join(2000)
        bitmap.recycle()
        return if (rec.stop()) file else null
    }
}
