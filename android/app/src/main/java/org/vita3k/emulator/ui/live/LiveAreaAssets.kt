package org.vita3k.emulator.ui.live

import org.vita3k.emulator.data.AppInfo
import java.io.File

/**
 * Pictures of the LiveArea of an installed game, read from `sce_sys/livearea/contents`.
 * The `template.xml` of the game names the files; when it is missing or odd the plain pictures of the game
 * (`pic0.png`, `icon0.png`) are used.
 */
data class LiveAreaAssets(
    val background: File?,
    val gate: File?,
    val startup: File?
) {
    companion object {
        private val IMAGE_REGEX = Regex("""([\w\-./]+\.(?:png|jpg|jpeg))""", RegexOption.IGNORE_CASE)

        /** The folder of the game, derived from the icon path (`<app>/sce_sys/icon0.png`). */
        private fun appDir(app: AppInfo): File? = app.iconFile?.parentFile?.parentFile

        fun load(app: AppInfo): LiveAreaAssets {
            val dir = appDir(app) ?: return LiveAreaAssets(null, null, null)
            val sceSys = File(dir, "sce_sys")
            val contents = File(sceSys, "livearea/contents")
            var background: File? = null
            var gate: File? = null
            var startup: File? = null
            try {
                val template = File(contents, "template.xml")
                if (template.isFile && template.length() < 512 * 1024) {
                    val xml = template.readText(Charsets.UTF_8)
                    background = firstImage(xml, "livearea-background", null, contents)
                    gate = firstImage(xml, "gate", "image", contents)
                    startup = firstImage(xml, "gate", "startup-image", contents)
                }
            } catch (_: Exception) {
            }
            if (background == null) background = File(sceSys, "pic0.png").takeIf { it.isFile }
            return LiveAreaAssets(background, gate, startup)
        }

        /** First picture file inside `<block>` (inside `<tag>` when given) that exists in [contents]. */
        private fun firstImage(xml: String, block: String, tag: String?, contents: File): File? {
            val blockMatch = Regex("<$block\\b.*?</$block>", RegexOption.DOT_MATCHES_ALL).find(xml) ?: return null
            var text = blockMatch.value
            if (tag != null) {
                text = Regex("<$tag\\b.*?</$tag>", RegexOption.DOT_MATCHES_ALL).find(text)?.value ?: return null
            }
            for (match in IMAGE_REGEX.findAll(text)) {
                val name = match.groupValues[1]
                if (name.contains("..")) continue
                val file = File(contents, name)
                if (file.isFile) return file
            }
            return null
        }
    }
}
