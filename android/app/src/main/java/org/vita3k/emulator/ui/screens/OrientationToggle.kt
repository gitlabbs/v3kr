package org.vita3k.emulator.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.StayCurrentLandscape
import androidx.compose.material.icons.filled.StayCurrentPortrait
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private const val PREFS = "ui_orientation"

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Next to the logo: turns the app screen to auto-rotate, portrait or landscape (kept between starts). */
@Composable
fun OrientationToggle() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var mode by remember { mutableIntStateOf(prefs.getInt("mode", 2)) }
    fun apply(m: Int) {
        context.findActivity()?.requestedOrientation = when (m) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        // Re-dispatch window insets after rotation so no stale landscape bar padding stays.
        val act = context.findActivity()
        val decor = act?.window?.decorView
        if (decor != null) {
            for (d in longArrayOf(300, 800, 1500)) {
                decor.postDelayed({ androidx.core.view.ViewCompat.requestApplyInsets(decor) }, d)
            }
        }
    }
    LaunchedEffect(Unit) { apply(mode) }
    IconButton(onClick = {
        mode = (mode + 1) % 3
        prefs.edit().putInt("mode", mode).apply()
        apply(mode)
        android.widget.Toast.makeText(
            context,
            context.getString(
                when (mode) {
                    1 -> org.vita3k.emulator.R.string.orientation_portrait
                    2 -> org.vita3k.emulator.R.string.orientation_landscape
                    else -> org.vita3k.emulator.R.string.orientation_auto
                }
            ),
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }) {
        Icon(
            when (mode) {
                1 -> Icons.Default.StayCurrentPortrait
                2 -> Icons.Default.StayCurrentLandscape
                else -> Icons.Default.ScreenRotation
            },
            contentDescription = null
        )
    }
}
