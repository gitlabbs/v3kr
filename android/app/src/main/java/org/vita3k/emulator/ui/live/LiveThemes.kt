package org.vita3k.emulator.ui.live

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.vita3k.emulator.NativeLib
import java.io.File

/**
 * Installed PS Vita themes (`ux0/theme/<content_id>/theme.xml`) turned into [LiveTheme]s. The chosen theme is
 * remembered and mirrored to `ux0/data/vita3r/theme/current.txt` so that the PKGj store can follow it.
 */
object LiveThemes {
    private const val PREFS = "live_theme"
    private const val KEY = "selected"

    private fun themeRoot() = File(NativeLib.getCurrentEmulatorPath(), "ux0/theme")

    fun autoLock(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("auto_lock", true)

    fun setAutoLock(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("auto_lock", on).apply()
    }

    /** "Change the theme every time the app is left" (offered when more than two themes are installed). */
    fun rotate(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("rotate", false)

    fun setRotate(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("rotate", on).apply()
    }

    /** Another installed theme (never the built-in default, never the current one), or null. */
    fun nextRandom(current: LiveTheme): LiveTheme? =
        installed().filter { it.id != current.id }.randomOrNull()

    private var rotatedThisProcess = false

    /** True once per process: a fresh start of the app counts as having left it before. */
    fun consumeStartRotation(): Boolean {
        if (rotatedThisProcess) return false
        rotatedThisProcess = true
        return true
    }

    fun installed(): List<LiveTheme> {
        val dirs = themeRoot().listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.sortedBy { it.name }.mapNotNull { runCatching { load(it) }.getOrNull() }
    }

    /** a theme was chosen before (it may still be loading while the storage starts) */
    fun hasSelection(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) != null

    fun selected(context: Context): LiveTheme {
        val id = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return LiveTheme.Default
        // the storage may not be ready yet right after a start: keep the choice and do not touch the shared file
        if (!NativeLib.isInitialized()) return LiveTheme.Default
        val dir = File(themeRoot(), id)
        val theme = if (dir.isDirectory) runCatching { load(dir) }.getOrNull() ?: LiveTheme.Default else LiveTheme.Default
        if (theme.id.isEmpty()) return theme
        refreshShared(theme)
        return shuffled(theme)
    }

    /** Same theme with the home pages in another order and a random lock picture: the emulator looks alive. */
    fun shuffled(theme: LiveTheme): LiveTheme {
        if (theme.id.isEmpty()) return theme
        val lock = (theme.pages.mapNotNull { it.image } + listOfNotNull(theme.lockImage)).randomOrNull()
        return theme.copy(pages = theme.pages.shuffled(), lockImage = lock ?: theme.lockImage)
    }

    /** A new picture for the store (called when the app is entered, left or a game/PKGj is started). */
    fun refreshShared(theme: LiveTheme) {
        if (theme.id.isEmpty()) return
        // decoding and re-encoding the picture is too heavy for the UI thread
        Thread { runCatching { writeShared(theme) } }.start()
    }

    /**
     * A theme that appeared since the last call (e.g. just installed from the store), or null. The first call only
     * remembers what is installed. A theme is taken once its folder has been quiet for a couple of seconds so that
     * a half-copied one is not applied.
     */
    fun detectNew(context: Context): LiveTheme? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val known = prefs.getStringSet("known", null)
        val dirs = (themeRoot().listFiles { f -> f.isDirectory && File(f, "theme.xml").isFile } ?: emptyArray())
        val now = System.currentTimeMillis()
        val settled = dirs.filter { now - it.lastModified() > 2500 }
        if (known == null) {
            prefs.edit().putStringSet("known", settled.map { it.name }.toSet()).apply()
            return null
        }
        val fresh = settled.filter { it.name !in known }.maxByOrNull { it.lastModified() } ?: return null
        prefs.edit().putStringSet("known", known + settled.map { it.name }).apply()
        return runCatching { load(fresh) }.getOrNull()
    }

    fun select(context: Context, theme: LiveTheme) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (theme.id.isEmpty()) remove(KEY) else putString(KEY, theme.id)
        }.apply()
        writeShared(theme)
    }

    /**
     * The picture PKGj shows. A theme with a single picture gives it to both the app and the store; with several
     * distinct pictures (home pages and lock screen) the store gets another one than the first home page.
     */
    fun pkgjImage(theme: LiveTheme): File? {
        // the store gets one of the theme's full-size pictures, a different one each time (thumbnails as a fallback)
        theme.pages.mapNotNull { it.image }.randomOrNull()?.let { return it }
        theme.pages.mapNotNull { it.thumb }.randomOrNull()?.let { return it }
        val all = (theme.pages.mapNotNull { it.image } + listOfNotNull(theme.lockImage)).distinct()
        return all.getOrNull(1) ?: all.firstOrNull() ?: theme.backgroundImage
    }

    private fun convertForPkgj(src: File, out: File): String? = runCatching {
        val bmp = android.graphics.BitmapFactory.decodeFile(src.path) ?: return@runCatching null
        val w = 960
        val h = 544
        val scale = maxOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        val sw = (bmp.width * scale).toInt().coerceAtLeast(w)
        val sh = (bmp.height * scale).toInt().coerceAtLeast(h)
        val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val cropped = android.graphics.Bitmap.createBitmap(scaled, (sw - w) / 2, (sh - h) / 2, w, h)
        // opaque => the encoder writes a plain RGB PNG, the same kind as PKGj's built-in background
        cropped.setHasAlpha(false)
        val tmp = File(out.parentFile, "background.png.tmp")
        tmp.outputStream().use { cropped.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(out)) return@runCatching null
        "ux0:data/vita3r/theme/background.png"
    }.getOrNull()

    /** Small key=value file for PKGj: wallpaper path (Vita style) and colours as 0xAARRGGBB. */
    private val sharedLock = Any()

    private fun writeShared(theme: LiveTheme) {
        synchronized(sharedLock) { writeSharedImpl(theme) }
    }

    private fun writeSharedImpl(theme: LiveTheme) {
        runCatching {
            val dir = File(NativeLib.getCurrentEmulatorPath(), "ux0/data/vita3r/theme")
            dir.mkdirs()
            val file = File(dir, "current.txt")
            if (theme.id.isEmpty()) {
                file.delete()
                return
            }
            fun hex(c: Color) = "0x%08X".format(c.toArgb())
            // resolve() returns canonical files (storage symlinks resolved), so compare against the canonical folder
            val root = File(themeRoot(), theme.id).canonicalPath
            val picture = pkgjImage(theme)
            // PKGj only reads plain RGBA pictures reliably (Vita themes use palette PNGs of odd sizes), so hand it a
            // converted 960x544 copy; fall back to the original path if the conversion fails
            val bg = picture?.let { convertForPkgj(it, File(dir, "background.png")) }
                ?: picture?.canonicalPath?.takeIf { it.startsWith("$root/") }
                    ?.let { "ux0:theme/${theme.id}/${it.removePrefix("$root/")}" }.orEmpty()
            val tmp = File(dir, "current.txt.tmp")
            tmp.writeText(
                "id=${theme.id}\nbackground=$bg\nbar=${hex(theme.barColor)}\n" +
                    "accent=${hex(theme.accent)}\ntext=${hex(theme.textColor)}\n"
            )
            tmp.renameTo(file)
        }
    }

    private fun tag(xml: String, name: String): String? =
        Regex("<$name>\\s*([^<]*?)\\s*</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)
            ?.takeIf { it.isNotEmpty() }

    private fun color(raw: String?): Color? {
        var v = raw?.trim() ?: return null
        if (v.isEmpty()) return null
        v = v.removePrefix("#").removePrefix("0x").removePrefix("0X")
        val n = v.toLongOrNull(16) ?: v.toLongOrNull() ?: return null
        val argb = if (v.length <= 6 && n <= 0xFFFFFF) 0xFF000000L or n else n
        return Color(argb.toInt())
    }

    private fun resolve(dir: File, rel: String?): File? {
        if (rel.isNullOrBlank()) return null
        val f = File(dir, rel.trim().replace('\\', '/').trimStart('/')).canonicalFile
        return if (f.path.startsWith(dir.canonicalPath) && f.isFile) f else null
    }

    private fun load(dir: File): LiveTheme? {
        val xmlFile = File(dir, "theme.xml")
        if (!xmlFile.isFile) return null
        val xml = xmlFile.readText()
        val name = Regex("<m_title>(.*?)</m_title>", RegexOption.DOT_MATCHES_ALL).find(xml)?.let { m ->
            tag(m.groupValues[1], "m_default") ?: tag(m.groupValues[1], "m_en") ?: m.groupValues[1].trim()
        }?.takeIf { it.isNotBlank() && !it.startsWith("<") } ?: dir.name
        val blocks = Regex("<BackgroundParam>(.*?)</BackgroundParam>", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).map { it.groupValues[1] }.toList()
        val pages = blocks.map { b -> LivePage(resolve(dir, tag(b, "m_imageFilePath")), color(tag(b, "m_fontColor")), resolve(dir, tag(b, "m_thumbnailFilePath"))) }
        val bgBlock = blocks.firstOrNull() ?: ""
        val bg = pages.firstNotNullOfOrNull { it.image }
        val lock = resolve(dir, tag(xml, "m_filePath"))
        val bar = color(tag(xml, "m_barColor"))
        val indicator = color(tag(xml, "m_indicatorColor"))
        val font = color(tag(bgBlock, "m_fontColor"))
        val d = LiveTheme.Default
        val icons = listOf("Settings", "Trophy", "ContentsManager", "Power", "Music", "Calendar", "Browser", "Photo", "Video", "yellow", "noinfo")
            .mapNotNull { n -> resolve(dir, "$n.png")?.let { n to it } }.toMap()
        return d.copy(
            icons = icons,
            id = dir.name,
            pages = pages,
            name = name,
            backgroundImage = bg ?: resolve(dir, tag(xml, "m_previewFilePath")),
            lockImage = lock ?: bg,
            dateColor = color(tag(xml, "m_dateColor")),
            bgm = resolve(dir, tag(xml, "m_bgmFilePath")),
            indicatorImage = Regex("<(m_\\w*[Ii]ndicator\\w*(?:File)?Path)>\\s*([^<]+?)\\s*</\\1>").findAll(xml)
                .firstNotNullOfOrNull { resolve(dir, it.groupValues[2]) },
            notifyBg = color(tag(xml, "m_notifyBgColor")),
            notifyBorder = color(tag(xml, "m_notifyBorderColor")),
            notifyFont = color(tag(xml, "m_notifyFontColor")),
            textColor = font ?: d.textColor,
            accent = indicator ?: d.accent,
            barColor = bar?.copy(alpha = 0.55f) ?: d.barColor
        )
    }
}
