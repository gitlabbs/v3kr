package org.vita3k.emulator.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * List of ready translations kept in the repository (docs/translations/catalog.json). Each entry names the games it fits,
 * where its archive is and the SHA-256 of that archive; the app downloads it, checks the sum and hands it to
 * [TranslationInstaller], like an archive the person picked by hand.
 */
object TranslationCatalog {
    private const val CATALOG_URL = "https://raw.githubusercontent.com/gitlabbs/v3kr/main/docs/translations/catalog.json"
    private const val MAX_ARCHIVE_BYTES = 1L shl 30
    private const val CACHE_MS = 10 * 60 * 1000L

    data class Entry(
        val id: String,
        val titleIds: List<String>,
        val name: String,
        val language: String,
        val version: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long,
        val note: String
    )

    sealed class Download {
        data class Done(val file: File) : Download()
        data class Failed(val checksum: Boolean) : Download()
    }

    private var cached: List<Entry>? = null
    private var cachedAt = 0L

    /** Entries for [titleId]; null when the catalog could not be loaded (no network, bad file). */
    suspend fun entriesFor(titleId: String): List<Entry>? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        var all = cached?.takeIf { now - cachedAt < CACHE_MS }
        if (all == null) {
            all = runCatching { parse(httpGet(CATALOG_URL)) }.getOrNull()
            if (all != null) {
                cached = all
                cachedAt = now
            }
        }
        all?.filter { entry -> entry.titleIds.any { it.equals(titleId, ignoreCase = true) } }
    }

    private fun parse(text: String): List<Entry> {
        val array = JSONObject(text).optJSONArray("translations") ?: return emptyList()
        val out = ArrayList<Entry>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val ids = o.optJSONArray("titleIds") ?: continue
            val url = o.optString("url")
            // only https archives: the sum protects the content, the scheme protects the request
            if (!url.startsWith("https://")) continue
            out.add(
                Entry(
                    id = o.optString("id", url),
                    titleIds = (0 until ids.length()).map { ids.optString(it) }.filter { it.isNotBlank() },
                    name = o.optString("name"),
                    language = o.optString("language", "ru"),
                    version = o.optString("version"),
                    url = url,
                    sha256 = o.optString("sha256").lowercase(),
                    sizeBytes = o.optLong("size", 0L),
                    note = o.optString("note")
                )
            )
        }
        return out
    }

    /** Downloads the archive into the cache folder and checks its SHA-256 (entries without a sum are refused). */
    suspend fun download(context: Context, entry: Entry, onProgress: (Int) -> Unit): Download = withContext(Dispatchers.IO) {
        if (entry.sha256.length != 64) return@withContext Download.Failed(checksum = true)
        val dir = File(context.cacheDir, "translations").apply { mkdirs() }
        val name = entry.url.substringBefore('?').substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "translation.zip" }
        val target = File(dir, name)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val connection = (URL(entry.url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "Vita3K-Android")
            }
            try {
                connection.connect()
                if (connection.responseCode !in 200..299) return@withContext Download.Failed(checksum = false)
                val total = connection.contentLengthOr(entry.sizeBytes)
                if (total > MAX_ARCHIVE_BYTES) return@withContext Download.Failed(checksum = false)
                var done = 0L
                var lastPercent = -1
                connection.inputStream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            done += read
                            if (done > MAX_ARCHIVE_BYTES) return@withContext Download.Failed(checksum = false)
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            if (total > 0) {
                                val percent = (done * 100 / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onProgress(percent)
                                }
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            target.delete()
            return@withContext Download.Failed(checksum = false)
        }
        val sum = digest.digest().joinToString("") { "%02x".format(it) }
        if (sum != entry.sha256) {
            target.delete()
            return@withContext Download.Failed(checksum = true)
        }
        Download.Done(target)
    }

    private fun HttpURLConnection.contentLengthOr(fallback: Long): Long =
        contentLengthLong.takeIf { it > 0 } ?: fallback

    private fun httpGet(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("User-Agent", "Vita3K-Android")
        }
        return try {
            connection.connect()
            check(connection.responseCode in 200..299)
            connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }
}
