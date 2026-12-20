package org.vita3k.emulator.ui.live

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

/** The built-in gallery: a grid of the pictures, a full-screen viewer with swiping and deleting. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveGallery(theme: LiveTheme, startOnVideos: Boolean, onClose: () -> Unit) {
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
        } else if (viewing == null || videosTab) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(130.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(items.size) { index ->
                    AsyncImage(
                        model = items[index],
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clickable { if (!videosTab) viewing = index }
                    )
                }
            }
        } else {
            val start = viewing!!.coerceIn(0, items.size - 1)
            val pager = rememberPagerState(initialPage = start, pageCount = { items.size })
            Box(modifier = Modifier.fillMaxSize()) {
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
                    AsyncImage(
                        model = items[page],
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                IconButton(
                    onClick = {
                        items.getOrNull(pager.currentPage)?.delete()
                        refresh++
                        viewing = null
                    },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                ) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.live_gallery_delete), tint = Color.White)
                }
            }
        }
    }
}
