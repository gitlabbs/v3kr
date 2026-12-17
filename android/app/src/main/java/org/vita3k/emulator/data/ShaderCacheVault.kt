package org.vita3k.emulator.data

import android.content.Context
import android.os.Environment
import android.util.Log
import org.json.JSONObject
import org.vita3k.emulator.BuildConfig
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.StorageAccess
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Backup copy of the shader cache in `Download/Vita3R/ShaderCache`.
 *
 * The working cache lives in the app's own data folder and disappears with a reinstall. The vault is a plain folder
 * in Downloads (the app has "all files access"), so it survives reinstalls and updates:
 *   - after a game was played, new shaders are copied into the vault ([backupAll]);
 *   - before a game starts (or from "Game preparation"), the vault is copied back if the cache is still usable
 *     ([restoreTitle]).
 *
 * Layout: `<vault>/<title id>/<self name>/` with the SPIR-V files (`v<ver>-<sha>.spv`), `hashs-vk.dat` and `meta.json`.
 * The driver specific `pipeline-cache*.dat` is never copied: it only fits the driver it was built with.
 *
 * `hashs-vk.dat` = u64 count, u32 shader version, u32 GPU features mask, then 64 bytes (two SHA-256) per pair.
 * The emulator deletes the whole cache of a title when the version or the mask differ, so the vault applies the same
 * rules: a cache that does not fit is not restored, and the next backup replaces it with the new one.
 */
object ShaderCacheVault {
    private const val TAG = "ShaderCacheVault"
    private const val HASHES = "hashs-vk.dat"
    private const val META = "meta.json"
    private const val HEADER_SIZE = 8 + 4 + 4
    private const val PAIR_SIZE = 64

    // a file written this recently may still be in the middle of a write by the running emulator
    private const val QUIET_MS = 5_000L

    class Local(val shadersDir: File, val version: Int)

    enum class StaleReason { SHADER_VERSION, GPU_FEATURES, DAMAGED }

    sealed class Verdict {
        /** The vault has nothing for this title. */
        object NoBackup : Verdict()

        /** The app has no access to all files, so the vault cannot be reached. */
        object NoAccess : Verdict()

        /** The backup fits: [shaders] pairs are in it, [restored] files were copied back. */
        class Usable(val shaders: Int, val restored: Int) : Verdict()

        /** The backup does not fit and will be replaced when the game builds a new cache. */
        class Stale(val reason: StaleReason) : Verdict()
    }

    private class Header(val count: Long, val version: Int, val mask: Int)

    private class Meta(val version: Int, val mask: Int)

    fun vaultRoot(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Vita3R/ShaderCache")

    fun hasAccess(context: Context): Boolean = StorageAccess.hasStorageAccess(context)

    /** Where the emulator keeps its cache and which shader version it writes now; null while the emulator is not ready. */
    fun local(): Local? {
        val raw = try {
            NativeLib.getShaderCacheInfo()
        } catch (e: Throwable) {
            Log.w(TAG, "no shader cache info: $e")
            return null
        }
        val split = raw.lastIndexOf('|')
        if (split <= 0) return null
        val version = raw.substring(split + 1).toIntOrNull() ?: return null
        return Local(File(raw.substring(0, split)), version)
    }

    // ---- file formats ----

    private fun readHeader(file: File): Header? {
        if (!file.isFile || file.length() < HEADER_SIZE) return null
        return try {
            RandomAccessFile(file, "r").use {
                val buffer = ByteArray(HEADER_SIZE)
                it.readFully(buffer)
                val bb = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
                Header(bb.long, bb.int, bb.int)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** A list is whole when its size matches the count in its header (a half written file does not). */
    private fun readWholeHeader(file: File): Header? {
        val header = readHeader(file) ?: return null
        if (header.count < 0 || header.count > (Int.MAX_VALUE - HEADER_SIZE) / PAIR_SIZE) return null
        return if (file.length() == HEADER_SIZE + header.count * PAIR_SIZE) header else null
    }

    private fun readMeta(dir: File): Meta? {
        val file = File(dir, META)
        if (!file.isFile) return null
        return try {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            Meta(json.getInt("shader_version"), json.getInt("features_mask"))
        } catch (_: Exception) {
            null
        }
    }

    private fun writeMeta(dir: File, header: Header, shaders: Int) {
        val json = JSONObject()
            .put("shader_version", header.version)
            .put("features_mask", header.mask)
            .put("shaders", shaders)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("updated", System.currentTimeMillis())
        writeAtomic(File(dir, META), json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeAtomic(target: File, bytes: ByteArray): Boolean {
        val tmp = File(target.parentFile, target.name + ".part")
        return try {
            target.parentFile?.mkdirs()
            tmp.writeBytes(bytes)
            if (tmp.renameTo(target)) true else { tmp.delete(); false }
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    private fun copyAtomic(source: File, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".part")
        return try {
            target.parentFile?.mkdirs()
            source.copyTo(tmp, overwrite = true)
            if (tmp.length() == source.length() && tmp.renameTo(target)) true else { tmp.delete(); false }
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    /** GPU features mask of this device, taken from a cache it has already written with the current version. */
    private fun deviceMask(local: Local): Int? {
        val titles = local.shadersDir.listFiles { f -> f.isDirectory }.orEmpty()
        for (title in titles) {
            for (app in title.listFiles { f -> f.isDirectory }.orEmpty()) {
                val header = readWholeHeader(File(app, HASHES)) ?: continue
                if (header.version == local.version) return header.mask
            }
        }
        return null
    }

    // ---- copying ----

    /** Copies the files [target] does not have yet, then merges the shader lists. Returns the number of files copied. */
    private fun sync(source: File, target: File, skipRecent: Boolean): Int {
        var copied = 0
        val now = System.currentTimeMillis()
        for (file in source.listFiles().orEmpty()) {
            val name = file.name
            if (!file.isFile || name == META || name == HASHES) continue
            if (name.startsWith("pipeline-cache") || name.endsWith(".part") || name.endsWith(".tmp")) continue
            if (file.length() == 0L) continue
            if (skipRecent && now - file.lastModified() < QUIET_MS) continue
            val destination = File(target, name)
            if (destination.isFile && destination.length() == file.length()) continue
            if (copyAtomic(file, destination)) copied++
        }
        if (mergeLists(File(source, HASHES), File(target, HASHES), skipRecent)) copied++
        return copied
    }

    /** Merges the shader pairs of [source] into [target] (created from it when missing). True if [target] changed. */
    private fun mergeLists(source: File, target: File, skipRecent: Boolean): Boolean {
        val from = readWholeHeader(source) ?: return false
        if (skipRecent && System.currentTimeMillis() - source.lastModified() < QUIET_MS) return false
        val to = readWholeHeader(target)
        if (to == null) return copyAtomic(source, target)
        if (from.version != to.version || from.mask != to.mask) return false

        fun pairs(file: File): List<ByteArray> {
            val bytes = file.readBytes()
            val list = ArrayList<ByteArray>((bytes.size - HEADER_SIZE) / PAIR_SIZE)
            var offset = HEADER_SIZE
            while (offset + PAIR_SIZE <= bytes.size) {
                list.add(bytes.copyOfRange(offset, offset + PAIR_SIZE))
                offset += PAIR_SIZE
            }
            return list
        }

        val existing = pairs(target)
        val seen = HashSet<ByteBuffer>()
        existing.forEach { seen.add(ByteBuffer.wrap(it)) }
        val added = pairs(source).filter { seen.add(ByteBuffer.wrap(it)) }
        if (added.isEmpty()) return false

        val total = existing.size + added.size
        val out = ByteBuffer.allocate(HEADER_SIZE + total * PAIR_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        out.putLong(total.toLong())
        out.putInt(to.version)
        out.putInt(to.mask)
        existing.forEach { out.put(it) }
        added.forEach { out.put(it) }
        return writeAtomic(target, out.array())
    }

    // ---- backup ----

    /** Copies the new shaders of every title into the vault. Safe to call often: only missing files are copied. */
    fun backupAll(context: Context): Int {
        if (!hasAccess(context)) return 0
        val local = local() ?: return 0
        val root = vaultRoot()
        var copied = 0
        for (title in local.shadersDir.listFiles { f -> f.isDirectory }.orEmpty()) {
            for (app in title.listFiles { f -> f.isDirectory }.orEmpty()) {
                copied += try {
                    backupApp(local, root, title.name, app)
                } catch (e: Exception) {
                    Log.w(TAG, "backup of ${title.name}/${app.name} failed: $e")
                    0
                }
            }
        }
        if (copied > 0) Log.i(TAG, "shader cache backup: $copied files copied")
        return copied
    }

    private fun backupApp(local: Local, root: File, title: String, app: File): Int {
        val header = readWholeHeader(File(app, HASHES)) ?: return 0
        // a cache of another version is going to be deleted by the emulator: it must not replace the backup
        if (header.version != local.version) return 0

        val vault = File(root, "$title/${app.name}")
        val meta = readMeta(vault)
        if (vault.isDirectory && (meta == null || meta.version != header.version || meta.mask != header.mask)) {
            // the old backup does not fit this core or GPU any more: replace it with the new cache
            Log.i(TAG, "replacing outdated backup of $title/${app.name}")
            vault.deleteRecursively()
        }
        val copied = sync(app, vault, skipRecent = true)
        val saved = readWholeHeader(File(vault, HASHES))
        if (saved != null) writeMeta(vault, saved, saved.count.toInt())
        return copied
    }

    // ---- restore ----

    /**
     * Checks the backup of [titleId] and, when it fits, copies it into the working cache.
     * Run it before the game starts: the emulator reads the cache when it launches.
     */
    fun restoreTitle(context: Context, titleId: String): Verdict {
        if (!hasAccess(context)) return Verdict.NoAccess
        val local = local() ?: return Verdict.NoBackup
        val titleVault = File(vaultRoot(), titleId)
        val apps = titleVault.listFiles { f -> f.isDirectory }.orEmpty()
        if (apps.isEmpty()) return Verdict.NoBackup

        val mask = deviceMask(local)
        var shaders = 0
        var restored = 0
        var usable = false
        var stale: StaleReason? = null
        for (vault in apps) {
            val saved = readWholeHeader(File(vault, HASHES))
            val meta = readMeta(vault)
            if (saved == null || meta == null) {
                stale = stale ?: StaleReason.DAMAGED
                continue
            }
            if (meta.version != local.version || saved.version != local.version) {
                stale = stale ?: StaleReason.SHADER_VERSION
                continue
            }
            // without a cache of its own the device cannot tell its mask yet; the emulator drops an unfit cache itself
            if (mask != null && (meta.mask != mask || saved.mask != mask)) {
                stale = stale ?: StaleReason.GPU_FEATURES
                continue
            }
            usable = true
            shaders += saved.count.toInt()
            restored += try {
                sync(vault, File(local.shadersDir, "$titleId/${vault.name}"), skipRecent = false)
            } catch (e: Exception) {
                Log.w(TAG, "restore of $titleId/${vault.name} failed: $e")
                0
            }
        }
        return when {
            usable -> Verdict.Usable(shaders, restored)
            stale != null -> Verdict.Stale(stale)
            else -> Verdict.NoBackup
        }
    }

    // ---- housekeeping ----

    fun sizeBytes(): Long {
        val root = vaultRoot()
        if (!root.isDirectory) return 0
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun clear(context: Context): Boolean {
        if (!hasAccess(context)) return false
        val root = vaultRoot()
        return !root.exists() || root.deleteRecursively()
    }
}
