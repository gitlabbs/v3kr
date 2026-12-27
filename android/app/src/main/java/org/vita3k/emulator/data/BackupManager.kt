package org.vita3k.emulator.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vita3k.emulator.NativeLib
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * One-file backup of the user's data: emulator settings, per-game configs, game patches and everything the
 * users own (save data, trophies, user settings). Games, firmware and caches are not included.
 */
internal object BackupManager {
    private const val MARKER = "vita3k-redux-backup.txt"

    // paths relative to the storage folder (the parent of "vita")
    private val roots = listOf("config.yml", "config", "patch", "vita/ux0/user")

    private fun storageDir(): File {
        val vitaPath = NativeLib.getCurrentEmulatorPath().trimEnd('/')
        require(vitaPath.isNotEmpty()) { "Emulator is not initialised yet" }
        return File(vitaPath).parentFile ?: error("Storage folder not found")
    }

    /** Writes the backup zip to [out]; [savesOnly] keeps just the users' folder (saves, trophies, user settings). Returns the file count. */
    private fun writeZip(out: OutputStream, storage: File, savesOnly: Boolean): Int {
        var count = 0
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(MARKER))
            zip.write("Vita3R backup\nversion=${NativeLib.getAppVersion()}\ntime=${Date()}\nsaves_only=$savesOnly\n".toByteArray())
            zip.closeEntry()
            for (root in if (savesOnly) listOf("vita/ux0/user") else roots) {
                val file = File(storage, root)
                if (!file.exists()) continue
                file.walkTopDown().filter { it.isFile }.forEach { f ->
                    val entry = f.relativeTo(storage).invariantSeparatorsPath
                    zip.putNextEntry(ZipEntry(entry))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    count++
                }
            }
        }
        return count
    }

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    /** Suggested file name for a backup the person puts where they like. */
    fun suggestedName(savesOnly: Boolean): String = (if (savesOnly) "Vita3R-saves-" else "Vita3K-backup-") + stamp() + ".zip"

    /** Creates the zip in Downloads and returns its name. A failed export leaves no half written file behind. */
    suspend fun exportToDownloads(context: Context): String = withContext(Dispatchers.IO) {
        val storage = storageDir()
        val name = "Vita3K-backup-${stamp()}.zip"
        val target = createDownloadsTarget(context, name)
        var done = false
        try {
            val count = target.open().use { out -> writeZip(out, storage, savesOnly = false) }
            require(count > 0) { "Nothing to back up" }
            target.finish()
            done = true
        } finally {
            if (!done) target.discard()
        }
        name
    }

    /**
     * Writes the backup to a document the person chose (any provider the system file chooser offers, cloud storage
     * included). A failed export removes the half written document. Returns the number of files.
     */
    suspend fun exportToUri(context: Context, uri: Uri, savesOnly: Boolean): Int = withContext(Dispatchers.IO) {
        val storage = storageDir()
        var count = 0
        try {
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot write the chosen file")
            out.use { count = writeZip(it, storage, savesOnly) }
            require(count > 0) { "Nothing to back up" }
        } catch (e: Exception) {
            runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
            throw e
        }
        count
    }

    private const val AUTO_KEEP = 5
    private const val AUTO_INTERVAL_MS = 20L * 60 * 60 * 1000

    /** Folder of the automatic backups, next to the "vita" folder (kept when the app data is cleared from inside the app). */
    fun autoBackupDir(): File = File(storageDir(), "backups")

    /**
     * Saves-only backup at most once in ~20 hours, the newest [AUTO_KEEP] are kept. Never throws: a backup that cannot be
     * made must not stop the app from starting.
     */
    suspend fun autoBackupIfDue(context: Context) = withContext(Dispatchers.IO) {
        try {
            if (!AppStorage.autoBackup(context)) return@withContext
            val now = System.currentTimeMillis()
            if (now - AppStorage.lastAutoBackup(context) < AUTO_INTERVAL_MS) return@withContext
            val storage = storageDir()
            if (!File(storage, "vita/ux0/user").isDirectory) return@withContext
            val dir = autoBackupDir().apply { mkdirs() }
            val target = File(dir, "auto-saves-${stamp()}.zip")
            val temp = File(dir, target.name + ".tmp")
            val count = try {
                temp.outputStream().use { writeZip(it, storage, savesOnly = true) }
            } catch (e: Exception) {
                temp.delete()
                throw e
            }
            if (count <= 0 || !temp.renameTo(target)) {
                temp.delete()
                return@withContext
            }
            AppStorage.setLastAutoBackup(context, now)
            dir.listFiles { f -> f.name.startsWith("auto-saves-") && f.name.endsWith(".zip") }
                ?.sortedByDescending { it.name }
                ?.drop(AUTO_KEEP)
                ?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    /** True if the last [restore] call already changed files (the app has to restart even if it failed halfway). */
    @Volatile
    var restoreTouchedFiles = false
        private set

    // zip entry names may not climb out of their folder
    private fun safeName(name: String): Boolean =
        name.isNotEmpty() && !name.startsWith("/") && !name.contains('\\') && name.split('/').none { it == ".." || it == "." || it.isEmpty() }

    /**
     * Restores a backup zip over the current data. Returns the number of files written. The app must restart afterwards.
     * The whole zip is checked first (marker, entry names), nothing is written for a file that is not a backup.
     */
    suspend fun restore(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        restoreTouchedFiles = false
        val storage = storageDir()
        val canonicalRoots = roots.associateWith { File(storage, it).canonicalFile }

        // random access to the zip needs a real file
        val temp = File.createTempFile("restore", ".zip", context.cacheDir)
        try {
            (context.contentResolver.openInputStream(uri) ?: error("Cannot open the file")).use { input ->
                temp.outputStream().use { input.copyTo(it) }
            }
            ZipFile(temp).use { zip ->
                require(zip.getEntry(MARKER) != null) { "This is not a Vita3R backup" }

                // (entry, target) of everything that may be written
                val work = ArrayList<Pair<ZipEntry, File>>()
                for (entry in zip.entries()) {
                    if (entry.name == MARKER || entry.isDirectory) continue
                    if (!safeName(entry.name)) throw IllegalArgumentException("Unsafe path in the backup: ${entry.name}")
                    val root = roots.firstOrNull { entry.name == it || entry.name.startsWith("$it/") } ?: continue
                    val canonicalRoot = canonicalRoots.getValue(root)
                    val target = File(storage, entry.name).canonicalFile
                    // the file has to stay inside the very folder of its root, not only inside the storage
                    if (target != canonicalRoot && !target.path.startsWith(canonicalRoot.path + File.separator))
                        throw IllegalArgumentException("Unsafe path in the backup: ${entry.name}")
                    work.add(entry to target)
                }

                var count = 0
                for ((entry, target) in work) {
                    target.parentFile?.mkdirs()
                    val tmp = File(target.parentFile, target.name + ".restore")
                    zip.getInputStream(entry).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    restoreTouchedFiles = true
                    if (target.exists()) target.delete()
                    check(tmp.renameTo(target)) { "Cannot write ${entry.name}" }
                    count++
                }
                count
            }
        } finally {
            temp.delete()
        }
    }

    /** A file in Downloads that becomes visible only when it is complete. */
    private class DownloadsTarget(
        val open: () -> OutputStream,
        val finish: () -> Unit,
        val discard: () -> Unit
    )

    private fun createDownloadsTarget(context: Context, name: String): DownloadsTarget {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Cannot create a file in Downloads")
            return DownloadsTarget(
                open = { context.contentResolver.openOutputStream(uri) ?: error("Cannot open $name for writing") },
                finish = {
                    val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    context.contentResolver.update(uri, done, null, null)
                },
                discard = { runCatching { context.contentResolver.delete(uri, null, null) } }
            )
        }
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        dir.mkdirs()
        val file = File(dir, name)
        return DownloadsTarget(
            open = { file.outputStream() },
            finish = {},
            discard = { runCatching { file.delete() } }
        )
    }
}
