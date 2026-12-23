package org.vita3k.emulator.ui.live

import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import org.vita3k.emulator.NativeLib
import org.vita3k.emulator.R
import java.io.File

/** Pictures and recordings made by the emulator itself live here (ux0/data/vita3r/gallery). */
object GalleryStore {
    fun photosDir(): File = File(NativeLib.getCurrentEmulatorPath(), "ux0/data/vita3r/gallery/photos")
    fun videosDir(): File = File(NativeLib.getCurrentEmulatorPath(), "ux0/data/vita3r/gallery/videos")

    fun photos(): List<File> =
        (photosDir().listFiles { f -> f.isFile && f.extension.lowercase() in listOf("png", "jpg", "jpeg") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }

    fun videos(): List<File> =
        (videosDir().listFiles { f -> f.isFile && f.extension.lowercase() == "mp4" } ?: emptyArray())
            .sortedByDescending { it.lastModified() }
}

/**
 * "Save to the device": copies a picture or recording to Download/Vita3R/gallery/photo or .../video
 * (through MediaStore, so no storage permission is needed on Android 10+).
 */
fun saveToDevice(context: Context, file: File, video: Boolean): Boolean {
    val sub = if (video) "video" else "photo"
    val mime = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        else -> "video/mp4"
    }
    return runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Vita3R/gallery/$sub")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching false
            context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: return@runCatching false
            true
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Vita3R/gallery/$sub")
            dir.mkdirs()
            file.copyTo(File(dir, file.name), overwrite = true)
            true
        }
    }.getOrDefault(false)
}

private const val ZOOM_MIN = 50f
private const val ZOOM_MAX = 200f

@Composable
private fun VideoThumb(file: File, modifier: Modifier) {
    val bitmap by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val r = MediaMetadataRetriever()
                r.setDataSource(file.path)
                val frame = r.getFrameAtTime(0)
                r.release()
                frame
            }.getOrNull()
        }
    }
    val b = bitmap
    if (b != null) {
        Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    } else {
        Box(modifier = modifier.background(Color(0xFF222222)))
    }
}

@Composable
private fun VideoPlayer(file: File, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            VideoView(ctx).also { view ->
                val controller = MediaController(ctx)
                controller.setAnchorView(view)
                view.setMediaController(controller)
                view.setVideoPath(file.path)
                view.setOnPreparedListener { it.isLooping = false; view.start() }
            }
        },
        onRelease = { it.stopPlayback() }
    )
}

/** The built-in gallery: a grid of the pictures and recordings, a full-screen viewer with swiping, zoom 50-200 %, saving and deleting. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveGallery(theme: LiveTheme, startOnVideos: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    var videosTab by remember { mutableStateOf(startOnVideos) }
    var refresh by remember { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf<Int?>(null) }
    val photos = remember(refresh) { GalleryStore.photos() }
    val videos = remember(refresh) { GalleryStore.videos() }
    val items = if (videosTab) videos else photos

    BackHandler { if (viewing != null) viewing = null else onClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xEE000000))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { if (viewing != null) viewing = null else onClose() }) {
                Icon(Icons.Default.ArrowBack, contentDescription = null, tint = Color.White)
            }
            TextButton(onClick = { videosTab = false; viewing = null }) {
                Text(
                    stringResource(R.string.live_gallery_photos),
                    color = if (!videosTab) theme.accent else Color.White.copy(alpha = 0.7f)
                )
            }
            TextButton(onClick = { videosTab = true; viewing = null }) {
                Text(
                    stringResource(R.string.live_gallery_videos),
                    color = if (videosTab) theme.accent else Color.White.copy(alpha = 0.7f)
                )
            }
        }
        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.live_gallery_empty), color = Color.White.copy(alpha = 0.7f))
            }
        } else if (viewing == null) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(130.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(items.size) { index ->
                    val cell = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clickable { viewing = index }
                    if (videosTab) {
                        VideoThumb(items[index], cell)
                    } else {
                        AsyncImage(
                            model = items[index],
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = cell
                        )
                    }
                }
            }
        } else {
            val start = viewing!!.coerceIn(0, items.size - 1)
            val pager = rememberPagerState(initialPage = start, pageCount = { items.size })
            // 100 % by default, 50 % at least, 200 % at most; the same for pictures and recordings
            var zoom by remember { mutableFloatStateOf(100f) }
            var pan by remember { mutableStateOf(Offset.Zero) }
            androidx.compose.runtime.LaunchedEffect(pager.currentPage) { zoom = 100f; pan = Offset.Zero }
            val viewerScope = androidx.compose.runtime.rememberCoroutineScope()
            val viewerFocus = remember { androidx.compose.ui.focus.FocusRequester() }
            androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { viewerFocus.requestFocus() } }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .focusRequester(viewerFocus)
                    .onPreviewKeyEvent { e ->
                        // gamepad: left / right = the previous / next picture
                        if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) {
                            when (e.key) {
                                androidx.compose.ui.input.key.Key.DirectionLeft -> {
                                    viewerScope.launch { pager.animateScrollToPage((pager.currentPage - 1).coerceAtLeast(0)) }
                                    true
                                }
                                androidx.compose.ui.input.key.Key.DirectionRight -> {
                                    viewerScope.launch { pager.animateScrollToPage((pager.currentPage + 1).coerceAtMost(items.size - 1)) }
                                    true
                                }
                                else -> false
                            }
                        } else false
                    }
                    .focusable()
            ) {
                HorizontalPager(
                    state = pager,
                    userScrollEnabled = zoom <= 100f,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .onSizeChanged { size = it }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        if (event.changes.size >= 2) {
                                            zoom = (zoom * event.calculateZoom()).coerceIn(ZOOM_MIN, ZOOM_MAX)
                                            event.changes.forEach { it.consume() }
                                        } else if (zoom > 100f) {
                                            val d = event.changes.first().positionChange()
                                            val limX = size.width * (zoom / 100f - 1f) / 2f
                                            val limY = size.height * (zoom / 100f - 1f) / 2f
                                            pan = Offset(
                                                (pan.x + d.x).coerceIn(-limX, limX),
                                                (pan.y + d.y).coerceIn(-limY, limY)
                                            )
                                            event.changes.forEach { it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                            .graphicsLayer {
                                scaleX = zoom / 100f
                                scaleY = zoom / 100f
                                translationX = pan.x
                                translationY = pan.y
                            }
                    ) {
                        val file = items[page]
                        if (videosTab) {
                            VideoPlayer(file, Modifier.fillMaxSize())
                        } else {
                            AsyncImage(
                                model = file,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
                // the controls sit in a column at the left edge: the buttons at the bottom right belong to the home screen
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 8.dp, bottom = 120.dp)
                        .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(24.dp)),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    IconButton(onClick = { zoom = (zoom - 25f).coerceIn(ZOOM_MIN, ZOOM_MAX) }) {
                        Icon(Icons.Default.Remove, contentDescription = null, tint = Color.White)
                    }
                    TextButton(onClick = { zoom = 100f; pan = Offset.Zero }) {
                        Text("${zoom.toInt()}%", color = Color.White)
                    }
                    IconButton(onClick = { zoom = (zoom + 25f).coerceIn(ZOOM_MIN, ZOOM_MAX) }) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = Color.White)
                    }
                    IconButton(onClick = {
                        val file = items.getOrNull(pager.currentPage) ?: return@IconButton
                        val ok = saveToDevice(context, file, videosTab)
                        val sub = if (videosTab) "video" else "photo"
                        Toast.makeText(
                            context,
                            if (ok) context.getString(R.string.live_gallery_saved, sub)
                            else context.getString(R.string.live_gallery_save_failed),
                            Toast.LENGTH_LONG
                        ).show()
                    }) {
                        Icon(Icons.Default.SaveAlt, contentDescription = stringResource(R.string.live_gallery_save), tint = Color.White)
                    }
                    IconButton(onClick = {
                        items.getOrNull(pager.currentPage)?.delete()
                        refresh++
                        viewing = null
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.live_gallery_delete), tint = Color.White)
                    }
                }
            }
        }
    }
}
