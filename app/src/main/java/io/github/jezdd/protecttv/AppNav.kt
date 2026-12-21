package io.github.jezdd.protecttv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Everything shown once the app is configured: a slim tab bar (Wall, Cameras, Network, Clients,
 * Settings) above the current section.
 *
 * The camera list and the one [NetworkMonitor] live here, above the sections, so switching tabs
 * never fetches anything again; so does each section's scroll position and last-focused item.
 * Nothing is drawn, played or polled while [inForeground] is false.
 *
 * Remote: Up from a section's top row reaches the tab bar (landing on the current tab), OK
 * switches section, Down returns to the item that had focus before; Menu jumps straight to the
 * tab bar. Back at a section's root is left to the system (exits), except in Settings, where it
 * returns to the previous section; Back in a device's details or full-screen video returns to
 * where it was opened, and so does Back in Clients when it was opened from the Network section.
 */
@Composable
fun AppRoot(settings: AppSettings, inForeground: Boolean, onSaveSettings: (AppSettings) -> Unit) {
    val context = LocalContext.current
    val appVersion = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }
    val updates = rememberUpdateController(inForeground = inForeground, autoCheck = settings.checkUpdates)
    val updateState by updates.state.collectAsState()
    val sections = remember(settings.showNetwork) { availableSections(settings.showNetwork) }
    var chosen by remember { mutableStateOf(startSection(settings.startScreen, settings.showNetwork)) }
    var previous by remember { mutableStateOf(Section.CAMERAS) }
    // A section can disappear under the user (network status switched off in Settings).
    val section = if (chosen in sections) chosen else Section.CAMERAS

    // ---- shared data ----
    var reloadKey by remember { mutableIntStateOf(0) }
    val cameraState = rememberCameraListState(settings.host, settings.apiKey, reloadKey)
    // Read-only network monitoring; it only polls while its state is collected (below).
    val monitor = remember(settings.host, settings.apiKey) { NetworkMonitor(settings.host, settings.apiKey) }
    DisposableEffect(monitor) { onDispose { monitor.close() } }
    var network by remember(monitor) { mutableStateOf(NetworkState()) }
    val nvrMac = cameraState.consoleInfo?.mac
    LaunchedEffect(monitor, nvrMac) { monitor.protectNvrMac = nvrMac }

    // ---- per-section UI state that must survive tab switches ----
    val focus = remember { ContentFocus() }
    val camerasUi = remember(cameraState) { CameraGridUi() }
    val wallUi = remember(cameraState) { CameraGridUi() }
    val networkUi = remember(monitor) { NetworkUi() }
    val clientsUi = remember(monitor) { ClientsUi() }

    // Clients was opened from the Network section (its Clients tile, or a device's "Show the
    // clients"): Back then returns there instead of leaving the app.
    var clientsFromNetwork by remember { mutableStateOf(false) }

    var fullScreenIndex by remember(cameraState) { mutableStateOf<Int?>(null) }
    var review by remember { mutableStateOf<ConsoleCertificateChangedException?>(null) }

    fun refreshAll() {
        reloadKey++
        monitor.refresh()
    }
    fun goTo(target: Section) {
        if (target != section) previous = section
        chosen = target
    }

    // A certificate alert belongs to the console it was raised for: drop it if the address changed.
    LaunchedEffect(settings.host) { ConsoleHttp.retainAlertFor(settings.host) }

    // Coming back to the app after a failed load: try again without being asked.
    LaunchedEffect(inForeground) { if (inForeground && cameraState.error != null) reloadKey++ }

    val fullScreen = fullScreenIndex?.takeIf { cameraState.cameras.isNotEmpty() }
    val reviewing = review
    val consoleName = cameraState.consoleInfo?.name
    val snapshot = network.snapshot
    val meta = withUpdateNote(
        headerMeta(
            section = section,
            cameraCount = if (cameraState.loading || cameraState.error != null) null else cameraState.cameras.size,
            network = network.status,
            deviceCount = snapshot?.devices?.size,
            clientCount = snapshot?.takeIf { it.clientsFetchedAt != null }?.clients?.size,
        ),
        UpdateText.headerNote(updateState),
    )

    // On the Wall the tabs dim after 30 s without a key press (they are on screen all day) and
    // come back with the next one; the current tab stays blue throughout.
    var inputCount by remember { mutableIntStateOf(0) }
    var tabsDimmed by remember { mutableStateOf(false) }
    LaunchedEffect(section, inputCount, inForeground, fullScreen, reviewing) {
        tabsDimmed = false
        if (section == Section.WALL) {
            delay(WALL_TABS_DIM_AFTER_MS)
            tabsDimmed = true
        }
    }

    // Polling follows the screen: it runs while the tabs are visible and stops in the
    // background, in full-screen video (where every bit of console and decoder capacity goes to
    // the stream) and when network status is switched off.
    if (inForeground && settings.showNetwork && fullScreen == null) {
        LaunchedEffect(monitor) { monitor.state.collect { network = it } }
    }

    when {
        // Leaving the app stops all video and polling; the loaded data is kept for the return.
        !inForeground -> Box(Modifier.fillMaxSize().background(Tv.Bg))

        reviewing != null -> ConsoleIdentityScreen(
            change = reviewing,
            consoleName = consoleName,
            sections = sections,
            current = section,
            onCancel = { review = null },
            onTrust = { change ->
                // Replaces the pin, then retries everything that was failing.
                ConsoleHttp.trustNewCertificate(change)
                review = null
                refreshAll()
            },
        )

        fullScreen != null -> FullScreenViewer(
            api = cameraState.api,
            cameras = cameraState.cameras,
            startIndex = fullScreen,
            useRtsps = settings.useRtsps,
            audioEnabled = settings.audio,
            snapshotSeconds = settings.snapshotSeconds,
            onExit = { last ->
                (if (section == Section.WALL) wallUi else camerasUi).lastFocused = last
                fullScreenIndex = null
            },
            onReviewCertificate = { review = it },
            // After a review (and the reload that follows trusting) reopen on the camera being watched.
            onIndexChange = { fullScreenIndex = it },
        )

        else -> {
            val selectedTab = remember { FocusRequester() }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Tv.Bg)
                    .padding(horizontal = Tv.SafeX, vertical = Tv.SafeY)
                    .onPreviewKeyEvent { event ->
                        if (section == Section.WALL && event.type == KeyEventType.KeyDown) inputCount++
                        if (event.key == Key.Menu && !focus.tabsFocused) {
                            if (event.type == KeyEventType.KeyDown) runCatching { selectedTab.requestFocus() }
                            true
                        } else {
                            false
                        }
                    },
            ) {
                AppHeader(
                    consoleName = consoleName,
                    meta = meta,
                    sections = sections,
                    current = section,
                    dimTabs = tabsDimmed,
                    focus = focus,
                    selectedTab = selectedTab,
                    onSelect = {
                        // Chosen from the tab bar, Clients always starts with everyone, not with
                        // the one device it was last opened for.
                        if (clientsFromNetwork) {
                            clientsFromNetwork = false
                            if (clientsUi.filter.kind == ClientFilter.Kind.DEVICE) clientsUi.filter = ClientFilter()
                        }
                        goTo(it)
                    },
                )
                Spacer(Modifier.height(Tv.Space4))
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when (section) {
                        Section.WALL -> WallScreen(
                            consoleName = consoleName,
                            cameraState = cameraState,
                            settings = settings,
                            network = network,
                            ui = wallUi,
                            focus = focus,
                            onOpenCamera = { fullScreenIndex = it },
                            onRetryCameras = { refreshAll() },
                            onOpenSettings = { goTo(Section.SETTINGS) },
                            onReviewCertificate = { review = it },
                        )
                        Section.CAMERAS -> CamerasScreen(
                            consoleName = consoleName,
                            state = cameraState,
                            settings = settings,
                            network = network,
                            ui = camerasUi,
                            focus = focus,
                            onOpenCamera = { fullScreenIndex = it },
                            onRefresh = { refreshAll() },
                            onOpenSettings = { goTo(Section.SETTINGS) },
                            onReviewCertificate = { review = it },
                        )
                        Section.NETWORK -> NetworkScreen(
                            network = network,
                            ui = networkUi,
                            focus = focus,
                            about = NetworkAbout(
                                consoleName = consoleName,
                                cameraSummary = cameraState.cameras.takeIf { !cameraState.loading && cameraState.error == null }
                                    ?.let { list -> cameraSummaryText(list.size, list.count { !it.rtspOff }) },
                                onHideNetwork = { onSaveSettings(settings.copy(showNetwork = false)) },
                            ),
                            onOpenClients = { deviceId ->
                                // From a device's page: its clients only. From the overview: everyone.
                                clientsUi.filter = if (deviceId != null) ClientFilter(ClientFilter.Kind.DEVICE, deviceId) else ClientFilter()
                                clientsFromNetwork = true
                                goTo(Section.CLIENTS)
                            },
                            onRetry = { monitor.refresh() },
                            onReviewCertificate = { review = it },
                        )
                        Section.CLIENTS -> {
                            // Back to where Clients was opened from: the device's page is still
                            // open in the Network section, the overview keeps its focused row.
                            BackHandler(enabled = clientsFromNetwork) {
                                clientsFromNetwork = false
                                if (clientsUi.filter.kind == ClientFilter.Kind.DEVICE) clientsUi.filter = ClientFilter()
                                goTo(Section.NETWORK)
                            }
                            ClientsScreen(
                            network = network,
                            ui = clientsUi,
                            focus = focus,
                            about = NetworkAbout(
                                consoleName = consoleName,
                                cameraSummary = cameraState.cameras.takeIf { !cameraState.loading && cameraState.error == null }
                                    ?.let { list -> cameraSummaryText(list.size, list.count { !it.rtspOff }) },
                                onHideNetwork = { onSaveSettings(settings.copy(showNetwork = false)) },
                            ),
                            onRetry = { monitor.refresh() },
                            onReviewCertificate = { review = it },
                            )
                        }
                        Section.SETTINGS -> SettingsScreen(
                            initial = settings,
                            canCancel = true,
                            onSave = { saved ->
                                onSaveSettings(saved)
                                chosen = if (previous == Section.SETTINGS) Section.CAMERAS else previous
                            },
                            onCancel = { chosen = if (previous == Section.SETTINGS) Section.CAMERAS else previous },
                            focus = focus,
                            onReviewCertificate = { review = it },
                            consoleName = consoleName,
                            appVersion = appVersion,
                            updates = updates,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The header every screen shares: the app and console names on the left, the section tabs in
 * the middle, a few words about what is loaded and the clock on the right.
 *
 * The tabs never take focus by themselves. When focus arrives from the content it is passed to
 * the current section's tab, so Up followed by Down always returns to the same place. Without
 * [focus] (first-time setup, the certificate dialog) the tabs are drawn but can't be focused.
 *
 * @param dimTabs the tabs that aren't current go grey: the Wall after 30 s without a key press.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AppHeader(
    consoleName: String?,
    meta: String,
    sections: List<Section>,
    current: Section?,
    dimTabs: Boolean = false,
    focus: ContentFocus? = null,
    selectedTab: FocusRequester? = null,
    onSelect: (Section) -> Unit = {},
) {
    if (focus != null) DisposableEffect(focus) { onDispose { focus.tabsFocused = false } }
    HeaderLayout(
        Modifier.fillMaxWidth().height(Tv.HeaderHeight),
        left = {
            Row {
                TvText("Protect TV", Tv.Brand, modifier = Modifier.alignByBaseline())
                if (consoleName != null) {
                    Spacer(Modifier.width(9.dp))
                    TvText(consoleName, Tv.Body, color = Tv.TextDim, modifier = Modifier.alignByBaseline().weight(1f, fill = false))
                }
            }
        },
        tabs = {
            Row(
                modifier = if (focus == null) Modifier else Modifier
                    // Arriving from outside the bar lands on the current section's tab. Done with the
                    // focus group's own entry rule, not by watching focus changes: moving between two
                    // tabs briefly reports "no focus", which used to bounce focus back to the current tab.
                    .focusProperties { if (selectedTab != null) enter = { selectedTab } }
                    .focusGroup()
                    .onFocusChanged { state -> focus.tabsFocused = state.hasFocus }
                    .onKeyEvent { event ->
                        // Down goes to the item the section had focused last, not merely the nearest one.
                        event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown && focus.enterContent()
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tv.Space2),
            ) {
                sections.forEach { s ->
                    TabItem(
                        label = s.label,
                        selected = s == current,
                        dimmed = dimTabs,
                        onClick = if (focus == null) null else ({ onSelect(s) }),
                        modifier = if (s == current && selectedTab != null) Modifier.focusRequester(selectedTab) else Modifier,
                    )
                }
            }
        },
        right = {
            Row {
                TvText(meta, Tv.Body, color = Tv.TextDim, align = TextAlign.End, modifier = Modifier.alignByBaseline().weight(1f, fill = false))
                Spacer(Modifier.width(11.dp))
                Clock(Modifier.alignByBaseline())
            }
        },
    )
}

/**
 * Places the header's three parts as the design does: the names in a fixed slot at the left, the
 * few words and the clock in a fixed slot at the right, and the tabs centred between the two
 * slots. The tabs therefore never move, whatever the words or the time are. Text that is wider
 * than its slot may run on into the gap beside the tabs, and is shortened only when it reaches them.
 */
@Composable
private fun HeaderLayout(
    modifier: Modifier,
    left: @Composable () -> Unit,
    tabs: @Composable () -> Unit,
    right: @Composable () -> Unit,
) {
    Layout(content = { Box { left() }; Box { tabs() }; Box { right() } }, modifier = modifier) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val gap = Tv.Space4.roundToPx()
        val tabsPlaceable = measurables[1].measure(loose)
        // The slots give way, in proportion, only if the tabs would not fit between them.
        var leftSlot = HeaderLeftSlot.roundToPx()
        var rightSlot = HeaderRightSlot.roundToPx()
        val between = width - tabsPlaceable.width
        if (leftSlot + rightSlot > between) {
            leftSlot = between.coerceAtLeast(0) * leftSlot / (leftSlot + rightSlot)
            rightSlot = between.coerceAtLeast(0) - leftSlot
        }
        val tabsX = leftSlot + (width - leftSlot - rightSlot - tabsPlaceable.width) / 2
        val leftPlaceable = measurables[0].measure(loose.copy(maxWidth = (tabsX - gap).coerceAtLeast(0)))
        val rightPlaceable = measurables[2].measure(loose.copy(maxWidth = (width - tabsX - tabsPlaceable.width - gap).coerceAtLeast(0)))
        val height = constraints.maxHeight
        layout(width, height) {
            leftPlaceable.place(0, (height - leftPlaceable.height) / 2)
            tabsPlaceable.place(tabsX, (height - tabsPlaceable.height) / 2)
            rightPlaceable.place(width - rightPlaceable.width, (height - rightPlaceable.height) / 2)
        }
    }
}

// The header's side slots: 360 and 440 px in the design.
private val HeaderLeftSlot = 180.dp
private val HeaderRightSlot = 220.dp

/**
 * One tab, 32 dp tall. The current section is filled with the strong accent; focus is marked
 * separately, by the ring, the growth and (on other tabs) the focus fill.
 */
@Composable
private fun TabItem(label: String, selected: Boolean, dimmed: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = modifier
            .tvFocus(focused, FocusScale.TAB)
            .height(32.dp)
            .clip(Tv.PanelShape)
            .background(
                when {
                    selected -> Tv.AccentStrong
                    focused -> Tv.FocusFill
                    else -> Tv.Panel
                }
            )
            .then(if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick) else Modifier)
            .padding(horizontal = Tv.Space4),
        contentAlignment = Alignment.Center,
    ) {
        TvText(
            label,
            Tv.Tab,
            color = when {
                selected || focused -> Tv.Text
                dimmed -> Tv.TextMuted
                else -> Tv.TextSoft
            },
        )
    }
}
