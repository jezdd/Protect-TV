package io.github.jezdd.protecttv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// The update flow's pieces for the screens: one controller for the whole app and two rows for
// Settings (the on/off switch itself is an ordinary toggle in the form). The words come from UpdateText.

/**
 * The app's update controller. Create it once, above the tabs, and pass it down. While
 * [inForeground] it looks once a minute whether the daily check is due, and only if [autoCheck]
 * is on; nothing runs in the background.
 */
@Composable
fun rememberUpdateController(inForeground: Boolean, autoCheck: Boolean): UpdateController {
    val context = LocalContext.current.applicationContext
    val controller = remember {
        val version = AndroidUpdatePlatform(context).installedVersionName
        UpdateController(AndroidUpdatePlatform(context), PrefsUpdateStore(context), GithubUpdateSource(version))
    }
    DisposableEffect(controller) { onDispose { controller.close() } }
    val auto by rememberUpdatedState(autoCheck)
    LaunchedEffect(controller, inForeground) {
        while (inForeground) {
            withContext(Dispatchers.IO) { controller.tick(auto) }
            delay(60_000)
        }
    }
    return controller
}

/**
 * The Settings rows: "Check now" always, and "Update available (x.y.z)" below it when the last
 * check found a newer version (OK downloads, verifies and opens the system installer).
 */
@Composable
fun UpdateSettingsRows(controller: UpdateController, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsState()
    val now = rememberNowMs(60_000L)
    TvActionRow(
        title = UpdateText.CHECK_TITLE,
        subtitle = UpdateText.checkSubtitle(state, now),
        action = UpdateText.checkAction(state) ?: "",
        onClick = { if (UpdateText.checkAction(state) != null) controller.checkNow() },
        modifier = modifier,
    )
    val available = UpdateText.availableTitle(state)
    if (available != null) {
        TvActionRow(
            title = available,
            subtitle = UpdateText.availableSubtitle(state),
            action = UpdateText.availableAction(state) ?: "",
            onClick = { if (UpdateText.availableAction(state) != null) controller.install() },
            modifier = modifier,
        )
    }
}
