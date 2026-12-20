package org.vita3k.emulator.ui.live

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import java.io.File

/** A theme picture filling the screen (cropped at the sides in portrait). */
@Composable
fun ThemePicture(file: File, modifier: Modifier = Modifier.fillMaxSize()) {
    AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}
