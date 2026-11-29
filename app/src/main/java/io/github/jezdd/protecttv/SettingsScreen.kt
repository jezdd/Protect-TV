package io.github.jezdd.protecttv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SettingsScreen(
    initial: AppSettings,
    canCancel: Boolean,
    onSave: (AppSettings) -> Unit,
    onCancel: () -> Unit,
) {
    var host by remember { mutableStateOf(initial.host) }
    var key by remember { mutableStateOf(initial.apiKey) }
    var liveGrid by remember { mutableStateOf(initial.liveGrid) }
    var useRtsps by remember { mutableStateOf(initial.useRtsps) }
    var audio by remember { mutableStateOf(initial.audio) }
    var error by remember { mutableStateOf<String?>(null) }
    val firstField = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { firstField.requestFocus() } }
    if (canCancel) BackHandler { onCancel() }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = TvColors.Accent,
        focusedLabelColor = TvColors.Accent,
        cursorColor = TvColors.Accent,
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
    )

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 64.dp, vertical = 40.dp),
    ) {
        // Left: what this is and how to get a key.
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().padding(end = 48.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Protect TV", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold)
            Text("Live view for your UniFi Protect cameras", color = TvColors.TextDim, fontSize = 18.sp)
            Spacer(Modifier.height(36.dp))
            Text("How to get an API key", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            SetupStep(1, "Open your UniFi console in a web browser")
            SetupStep(2, "Go to Settings → Control Plane → Integrations")
            SetupStep(3, "Create an API key and enter it here")
            Spacer(Modifier.height(20.dp))
            Text(
                "This TV must be on the same network as the console. Requires UniFi Protect 5.3 or later.",
                color = TvColors.TextDim, fontSize = 14.sp,
            )
        }

        // Right: the form.
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it; error = null },
                label = { Text("Console IP address") },
                placeholder = { Text("192.168.1.1") },
                singleLine = true,
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().focusRequester(firstField),
            )
            OutlinedTextField(
                value = key,
                onValueChange = { key = it; error = null },
                label = { Text("API key") },
                singleLine = true,
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            TvToggleRow(
                title = "Live video in grid",
                subtitle = "Plays every tile live. Uses more power; best with 4 cameras or fewer. Off shows a snapshot that refreshes every 30 seconds.",
                checked = liveGrid,
                onChange = { liveGrid = it },
            )
            TvToggleRow(
                title = "Camera audio in full screen",
                subtitle = "Plays sound from cameras with their microphone on. Can make full screen slower to start.",
                checked = audio,
                onChange = { audio = it },
            )
            TvToggleRow(
                title = "Encrypted stream (RTSPS)",
                subtitle = "Off uses the console's standard RTSP port 7447, which works on most devices.",
                checked = useRtsps,
                onChange = { useRtsps = it },
            )
            error?.let { Text(it, color = TvColors.Error, fontSize = 15.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvButton(
                    text = "Save & connect",
                    primary = true,
                    onClick = {
                        if (host.isBlank() || key.isBlank()) {
                            error = "Enter both the console IP address and the API key."
                        } else {
                            onSave(AppSettings(host.trim(), key.trim(), liveGrid, useRtsps, audio))
                        }
                    },
                )
                if (canCancel) TvButton(text = "Cancel", onClick = onCancel)
            }
        }
    }
}

@Composable
private fun SetupStep(number: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 5.dp)) {
        Box(
            modifier = Modifier.size(26.dp).clip(CircleShape).background(TvColors.Accent),
            contentAlignment = Alignment.Center,
        ) {
            Text("$number", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Text(text, color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
    }
}
