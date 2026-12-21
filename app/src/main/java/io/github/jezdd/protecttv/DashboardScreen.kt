package io.github.jezdd.protecttv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.LocalTime
import kotlin.math.roundToInt

/** The camera list, loaded once above the sections so switching tabs doesn't fetch it again. */
@Stable
class CameraListState(val api: ProtectApiClient) {
    var cameras by mutableStateOf<List<ProtectCamera>>(emptyList())
        internal set
    var loading by mutableStateOf(true)
        internal set

    /** A fixed sentence from [SafeErrors], never raw exception text. */
    var error by mutableStateOf<String?>(null)
        internal set

    /** Set when loading failed because the console's certificate no longer matches the pinned one. */
    var certificateChange by mutableStateOf<ConsoleCertificateChangedException?>(null)
        internal set
    var consoleInfo by mutableStateOf<ConsoleInfo?>(null)
        internal set
}

/** Loads the cameras for this console; loads again whenever [reloadKey] changes. */
@Composable
fun rememberCameraListState(host: String, apiKey: String, reloadKey: Int): CameraListState {
    val state = remember(host, apiKey) { CameraListState(ProtectApiClient(host, apiKey)) }
    LaunchedEffect(state, reloadKey) {
        state.loading = true
        state.error = null
        state.certificateChange = null
        try {
            // The console's name is a nice-to-have: never let it block or fail the camera list.
            state.api.fetchConsoleInfo()?.let { state.consoleInfo = it }
            state.cameras = state.api.fetchCameras()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Always one of the app's own fixed sentences, never the raw error text.
            state.error = SafeErrors.userText(e)
            state.certificateChange = findCertificateChange(e)
            ConsoleHttp.logFailure("Couldn't load cameras", e)
        }
        state.loading = false
    }
    return state
}

/** Where a camera grid was left: kept above the sections so focus and scroll survive tab switches. */
@Stable
class CameraGridUi {
    var lastFocused by mutableIntStateOf(0)
    val gridState = LazyGridState()
}

/**
 * The Cameras section: the camera grid, and under it one line of key hints, anything the user
 * should switch on in Protect for live video, and Refresh.
 */
@Composable
fun CamerasScreen(
    consoleName: String?,
    state: CameraListState,
    settings: AppSettings,
    network: NetworkState,
    ui: CameraGridUi,
    focus: ContentFocus,
    onOpenCamera: (Int) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onReviewCertificate: (ConsoleCertificateChangedException) -> Unit,
) {
    val cameras = state.cameras
    val consoleDevice = network.snapshot?.console?.takeIf { settings.showNetwork && network.status is NetworkStatus.Ok }
    val busyCpu = consoleDevice?.stats?.cpuPct?.takeIf {
        network.issues.any { i -> i.kind == IssueKind.CPU_HIGH && i.deviceId != null && i.deviceId == consoleDevice.id }
    }
    val listShown = !state.loading && state.error == null && cameras.isNotEmpty()

    Column(modifier = Modifier.fillMaxSize()) {
        CameraArea(
            consoleName = consoleName,
            state = state,
            settings = settings,
            ui = ui,
            focus = focus,
            onOpenCamera = onOpenCamera,
            onRetry = onRefresh,
            onOpenSettings = onOpenSettings,
            onReviewCertificate = onReviewCertificate,
            modifier = Modifier.fillMaxWidth().weight(1f),
            spacing = Tv.Space4,
        )
        if (listShown) {
            // As slim as the Refresh button allows, so the tiles keep as much height as they can.
            Spacer(Modifier.height(Tv.Space2))
            Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                TvText("OK: full screen · Menu: sections", Tv.Small)
                // Protect TV never changes Protect settings, so it says what to switch on there.
                val liveGridActive = settings.liveGrid && cameras.size <= AppSettings.MAX_LIVE_GRID_CAMERAS
                val hints = cameraFooterHints(
                    rtspOffNames = cameras.filter { it.rtspOff }.map { it.name },
                    highOnlyNames = if (liveGridActive) cameras.filter { it.highOnly }.map { it.name } else emptyList(),
                    snapshotSeconds = settings.snapshotSeconds,
                    busyCpuPct = busyCpu?.roundToInt(),
                )
                // Every note that applies: one fits on a line; more go on two lines a size smaller.
                TvText(
                    hints.joinToString(" · "),
                    if (hints.size > 1) Tv.Caption else Tv.Small,
                    color = if (busyCpu != null && hints.size == 1) Tv.Warning else Tv.TextDim,
                    align = TextAlign.End,
                    maxLines = if (hints.size > 1) 2 else 1,
                    modifier = Modifier.weight(1f).padding(horizontal = Tv.Space5),
                )
                // Kept clear of the focus growth so the ring stays inside the safe margin.
                TvButton("Refresh", onClick = onRefresh, compact = true, modifier = Modifier.padding(end = Tv.Space2))
            }
        }
    }
}

/**
 * The camera grid with its loading, error and empty states. Used by the Cameras section and, at
 * a little over half the width, by the Wall. OK on a tile calls [onOpenCamera] with the camera's index.
 *
 * @param emptySlots fill the last row with dashed "Empty slot" placeholders (the Wall).
 * @param wallTiles the Wall's smaller name bar, for its narrower tiles beside the rail.
 */
@Composable
fun CameraArea(
    consoleName: String?,
    state: CameraListState,
    settings: AppSettings,
    ui: CameraGridUi,
    focus: ContentFocus,
    onOpenCamera: (Int) -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onReviewCertificate: (ConsoleCertificateChangedException) -> Unit,
    modifier: Modifier = Modifier,
    spacing: Dp = Tv.Space4,
    emptySlots: Boolean = false,
    wallTiles: Boolean = false,
) {
    val cameras = state.cameras
    val console = consoleName ?: state.api.host.ifEmpty { "the console" }
    // A certificate mismatch met after the list was loaded (by a snapshot, or by an encrypted
    // live tile) never reaches the list's own error state, so it is picked up here: the grid is
    // replaced by the same panel, which also stops every tile from retrying the refused handshake.
    val certificateAlert by ConsoleHttp.certificateAlert.collectAsState()
    val liveChange = consoleCertificateChange(certificateAlert, state.api.host, includeStream = settings.useRtsps)
    val error = state.error ?: liveChange?.let { SafeErrors.CERT_CHANGED }
    val retry: () -> Unit = {
        // Drop the alert so the grid's connections are really tried again; a mismatch that is
        // still there raises it again at once.
        liveChange?.let { ConsoleHttp.dismissAlert(it) }
        onRetry()
    }
    // Unattended wall: look again by itself once a minute, in case the pinned certificate is back
    // (the mismatch may have been another device answering briefly at the console's address).
    val listChange = state.certificateChange
    val currentOnRetry by rememberUpdatedState(onRetry)
    if (!state.loading && listChange != null) {
        // The list itself failed to load: load it again.
        LaunchedEffect(listChange) {
            delay(CERTIFICATE_RECHECK_MS * 2)
            ConsoleHttp.dismissAlert(listChange)
            currentOnRetry()
        }
    } else if (!state.loading && state.error == null && liveChange != null) {
        // The list is fine; bring the tiles back. A mismatch that is still there raises the alert again.
        LaunchedEffect(liveChange) {
            delay(CERTIFICATE_RECHECK_MS * 2)
            ConsoleHttp.dismissAlert(liveChange)
        }
    }
    Box(modifier) {
        when {
            // A still panel with a stepped bar: no spinner anywhere in the app.
            state.loading -> StatePanel(
                title = "Connecting to $console",
                body = "Reading the camera list.",
                progressStep = 1,
            )

            error != null -> {
                val change = state.certificateChange ?: liveChange
                val first = remember { FocusRequester() }
                ContentEntry(focus, "camera-error") { first.requestFocus() }
                StatePanel(
                    title = if (change != null) "Console identity changed" else "Couldn't load cameras",
                    glyph = if (change != null) Glyph.SHIELD else null,
                    glyphColor = Tv.AccentText,
                    body = error,
                    detail = if (change != null) "Cameras stay paused until you review the new certificate." else null,
                ) {
                    if (change != null) {
                        // The pinned certificate no longer matches. Only the user can decide to accept the new one.
                        TvButton("Review certificate", primary = true, onClick = { onReviewCertificate(change) }, focusRequester = first)
                        TvButton("Try again", onClick = retry)
                    } else {
                        TvButton("Try again", primary = true, onClick = onRetry, focusRequester = first)
                    }
                    TvButton("Open Settings", onClick = onOpenSettings)
                }
            }

            cameras.isEmpty() -> {
                val first = remember { FocusRequester() }
                ContentEntry(focus, "camera-empty") { first.requestFocus() }
                StatePanel(
                    title = "No cameras on $console yet",
                    glyph = Glyph.CAMERA,
                    body = "Protect TV is connected, but UniFi Protect reports no connected cameras. Cameras that are " +
                        "offline or still adopting are hidden. Adopt a camera in the Protect app, then press Check again.",
                ) {
                    TvButton("Check again", onClick = onRetry, focusRequester = first)
                }
            }

            else -> CameraGrid(
                api = state.api,
                cameras = cameras,
                settings = settings,
                ui = ui,
                focus = focus,
                onOpenCamera = onOpenCamera,
                spacing = spacing,
                emptySlots = emptySlots,
                wallTiles = wallTiles,
            )
        }
    }
}

/** The grid itself: live tiles for up to [AppSettings.MAX_LIVE_GRID_CAMERAS] cameras, snapshots otherwise. */
@Composable
fun CameraGrid(
    api: ProtectApiClient,
    cameras: List<ProtectCamera>,
    settings: AppSettings,
    ui: CameraGridUi,
    focus: ContentFocus,
    onOpenCamera: (Int) -> Unit,
    modifier: Modifier = Modifier,
    spacing: Dp = Tv.Space4,
    emptySlots: Boolean = false,
    wallTiles: Boolean = false,
) {
    val requesters = remember(cameras) { List(cameras.size) { FocusRequester() } }
    // Bring the tile that had focus last back on screen (after full screen, or a tab switch).
    LaunchedEffect(requesters) { ui.gridState.scrollToItem(ui.lastFocused.coerceIn(0, cameras.lastIndex)) }
    ContentEntry(focus, requesters) { requesters[ui.lastFocused.coerceIn(0, cameras.lastIndex)].requestFocus() }
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        // Size tiles so every row fits on screen (up to 3 rows; more than that scrolls), with the
        // column count that gives the largest tiles in this area: the Wall's camera area is much
        // narrower than the Cameras section's, and one camera gets the whole area.
        val columns = cameraGridColumns(cameras.size, maxWidth.value, maxHeight.value, spacing.value, 0f)
        val tileWidth = cameraTileWidthDp(cameras.size, columns, maxWidth.value, maxHeight.value, spacing.value, 0f).dp
        val gridWidth = minOf(maxWidth, tileWidth * columns + spacing * (columns - 1))
        // The word "Snapshot" goes only where a tile is too narrow for a name beside it (the
        // Wall with three columns); in the Cameras section the name bar is the same at every size.
        val snapshotWord = tileWidth >= 200.dp
        // The focused tile grows by 4% and carries its ring with it, so a large tile (one camera
        // filling the area) reaches further beyond its bounds than the usual focus room.
        val room = maxOf(Tv.FocusRoom, tileWidth * (9f / 16f) * 0.02f + 6.dp)
        val slots = if (emptySlots && cameras.size > 1) (columns - cameras.size % columns) % columns else 0
        // The grid reaches a little beyond its area on every side, so the focused tile's ring and
        // growth aren't clipped at the edges; the padding puts the tiles back where they belong.
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = ui.gridState,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
            contentPadding = PaddingValues(room),
            modifier = Modifier.bleed(room).width(gridWidth + room * 2).fillMaxHeight(),
        ) {
            items(cameras.size, key = { cameras[it].id }) { i ->
                CameraTile(
                    api = api,
                    camera = cameras[i],
                    cameraCount = cameras.size,
                    // Live tiles only for small setups; bigger grids always use snapshots.
                    live = settings.liveGrid && cameras.size <= AppSettings.MAX_LIVE_GRID_CAMERAS,
                    snapshotSeconds = settings.snapshotSeconds,
                    useRtsps = settings.useRtsps,
                    wallBar = wallTiles,
                    snapshotWord = snapshotWord,
                    focusRequester = requesters[i],
                    onFocused = { ui.lastFocused = i },
                    onClick = { onOpenCamera(i) },
                )
            }
            items(slots, key = { "empty-slot-$it" }) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f).dashedBorder(Tv.Line, Tv.RadiusPanel),
                    contentAlignment = Alignment.Center,
                ) {
                    TvText("Empty slot", Tv.Caption, color = Tv.TextMuted)
                }
            }
        }
    }
}

/**
 * A camera tile, 16:9: the picture, a bar along the bottom with the name and either the LIVE
 * pill or the time of the snapshot, and "RTSP OFF" at the top left when the camera can't be live.
 */
@Composable
private fun CameraTile(
    api: ProtectApiClient,
    camera: ProtectCamera,
    cameraCount: Int,
    live: Boolean,
    snapshotSeconds: Int,
    useRtsps: Boolean,
    wallBar: Boolean,
    snapshotWord: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .tvFocus(focused, FocusScale.TILE)
            .clip(Tv.PanelShape)
            .background(Tv.Tile)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        // Null if no light stream is on, or the console's stream address failed validation.
        val stream = camera.gridStream(cameraCount)?.let { api.playableUrl(it, useRtsps) }
        val isLive = live && stream != null
        var snapshotTime by remember(camera.id) { mutableStateOf<LocalTime?>(null) }
        if (isLive) {
            RtspVideoPlayer(
                url = stream,
                muted = true,
                fill = true,
                textureView = true,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            SnapshotImage(
                api = api,
                cameraId = camera.id,
                refreshSeconds = snapshotSeconds,
                onUpdated = { snapshotTime = LocalTime.now() },
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!isLive && camera.rtspOff) {
            StatusPill("RTSP OFF", PillStyle.WARNING, Modifier.align(Alignment.TopStart).padding(Tv.Space3))
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                // 72 px in the Cameras section, 64 px on the Wall's smaller tiles.
                .height(if (wallBar) 32.dp else 36.dp)
                .background(Tv.Scrim)
                .padding(horizontal = if (wallBar) Tv.Space3 else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvText(camera.name, if (wallBar) Tv.Row else Tv.CameraName, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(Tv.Space2))
            if (isLive) {
                StatusPill("LIVE", PillStyle.LIVE)
            } else {
                // The time the picture on screen was taken; on a narrow tile, without the word.
                val time = snapshotTime?.format(timeFormatter())
                if (time != null) {
                    TvText(if (snapshotWord) "Snapshot $time" else time, if (wallBar) Tv.CaptionStrong else Tv.SmallStrong, color = Tv.TextSoft)
                }
            }
        }
    }
}

/**
 * Camera snapshot refreshed every [refreshSeconds] (a user setting, default 30). Requests are
 * sequential per tile, so a slow console simply refreshes less often rather than piling up.
 */
@Composable
internal fun SnapshotImage(
    api: ProtectApiClient,
    cameraId: String,
    refreshSeconds: Int,
    onUpdated: () -> Unit,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    background: Color = Tv.Tile,
) {
    val currentOnUpdated by rememberUpdatedState(onUpdated)
    var image by remember(cameraId) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(cameraId) { mutableStateOf(false) }

    // A certificate mismatch on the console's web port pauses the refresh: repeating a refused
    // handshake every few seconds helps nobody. Whoever shows this picture explains why.
    val certificateAlert by ConsoleHttp.certificateAlert.collectAsState()
    val blockedBy = consoleCertificateChange(certificateAlert, api.host, includeStream = false)

    LaunchedEffect(api, cameraId, refreshSeconds, blockedBy) {
        if (blockedBy != null) {
            // Look once more after a while, in case the pinned certificate is back. Dropping the
            // alert restarts this effect; a mismatch that is still there raises it again.
            delay(CERTIFICATE_RECHECK_MS)
            ConsoleHttp.dismissAlert(blockedBy)
            return@LaunchedEffect
        }
        val intervalMs = refreshSeconds * 1_000L
        while (isActive) {
            val startedAt = System.currentTimeMillis()
            val bitmap = try {
                withContext(Dispatchers.IO) {
                    api.fetchSnapshot(cameraId)?.let { decodeScaled(it, targetWidth = 960) }
                }
            } catch (e: ConsoleCertificateChangedException) {
                // Not "no image": the console's identity is in question. The alert this raised
                // restarts the effect in its paused branch; should the alert already be gone
                // again, wait just as long before the next attempt.
                delay(CERTIFICATE_RECHECK_MS)
                continue
            }
            if (bitmap != null) {
                image = bitmap.asImageBitmap()
                failed = false
                currentOnUpdated()
            } else if (image == null) {
                failed = true
            }
            // Retry sooner if we have nothing to show yet; otherwise keep to the chosen interval,
            // counting the time the fetch itself took.
            val waitMs = if (image == null) minOf(5_000L, intervalMs) else intervalMs
            delay((waitMs - (System.currentTimeMillis() - startedAt)).coerceAtLeast(0L))
        }
    }

    Box(modifier.background(background), contentAlignment = Alignment.Center) {
        val current = image
        when {
            current != null -> Image(
                bitmap = current,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
            // Still words while the first picture is on its way: no spinner.
            failed -> TvText("No image", Tv.Caption, color = Tv.TextMuted)
            else -> TvText("Loading image", Tv.Caption, color = Tv.TextMuted)
        }
    }
}

/** Decodes a JPEG at roughly [targetWidth] pixels to keep memory low on FireStick. */
private fun decodeScaled(bytes: ByteArray, targetWidth: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
