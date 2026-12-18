package org.vita3k.emulator.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.R
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

/**
 * Installs an "extension": a zip archive that carries an optional PS Vita app (a .vpk) and optional data files.
 *
 * Layout of the zip:
 *   manifest.json   {"id": "...", "name": "...", "version": "...", "vpk": "app.vpk",
 *                    "files": "files", "keep_newer": true, "built_at": 1796299579}
 *   app.vpk         optional; installed like any other .vpk (re-installed when the extension is updated)
 *   files/...       optional; copied into the emulated ux0: partition with the same relative paths
 *
 * Nothing is executed from the archive and every path is checked to stay inside its target folder.
 */
object ExtensionInstaller {

    sealed class Result {
        data class Success(val name: String, val version: String) : Result()
        data class Failure(val reason: Reason) : Result()
    }

    enum class Reason { NOT_AN_EXTENSION, BAD_MANIFEST, UNSAFE_PATH, TOO_LARGE, APP_INSTALL_FAILED, IO_ERROR }

    internal const val MAX_UNPACKED_BYTES = 3L shl 30
    private val idRegex = Regex("^[A-Za-z0-9._-]{1,64}$")

    suspend fun install(context: Context, zipPath: String, onProgress: (Int, String) -> Unit): Result =
        withContext(Dispatchers.IO) {
            val work = File(context.cacheDir, "extension_${System.currentTimeMillis()}")
            try {
                onProgress(0, context.getString(R.string.extension_status_unpacking))
                work.mkdirs()
                unpack(File(zipPath), work)?.let { return@withContext Result.Failure(it) }

                val manifestFile = File(work, "manifest.json")
                if (!manifestFile.isFile) return@withContext Result.Failure(Reason.NOT_AN_EXTENSION)
                val manifest = try {
                    JSONObject(manifestFile.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                    return@withContext Result.Failure(Reason.BAD_MANIFEST)
                }
                val id = manifest.optString("id").trim()
                val name = manifest.optString("name").trim()
                val version = manifest.optString("version").trim()
                if (!idRegex.matches(id) || name.isEmpty()) return@withContext Result.Failure(Reason.BAD_MANIFEST)

                val vpkName = manifest.optString("vpk", "app.vpk")
                if (vpkName.isNotEmpty()) {
                    val vpk = inside(work, vpkName) ?: return@withContext Result.Failure(Reason.UNSAFE_PATH)
                    if (vpk.isFile) {
                        onProgress(15, context.getString(R.string.extension_status_installing_app))
                        val ok = InstallRepository.installArchive(vpk.absolutePath, true) { percent, status ->
                            onProgress(15 + percent * 75 / 100, status)
                        }
                        if (!ok) return@withContext Result.Failure(Reason.APP_INSTALL_FAILED)
                    }
                }

                val filesName = manifest.optString("files", "files")
                val filesDir = inside(work, filesName)
                if (filesDir != null && filesDir.isDirectory) {
                    onProgress(92, context.getString(R.string.extension_status_copying))
                    val ux0 = File(NativeLib.getCurrentEmulatorPath().trimEnd('/'), "ux0")
                    val keepNewer = manifest.optBoolean("keep_newer", false)
                    val builtAtMs = manifest.optLong("built_at", 0L) * 1000L
                    for (file in filesDir.walkTopDown().filter { it.isFile }) {
                        val relative = file.relativeTo(filesDir).path
                        val target = inside(ux0, relative) ?: return@withContext Result.Failure(Reason.UNSAFE_PATH)
                        // a list refreshed on the device after the extension was built is not replaced by an older one
                        if (keepNewer && target.exists() && target.lastModified() >= builtAtMs) continue
                        target.parentFile?.mkdirs()
                        file.copyTo(target, overwrite = true)
                    }
                }

                context.getSharedPreferences("extensions", Context.MODE_PRIVATE)
                    .edit().putString("ext_$id", version).apply()
                onProgress(100, "")
                Result.Success(name, version)
            } catch (e: Exception) {
                Result.Failure(Reason.IO_ERROR)
            } finally {
                work.deleteRecursively()
            }
        }

    /** Resolves [relative] under [root]; null when the result would leave [root]. */
    internal fun inside(root: File, relative: String): File? {
        val target = File(root, relative)
        val base = root.canonicalPath + File.separator
        return if (target.canonicalPath.startsWith(base)) target else null
    }

    /** Returns null on success or the reason of the failure. */
    internal fun unpack(zip: File, into: File): Reason? {
        var total = 0L
        ZipInputStream(FileInputStream(zip).buffered()).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                val target = inside(into, entry.name) ?: return Reason.UNSAFE_PATH
                if (entry.isDirectory) {
                    target.mkdirs()
                    continue
                }
                target.parentFile?.mkdirs()
                target.outputStream().buffered().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_UNPACKED_BYTES) return Reason.TOO_LARGE
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
        return null
    }
}
