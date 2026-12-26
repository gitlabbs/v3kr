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
        data class Success(
            val titles: List<String>,
            val files: Int,
            val replacedNow: List<String>,
            val addedNow: List<String>,
            /** taiHEN plugins copied to ux0/tai (their lines are added to ux0/tai/config.txt) */
            val plugins: List<String> = emptyList(),
            val configTitles: List<String> = emptyList()
        ) : Result()
        data class Failure(val reason: Reason, val detail: String = "") : Result()
    }

    enum class Reason { NO_TRANSLATION_FOUND, GAME_NOT_INSTALLED, UNSAFE_PATH, TOO_LARGE, IO_ERROR }

    private val titleIdRegex = Regex("^[A-Z]{4}[0-9]{5}$")

    private fun ux0(): File = File(NativeLib.getCurrentEmulatorPath().trimEnd('/'), "ux0")

    private fun backupRoot(titleId: String) = File(ux0(), "data/vita3r/translations/$titleId")

    fun hasTranslation(titleId: String): Boolean =
        titleIdRegex.matches(titleId) && File(backupRoot(titleId), "manifest.json").isFile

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
                unpackArchive(File(zipPath), work)?.let {
                    return@withContext Result.Failure(
                        when (it) {
                            ExtensionInstaller.Reason.TOO_LARGE -> Reason.TOO_LARGE
                            ExtensionInstaller.Reason.UNSAFE_PATH -> Reason.UNSAFE_PATH
                            else -> Reason.IO_ERROR
                        }
                    )
                }

                val sources = findTitleFolders(work)
                val pluginFiles = work.walkTopDown()
                    .filter { it.isFile && (it.extension.equals("suprx", true) || it.extension.equals("skprx", true)) }
                    .toList()
                if (sources.isEmpty() && pluginFiles.isEmpty()) return@withContext Result.Failure(Reason.NO_TRANSLATION_FOUND)
                val appRoot = File(ux0(), "app")
                sources.firstOrNull { !File(appRoot, it.name).isDirectory }?.let {
                    return@withContext Result.Failure(Reason.GAME_NOT_INSTALLED, it.name)
                }

                onProgress(20, context.getString(R.string.translation_status_copying))
                var copied = 0
                val replacedNow = ArrayList<String>()
                val addedNow = ArrayList<String>()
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
                        if (target.exists()) replacedNow.add(relative) else addedNow.add(relative)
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
                val plugin = if (pluginFiles.isNotEmpty()) installPlugins(work, pluginFiles) else null
                onProgress(100, "")
                Result.Success(
                    sources.map { it.name }, copied, replacedNow, addedNow,
                    plugin?.first ?: emptyList(), plugin?.second ?: emptyList()
                )
            } catch (e: Exception) {
                Result.Failure(Reason.IO_ERROR)
            } finally {
                work.deleteRecursively()
            }
        }

    /**
     * taiHEN plugins of a translation (a `.suprx` and, usually, `config_example.txt`): the plugin files go to
     * `ux0/tai/` and the config lines (`*TITLE_ID` then the plugin path) are merged into `ux0/tai/config.txt`,
     * with the plugin paths rewritten to `ux0:tai/<file>`. The emulator reads `ux0/tai/config.txt` first, so an
     * existing `ur0/tai/config.txt` is copied there before the first change.
     * @return the plugin file names and the sections that got lines
     */
    private fun installPlugins(work: File, pluginFiles: List<File>): Pair<List<String>, List<String>> {
        val tai = File(ux0(), "tai")
        tai.mkdirs()
        val names = ArrayList<String>()
        for (plugin in pluginFiles) {
            plugin.copyTo(File(tai, plugin.name), overwrite = true)
            names.add(plugin.name)
        }
        // lines of the config example(s) shipped with the plugin: section -> plugin paths of OUR plugins
        val wanted = LinkedHashMap<String, MutableList<String>>()
        val examples = work.walkTopDown()
            .filter { it.isFile && it.extension.equals("txt", true) && it.name.lowercase().contains("config") }
        for (example in examples) {
            var section: String? = null
            for (raw in example.readLines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (line.startsWith("*")) {
                    section = line
                    continue
                }
                val file = line.substringAfterLast('/').substringAfterLast(':')
                if (section != null && names.any { it.equals(file, ignoreCase = true) }) {
                    wanted.getOrPut(section) { ArrayList() }.add("ux0:tai/$file")
                }
            }
        }
        if (wanted.isEmpty()) return names to emptyList()

        val config = File(tai, "config.txt")
        if (!config.isFile) {
            val ur0 = File(ux0().parentFile, "ur0/tai/config.txt")
            if (ur0.isFile) ur0.copyTo(config, overwrite = true)
        }
        val lines = if (config.isFile) config.readLines().toMutableList() else ArrayList()
        // only the lines this call really adds are recorded: lines the person wrote by hand stay when it is removed
        val inserted = LinkedHashMap<String, MutableList<String>>()
        for ((section, paths) in wanted) {
            var start = lines.indexOfFirst { it.trim() == section }
            if (start < 0) {
                if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
                lines.add(section)
                start = lines.size - 1
            }
            var end = start + 1
            while (end < lines.size && !lines[end].trim().startsWith("*")) end++
            // insert before trailing blank lines of the section
            var insertAt = end
            while (insertAt - 1 > start && lines[insertAt - 1].isBlank()) insertAt--
            for (path in paths) {
                val present = (start + 1 until end).any { lines[it].trim().equals(path, ignoreCase = true) }
                if (!present) {
                    lines.add(insertAt, path)
                    inserted.getOrPut(section) { ArrayList() }.add(path)
                    insertAt++
                    end++
                }
            }
        }
        config.writeText(lines.joinToString("\n") + "\n")
        // remember our config lines per title, so that [remove] takes the plugin out again
        for ((section, paths) in inserted) {
            val titleId = section.removePrefix("*")
            if (!titleIdRegex.matches(titleId)) continue
            try {
                val dir = backupRoot(titleId)
                dir.mkdirs()
                val all = linkedSetOf<String>()
                File(dir, "plugins.json").takeIf { it.isFile }?.let {
                    val old = JSONArray(it.readText(Charsets.UTF_8))
                    for (i in 0 until old.length()) all.add(old.getString(i))
                }
                all.addAll(paths)
                File(dir, "plugins.json").writeText(JSONArray(all.toList()).toString(), Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }
        return names to wanted.keys.map { it.removePrefix("*") }
    }

    /** Takes the plugin lines this app added for [titleId] out of ux0/tai/config.txt and deletes unused plugin files. */
    private fun removePlugins(titleId: String, backup: File) {
        val record = File(backup, "plugins.json")
        if (!record.isFile) return
        try {
            val recorded = JSONArray(record.readText(Charsets.UTF_8))
            val paths = (0 until recorded.length()).map { recorded.getString(it) }
            val tai = File(ux0(), "tai")
            val config = File(tai, "config.txt")
            if (!config.isFile) return
            val lines = config.readLines().toMutableList()
            val section = lines.indexOfFirst { it.trim() == "*$titleId" }
            if (section >= 0) {
                var end = section + 1
                while (end < lines.size && !lines[end].trim().startsWith("*")) end++
                for (i in end - 1 downTo section + 1) {
                    if (paths.any { it.equals(lines[i].trim(), ignoreCase = true) }) lines.removeAt(i)
                }
            }
            config.writeText(lines.joinToString("\n") + "\n")
            // a plugin file stays when another line of the config still uses it
            for (path in paths) {
                val name = path.substringAfterLast('/')
                val used = lines.any { it.trim().substringAfterLast('/').equals(name, ignoreCase = true) }
                if (!used) ExtensionInstaller.inside(tai, name)?.delete()
            }
        } catch (_: Exception) {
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
            removePlugins(titleId, backup)
            backup.deleteRecursively()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Unpacks a .zip, .rar or .7z (told by the first bytes, not the name); null on success. */
    private fun unpackArchive(archive: File, into: File): ExtensionInstaller.Reason? {
        val magic = ByteArray(6)
        val read = archive.inputStream().use { it.read(magic) }
        val isRar = read >= 4 && magic[0] == 'R'.code.toByte() && magic[1] == 'a'.code.toByte() &&
            magic[2] == 'r'.code.toByte() && magic[3] == '!'.code.toByte()
        val isSevenZ = read >= 6 && magic[0] == '7'.code.toByte() && magic[1] == 'z'.code.toByte() &&
            magic[2] == 0xBC.toByte() && magic[3] == 0xAF.toByte() && magic[4] == 0x27.toByte() && magic[5] == 0x1C.toByte()
        return when {
            isRar -> unpackRar(archive, into)
            isSevenZ -> unpackSevenZ(archive, into)
            else -> ExtensionInstaller.unpack(archive, into)
        }
    }

    private fun copyLimited(input: java.io.InputStream, target: File, total: LongArray): Boolean {
        target.parentFile?.mkdirs()
        target.outputStream().buffered().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total[0] += n
                if (total[0] > ExtensionInstaller.MAX_UNPACKED_BYTES) return false
                out.write(buffer, 0, n)
            }
        }
        return true
    }

    private fun unpackRar(archive: File, into: File): ExtensionInstaller.Reason? {
        val total = LongArray(1)
        com.github.junrar.Archive(archive).use { rar ->
            if (rar.isEncrypted) return ExtensionInstaller.Reason.IO_ERROR
            for (header in rar.fileHeaders) {
                val name = header.fileName.replace('\\', '/')
                val target = ExtensionInstaller.inside(into, name) ?: return ExtensionInstaller.Reason.UNSAFE_PATH
                if (header.isDirectory) {
                    target.mkdirs()
                    continue
                }
                target.parentFile?.mkdirs()
                // junrar writes to a stream; the size is counted on the way
                var tooLarge = false
                target.outputStream().buffered().use { out ->
                    rar.extractFile(header, object : java.io.OutputStream() {
                        override fun write(b: Int) {
                            total[0]++
                            if (total[0] > ExtensionInstaller.MAX_UNPACKED_BYTES) { tooLarge = true; throw java.io.IOException("too large") }
                            out.write(b)
                        }
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            total[0] += len
                            if (total[0] > ExtensionInstaller.MAX_UNPACKED_BYTES) { tooLarge = true; throw java.io.IOException("too large") }
                            out.write(b, off, len)
                        }
                    })
                }
                if (tooLarge) return ExtensionInstaller.Reason.TOO_LARGE
            }
        }
        return null
    }

    private fun unpackSevenZ(archive: File, into: File): ExtensionInstaller.Reason? {
        val total = LongArray(1)
        org.apache.commons.compress.archivers.sevenz.SevenZFile(archive).use { sevenZ ->
            while (true) {
                val entry = sevenZ.nextEntry ?: break
                val target = ExtensionInstaller.inside(into, entry.name) ?: return ExtensionInstaller.Reason.UNSAFE_PATH
                if (entry.isDirectory) {
                    target.mkdirs()
                    continue
                }
                val stream = object : java.io.InputStream() {
                    override fun read(): Int = sevenZ.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int = sevenZ.read(b, off, len)
                }
                if (!copyLimited(stream, target, total)) return ExtensionInstaller.Reason.TOO_LARGE
            }
        }
        return null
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
