package org.vita3k.emulator.ui.screens.emulation

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
        // room for the F button of the touch switch and the video button that follows
        Spacer(Modifier.width(140.dp))
    }
}
