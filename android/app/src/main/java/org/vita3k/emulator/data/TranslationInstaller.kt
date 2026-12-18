package org.vita3k.emulator.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.R
import java.io.File

/**
 * Installs a fan translation of a PS Vita game from a zip archive.
 *
 * Translations are published for the rePatch plugin: a folder `rePatch/<TITLE_ID>/...` (or the older
 * `patch/<TITLE_ID>/...`) whose files replace files of the game. The emulator has no rePatch, so the files are
 * copied over `ux0/app/<TITLE_ID>/`, which is where the emulator keeps the game (updates are merged there too).
 * For the old `patch` layout the `sce_sys` folder is skipped, as the instructions of such translations say.
 *
 * The original files that get replaced are saved first, in
 * `ux0/data/vita3r/translations/<TITLE_ID>/orig/`, together with `manifest.json` (replaced and added files),
 * so that [remove] can put the game back as it was. Nothing is executed from the archive.
 */
object TranslationInstaller {

    sealed class Result {
        data class Success(val titles: List<String>, val files: Int) : Result()
        data class Failure(val reason: Reason, val detail: String = "") : Result()
    }

    enum class Reason { NO_TRANSLATION_FOUND, GAME_NOT_INSTALLED, UNSAFE_PATH, TOO_LARGE, IO_ERROR }

    private val titleIdRegex = Regex("^[A-Z]{4}[0-9]{5}$")

    private fun ux0(): File = File(NativeLib.getCurrentEmulatorPath().trimEnd('/'), "ux0")

    private fun backupRoot(titleId: String) = File(ux0(), "data/vita3r/translations/$titleId")

    /** Title ids that carry a translation installed by this app. */
    fun installedTitles(): List<String> =
        File(ux0(), "data/vita3r/translations").listFiles()
            ?.filter { File(it, "manifest.json").isFile }?.map { it.name }?.sorted() ?: emptyList()

    suspend fun install(context: Context, zipPath: String, onProgress: (Int, String) -> Unit): Result =
        withContext(Dispatchers.IO) {
            val work = File(context.cacheDir, "translation_${System.currentTimeMillis()}")
            try {
                onProgress(0, context.getString(R.string.translation_status_unpacking))
                work.mkdirs()
                ExtensionInstaller.unpack(File(zipPath), work)?.let {
                    return@withContext Result.Failure(
                        when (it) {
                            ExtensionInstaller.Reason.TOO_LARGE -> Reason.TOO_LARGE
                            ExtensionInstaller.Reason.UNSAFE_PATH -> Reason.UNSAFE_PATH
                            else -> Reason.IO_ERROR
                        }
                    )
                }

                val sources = findTitleFolders(work)
                if (sources.isEmpty()) return@withContext Result.Failure(Reason.NO_TRANSLATION_FOUND)
                val appRoot = File(ux0(), "app")
                sources.firstOrNull { !File(appRoot, it.name).isDirectory }?.let {
                    return@withContext Result.Failure(Reason.GAME_NOT_INSTALLED, it.name)
                }

                onProgress(20, context.getString(R.string.translation_status_copying))
                var copied = 0
                for ((index, source) in sources.withIndex()) {
                    val titleId = source.name
                    val skipSceSys = source.parentFile?.name.equals("patch", ignoreCase = true)
                    val gameDir = File(appRoot, titleId)
                    val backup = backupRoot(titleId)
                    val manifest = readManifest(backup)
                    val replaced = manifest.first
                    val added = manifest.second
                    for (file in source.walkTopDown().filter { it.isFile }) {
                        val relative = file.relativeTo(source).invariantSeparatorsPath
                        if (skipSceSys && (relative == "sce_sys" || relative.startsWith("sce_sys/"))) continue
                        val target = ExtensionInstaller.inside(gameDir, relative)
                            ?: return@withContext Result.Failure(Reason.UNSAFE_PATH)
                        if (target.exists()) {
                            // only the very first original is kept, so a second translation cannot overwrite it
                            if (relative !in replaced && relative !in added) {
                                val saved = ExtensionInstaller.inside(File(backup, "orig"), relative)
                                    ?: return@withContext Result.Failure(Reason.UNSAFE_PATH)
                                saved.parentFile?.mkdirs()
                                target.copyTo(saved, overwrite = true)
                                replaced.add(relative)
                            }
                        } else if (relative !in added && relative !in replaced) {
                            added.add(relative)
                        }
                        target.parentFile?.mkdirs()
                        file.copyTo(target, overwrite = true)
                        copied++
                    }
                    writeManifest(backup, replaced, added)
                    onProgress(20 + (index + 1) * 80 / sources.size, "")
                }
                onProgress(100, "")
                Result.Success(sources.map { it.name }, copied)
            } catch (e: Exception) {
                Result.Failure(Reason.IO_ERROR)
            } finally {
                work.deleteRecursively()
            }
        }

    /** Puts the original files of the game back and deletes the files the translation added. */
    suspend fun remove(titleId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!titleIdRegex.matches(titleId)) return@withContext false
            val backup = backupRoot(titleId)
            if (!File(backup, "manifest.json").isFile) return@withContext false
            val (replaced, added) = readManifest(backup)
            val gameDir = File(ux0(), "app/$titleId")
            for (relative in replaced) {
                val saved = ExtensionInstaller.inside(File(backup, "orig"), relative) ?: continue
                val target = ExtensionInstaller.inside(gameDir, relative) ?: continue
                if (saved.isFile) saved.copyTo(target, overwrite = true)
            }
            for (relative in added) {
                ExtensionInstaller.inside(gameDir, relative)?.delete()
            }
            backup.deleteRecursively()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Folders named like a title id (ABCD12345), searched anywhere in the archive; not searched inside one. */
    private fun findTitleFolders(root: File): List<File> {
        val found = ArrayList<File>()
        fun walk(dir: File) {
            for (child in dir.listFiles()?.sortedBy { it.name } ?: return) {
                if (!child.isDirectory) continue
                if (titleIdRegex.matches(child.name)) found.add(child) else walk(child)
            }
        }
        walk(root)
        return found
    }

    private fun readManifest(backup: File): Pair<MutableSet<String>, MutableSet<String>> {
        val replaced = linkedSetOf<String>()
        val added = linkedSetOf<String>()
        val file = File(backup, "manifest.json")
        if (file.isFile) {
            try {
                val json = JSONObject(file.readText(Charsets.UTF_8))
                json.optJSONArray("replaced")?.let { for (i in 0 until it.length()) replaced.add(it.getString(i)) }
                json.optJSONArray("added")?.let { for (i in 0 until it.length()) added.add(it.getString(i)) }
            } catch (_: Exception) {
            }
        }
        return replaced to added
    }

    private fun writeManifest(backup: File, replaced: Set<String>, added: Set<String>) {
        backup.mkdirs()
        val json = JSONObject()
            .put("replaced", JSONArray(replaced.toList()))
            .put("added", JSONArray(added.toList()))
        val tmp = File(backup, "manifest.json.tmp")
        tmp.writeText(json.toString(), Charsets.UTF_8)
        tmp.renameTo(File(backup, "manifest.json"))
    }
}
