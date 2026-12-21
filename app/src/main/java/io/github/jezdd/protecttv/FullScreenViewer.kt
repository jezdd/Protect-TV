package io.github.jezdd.protecttv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.LocalTime

/** The height of the overlay across the top of full screen, and of the gap a badge leaves below it. */
private val OverlayHeight = 62.dp

/** A chip of words over the picture: a title and up to two lines under it, on the scrim. */
@Composable
private fun PictureNotice(title: String, modifier: Modifier = Modifier, glyph: Glyph? = null, lines: List<String> = emptyList()) {
    Column(
        modifier
            .widthIn(max = 520.dp)
            .clip(Tv.PanelShape)
            .background(Tv.Scrim)
            .padding(horizontal = Tv.Space6, vertical = Tv.Space5),
        verticalArrangement = Arrangement.spacedBy(Tv.Space2),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tv.Space3)) {
            if (glyph != null) TvGlyph(glyph, Tv.AccentText, 24.dp)
            TvText(title, Tv.Title, maxLines = 2)
        }
        lines.forEach { TvText(it, Tv.Body, color = Tv.TextSoft, maxLines = 3) }
    }
}

/** "Console identity changed", why, and what OK does. Words first; the colour only supports them. */
@Composable
private fun CertificatePrompt(reason: String, modifier: Modifier = Modifier) {
    PictureNotice("Console identity changed", modifier, glyph = Glyph.SHIELD, lines = listOf(reason, "Press OK to review it."))
}

/**
 * Full-screen high-quality playback with audio. There are no focusable controls: Left/Right
 * switch camera directly, Back returns to the grid with focus on this camera's tile. The overlay
 * across the top fades out 4 s after the last key press and comes back with any key.
 */
@Composable
fun FullScreenViewer(
    api: ProtectApiClient,
    cameras: List<ProtectCamera>,
    startIndex: Int,
    useRtsps: Boolean,
    audioEnabled: Boolean,
    snapshotSeconds: Int,
    onExit: (lastIndex: Int) -> Unit,
    /** Called when the user presses OK on a "certificate changed" playback failure. */
    onReviewCertificate: ((ConsoleCertificateChangedException) -> Unit)? = null,
    /** Told which camera is showing, so the viewer can be reopened on it (e.g. after a review). */
    onIndexChange: (Int) -> Unit = {},
) {
    if (cameras.isEmpty()) {
        // The list was reloaded and came back empty: there is nothing to show here any more.
        LaunchedEffect(Unit) { onExit(0) }
        return
    }
    var storedIndex by remember { mutableIntStateOf(clampIndex(startIndex, cameras.size)) }
    // The camera list can be reloaded (and come back shorter) while this screen is open, so the
    // remembered position is clamped every time it is read.
    val index = clampIndex(storedIndex, cameras.size)
    LaunchedEffect(index) { onIndexChange(index) }
    var overlayVisible by remember { mutableStateOf(true) }
    var overlayPing by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val camera = cameras[index]
    var status by remember(camera.id) { mutableStateOf(PlayerStatus.CONNECTING) }
    // Null if RTSP is off, or the console's stream address failed validation: snapshots instead.
    val stream = camera.liveStream?.let { api.playableUrl(it, useRtsps) }
    var snapshotTime by remember(camera.id) { mutableStateOf<LocalTime?>(null) }
    // A certificate mismatch on the encrypted stream port only reaches the player as a generic
    // failure; ConsoleHttp records it so the user can be asked what to do.
    // Only an alert for this console and this stream's own port counts: a plain RTSP stream, or an
    // alert left by some other connection, must never lead to a "trust new certificate" prompt.
    val certificateAlert by ConsoleHttp.certificateAlert.collectAsState()
    val certificateChange = when {
        onReviewCertificate == null -> null
        stream != null -> streamCertificateChange(certificateAlert, api.host, stream).takeIf { status == PlayerStatus.ERROR }
        // Snapshot mode reads from the console's web port.
        else -> consoleCertificateChange(certificateAlert, api.host, includeStream = false)
    }
    // Play without audio when the mic is off, or when the stream hasn't started after a few
    // seconds (an advertised-but-silent audio track stalls the player). Changing this recreates
    // the player rather than switching tracks mid-session, which Media3's RTSP client can't handle.
    var audioOff by remember(camera.id) { mutableStateOf(!audioEnabled || !camera.hasAudio) }
    var everPlayed by remember(camera.id) { mutableStateOf(false) }
    if (status == PlayerStatus.PLAYING) everPlayed = true
    // Restarts whenever status changes, so it only fires if we stay not-playing for the whole delay.
    LaunchedEffect(camera.id, audioOff, status) {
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
            .background(Tv.Video)
            .focusRequester(focus)
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.MediaNext, Key.ChannelUp -> {
                        storedIndex = (index + 1) % cameras.size
                        overlayPing++
                        true
                    }
                    Key.DirectionLeft, Key.MediaPrevious, Key.ChannelDown -> {
                        storedIndex = (index - 1 + cameras.size) % cameras.size
                        overlayPing++
                        true
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        val change = certificateChange
                        if (change != null && onReviewCertificate != null) onReviewCertificate(change) else overlayPing++
                        true
                    }
                    Key.DirectionUp, Key.DirectionDown, Key.Menu -> {
                        overlayPing++
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        if (stream != null) {
            key(camera.id) {
                RtspVideoPlayer(
                    url = stream,
                    muted = audioOff,
                    fill = false,
                    textureView = false,
                    modifier = Modifier.fillMaxSize(),
                    onStatus = { s, _ -> status = s },
                )
            }
            when (status) {
                // Still words while the stream starts: no spinner.
                PlayerStatus.CONNECTING -> PictureNotice("Connecting to ${camera.name}", Modifier.align(Alignment.Center))
                PlayerStatus.ERROR -> if (certificateChange != null) {
                    CertificatePrompt("The console's video stream is presenting a different security certificate.", Modifier.align(Alignment.Center))
                } else {
                    PictureNotice(
                        "Can't play this stream. Trying again",
                        Modifier.align(Alignment.Center),
                        lines = listOf(
                            if (useRtsps) "Try turning off \"Encrypted streams\" in Settings."
                            else "Check the console allows RTSP on port 7447, or try \"Encrypted streams\" in Settings.",
                        ),
                    )
                }
                PlayerStatus.PLAYING -> Unit
            }
        } else {
            // No live stream: show the camera's snapshot, refreshed at the snapshot setting, with
            // an always-visible badge so it's clear this isn't live. (RTSP advice is on the grid.)
            SnapshotImage(
                api = api,
                cameraId = camera.id,
                refreshSeconds = snapshotSeconds,
                onUpdated = { snapshotTime = LocalTime.now() },
                contentScale = ContentScale.Fit,
                background = Tv.Video,
                modifier = Modifier.fillMaxSize(),
            )
            if (certificateChange != null) {
                // The picture (if any) is the last one read before the certificate changed.
                CertificatePrompt("The console is presenting a different security certificate. Pictures are paused.", Modifier.align(Alignment.Center))
            }
        }

        AnimatedVisibility(
            visible = overlayVisible,
            enter = fadeIn(tween(Tv.FadeMs)),
            exit = fadeOut(tween(Tv.FadeMs)),
            modifier = Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = Tv.SafeX, vertical = Tv.SafeY),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(OverlayHeight)
                    .clip(Tv.PanelShape)
                    .background(Tv.Scrim)
                    .padding(horizontal = Tv.Space5),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f).padding(end = Tv.Space5), verticalAlignment = Alignment.CenterVertically) {
                    TvText(camera.name, Tv.TitleLarge, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(Tv.Space4))
                    Box(Modifier.border(Tv.Stroke, Tv.LineStrong, Tv.InnerShape).padding(horizontal = 7.dp, vertical = 2.dp)) {
                        TvText("${index + 1} of ${cameras.size}", Tv.Row, color = Tv.TextSoft)
                    }
                }
                KeyCap(glyph = Glyph.CHEVRON_LEFT, onPicture = true)
                Spacer(Modifier.width(5.dp))
                KeyCap(glyph = Glyph.CHEVRON_RIGHT, onPicture = true)
                Spacer(Modifier.width(5.dp))
                TvText("Left / Right: switch camera", Tv.Body, color = Tv.TextSoft)
                Spacer(Modifier.width(14.dp))
                KeyCap("Back", onPicture = true)
                Spacer(Modifier.width(5.dp))
                TvText("grid", Tv.Body, color = Tv.TextSoft)
            }
        }

        // Drawn last so nothing dims it, and always visible while the camera isn't live (the
        // top overlay fades, this doesn't). To spare the panel it moves to the next corner every
        // ten minutes; in a top corner it sits below where the overlay appears.
        if (stream == null) {
            val corner = snapshotBadgeCorner(LocalBurnInStep.current)
            val time = snapshotTime?.format(timeFormatter(seconds = true))
            Row(
                modifier = Modifier
                    .align(
                        when (corner) {
                            0 -> Alignment.BottomStart
                            1 -> Alignment.TopStart
                            2 -> Alignment.TopEnd
                            else -> Alignment.BottomEnd
                        }
                    )
                    .padding(
                        start = Tv.SafeX,
                        end = Tv.SafeX,
                        top = Tv.SafeY + OverlayHeight + Tv.Space3,
                        bottom = Tv.SafeY,
                    )
                    .clip(Tv.PanelShape)
                    .background(Tv.Scrim)
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(
                    Modifier.height(26.dp).clip(Tv.InnerShape).background(Tv.Warning).padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    TvGlyph(Glyph.SNAPSHOT, Tv.Bg, 13.dp)
                    TvText("SNAPSHOT MODE", Tv.Pill.copy(fontSize = Tv.Body.fontSize), color = Tv.Bg)
                }
                TvText(
                    if (time != null) "Last image $time · refreshes every $snapshotSeconds s" else "Refreshes every $snapshotSeconds s",
                    Tv.Body,
                    color = Tv.TextSoft,
                )
            }
        }
    }
}
