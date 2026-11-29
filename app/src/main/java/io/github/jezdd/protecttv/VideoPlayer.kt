package io.github.jezdd.protecttv

import android.net.Uri
import android.util.Log
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

enum class PlayerStatus { CONNECTING, PLAYING, ERROR }

/**
 * Low-latency RTSP(S) player. Reconnects automatically if the stream drops.
 *
 * @param fill crop to fill the frame (grid tiles) instead of letterboxing (full screen).
 * @param textureView use a TextureView so the video respects rounded corners and focus scaling.
 */
@OptIn(UnstableApi::class)
@Composable
fun RtspVideoPlayer(
    url: String,
    muted: Boolean,
    fill: Boolean,
    textureView: Boolean,
    modifier: Modifier = Modifier,
    onStatus: (PlayerStatus, String?) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val currentOnStatus by rememberUpdatedState(onStatus)
    var retryCount by remember(url) { mutableIntStateOf(0) }

    val player = remember(url, muted) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(500, 2_000, 250, 500)
            .build()
        ExoPlayer.Builder(context).setLoadControl(loadControl).build().apply {
            volume = if (muted) 0f else 1f
            // Must be set BEFORE prepare(): changing track selection while the RTSP session is
            // being set up makes Media3 send a second SETUP mid-PLAY, which crashes RtspClient.
            // Muted tiles skip audio entirely, which also saves decoding on FireStick hardware.
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
                .build()
        }
    }

    DisposableEffect(player) {
        val factory = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setTimeoutMs(10_000)
        if (url.startsWith("rtsps", ignoreCase = true)) {
            factory.setSocketFactory(SslHelper.sslSocketFactory)
        }
        val source = factory.createMediaSource(MediaItem.fromUri(Uri.parse(url)))

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        Log.i("ProtectTV", "Playing (muted=$muted)")
                        currentOnStatus(PlayerStatus.PLAYING, null)
                    }
                    Player.STATE_BUFFERING -> {
                        Log.i("ProtectTV", "Buffering (muted=$muted)")
                        currentOnStatus(PlayerStatus.CONNECTING, null)
                    }
                    Player.STATE_ENDED -> retryCount++ // live stream dropped: reconnect
                    else -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0) {
                    Log.i("ProtectTV", "Video ${videoSize.width}x${videoSize.height} (muted=$muted)")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w("ProtectTV", "Playback error: ${error.errorCodeName}", error)
                currentOnStatus(PlayerStatus.ERROR, error.errorCodeName)
                retryCount++
            }
        }
        player.addListener(listener)
        player.setMediaSource(source)
        player.playWhenReady = true
        player.prepare()

        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player, retryCount) {
        if (retryCount > 0) {
            delay(3_000)
            player.prepare()
        }
    }

    AndroidView(
        factory = { ctx ->
            val layout = if (textureView) R.layout.player_texture else R.layout.player_surface
            (LayoutInflater.from(ctx).inflate(layout, null, false) as PlayerView).apply {
                isFocusable = false
                isFocusableInTouchMode = false
                setKeepContentOnPlayerReset(true)
            }
        },
        update = { view ->
            view.player = player
            view.resizeMode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        },
        onRelease = { view -> view.player = null },
        modifier = modifier,
    )
}
