package io.github.jezdd.protecttv

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {

    /** Video only plays while the app is on screen; leaving the app stops all streams. */
    private var inForeground by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A camera wall shouldn't let the TV fall asleep.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val store = SettingsStore(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = TvColors.Accent,
                    background = TvColors.Background,
                    surface = TvColors.Background,
                )
            ) {
                var settings by remember { mutableStateOf(store.load()) }
                var editing by remember { mutableStateOf(!settings.isConfigured) }

                Surface(modifier = Modifier.fillMaxSize(), color = TvColors.Background) {
                    when {
                        editing -> SettingsScreen(
                            initial = settings,
                            canCancel = settings.isConfigured,
                            onSave = {
                                store.save(it)
                                settings = it
                                editing = false
                            },
                            onCancel = { editing = false },
                        )
                        !inForeground -> Box(Modifier.fillMaxSize().background(TvColors.Background))
                        else -> DashboardScreen(settings = settings, onOpenSettings = { editing = true })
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
