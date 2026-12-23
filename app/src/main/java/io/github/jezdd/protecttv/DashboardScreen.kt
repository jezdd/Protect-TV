package io.github.jezdd.protecttv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.DateFormat
import android.util.Log
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
fun DashboardScreen(settings: AppSettings, onOpenSettings: () -> Unit) {
    val api = remember(settings) { ProtectApiClient(settings.host, settings.apiKey) }
    var cameras by remember { mutableStateOf<List<ProtectCamera>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var fullScreenIndex by remember { mutableStateOf<Int?>(null) }
    var lastFocused by remember { mutableIntStateOf(0) }
    val gridState = rememberLazyGridState()
    var consoleInfo by remember(api) { mutableStateOf<ConsoleInfo?>(null) }
    val serverName = consoleInfo?.name
    var consoleStats by remember(api) { mutableStateOf<ConsoleStats?>(null) }
    var consoleBusy by remember(api) { mutableStateOf(false) }
    val context = LocalContext.current
    val appVersion = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }

    LaunchedEffect(api, reloadKey) {
        loading = true
        error = null
        try {
            // The console's name is a nice-to-have: never let it block or fail the camera list.
            api.fetchConsoleInfo()?.let { consoleInfo = it }
            cameras = api.fetchCameras()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = (e as? ProtectApiException)?.message ?: "Couldn't connect to UniFi Protect."
        }
        loading = false
    }

    val index = fullScreenIndex
    if (index != null && cameras.isNotEmpty()) {
        FullScreenViewer(
            api = api,
            cameras = cameras,
            startIndex = index,
            useRtsps = settings.useRtsps,
            audioEnabled = settings.audio,
            snapshotSeconds = settings.snapshotSeconds,
            onExit = { last ->
                lastFocused = last
                fullScreenIndex = null
            },
        )
        return
    }

    // Console CPU / memory / uptime, read every 30 s while the grid is on screen (this effect is
    // left behind when full screen opens, which stops it). Read-only GETs to the Network API.
    if (settings.showConsoleStatus && !loading && error == null) {
        LaunchedEffect(api, consoleInfo?.mac) {
            var ref: NetworkDeviceRef? = null
            var lastOk = System.currentTimeMillis()
            var highCpuReadings = 0
            while (isActive) {
                try {
                    val found = ref ?: api.findConsoleInNetwork(consoleInfo?.mac)
                    if (found == null) {
                        Log.i("ProtectTV", "Console not found in the Network API; status hidden")
                        consoleStats = null
                        return@LaunchedEffect
                    }
                    ref = found
                    val stats = api.fetchConsoleStats(found)
                    consoleStats = stats
                    lastOk = System.currentTimeMillis()
                    highCpuReadings = if ((stats.cpuPct ?: 0.0) >= CPU_BUSY_PCT) highCpuReadings + 1 else 0
                    consoleBusy = highCpuReadings >= 2
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NetworkApiUnavailable) {
                    Log.i("ProtectTV", "No Network API access (${e.message}); console status hidden")
                    consoleStats = null
                    consoleBusy = false
                    return@LaunchedEffect
                } catch (e: Exception) {
                    Log.w("ProtectTV", "Console status read failed: ${e.message}")
                    // Keep the last reading for a while; hide it if the console stays unreachable.
                    if (System.currentTimeMillis() - lastOk > STATUS_STALE_MS) {
                        consoleStats = null
                        consoleBusy = false
                    }
                }
                delay(STATUS_REFRESH_MS)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 40.dp, vertical = 28.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row {
                    Text(
                        "Protect TV",
                        color = Color.White,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.alignByBaseline(),
                    )
                    if (appVersion != null) {
                        Text(
                            "v$appVersion",
                            color = TvColors.TextDim,
                            fontSize = 15.sp,
                            modifier = Modifier.alignByBaseline().padding(start = 10.dp),
                        )
                    }
                }
                // e.g. "Home NVR · 3 cameras · 192.168.1.1"
                val cameraCount = if (loading) null else "${cameras.size} camera${if (cameras.size == 1) "" else "s"}"
                val subtitle = listOfNotNull(serverName, cameraCount, api.host).joinToString("  ·  ")
                Text(subtitle, color = TvColors.TextDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val stats = if (settings.showConsoleStatus) consoleStats else null
                if (stats != null) Text(
                    buildAnnotatedString {
                        append("Console")
                        stats.cpuPct?.let {
                            append("  ·  ")
                            withStyle(SpanStyle(color = if (consoleBusy) TvColors.Warning else TvColors.TextDim)) {
                                append("CPU ${it.roundToInt()}%")
                            }
                        }
                        stats.memPct?.let {
                            append("  ·  ")
                            withStyle(SpanStyle(color = if (it >= MEM_HIGH_PCT) TvColors.Warning else TvColors.TextDim)) {
                                append("Mem ${it.roundToInt()}%")
                            }
                        }
                        stats.uptimeSec?.let { append("  ·  Up ${formatUptime(it)}") }
                    },
                    color = TvColors.TextDim,
                    fontSize = 14.sp,
                )
                if (!loading && error == null) {
                    // Protect TV never changes Protect settings, so tell the user what to switch on themselves.
                    val liveGridActive = settings.liveGrid && cameras.size <= AppSettings.MAX_LIVE_GRID_CAMERAS
                    val offCount = cameras.count { it.rtspOff }
                    val highOnlyCount = if (liveGridActive) cameras.count { it.highOnly } else 0
                    val busyCpu = consoleStats?.cpuPct?.takeIf { settings.showConsoleStatus && consoleBusy }
                    val hints = listOfNotNull(
                        busyCpu?.let { "Console busy (CPU ${it.roundToInt()}%) – live video may stutter" },
                        if (offCount > 0) "${cameraWord(offCount)} RTSP off – turn it on in UniFi Protect for live video" else null,
                        if (highOnlyCount > 0) "${cameraWord(highOnlyCount)} only High quality on – turn on Medium in Protect for live video in the grid" else null,
                    )
                    hints.forEach { Text(it, color = TvColors.Warning, fontSize = 14.sp) }
                }
            }
            Spacer(Modifier.width(24.dp))
            Clock()
            Spacer(Modifier.width(28.dp))
            TvButton("Refresh", onClick = { reloadKey++ })
            Spacer(Modifier.width(12.dp))
            TvButton("Settings", onClick = onOpenSettings)
        }
        Spacer(Modifier.height(20.dp))

        when {
            loading -> CenterMessage {
                CircularProgressIndicator(color = TvColors.Accent)
                Spacer(Modifier.height(16.dp))
                Text("Connecting to ${api.host}…", color = TvColors.TextDim, fontSize = 16.sp)
            }

            error != null -> CenterMessage {
                Text("Couldn't load cameras", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(error.orEmpty(), color = TvColors.Error, fontSize = 16.sp)
                Spacer(Modifier.height(24.dp))
                val retry = remember { FocusRequester() }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvButton("Try again", primary = true, onClick = { reloadKey++ }, focusRequester = retry)
                    TvButton("Change IP / API key", onClick = onOpenSettings)
                }
                LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
            }

            cameras.isEmpty() -> CenterMessage {
                Text("No connected cameras found", color = Color.White, fontSize = 22.sp)
                Spacer(Modifier.height(8.dp))
                Text("Cameras that are offline or still adopting are hidden.", color = TvColors.TextDim, fontSize = 16.sp)
            }

            else -> {
                val columns = if (cameras.size <= 4) 2 else 3
                val requesters = remember(cameras) { List(cameras.size) { FocusRequester() } }
                LaunchedEffect(requesters) {
                    val target = lastFocused.coerceIn(0, cameras.lastIndex)
                    gridState.scrollToItem(target)
                    delay(100)
                    runCatching { requesters[target].requestFocus() }
                }
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                // Size tiles so every row fits on screen (up to 3 rows; more than that scrolls).
                val spacing = 16.dp
                val pad = 8.dp
                val rows = ((cameras.size + columns - 1) / columns).coerceIn(1, 3)
                val tileHeight = (maxHeight - pad * 2 - spacing * (rows - 1)) / rows
                val gridWidth = minOf(
                    maxWidth,
                    tileHeight * (16f / 9f) * columns + spacing * (columns - 1) + pad * 2,
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                    verticalArrangement = Arrangement.spacedBy(spacing),
                    contentPadding = PaddingValues(pad),
                    modifier = Modifier.width(gridWidth).fillMaxHeight(),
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
                            focusRequester = requesters[i],
                            onFocused = { lastFocused = i },
                            onClick = { fullScreenIndex = i },
                        )
                    }
                }
                }
            }
        }
    }
}

private const val CPU_BUSY_PCT = 85.0          // two readings in a row (~1 min) at or above this -> "busy"
private const val MEM_HIGH_PCT = 90.0
private const val STATUS_REFRESH_MS = 30_000L
private const val STATUS_STALE_MS = 120_000L   // hide the status if no reading for this long

/** "2d 13h", "5h 12m" or "7m". */
private fun formatUptime(seconds: Long): String {
    val days = seconds / 86_400
    val hours = (seconds % 86_400) / 3_600
    val minutes = (seconds % 3_600) / 60
    return when {
        days > 0 -> "${days}d ${hours}h"
        hours > 0 -> "${hours}h ${minutes}m"
        else -> "${minutes}m"
    }
}

/** "1 camera has" / "2 cameras have". */
private fun cameraWord(count: Int) = if (count == 1) "1 camera has" else "$count cameras have"

@Composable
private fun CenterMessage(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}

@Composable
private fun CameraTile(
    api: ProtectApiClient,
    camera: ProtectCamera,
    cameraCount: Int,
    live: Boolean,
    snapshotSeconds: Int,
    useRtsps: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, label = "tileScale")
    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .focusRequester(focusRequester)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clip(shape)
            .background(Color.Black)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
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

        // Top-left badges: "LIVE" for live video, otherwise the time of the last snapshot,
        // plus "RTSP OFF" when the camera has no stream switched on in Protect.
        Row(
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isLive) {
                TileBadge("LIVE", TvColors.Live)
            } else {
                if (camera.rtspOff) TileBadge("RTSP OFF", TvColors.Warning, textColor = Color.Black)
                snapshotTime?.let { TileBadge(it.format(timeFormatter()), Color.Black.copy(alpha = 0.6f)) }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                camera.name,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Focus ring drawn on top of the video.
        Box(
            Modifier.fillMaxSize().border(
                width = if (focused) 3.dp else 1.dp,
                color = if (focused) TvColors.Accent else Color.White.copy(alpha = 0.08f),
                shape = shape,
            )
        )
    }
}

@Composable
private fun TileBadge(text: String, color: Color, modifier: Modifier = Modifier, textColor: Color = Color.White) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(text, color = textColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
    }
}

@Composable
internal fun timeFormatter(): DateTimeFormatter {
    val context = LocalContext.current
    return remember {
        DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a")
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
) {
    val currentOnUpdated by rememberUpdatedState(onUpdated)
    var image by remember(cameraId) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(cameraId) { mutableStateOf(false) }

    LaunchedEffect(api, cameraId, refreshSeconds) {
        val intervalMs = refreshSeconds * 1_000L
        while (isActive) {
            val startedAt = System.currentTimeMillis()
            val bitmap = withContext(Dispatchers.IO) {
                api.fetchSnapshot(cameraId)?.let { decodeScaled(it, targetWidth = 960) }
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

    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val current = image
        when {
            current != null -> Image(
                bitmap = current,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
            failed -> Text("No image", color = TvColors.TextDim, fontSize = 14.sp)
            else -> CircularProgressIndicator(color = TvColors.Accent, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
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
