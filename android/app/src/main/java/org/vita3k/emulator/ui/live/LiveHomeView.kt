package org.vita3k.emulator.ui.live

import org.vita3k.emulator.ui.consoleLongPress
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import org.vita3k.emulator.R
import org.vita3k.emulator.data.AppInfo
import java.text.DateFormat
import java.util.Date

/**
 * V3ReduxLive: the home screen in the manner of the PS Vita LiveArea. Pages of round "bubbles" over the
 * wallpaper of the theme, an information bar on top; a tap opens the screen of the game, a long press the
 * usual menu of the game.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveHomeView(
    apps: List<AppInfo>,
    theme: LiveTheme,
    onLaunch: (AppInfo) -> Unit,
    onMenu: (AppInfo) -> Unit,
    onThemeSelected: (LiveTheme) -> Unit = {},
    onSettings: () -> Unit = {},
    onTrophies: () -> Unit = {},
    onInstall: () -> Unit = {},
    themesRequest: Int = 0,
    lockBlocked: Boolean = false,
    modifier: Modifier = Modifier
) {
    var showThemes by remember { mutableStateOf(false) }
    // the palette button lives next to the "+" button of the screen; it asks for the theme dialog here
    androidx.compose.runtime.LaunchedEffect(themesRequest) { if (themesRequest > 0) showThemes = true }
    var showRecent by remember { mutableStateOf(false) }
    var showExit by remember { mutableStateOf(false) }
    var galleryVideos by remember { mutableStateOf<Boolean?>(null) }
    // number of game updates the store (PKGj) has for the installed games
    var storeUpdates by remember { mutableStateOf<Int?>(null) }
    androidx.compose.runtime.LaunchedEffect(apps) {
        storeUpdates = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { StoreUpdates.count(apps) }
    }
    var locked by remember { mutableStateOf(false) }
    val homeContext = LocalContext.current
    var musicOn by remember { mutableStateOf(LiveMusic.enabled(homeContext)) }
    LiveMusicEffect(theme.bgm, musicOn)
    var rotate by remember { mutableStateOf(LiveThemes.rotate(homeContext)) }
    val themeNow by androidx.compose.runtime.rememberUpdatedState(theme)
    val rotateNow by androidx.compose.runtime.rememberUpdatedState(rotate)
    val onThemeNow by androidx.compose.runtime.rememberUpdatedState(onThemeSelected)
    // a new theme after the app was left (and after a fresh start) when the option is on
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (LiveThemes.consumeStartRotation() && rotateNow) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { LiveThemes.nextRandom(themeNow) }
                ?.let { onThemeNow(it) }
        }
    }
    androidx.compose.runtime.DisposableEffect(homeContext) {
        val owner = homeContext as? androidx.lifecycle.LifecycleOwner
        var left = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) left = true
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START && left) {
                left = false
                if (rotateNow) LiveThemes.nextRandom(themeNow)?.let { onThemeNow(it) }
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    var autoLock by remember { mutableStateOf(LiveThemes.autoLock(homeContext)) }
    val blockedNow by androidx.compose.runtime.rememberUpdatedState(lockBlocked)
    val autoLockNow by androidx.compose.runtime.rememberUpdatedState(autoLock)
    // like the Vita: the lock screen comes back by itself after the phone screen was turned off
    androidx.compose.runtime.DisposableEffect(homeContext) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: android.content.Intent?) {
                if (autoLockNow && !blockedNow) locked = true
            }
        }
        homeContext.registerReceiver(receiver, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF))
        onDispose { runCatching { homeContext.unregisterReceiver(receiver) } }
    }
    var openedId by remember { mutableStateOf<String?>(null) }
    // the system bubbles of the home screen come first, the games follow (useless Vita ones are left out)
    val systemEntries = listOf(
        LiveSystem.SETTINGS, LiveSystem.TROPHIES, LiveSystem.CONTENT, LiveSystem.BROWSER,
        LiveSystem.PHOTO, LiveSystem.VIDEO, LiveSystem.RECENT, LiveSystem.MUSIC, LiveSystem.POWER
    )
    val entryCount = systemEntries.size + apps.size
    val runSystem: (LiveSystem) -> Unit = { sys ->
        when (sys) {
            LiveSystem.SETTINGS -> onSettings()
            LiveSystem.TROPHIES -> onTrophies()
            LiveSystem.CONTENT -> onInstall()
            LiveSystem.BROWSER -> openUrl(homeContext, "https://4pda.to/forum/index.php?showtopic=1130087")
            LiveSystem.PHOTO -> galleryVideos = false
            LiveSystem.VIDEO -> galleryVideos = true
            LiveSystem.RECENT -> showRecent = true
            LiveSystem.MUSIC -> { musicOn = !musicOn; LiveMusic.setEnabled(homeContext, musicOn) }
            LiveSystem.POWER -> showExit = true
        }
    }
    val opened = apps.firstOrNull { it.titleId == openedId }
    BackHandler(enabled = opened != null && !locked) { openedId = null }

    Box(modifier = modifier.fillMaxSize()) {
        LiveBackground(theme)
        Column(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val landscape = maxWidth > maxHeight
                val columns = if (landscape) 6 else 3
                val rows = if (landscape) 2 else 4
                val perPage = columns * rows
                val pages = ((entryCount + perPage - 1) / perPage).coerceAtLeast(1)
                val pagerState = rememberPagerState(pageCount = { pages })
                val pagerScope = rememberCoroutineScope()
                val consoleContext = androidx.compose.ui.platform.LocalContext.current
                Box(modifier = Modifier.fillMaxSize().onPreviewKeyEvent { e ->
                    // gamepad L1 / R1 turn the pages
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.PageDown || e.key == Key.PageUp)) {
                        val target = pagerState.currentPage + if (e.key == Key.PageDown) 1 else -1
                        if (target in 0 until pages) pagerScope.launch { pagerState.animateScrollToPage(target) }
                        true
                    } else false
                }) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize()
                    ) { page ->
                        val firstIndex = page * perPage
                        val look = theme.pages.takeIf { it.isNotEmpty() }?.get(page % theme.pages.size)
                        val pageTheme = if (look == null) theme else theme.copy(
                            textColor = look.fontColor ?: theme.textColor
                        )
                        Box(modifier = Modifier.fillMaxSize()) {
                            // every page brings its own wallpaper that swipes with it, as on the Vita
                            if (look?.image != null && look.image.isFile) {
                                // a page picture with transparent parts must not let the plain default colour show
                                val base = theme.backgroundImage ?: theme.lockImage
                                if (base != null && base.isFile && base != look.image) ThemePicture(base)
                                ThemePicture(look.image)
                            }
                        val pageFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                        if (page == pagerState.settledPage && openedId == null && !locked) {
                            LaunchedEffect(page, pagerState.settledPage, openedId) {
                                delay(200)
                                if (org.vita3k.emulator.ui.ConsoleMode.active(consoleContext))
                                    runCatching { pageFocus.requestFocus() }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .focusRequester(pageFocus)
                                .focusGroup()
                                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 34.dp),
                            verticalArrangement = Arrangement.SpaceEvenly
                        ) {
                            for (r in 0 until rows) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    for (c in 0 until columns) {
                                        val index = firstIndex + r * columns + c
                                        val sys = systemEntries.getOrNull(index)
                                        val app = if (sys == null) apps.getOrNull(index - systemEntries.size) else null
                                        Box(
                                            modifier = Modifier.weight(1f),
                                            contentAlignment = Alignment.TopCenter
                                        ) {
                                            if (sys != null) {
                                                LiveSystemBubble(
                                                    sys = sys,
                                                    theme = pageTheme,
                                                    active = sys != LiveSystem.MUSIC || musicOn,
                                                    onClick = { runSystem(sys) }
                                                )
                                            } else if (app != null) {
                                                LiveBubble(
                                                    app = app,
                                                    badge = if (app.titleId == "PKGJ00000") storeUpdates else null,
                                                    theme = pageTheme,
                                                    onClick = { openedId = app.titleId },
                                                    onLongClick = { onMenu(app) }
                                                )
                                            } else {
                                                Spacer(Modifier.height(1.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        }
                    }
                    if (pages > 1) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            repeat(pages) { index ->
                                val active = index == pagerState.currentPage
                                val indicator = theme.indicatorImage
                                if (indicator != null) {
                                    AsyncImage(
                                        model = indicator,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .padding(horizontal = 3.dp)
                                            .size(if (active) 16.dp else 12.dp)
                                            .alpha(if (active) 1f else 0.45f)
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 4.dp)
                                            .size(if (active) 10.dp else 8.dp)
                                            .clip(CircleShape)
                                            .background(if (active) theme.accent else Color.Transparent)
                                            .border(1.5.dp, if (active) theme.accent else theme.textColor.copy(alpha = 0.6f), CircleShape)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (opened != null) {
            LiveGameScreen(
                app = opened,
                theme = theme,
                onLaunch = { onLaunch(opened) },
                onMenu = { onMenu(opened) },
                onClose = { openedId = null }
            )
        }
        if (locked) {
            BackHandler { locked = false }
            LiveLockScreen(theme = theme, apps = apps, onUnlock = { locked = false })
        }
        galleryVideos?.let { videos ->
            LiveGallery(theme = theme, startOnVideos = videos, onClose = { galleryVideos = null })
        }
        if (showExit) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showExit = false },
                title = { Text(stringResource(R.string.live_exit_title)) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        showExit = false
                        var c: Context? = homeContext
                        while (c is android.content.ContextWrapper) {
                            if (c is android.app.Activity) { c.finishAndRemoveTask(); break }
                            c = c.baseContext
                        }
                    }) { Text(stringResource(R.string.live_exit_confirm)) }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { showExit = false }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }
        if (showRecent) {
            LiveCalendar(theme = theme, apps = apps, onClose = { showRecent = false })
        }
        if (showThemes) {
            LiveThemeDialog(
                current = theme,
                autoLock = autoLock,
                rotate = rotate,
                onRotate = { rotate = it; LiveThemes.setRotate(homeContext, it) },
                onAutoLock = { autoLock = it; LiveThemes.setAutoLock(homeContext, it) },
                onSelect = { onThemeSelected(it); showThemes = false },
                onDismiss = { showThemes = false }
            )
        }
    }
}

@Composable
private fun LiveBackground(theme: LiveTheme) {
    val image = theme.backgroundImage
    // pages bring their own wallpapers; drawing this one too would show the picture twice, shifted
    val pagesHaveImages = theme.pages.any { it.image != null }
    if (image != null && image.isFile && !pagesHaveImages) {
        AsyncImage(
            model = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x22000000))
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(theme.gradientTop, theme.gradientBottom)))
        )
    }
}

@Composable
private fun LiveInfoBar(
    theme: LiveTheme,
    onThemes: () -> Unit,
    musicOn: Boolean,
    hasMusic: Boolean,
    onMusic: () -> Unit
) {
    val context = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var battery by remember { mutableStateOf(batteryPercent(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            battery = batteryPercent(context)
            delay(20_000)
        }
    }
    val time = remember(now) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)) }
    val date = remember(now / 60_000) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(now)) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(theme.barColor)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "V3ReduxLive",
            color = theme.accent,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp
        )
        IconButton(onClick = onThemes, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.Palette, contentDescription = stringResource(R.string.live_themes), tint = theme.accent)
        }
        IconButton(onClick = onMusic, modifier = Modifier.size(32.dp)) {
            Icon(
                if (musicOn) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                contentDescription = stringResource(R.string.live_music),
                tint = theme.accent.copy(alpha = if (hasMusic) 1f else 0.4f)
            )
        }
        Spacer(Modifier.weight(1f))
        Text(date, color = theme.textColor.copy(alpha = 0.8f), fontSize = 13.sp)
        Spacer(Modifier.width(12.dp))
        Text(time, color = theme.textColor, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        if (battery >= 0) {
            Spacer(Modifier.width(12.dp))
            Text("$battery%", color = theme.textColor.copy(alpha = 0.8f), fontSize = 13.sp)
        }
    }
}

private fun batteryPercent(context: Context): Int {
    val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    return if (level >= 0 && scale > 0) level * 100 / scale else -1
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LiveBubble(
    app: AppInfo,
    theme: LiveTheme,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    badge: Int? = null
) {
    val haptic = LocalHapticFeedback.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(vertical = 4.dp)
            .consoleLongPress(onLongClick)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                }
            )
    ) {
        val icon = app.iconFile
        val shape = CircleShape
        Box {
        if (icon != null) {
            AsyncImage(
                model = icon,
                contentDescription = app.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(78.dp)
                    .shadow(8.dp, shape)
                    .clip(shape)
                    .border(2.dp, theme.textColor.copy(alpha = 0.55f), shape)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(78.dp)
                    .shadow(8.dp, shape)
                    .clip(shape)
                    .background(theme.accent.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center
            ) {
                Text(app.title.take(2).uppercase(), color = theme.textColor, fontWeight = FontWeight.Bold)
            }
        }
        if (badge != null) {
            // the corner badge of the Vita: yellow with the number of updates, blue when there is nothing new
            val picture = theme.icons[if (badge > 0) "yellow" else "noinfo"]
            Box(modifier = Modifier.align(Alignment.TopEnd).size(34.dp), contentAlignment = Alignment.Center) {
                if (picture != null) {
                    AsyncImage(model = picture, contentDescription = null, modifier = Modifier.fillMaxSize())
                } else {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(if (badge > 0) Color(0xFFF2B84B) else Color(0xFF4A90D9))
                    )
                }
                if (badge > 0) {
                    Text(
                        badge.toString(),
                        color = Color(0xFF202020),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        }
        Text(
            app.title,
            color = theme.textColor,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .width(92.dp)
                .padding(top = 6.dp)
        )
    }
}

/** The screen of one game: its LiveArea background, the gate with the start button and quick actions. */
@Composable
private fun LiveGameScreen(
    app: AppInfo,
    theme: LiveTheme,
    onLaunch: () -> Unit,
    onMenu: () -> Unit,
    onClose: () -> Unit
) {
    val assets = remember(app.titleId, app.iconPath) { LiveAreaAssets.load(app) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A14))
    ) {
        val bg = assets.background ?: app.iconFile
        if (bg != null) {
            AsyncImage(
                model = bg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0x33000000), Color(0xCC000000))
                    )
                )
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(24.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(theme.barColor.copy(alpha = 0.7f))
                .border(1.dp, (theme.notifyBorder ?: theme.accent).copy(alpha = 0.7f), RoundedCornerShape(28.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val gate = assets.gate ?: app.iconFile
            if (gate != null) {
                AsyncImage(
                    model = gate,
                    contentDescription = app.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp > androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp) 96.dp else 160.dp)
                        .shadow(16.dp, RoundedCornerShape(80.dp))
                        .clip(CircleShape)
                )
            }
            Text(
                app.title,
                color = theme.textColor,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp)
            )
            Text(
                app.titleId + if (app.appVer.isNotEmpty()) "  v${app.appVer}" else "",
                color = theme.textColor.copy(alpha = 0.7f),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 24.dp)
            )
            Button(
                onClick = onLaunch,
                colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = Color.Black),
                modifier = Modifier.fillMaxWidth(0.7f)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.live_start))
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onMenu,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White.copy(alpha = 0.18f),
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth(0.7f)
            ) {
                Icon(Icons.Default.MoreHoriz, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.live_more))
            }
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
        ) {
            Text("✕", color = Color.White, fontSize = 22.sp)
        }
    }
}


private enum class LiveSystem(
    val themeIcon: String,
    val label: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector
) {
    SETTINGS("Settings", R.string.live_sys_settings, Icons.Default.Settings),
    TROPHIES("Trophy", R.string.live_sys_trophies, Icons.Default.EmojiEvents),
    CONTENT("ContentsManager", R.string.live_sys_content, Icons.Default.Add),
    BROWSER("Browser", R.string.live_sys_browser, Icons.Default.Public),
    PHOTO("Photo", R.string.live_sys_photo, Icons.Default.PhotoLibrary),
    VIDEO("Video", R.string.live_sys_video, Icons.Default.Videocam),
    RECENT("Calendar", R.string.live_sys_recent, Icons.Default.History),
    MUSIC("Music", R.string.live_sys_music, Icons.Default.MusicNote),
    POWER("Power", R.string.live_sys_power, Icons.Default.PowerSettingsNew)
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun openGallery(context: Context) {
    val gallery = android.content.Intent.makeMainSelectorActivity(
        android.content.Intent.ACTION_MAIN, android.content.Intent.CATEGORY_APP_GALLERY
    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(gallery) }.isFailure) {
        runCatching {
            context.startActivity(
                android.content.Intent(
                    android.content.Intent.ACTION_VIEW,
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

@Composable
private fun LiveSystemBubble(sys: LiveSystem, theme: LiveTheme, active: Boolean, onClick: () -> Unit) {
    val picture = theme.icons[sys.themeIcon]
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(vertical = 4.dp)
            .clickable(onClick = onClick)
            .alpha(if (active) 1f else 0.5f)
    ) {
        if (picture != null) {
            AsyncImage(
                model = picture,
                contentDescription = stringResource(sys.label),
                modifier = Modifier.size(78.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(78.dp)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(theme.accent.copy(alpha = 0.35f))
                    .border(2.dp, theme.textColor.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(sys.icon, contentDescription = null, tint = theme.textColor, modifier = Modifier.size(36.dp))
            }
        }
        Text(
            stringResource(sys.label),
            color = theme.textColor,
            fontSize = 12.sp,
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp).width(86.dp)
        )
    }
}
