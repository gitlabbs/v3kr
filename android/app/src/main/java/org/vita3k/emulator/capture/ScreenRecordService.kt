package org.vita3k.emulator.capture

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.vita3k.emulator.R
import org.vita3k.emulator.ui.live.GalleryStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Simple recording: the Android screen as it is (controls included) plus the game's sound, through
 * MediaProjection and playback capture. The clean variant is [CleanRecorder].
 */
class ScreenRecordService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: Mp4Recorder? = null
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish()
            return START_NOT_STICKY
        }
        startInForeground()
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null || running) {
            if (!running) finish()
            return START_NOT_STICKY
        }
        try {
            begin(code, data)
        } catch (_: Throwable) {
            finish()
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.live_rec_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        val notification = builder
            .setSmallIcon(R.drawable.ic_stat_redux)
            .setContentTitle(getString(R.string.live_rec_notification))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun begin(code: Int, data: Intent) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val mp = manager.getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                finish()
            }
        }, Handler(Looper.getMainLooper()))

        val metrics = resources.displayMetrics
        val scale = minOf(1f, 1280f / maxOf(metrics.widthPixels, metrics.heightPixels))
        val w = ((metrics.widthPixels * scale).toInt() / 2) * 2
        val h = ((metrics.heightPixels * scale).toInt() / 2) * 2

        var record: AudioRecord? = null
        val rate = 44100
        val canAudio = Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (canAudio) {
            record = runCatching {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                AudioRecord.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                            .build()
                    )
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build()
            }.getOrNull()
        }
        audioRecord = record

        val dir = GalleryStore.videosDir().also { it.mkdirs() }
        val stamp = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(Date())
        outFile = File(dir, "Vita3R_screen_$stamp.mp4")
        val rec = Mp4Recorder(outFile!!, w, h, rate, if (record != null) 2 else 0)
        recorder = rec
        rec.start()
        display = mp.createVirtualDisplay(
            "vita3r-record", w, h, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rec.inputSurface, null, null
        )
        running = true
        RecorderState.begin(false)
        if (record != null) {
            record.startRecording()
            audioThread = Thread({
                val pcm = ShortArray(4096)
                var samples = 0L
                while (running) {
                    val n = record.read(pcm, 0, pcm.size)
                    if (n <= 0) continue
                    val ptsUs = (System.nanoTime() - rec.t0Nanos) / 1000 - (n / 2) * 1_000_000L / rate
                    rec.writeAudio(pcm, n, maxOf(ptsUs, samples * 1_000_000L / rate / 2).coerceAtLeast(0))
                    samples += n
                }
            }, "screen-record-audio").also { it.start() }
        }
    }

    private var outFile: File? = null

    private fun finish() {
        val wasRunning = running
        running = false
        audioThread?.join(1500)
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        runCatching { display?.release() }
        runCatching { projection?.stop() }
        if (wasRunning) runCatching { recorder?.stop() }
        recorder = null
        audioRecord = null
        display = null
        projection = null
        RecorderState.end()
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) finish()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "org.vita3k.emulator.capture.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "vita3r_recording"
        private const val NOTIFICATION_ID = 4711

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenRecordService::class.java)
                .putExtra(EXTRA_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ScreenRecordService::class.java).setAction(ACTION_STOP))
        }
    }
}
