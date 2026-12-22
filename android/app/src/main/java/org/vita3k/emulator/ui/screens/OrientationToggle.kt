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

private fun applyUiOrientation(act: Activity?, m: Int) {
    act?.requestedOrientation = when (m) {
        1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        2 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    // Re-dispatch window insets after rotation so no stale landscape bar padding stays.
    val decor = act?.window?.decorView
    if (decor != null) {
        for (d in longArrayOf(300, 800, 1500)) {
            decor.postDelayed({ androidx.core.view.ViewCompat.requestApplyInsets(decor) }, d)
        }
    }
}

/** portrait <-> landscape; used by the gamepad SELECT button (the on-screen button still has the auto mode). */
fun cycleUiOrientation(act: Activity) {
    val prefs = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    // from the gamepad: simply turn the screen the other way (portrait <-> landscape)
    val landscape = act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val mode = if (landscape) 1 else 2
    prefs.edit().putInt("mode", mode).apply()
    applyUiOrientation(act, mode)
    android.widget.Toast.makeText(
        act,
        act.getString(
            when (mode) {
                1 -> org.vita3k.emulator.R.string.orientation_portrait
                2 -> org.vita3k.emulator.R.string.orientation_landscape
                else -> org.vita3k.emulator.R.string.orientation_auto
            }
        ),
        android.widget.Toast.LENGTH_SHORT
    ).show()
}

/** Next to the logo: turns the app screen to auto-rotate, portrait or landscape (kept between starts). */
@Composable
fun OrientationToggle() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var mode by remember { mutableIntStateOf(prefs.getInt("mode", 0)) }
    androidx.compose.runtime.DisposableEffect(prefs) {
        val l = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, _ -> mode = p.getInt("mode", 0) }
        prefs.registerOnSharedPreferenceChangeListener(l)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }
    LaunchedEffect(Unit) { applyUiOrientation(context.findActivity(), mode) }
    IconButton(onClick = { context.findActivity()?.let { cycleUiOrientation(it) } }) {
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
