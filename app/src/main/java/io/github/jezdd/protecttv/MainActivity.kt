package io.github.jezdd.protecttv

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    /** Video only plays while the app is on screen; leaving the app stops all streams. */
    private var inForeground by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A camera wall shouldn't let the TV fall asleep.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Certificate pins are persisted, so the console is recognised across restarts.
        ConsoleHttp.init(applicationContext)
        val store = SettingsStore(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Tv.AccentStrong,
                    background = Tv.Bg,
                    surface = Tv.Bg,
                    onBackground = Tv.Text,
                    onSurface = Tv.Text,
                )
            ) {
                var settings by remember { mutableStateOf(store.load()) }
                val save: (AppSettings) -> Unit = {
                    store.save(it)
                    settings = it
                }

                // All-day running: every ten minutes the whole layout moves a pixel or two (the
                // clock and badges with it), so nothing bright rests on the same pixels all day.
                // It only counts while the app is on screen.
                var burnInStep by remember { mutableLongStateOf(0L) }
                LaunchedEffect(inForeground) {
                    while (inForeground) {
                        delay(PIXEL_SHIFT_INTERVAL_MS)
                        burnInStep++
                    }
                }
                val shift = pixelShiftDp(burnInStep)

                Surface(modifier = Modifier.fillMaxSize(), color = Tv.Bg) {
                    // Inter is the app's font: every text style in Tv carries it, and anything
                    // that falls back to the ambient style gets it from here.
                    CompositionLocalProvider(LocalTextStyle provides Tv.Body, LocalBurnInStep provides burnInStep) {
                        Box(Modifier.fillMaxSize().offset { IntOffset(shift.first.dp.roundToPx(), shift.second.dp.roundToPx()) }) {
                            if (!settings.isConfigured) {
                                // First-time setup: the only screen without the tab bar.
                                SettingsScreen(initial = settings, canCancel = false, onSave = save, onCancel = {})
                            } else {
                                // Tabs, sections and the shared camera list / network monitor. It stays
                                // composed in the background so nothing is refetched on return, but
                                // shows, plays and polls nothing while inForeground is false.
                                AppRoot(settings = settings, inForeground = inForeground, onSaveSettings = save)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        inForeground = true
    }

    override fun onStop() {
        inForeground = false
        super.onStop()
    }
}
