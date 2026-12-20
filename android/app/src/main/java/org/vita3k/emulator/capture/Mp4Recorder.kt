package org.vita3k.emulator.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File
import java.nio.ByteOrder

/**
 * Writes an MP4: H.264 video from [inputSurface] (anything drawn onto it is encoded) and, when
 * [audioChannels] > 0, AAC audio from PCM given to [writeAudio]. Timestamps are microseconds since [t0Nanos].
 */
class Mp4Recorder(
    private val out: File,
    private val width: Int,
    private val height: Int,
    private val audioRate: Int,
    private val audioChannels: Int,
    bitRate: Int = 8_000_000
) {
    val t0Nanos: Long = System.nanoTime()
    val inputSurface: Surface

    private val videoCodec: MediaCodec
    private val audioCodec: MediaCodec?
    private val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val lock = Object()
    private val expectedTracks = if (audioChannels > 0) 2 else 1
    private var addedTracks = 0
    private var started = false
    private var videoTrack = -1
    private var audioTrack = -1
    @Volatile private var closing = false
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    @Volatile var wroteVideo = false
        private set

    init {
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        videoCodec.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = videoCodec.createInputSurface()
        audioCodec = if (audioChannels > 0) {
            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audioRate, audioChannels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                it.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        } else null
    }

    fun start() {
        videoCodec.start()
        audioCodec?.start()
        videoThread = Thread({ drain(videoCodec, true) }, "rec-video").also { it.start() }
        audioCodec?.let { codec -> audioThread = Thread({ drain(codec, false) }, "rec-audio").also { it.start() } }
    }

    /** Interleaved 16-bit PCM; [ptsUs] is the time of its first sample. */
    fun writeAudio(pcm: ShortArray, count: Int, ptsUs: Long) {
        val codec = audioCodec ?: return
        var offset = 0
        while (offset < count && !closing) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) continue
            val buf = codec.getInputBuffer(index) ?: continue
            buf.clear()
            val n = minOf(count - offset, buf.capacity() / 2)
            buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, offset, n)
            val chunkPts = ptsUs + (offset / audioChannels) * 1_000_000L / audioRate
            codec.queueInputBuffer(index, 0, n * 2, chunkPts, 0)
            offset += n
        }
    }

    private fun trackReady(isVideo: Boolean, format: MediaFormat) {
        synchronized(lock) {
            val track = muxer.addTrack(format)
            if (isVideo) videoTrack = track else audioTrack = track
            addedTracks++
            if (addedTracks == expectedTracks) {
                muxer.start()
                started = true
                lock.notifyAll()
            }
        }
    }

    private fun waitStarted(): Boolean {
        synchronized(lock) {
            while (!started && !closing) lock.wait(50)
            return started
        }
    }

    private fun drain(codec: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        var firstPts = -1L
        var offsetUs = 0L
        try {
            while (true) {
                val index = codec.dequeueOutputBuffer(info, 20_000)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> trackReady(isVideo, codec.outputFormat)
                    index >= 0 -> {
                        val data = codec.getOutputBuffer(index)
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (data != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            if (waitStarted()) {
                                if (isVideo) {
                                    if (firstPts < 0) {
                                        firstPts = info.presentationTimeUs
                                        // the first frame happens now, relative to the start of the recording
                                        offsetUs = (System.nanoTime() - t0Nanos) / 1000
                                    }
                                    info.presentationTimeUs = info.presentationTimeUs - firstPts + offsetUs
                                }
                                data.position(info.offset)
                                data.limit(info.offset + info.size)
                                synchronized(lock) {
                                    muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, data, info)
                                }
                                if (isVideo) wroteVideo = true
                            }
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (eos) break
                    }
                    else -> Unit
                }
            }
        } catch (_: Exception) {
        }
    }

    /** Finishes the file. Stop calling [writeAudio] and drawing onto the surface before. */
    fun stop(): Boolean {
        closing = true
        runCatching { videoCodec.signalEndOfInputStream() }
        audioCodec?.let { codec ->
            runCatching {
                val index = codec.dequeueInputBuffer(200_000)
                if (index >= 0) codec.queueInputBuffer(index, 0, 0, (System.nanoTime() - t0Nanos) / 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
        videoThread?.join(4000)
        audioThread?.join(4000)
        val ok = synchronized(lock) { started }
        runCatching { if (ok) muxer.stop() }
        runCatching { muxer.release() }
        runCatching { videoCodec.stop() }
        runCatching { videoCodec.release() }
        runCatching { audioCodec?.stop() }
        runCatching { audioCodec?.release() }
        runCatching { inputSurface.release() }
        if (!ok || !wroteVideo) {
            out.delete()
            return false
        }
        return true
    }
}
