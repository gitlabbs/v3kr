package org.vita3k.emulator.ui.screens.emulation

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.vita3k.emulator.Emulator
import org.vita3k.emulator.capture.CleanRecorder
import org.vita3k.emulator.capture.RecorderState
import org.vita3k.emulator.capture.ScreenRecordService
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.R
import org.vita3k.emulator.ui.live.GalleryStore

/** Whether the photo / video buttons are drawn over the game (a setting; the SELECT / START holds work either way). */
object CaptureButtonsPref {
    private const val PREFS = "own_keyboard"
    private var loaded = false

    var visible by androidx.compose.runtime.mutableStateOf(true)
        private set

    fun ensure(context: android.content.Context) {
        if (loaded) return
        loaded = true
        visible = context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean("capture_buttons", true)
    }

    fun set(context: android.content.Context, value: Boolean) {
        ensure(context)
        visible = value
        context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("capture_buttons", value).apply()
    }
}

/** The two round buttons at the top of the game screen on both sides of the F button: photo and (later) video. */
object CaptureOverlayHost {
    @JvmStatic
    fun attach(composeView: ComposeView) {
        composeView.setContent { CaptureButtons() }
    }
}

@Composable
private fun CaptureButtons() {
    val context = LocalContext.current
    CaptureButtonsPref.ensure(context)
    if (!CaptureButtonsPref.visible) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .alpha(0.55f)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.6f))
                .clickable {
                    val folder = GalleryStore.photosDir().absolutePath
                    Thread {
                        val ok = runCatching { NativeLib.takeScreenshot(folder) }.getOrDefault(false)
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            Toast.makeText(
                                context,
                                context.getString(if (ok) R.string.live_shot_saved else R.string.live_shot_failed),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }.start()
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        // room for the F button of the touch switch between the photo and the video button
        Spacer(Modifier.width(140.dp))
        RecordButton()
    }
}

@Composable
private fun RecordButton() {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val recording = RecorderState.recording
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(recording) {
        while (recording) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    Box {
        Box(
            modifier = Modifier
                .size(44.dp)
                .alpha(if (recording) 0.9f else 0.55f)
                .clip(CircleShape)
                .background(if (recording) Color(0xCCC62828) else Color.Black.copy(alpha = 0.6f))
                .clickable {
                    // one mode only: clean (game + sound)
                    if (recording) {
                        if (RecorderState.clean) CleanRecorder.stop() else ScreenRecordService.stop(context)
                    } else {
                        CleanRecorder.start { file ->
                            Handler(Looper.getMainLooper()).post {
                                Toast.makeText(
                                    context,
                                    context.getString(if (file != null) R.string.live_rec_saved else R.string.live_rec_failed),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (recording) {
                val seconds = ((now - RecorderState.startedAtMs) / 1000).coerceAtLeast(0)
                Text("%d:%02d".format(seconds / 60, seconds % 60), color = Color.White, fontSize = 11.sp)
            } else {
                Icon(Icons.Default.Videocam, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
            }
        }
    }
}
