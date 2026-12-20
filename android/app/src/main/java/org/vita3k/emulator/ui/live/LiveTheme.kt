package org.vita3k.emulator.ui.live

import androidx.compose.ui.graphics.Color
import java.io.File

/**
 * Look of V3ReduxLive: the background and the colours of the home screen. [Default] is the built-in dusk
 * look; a Vita theme (theme.xml) fills the same fields.
 */
/** One home-screen page of a Vita theme: its own wallpaper and the colour of the bubble captions. */
data class LivePage(val image: File?, val fontColor: Color?, val thumb: File? = null)

data class LiveTheme(
    val id: String = "",
    /** Wallpapers per page (BackgroundParam list of theme.xml); page n uses pages[n % size]. */
    val pages: List<LivePage> = emptyList(),
    val name: String = "",
    /** Lock screen picture of the theme (StartScreenProperty). */
    val lockImage: File? = null,
    /** Background music of the theme (m_bgmFilePath, ATRAC9). */
    val bgm: File? = null,
    /** Optional page indicator picture. */
    val indicatorImage: File? = null,
    /** Notification panel colours of the lock screen. */
    val notifyBg: Color? = null,
    val notifyBorder: Color? = null,
    val notifyFont: Color? = null,
    /** Colour of the date and time on the lock screen (m_dateColor). */
    val dateColor: Color? = null,
    /** Wallpaper of the home screen; when null the gradient is drawn. */
    val backgroundImage: File? = null,
    val gradientTop: Color = Color(0xFF0B1030),
    val gradientBottom: Color = Color(0xFF2A1B4A),
    val textColor: Color = Color.White,
    val accent: Color = Color(0xFFF2B84B),
    /** Tint of the top information bar. */
    val barColor: Color = Color(0x66000000),
    /** System bubble pictures of the theme by file name without extension (Settings, Trophy, Browser ...). */
    val icons: Map<String, File> = emptyMap()
) {
    companion object {
        val Default = LiveTheme()
    }
}
