package org.vita3k.emulator.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Play history for the calendar: one line per finished session (title id, title, start in ms, seconds played).
 * A running session is kept in a small "alive" file every half minute, so a killed process still leaves its time.
 */
object PlaySessions {
    data class Session(val titleId: String, val title: String, val startMs: Long, val seconds: Long) {
        val day: LocalDate get() = Instant.ofEpochMilli(startMs).atZone(ZoneId.systemDefault()).toLocalDate()
    }

    private const val IGNORED = "PKGJ00000"
    private val handler = Handler(Looper.getMainLooper())
    private var running: Pair<String, String>? = null
    private var startMs = 0L
    private var ticker: Runnable? = null

    private fun history(context: Context) = File(context.filesDir, "play_sessions.txt")
    private fun alive(context: Context) = File(context.filesDir, "play_active.txt")

    private fun clean(text: String) = text.replace('\t', ' ').replace('\n', ' ')

    fun begin(context: Context, titleId: String, title: String) {
        val app = context.applicationContext
        recover(app)
        if (titleId.isBlank() || titleId == IGNORED) return
        end(app)
        running = titleId to title.ifBlank { titleId }
        startMs = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                writeAlive(app)
                handler.postDelayed(this, 30_000)
            }
        }
        ticker = tick
        tick.run()
    }

    private fun writeAlive(context: Context) {
        val (id, title) = running ?: return
        runCatching {
            alive(context).writeText("${clean(id)}\t${clean(title)}\t$startMs\t${System.currentTimeMillis()}\n")
        }
    }

    fun end(context: Context) {
        val app = context.applicationContext
        ticker?.let { handler.removeCallbacks(it) }
        ticker = null
        val (id, title) = running ?: return
        running = null
        append(app, Session(id, title, startMs, (System.currentTimeMillis() - startMs) / 1000))
        alive(app).delete()
    }

    private fun append(context: Context, s: Session) {
        if (s.seconds < 5) return
        runCatching {
            history(context).appendText("${clean(s.titleId)}\t${clean(s.title)}\t${s.startMs}\t${s.seconds}\n")
        }
    }

    /** A session left behind by a process that was killed is closed at its last sign of life. */
    fun recover(context: Context) {
        if (running != null) return
        val file = alive(context)
        if (!file.isFile) return
        runCatching {
            val p = file.readText().trim().split('\t')
            if (p.size >= 4) {
                val start = p[2].toLong()
                append(context, Session(p[0], p[1], start, (p[3].toLong() - start) / 1000))
            }
        }
        file.delete()
    }

    fun all(context: Context): List<Session> {
        recover(context.applicationContext)
        val f = history(context)
        if (!f.isFile) return emptyList()
        return f.readLines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 4) return@mapNotNull null
            runCatching { Session(p[0], p[1], p[2].toLong(), p[3].toLong()) }.getOrNull()
        }
    }
}
