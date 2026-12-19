package org.vita3k.emulator.ui.live

import androidx.compose.ui.graphics.Color
import java.io.File

/**
 * Look of V3ReduxLive: the background and the colours of the home screen. [Default] is the built-in dusk
 * look; a Vita theme (theme.xml) fills the same fields.
 */
data class LiveTheme(
    val id: String = "",
    val name: String = "",
    /** Lock screen picture of the theme (StartScreenProperty). */
    val lockImage: File? = null,
    /** Wallpaper of the home screen; when null the gradient is drawn. */
    val backgroundImage: File? = null,
    val gradientTop: Color = Color(0xFF0B1030),
    val gradientBottom: Color = Color(0xFF2A1B4A),
    val textColor: Color = Color.White,
    val accent: Color = Color(0xFFF2B84B),
    /** Tint of the top information bar. */
    val barColor: Color = Color(0x66000000)
) {
    companion object {
        val Default = LiveTheme()
    }
}
