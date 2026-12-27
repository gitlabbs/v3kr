package org.vita3k.emulator.ui.bigpicture

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.BatteryManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import org.vita3k.emulator.R
import org.vita3k.emulator.ui.screens.emulation.KeyboardStyle
import org.vita3k.emulator.data.AppInfo
import org.vita3k.emulator.data.CompatibilityState
import org.vita3k.emulator.ui.components.AmbientBackground
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private const val STORE_ID = "PKGJ00000"

/** the Live theme the screen is drawn with (null: the plain dark look) */
private val LocalBpTheme = androidx.compose.runtime.staticCompositionLocalOf<org.vita3k.emulator.ui.live.LiveTheme?> { null }

@Composable
private fun hotkeyItems(context: android.content.Context): Array<SettingItem> {
    org.vita3k.emulator.Hotkeys.ensure(context)
    val ps = BigPicture.layout == 2
    val bindings = org.vita3k.emulator.Hotkeys.bindings
    val out = ArrayList<SettingItem>()
    for (action in org.vita3k.emulator.HotkeyAction.values()) {
        out.add(
            SettingItem(
                stringResource(action.labelRes),
                org.vita3k.emulator.ui.screens.settings.describeBinding(bindings[action], ps)
            ) { org.vita3k.emulator.ui.screens.settings.HotkeyUi.begin(context, action) }
        )
    }
    out.add(SettingItem(stringResource(R.string.hk_reset_all)) { org.vita3k.emulator.Hotkeys.resetAll(context) })
    return out.toTypedArray()
}

private class SettingItem(
    val label: String,
    val value: String? = null,
    val note: String? = null,
    /** name of the theme's system bubble shown in front of the row (Live look) */
    val icon: String? = null,
    val action: () -> Unit
)

/**
 * Big Picture. Covers the whole app list while it is open ([BigPicture.visible]); the cursor is drawn
 * by the screen itself (a scaled element with a double frame) and moved by [BigPicture.acts].
 */
@Composable
fun BigPictureHost(
    apps: List<AppInfo>,
    onLaunch: (AppInfo) -> Unit,
    onPrepare: (AppInfo) -> Unit,
    onInfo: (AppInfo) -> Unit,
    onGameSettings: (AppInfo) -> Unit,
    onFullSettings: () -> Unit,
    onTrophies: () -> Unit,
    onSaves: () -> Unit,
    onUsers: () -> Unit,
    onInstall: () -> Unit
) {
    val open = !BigPicture.dismissed && ((BigPicture.auto && BigPicture.padConnected) || BigPicture.manual)
    SideEffect { BigPicture.visible = open }
    LaunchedEffect(open) { if (!open) BigPicture.releaseAll() }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, ev ->
            // a key released while the app was away never arrives: forget what is held
            if (ev == Lifecycle.Event.ON_PAUSE) BigPicture.releaseAll()
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            BigPicture.visible = false
            BigPicture.releaseAll()
        }
    }
    if (!open) return
    if (BigPicture.layout == 0) {
        LayoutChooser()
        return
    }
    val context = LocalContext.current
    // the theme may not be readable yet while the app starts: ask again for a few seconds
    val live by produceState(org.vita3k.emulator.ui.live.LiveTheme.Default, open) {
        repeat(40) {
            val t = org.vita3k.emulator.ui.live.LiveThemes.selected(context)
            value = t
            if (t.id.isNotEmpty()) return@produceState
            delay(250)
        }
    }
    val theme = if (BigPicture.themeBg && live.id.isNotEmpty()) live else null
    val base = MaterialTheme.colorScheme
    val scheme = if (theme == null) base else {
        val accent = theme.accent
        base.copy(
            primary = accent,
            onPrimary = if (accent.luminance() > 0.5f) Color(0xFF14141A) else Color.White,
            onBackground = theme.textColor,
            onSurface = theme.textColor
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalBpTheme provides theme) {
        MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
            BigPictureScreen(
                apps, onLaunch, onPrepare, onInfo, onGameSettings,
                onFullSettings, onTrophies, onSaves, onUsers, onInstall
            )
            org.vita3k.emulator.ui.screens.settings.HotkeyDialogs()
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** portrait <-> landscape from what the screen is now (same preference as the button next to the logo) */
private fun toggleOrientation(context: Context) {
    val act = context.findActivity() ?: return
    val landscape = act.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val mode = if (landscape) 1 else 2
    context.getSharedPreferences("ui_orientation", Context.MODE_PRIVATE).edit().putInt("mode", mode).apply()
    act.requestedOrientation =
        if (mode == 1) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
}

@Composable
private fun BigPictureScreen(
    apps: List<AppInfo>,
    onLaunch: (AppInfo) -> Unit,
    onPrepare: (AppInfo) -> Unit,
    onInfo: (AppInfo) -> Unit,
    onGameSettings: (AppInfo) -> Unit,
    onFullSettings: () -> Unit,
    onTrophies: () -> Unit,
    onSaves: () -> Unit,
    onUsers: () -> Unit,
    onInstall: () -> Unit
) {
    val context = LocalContext.current
    val ring = MaterialTheme.colorScheme.primary
    val landscapeNow = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var sel by remember { mutableIntStateOf(0) }
    var setSel by remember { mutableIntStateOf(0) }
    var menuApp by remember { mutableStateOf<AppInfo?>(null) }
    var menuSel by remember { mutableIntStateOf(0) }
    var cols by remember { mutableIntStateOf(4) }

    val games = remember(apps) {
        apps.filter { it.titleId != STORE_ID }
            .sortedWith(compareByDescending<AppInfo> { it.lastPlayed }.thenBy { it.title.lowercase() })
    }
    val store = remember(apps) { apps.firstOrNull { it.titleId == STORE_ID } }
    val selC = sel.coerceIn(0, maxOf(0, games.size - 1))
    // no games yet but the store is installed: open on the store
    var tab by remember { mutableIntStateOf(if (games.isEmpty() && store != null) 1 else 0) }

    val itemOrientation = stringResource(R.string.bp_set_orientation)
    val textPortrait = stringResource(R.string.bp_orient_portrait)
    val textLandscape = stringResource(R.string.bp_orient_landscape)
    val textAuto = stringResource(R.string.bp_set_auto)
    val textOn = stringResource(R.string.bp_on)
    val textOff = stringResource(R.string.bp_off)
    val noteTouch = stringResource(R.string.bp_set_touch_note)
    KeyboardStyle.ensure(context)
    val items = listOf(
        SettingItem(itemOrientation, if (landscapeNow) textLandscape else textPortrait) { toggleOrientation(context) },
        SettingItem(
            stringResource(R.string.bp_set_layout),
            stringResource(if (BigPicture.layout == 2) R.string.bp_layout_ps else R.string.bp_layout_xbox)
        ) { BigPicture.setLayout(context, if (BigPicture.layout == 2) 1 else 2) },
        SettingItem(
            stringResource(R.string.settings_capture_buttons),
            if (org.vita3k.emulator.ui.screens.emulation.CaptureButtonsPref.visible) textOn else textOff
        ) {
            org.vita3k.emulator.ui.screens.emulation.CaptureButtonsPref.set(
                context, !org.vita3k.emulator.ui.screens.emulation.CaptureButtonsPref.visible
            )
        },
        SettingItem(
            stringResource(R.string.bp_set_theme_bg),
            if (BigPicture.themeBg) textOn else textOff
        ) { BigPicture.setThemeBg(context, !BigPicture.themeBg) },
        SettingItem(textAuto, if (BigPicture.auto) textOn else textOff) { BigPicture.setAuto(context, !BigPicture.auto) },
        SettingItem(
            stringResource(R.string.kb_style_touch),
            stringResource(KeyboardStyle.touchNames[KeyboardStyle.touch - 1])
        ) { KeyboardStyle.setTouch(context, KeyboardStyle.touch % 3 + 1) },
        SettingItem(
            stringResource(R.string.kb_style_pad),
            stringResource(KeyboardStyle.padNames[KeyboardStyle.pad - 1])
        ) { KeyboardStyle.setPad(context, KeyboardStyle.pad % 3 + 1) },
        *hotkeyItems(context),
        SettingItem(stringResource(R.string.bp_set_full), note = noteTouch, icon = "Settings", action = onFullSettings),
        SettingItem(stringResource(R.string.bp_set_trophies), note = noteTouch, icon = "Trophy", action = onTrophies),
        SettingItem(stringResource(R.string.bp_set_saves), note = noteTouch, icon = "Calendar", action = onSaves),
        SettingItem(stringResource(R.string.bp_set_users), note = noteTouch, icon = "Settings", action = onUsers),
        SettingItem(stringResource(R.string.bp_set_install), note = noteTouch, icon = "ContentsManager", action = onInstall),
        SettingItem(stringResource(R.string.bp_set_exit), icon = "Power") { BigPicture.close() }
    )

    val handle: (BigPicture.Act) -> Unit = handle@{ a ->
        if (a == BigPicture.Act.Rotate) {
            toggleOrientation(context)
            return@handle
        }
        val m = menuApp
        if (m != null) {
            val n = 5
            when (a) {
                BigPicture.Act.Up -> menuSel = (menuSel + n - 1) % n
                BigPicture.Act.Down -> menuSel = (menuSel + 1) % n
                BigPicture.Act.Back, BigPicture.Act.Menu, BigPicture.Act.Secondary, BigPicture.Act.Start -> menuApp = null
                BigPicture.Act.Select -> {
                    menuApp = null
                    when (menuSel) {
                        0 -> onLaunch(m)
                        1 -> onPrepare(m)
                        2 -> onInfo(m)
                        3 -> onGameSettings(m)
                        else -> runCatching {
                            context.startActivity(
                                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://4pda.to/forum/index.php?showtopic=771459"))
                            )
                        }
                    }
                }
                else -> {}
            }
            return@handle
        }
        when (a) {
            BigPicture.Act.Prev -> tab = (tab + 2) % 3
            BigPicture.Act.Next -> tab = (tab + 1) % 3
            BigPicture.Act.Back -> BigPicture.close()
            else -> when (tab) {
                0 -> {
                    val n = games.size
                    if (n == 0) return@handle
                    when (a) {
                        BigPicture.Act.Left -> sel = (selC - 1).coerceAtLeast(0)
                        BigPicture.Act.Right -> sel = (selC + 1).coerceAtMost(n - 1)
                        BigPicture.Act.Up -> if (selC - cols >= 0) sel = selC - cols
                        BigPicture.Act.Down -> {
                            val t = selC + cols
                            sel = if (t < n) t else if ((n - 1) / cols > selC / cols) n - 1 else selC
                        }
                        BigPicture.Act.Select -> onLaunch(games[selC])
                        BigPicture.Act.Menu, BigPicture.Act.Secondary, BigPicture.Act.Start -> {
                            menuApp = games[selC]
                            menuSel = 0
                        }
                        else -> {}
                    }
                }
                1 -> if (a == BigPicture.Act.Select) store?.let(onLaunch)
                else -> when (a) {
                    BigPicture.Act.Up -> setSel = (setSel - 1).coerceAtLeast(0)
                    BigPicture.Act.Down -> setSel = (setSel + 1).coerceAtMost(items.size - 1)
                    BigPicture.Act.Select -> items.getOrNull(setSel)?.action?.invoke()
                    else -> {}
                }
            }
        }
        Unit
    }
    val handleState = rememberUpdatedState(handle)
    LaunchedEffect(Unit) { BigPicture.acts.collect { handleState.value(it) } }
    BackHandler(enabled = true) { handleState.value(BigPicture.Act.Back) }

    val bg = MaterialTheme.colorScheme.background
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(bg, lerp(bg, ring, 0.22f), bg)))
            // the list underneath must not receive touches
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
    ) {
        val liveTheme = LocalBpTheme.current
        val themePic = remember(liveTheme) {
            liveTheme?.let { t ->
                (t.pages.mapNotNull { it.image } + listOfNotNull(t.backgroundImage, t.lockImage)).distinct().randomOrNull()
            }
        }
        if (themePic != null) {
            AsyncImage(
                model = themePic, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.58f)))
        } else {
            AmbientBackground()
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .padding(horizontal = 20.dp)
        ) {
            Box(
                Modifier.fillMaxWidth().background(
                    LocalBpTheme.current?.barColor ?: Color.Transparent,
                    RoundedCornerShape(18.dp)
                ).padding(horizontal = if (LocalBpTheme.current != null) 12.dp else 0.dp)
            ) { TopBar(tab) { tab = it } }
            Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
                when (tab) {
                    0 -> GamesPage(
                        games = games,
                        sel = selC,
                        ring = ring,
                        onCols = { cols = it },
                        onTap = { i ->
                            sel = i
                            onLaunch(games[i])
                        }
                    )
                    1 -> StorePage(store, ring) { store?.let(onLaunch) }
                    else -> SettingsPage(items, setSel, ring) { i ->
                        setSel = i
                        items[i].action()
                    }
                }
            }
            HintBar(tab)
        }

        menuApp?.let { app ->
            GameMenu(app, menuSel, ring) { i ->
                menuSel = i
                handleState.value(BigPicture.Act.Select)
            }
        }
    }
}

// ---------- parts ----------

internal fun Modifier.bpFrame(selected: Boolean, ring: Color, corner: Dp): Modifier = this.drawWithContent {
    drawContent()
    if (selected) {
        val c = CornerRadius(corner.toPx())
        val wo = 6.dp.toPx()
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(wo / 2, wo / 2),
            size = Size(size.width - wo, size.height - wo),
            cornerRadius = c,
            style = Stroke(width = wo)
        )
        val wi = 3.dp.toPx()
        val o = 1.5.dp.toPx() + wi / 2
        drawRoundRect(
            color = ring,
            topLeft = Offset(o, o),
            size = Size(size.width - 2 * o, size.height - 2 * o),
            cornerRadius = c,
            style = Stroke(width = wi)
        )
    }
}

@Composable
private fun TopBar(tab: Int, onTab: (Int) -> Unit) {
    val context = LocalContext.current
    val clock by produceState("--:--", context) {
        val fmt = DateTimeFormatter.ofPattern("HH:mm")
        while (true) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            value = LocalTime.now().format(fmt) + if (pct in 0..100) "   $pct%" else ""
            delay(20_000)
        }
    }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 640.dp
        val tabs: @Composable () -> Unit = {
            val labels = listOf(R.string.bp_tab_games, R.string.bp_tab_store, R.string.bp_tab_settings)
            labels.forEachIndexed { i, res ->
                val on = i == tab
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (on) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.08f))
                        // touch: a tap on the tab switches the section
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTab(i) }
                        .padding(horizontal = if (narrow) 14.dp else 18.dp, vertical = 8.dp)
                ) {
                    Text(
                        stringResource(res),
                        fontSize = if (narrow) 15.sp else 17.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground
                    )
                }
            }
        }
        val close: @Composable () -> Unit = {
            // touch: the way out (the gamepad uses B, the system gesture also works)
            Box(
                modifier = Modifier
                    .padding(start = 10.dp)
                    .size(40.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { BigPicture.close() },
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.material3.Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.bp_set_exit),
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }
        if (narrow) {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Vita3R", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.weight(1f))
                    Text(clock, fontSize = 15.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
                    close()
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    tabs()
                    Spacer(Modifier.weight(1f))
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Vita3R", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                Spacer(Modifier.weight(1f))
                KeyBadge("L1")
                Spacer(Modifier.width(8.dp))
                tabs()
                Spacer(Modifier.width(8.dp))
                KeyBadge("R1")
                Spacer(Modifier.weight(1f))
                Text(clock, fontSize = 17.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
                close()
            }
        }
    }
}

@Composable
private fun KeyBadge(label: String) {
    val glyph = if (BigPicture.layout == 2) psGlyphOf(label) else null
    if (glyph != null) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(Color.White.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            PsGlyph(glyph, 20.dp)
        }
        return
    }
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun HintBar(tab: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Hint("A", stringResource(if (tab == 0) R.string.bp_hint_play else R.string.bp_hint_select))
        if (tab == 0) Hint("Y", stringResource(R.string.bp_hint_menu))
        Hint("B", stringResource(R.string.bp_hint_exit))
        Hint("L1/R1", stringResource(R.string.bp_hint_tabs))
        Hint("SELECT", stringResource(R.string.bp_hint_rotate))
    }
}

@Composable
private fun Hint(key: String, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        KeyBadge(key)
        Text(text, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f))
    }
}

@Composable
private fun GamesPage(
    games: List<AppInfo>,
    sel: Int,
    ring: Color,
    onCols: (Int) -> Unit,
    onTap: (Int) -> Unit
) {
    if (games.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.bp_empty),
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                modifier = Modifier.widthIn(max = 420.dp)
            )
        }
        return
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight
        val heroW = if (landscape) (maxWidth * 0.32f) else maxWidth
        val gridW = if (landscape) maxWidth - heroW - 16.dp else maxWidth
        val columns = maxOf(2, (gridW / 150.dp).toInt())
        SideEffect { onCols(columns) }
        val state = rememberLazyGridState()

        LaunchedEffect(sel, columns) {
            val info = state.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.index == sel }
            val bottom = info.viewportEndOffset
            val fully = item != null && item.offset.y >= 0 && item.offset.y + item.size.height <= bottom
            if (!fully) {
                val row = sel / columns
                state.animateScrollToItem(maxOf(0, row - 1) * columns)
            }
        }

        val hero: @Composable () -> Unit = { Hero(games[sel], landscape) }
        val grid: @Composable (Modifier) -> Unit = { mod ->
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = state,
                modifier = mod,
                contentPadding = PaddingValues(10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(games, key = { _, a -> a.titleId }) { i, app ->
                    GameTile(app, i == sel, ring) { onTap(i) }
                }
            }
        }
        if (landscape) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.width(heroW).fillMaxHeight()) { hero() }
                Spacer(Modifier.width(16.dp))
                grid(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxWidth().height(150.dp)) { hero() }
                grid(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun GameTile(app: AppInfo, selected: Boolean, ring: Color, onClick: () -> Unit) {
    val scale by animateFloatAsState(if (selected) 1.08f else 1f, label = "tile")
    val theme = LocalBpTheme.current
    if (theme != null) {
        // Live look: a round bubble with the caption under it
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .zIndex(if (selected) 1f else 0f)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .aspectRatio(1f)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(theme.accent.copy(alpha = 0.35f))
                    .border(2.dp, theme.textColor.copy(alpha = 0.55f), CircleShape)
                    .bpFrame(selected, ring, 200.dp),
                contentAlignment = Alignment.Center
            ) {
                val icon = app.iconFile
                if (icon != null) {
                    AsyncImage(model = icon, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Text(app.title.take(2).uppercase(), color = theme.textColor, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                }
            }
            Text(
                app.title,
                color = theme.textColor,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        return
    }
    Box(
        modifier = Modifier
            .zIndex(if (selected) 1f else 0f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .bpFrame(selected, ring, 14.dp)
    ) {
        val icon = app.iconFile
        if (icon != null) {
            AsyncImage(
                model = icon,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                app.title.take(1).uppercase(),
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))))
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                app.title,
                fontSize = 12.sp,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun playtimeText(seconds: Long): String {
    if (seconds <= 0) return stringResource(R.string.app_info_playtime_never)
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return when {
        h > 0 -> stringResource(R.string.app_info_playtime_hm, h.toInt(), m.toInt())
        m > 0 -> stringResource(R.string.app_info_playtime_ms, m.toInt(), s.toInt())
        else -> stringResource(R.string.app_info_playtime_s, s.toInt())
    }
}

@Composable
private fun Hero(app: AppInfo, landscape: Boolean) {
    val icon = app.iconFile
    val content: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(if (landscape) 150.dp else 110.dp)
                .clip(if (LocalBpTheme.current != null) CircleShape else RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            if (icon != null) {
                AsyncImage(model = icon, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.size(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                app.title,
                fontSize = if (landscape) 24.sp else 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(app.titleId, fontSize = 14.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Text(
                stringResource(R.string.bp_playtime, playtimeText(app.playtime)),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f)
            )
            val c = app.compatibility
            if (c != CompatibilityState.UNKNOWN) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(c.colorHex))
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                ) {
                    Text(stringResource(c.labelResId), fontSize = 12.sp, color = Color(c.onColorHex))
                }
            }
        }
    }
    if (landscape) {
        Column(modifier = Modifier.fillMaxSize().padding(top = 6.dp)) { content() }
    } else {
        Row(modifier = Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

@Composable
private fun StorePage(store: AppInfo?, ring: Color, onOpen: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (store == null) {
            Text(
                stringResource(R.string.bp_store_missing),
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                modifier = Modifier.widthIn(max = 420.dp)
            )
        } else {
            Row(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.White.copy(alpha = 0.07f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onOpen)
                    .bpFrame(true, ring, 20.dp)
                    .padding(22.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(120.dp)
                        .clip(if (LocalBpTheme.current != null) CircleShape else RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    store.iconFile?.let {
                        AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.width(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.bp_store_title),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        stringResource(R.string.bp_store_desc),
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f)
                    )
                    Text(
                        stringResource(R.string.bp_store_press, BigPicture.btn("A")),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = ring
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(items: List<SettingItem>, sel: Int, ring: Color, onTap: (Int) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(sel) {
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == sel }
        val fully = item != null && item.offset >= 0 && item.offset + item.size <= info.viewportEndOffset
        if (!fully) state.animateScrollToItem(maxOf(0, sel - 1))
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = state,
            modifier = Modifier.widthIn(max = 640.dp).fillMaxHeight(),
            contentPadding = PaddingValues(vertical = 10.dp, horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(items) { i, item ->
                val on = i == sel
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = if (on) 0.14f else 0.07f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTap(i) }
                        .bpFrame(on, ring, 14.dp)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val bubble = LocalBpTheme.current?.icons?.get(item.icon ?: "")
                    if (bubble != null) {
                        AsyncImage(model = bubble, contentDescription = null, modifier = Modifier.size(44.dp))
                        Spacer(Modifier.width(14.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.label, fontSize = 18.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
                        item.note?.let {
                            Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                        }
                    }
                    item.value?.let {
                        Text(it, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = ring)
                    }
                }
            }
        }
    }
}

@Composable
private fun GameMenu(app: AppInfo, sel: Int, ring: Color, onTap: (Int) -> Unit) {
    val labels = listOf(
        stringResource(R.string.bp_menu_play),
        stringResource(R.string.bp_menu_prepare),
        stringResource(R.string.bp_menu_info),
        stringResource(R.string.bp_menu_settings),
        stringResource(R.string.translation_catalog_menu)
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 380.dp)
                .fillMaxWidth(0.8f)
                .clip(RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                app.title,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface
            )
            labels.forEachIndexed { i, label ->
                val on = i == sel
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = if (on) 0.16f else 0.06f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTap(i) }
                        .bpFrame(on, ring, 12.dp)
                        .padding(horizontal = 16.dp, vertical = 13.dp)
                ) {
                    Text(label, fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

enum class PsSym { Cross, Circle, Square, Triangle }

/** A B X Y -> the PlayStation symbol on the same position */
internal fun psGlyphOf(xbox: String): PsSym? = when (xbox) {
    "A" -> PsSym.Cross
    "B" -> PsSym.Circle
    "X" -> PsSym.Square
    "Y" -> PsSym.Triangle
    else -> null
}

/** PlayStation symbol drawn by hand: every one has the same size, weight and centre, in its usual colour */
@Composable
internal fun PsGlyph(sym: PsSym, size: Dp, tint: Color? = null) {
    val color = tint ?: when (sym) {
        PsSym.Cross -> Color(0xFF6EA8FE)
        PsSym.Circle -> Color(0xFFFF6B6B)
        PsSym.Square -> Color(0xFFE79AD6)
        PsSym.Triangle -> Color(0xFF5CD6A0)
    }
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val w = this.size.minDimension
        val st = androidx.compose.ui.graphics.drawscope.Stroke(
            width = w * 0.12f,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            join = androidx.compose.ui.graphics.StrokeJoin.Round
        )
        val m = w * 0.18f
        when (sym) {
            PsSym.Cross -> {
                drawLine(color, androidx.compose.ui.geometry.Offset(m, m), androidx.compose.ui.geometry.Offset(w - m, w - m), st.width, st.cap)
                drawLine(color, androidx.compose.ui.geometry.Offset(w - m, m), androidx.compose.ui.geometry.Offset(m, w - m), st.width, st.cap)
            }
            PsSym.Circle -> drawCircle(color, radius = w / 2 - m * 0.8f, style = st)
            PsSym.Square -> drawRoundRect(
                color,
                topLeft = androidx.compose.ui.geometry.Offset(m, m),
                size = androidx.compose.ui.geometry.Size(w - 2 * m, w - 2 * m),
                cornerRadius = CornerRadius(w * 0.05f),
                style = st
            )
            PsSym.Triangle -> {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w / 2, m * 0.9f)
                    lineTo(w - m * 0.9f, w - m * 1.15f)
                    lineTo(m * 0.9f, w - m * 1.15f)
                    close()
                }
                drawPath(path, color, style = st)
            }
        }
    }
}

/** first entry: which gamepad the person holds, so the hints name its buttons */
@Composable
private fun LayoutChooser() {
    val context = LocalContext.current
    var sel by remember { mutableIntStateOf(0) }
    val choose = rememberUpdatedState({ v: Int -> BigPicture.setLayout(context, v) })
    val selState = rememberUpdatedState(sel)
    LaunchedEffect(Unit) {
        BigPicture.acts.collect { a ->
            when (a) {
                BigPicture.Act.Left, BigPicture.Act.Up -> sel = 0
                BigPicture.Act.Right, BigPicture.Act.Down -> sel = 1
                BigPicture.Act.Select -> choose.value(selState.value + 1)
                BigPicture.Act.Back -> BigPicture.close()
                else -> {}
            }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // taps must not reach the games list underneath
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Text(
                stringResource(R.string.bp_layout_title),
                fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.bp_layout_note),
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f)
            )
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                listOf(
                    stringResource(R.string.bp_layout_xbox) to "A  B  X  Y",
                    stringResource(R.string.bp_layout_ps) to "\u2715  \u25CB  \u25A1  \u25B3"
                ).forEachIndexed { i, (name, glyphs) ->
                    val on = sel == i
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                else Color.White.copy(alpha = 0.10f)
                            )
                            .clickable { sel = i; choose.value(i + 1) }
                            .padding(horizontal = 26.dp, vertical = 18.dp)
                    ) {
                        Text(name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                        Spacer(Modifier.height(8.dp))
                        if (i == 1) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                PsSym.values().forEach { PsGlyph(it, 26.dp) }
                            }
                        } else {
                            Text(glyphs, fontSize = 18.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
                        }
                    }
                }
            }
        }
    }
}
