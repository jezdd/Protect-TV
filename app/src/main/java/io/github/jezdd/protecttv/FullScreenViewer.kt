package io.github.jezdd.protecttv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Full-screen high-quality playback with audio. Left/Right switches camera, Back returns to the grid. */
@Composable
fun FullScreenViewer(
    api: ProtectApiClient,
    cameras: List<ProtectCamera>,
    startIndex: Int,
    useRtsps: Boolean,
    audioEnabled: Boolean,
    snapshotSeconds: Int,
    onExit: (lastIndex: Int) -> Unit,
) {
    var index by remember { mutableIntStateOf(startIndex.coerceIn(0, cameras.lastIndex)) }
    var overlayVisible by remember { mutableStateOf(true) }
    var overlayPing by remember { mutableIntStateOf(0) }
    var status by remember(index) { mutableStateOf(PlayerStatus.CONNECTING) }
    val focus = remember { FocusRequester() }
    val camera = cameras[index]
    // Play without audio when the mic is off, or when the stream hasn't started after a few
    // seconds (an advertised-but-silent audio track stalls the player). Changing this recreates
    // the player rather than switching tracks mid-session, which Media3's RTSP client can't handle.
    var audioOff by remember(index) { mutableStateOf(!audioEnabled || !camera.hasAudio) }
    var everPlayed by remember(index) { mutableStateOf(false) }
    if (status == PlayerStatus.PLAYING) everPlayed = true
    // Restarts whenever status changes, so it only fires if we stay not-playing for the whole delay.
    LaunchedEffect(index, audioOff, status) {
        if (!audioOff && status != PlayerStatus.PLAYING) {
            delay(if (everPlayed) 8_000 else 6_000)
            audioOff = true
        }
    }

    BackHandler { onExit(index) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(overlayPing) {
        overlayVisible = true
        delay(4_000)
        overlayVisible = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.MediaNext, Key.ChannelUp -> {
                        index = (index + 1) % cameras.size
                        overlayPing++
                        true
                    }
                    Key.DirectionLeft, Key.MediaPrevious, Key.ChannelDown -> {
                        index = (index - 1 + cameras.size) % cameras.size
                        overlayPing++
                        true
                    }
                    Key.DirectionUp, Key.DirectionDown, Key.DirectionCenter, Key.Enter, Key.Menu -> {
                        overlayPing++
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        val stream = camera.liveStream
        if (stream != null) {
            key(camera.id) {
                RtspVideoPlayer(
                    url = api.playableUrl(stream, useRtsps),
                    muted = audioOff,
                    fill = false,
                    textureView = false,
                    modifier = Modifier.fillMaxSize(),
                    onStatus = { s, _ -> status = s },
                )
            }
            when (status) {
                PlayerStatus.CONNECTING -> CircularProgressIndicator(
                    color = TvColors.Accent,
                    modifier = Modifier.align(Alignment.Center),
                )
                PlayerStatus.ERROR -> Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Can't play this stream. Retrying…", color = Color.White, fontSize = 20.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (useRtsps) "Try turning off \"Encrypted stream (RTSPS)\" in Settings."
                        else "Check the console allows RTSP on port 7447, or try \"Encrypted stream (RTSPS)\" in Settings.",
                        color = TvColors.TextDim, fontSize = 15.sp,
                    )
                }
                PlayerStatus.PLAYING -> Unit
            }
        } else {
            // No live stream: show the camera's snapshot, with what the user can do about it.
            SnapshotImage(
                api = api,
                cameraId = camera.id,
                refreshSeconds = snapshotSeconds,
                onUpdated = {},
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.8f))
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (camera.streamsChecked) {
                    Text("RTSP is off for this camera", color = TvColors.Warning, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "To watch live: UniFi Protect → this camera → Settings → Advanced → turn on RTSP (High is enough).",
                        color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Then press Back and choose Refresh. Protect TV never changes your Protect settings.",
                        color = TvColors.TextDim, fontSize = 15.sp, textAlign = TextAlign.Center,
                    )
                } else {
                    Text("Couldn't check this camera's streams", color = TvColors.Warning, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Text("Press Back and choose Refresh to try again.", color = Color.White, fontSize = 16.sp)
                }
            }
        }

        AnimatedVisibility(
            visible = overlayVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)))
                    .padding(horizontal = 40.dp, vertical = 28.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(camera.name, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${index + 1} of ${cameras.size}   ·   ◀ ▶ switch camera   ·   Back for grid",
                        color = Color.White.copy(alpha = 0.75f), fontSize = 15.sp,
                    )
                }
                Clock()
            }
        }
    }
}
