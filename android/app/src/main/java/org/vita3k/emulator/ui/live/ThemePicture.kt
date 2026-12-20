package org.vita3k.emulator.ui.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.io.File

/**
 * A wide Vita theme picture. In landscape it fills the screen; in portrait it is shown whole (not cut at the
 * sides) over a blurred copy of itself so that no bars appear.
 */
@Composable
fun ThemePicture(file: File, modifier: Modifier = Modifier.fillMaxSize()) {
    val cfg = LocalConfiguration.current
    if (cfg.screenHeightDp > cfg.screenWidthDp) {
        Box(modifier) {
            AsyncImage(
                model = file, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(24.dp)
            )
            AsyncImage(
                model = file, contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    } else {
        AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    }
}
