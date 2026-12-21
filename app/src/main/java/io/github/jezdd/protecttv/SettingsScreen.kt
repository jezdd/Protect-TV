package io.github.jezdd.protecttv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Console address, API key and options. Shown with a bare header for first-time setup, and as
 * the Settings section under the tab bar afterwards (pass [focus]); this is the only screen with
 * text entry.
 *
 * The two text boxes never take focus while moving around with the D-pad (that would pop up
 * Fire TV's full-screen keyboard on the way past): each is a focusable box, and OK on the box
 * starts editing. The saved API key is never loaded into its box, so it can't be revealed from
 * this screen; leaving the box empty keeps it.
 *
 * @param focus non-null when shown as a section: the screen then takes no focus by itself while
 *   a tab has it, Down from the tab bar lands on the first option, and Back returns to the
 *   section the user came from (discarding unsaved changes, like "Discard changes").
 * @param onReviewCertificate opens the "Console identity changed" screen for a pending mismatch.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    initial: AppSettings,
    canCancel: Boolean,
    onSave: (AppSettings) -> Unit,
    onCancel: () -> Unit,
    focus: ContentFocus? = null,
    onReviewCertificate: ((ConsoleCertificateChangedException) -> Unit)? = null,
    consoleName: String? = null,
    appVersion: String? = null,
    updates: UpdateController? = null,
) {
    val embedded = focus != null
    var host by remember { mutableStateOf(initial.host) }
    // Only what is typed now. The saved key stays in storage and is never put on screen.
    var key by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    // First-time setup starts typing in the address box; otherwise a box is edited only after OK.
    var editingHost by remember { mutableStateOf(!embedded && !canCancel) }
    var editingKey by remember { mutableStateOf(false) }
    var hostFocused by remember { mutableStateOf(false) }
    var keyFocused by remember { mutableStateOf(false) }
    val hostRow = remember { FocusRequester() }
    val keyRow = remember { FocusRequester() }
    val keyField = remember { FocusRequester() }
    var liveGrid by remember { mutableStateOf(initial.liveGrid) }
    var snapshotSeconds by remember { mutableStateOf(initial.snapshotSeconds) }
    var useRtsps by remember { mutableStateOf(initial.useRtsps) }
    var audio by remember { mutableStateOf(initial.audio) }
    var showNetwork by remember { mutableStateOf(initial.showNetwork) }
    var startScreen by remember { mutableStateOf(initial.startScreen) }
    var checkUpdates by remember { mutableStateOf(initial.checkUpdates) }
    var hostError by remember { mutableStateOf<String?>(null) }
    var keyError by remember { mutableStateOf<String?>(null) }
    val firstField = remember { FocusRequester() }
    val firstSetting = remember { FocusRequester() }
    val certificateAlert by ConsoleHttp.certificateAlert.collectAsState()
    val pinned = remember(initial.host) { ConsoleHttp.pinnedFingerprint(initial.host) }
    val streamPinned = remember(initial.host) { ConsoleHttp.pinnedFingerprint(initial.host, Pins.RTSPS_PORT) }

    if (focus != null) {
        // Under the tab bar: enter on the first option.
        ContentEntry(focus, "settings") { firstSetting.requestFocus() }
        // As before the tabs existed: Back leaves Settings for the screen the user came from,
        // rather than closing the app with half-made changes.
        BackHandler { onCancel() }
    } else {
        // First-time setup starts in the IP box (its row asks for focus itself); otherwise on the first option.
        LaunchedEffect(Unit) { if (canCancel) runCatching { firstSetting.requestFocus() } }
        if (canCancel) BackHandler { onCancel() }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Tv.Bg)
            .then(if (embedded) Modifier else Modifier.padding(horizontal = Tv.SafeX, vertical = Tv.SafeY)),
    ) {
        if (!embedded) {
            // First-time setup: the same header, without sections to go to yet.
            AppHeader(consoleName = consoleName, meta = "Setup", sections = emptyList(), current = null)
            Spacer(Modifier.height(Tv.Space4))
        }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Tv.Space5)) {
            // Left: how to get a key, and what the app will and won't do with it.
            Column(
                Modifier.width(310.dp).fillMaxHeight().clip(Tv.PanelShape).background(Tv.Panel).padding(Tv.Space5),
                verticalArrangement = Arrangement.spacedBy(Tv.Space4),
            ) {
                TvLabel("CREATE AN API KEY")
                NumberedStep(
                    1,
                    "On a computer, sign in to ${consoleName ?: "your UniFi console"} in a browser (unifi.ui.com or its local address).",
                    title = "Open your console",
                )
                NumberedStep(
                    2,
                    "Go to Settings › Control Plane › Integrations and create an API key. Allow Protect and Network, read-only.",
                    title = "Create a key",
                )
                NumberedStep(
                    3,
                    "Type the console IP address and the key once with the remote. You won't need to again.",
                    title = "Enter it here",
                )
                Spacer(Modifier.weight(1f))
                Divider(Modifier.fillMaxWidth())
                TvText(
                    "Protect TV only reads data. It can't restart, block or change anything on your network or cameras.",
                    Tv.Small,
                    maxLines = 4,
                )
            }

            // Right: the form, with Save & connect fixed below it so the way to finish is always
            // on screen. The form scrolls, only as far as needed to show the focused row, and
            // reaches a little past its sides so focus rings aren't clipped.
            Column(Modifier.weight(1f).fillMaxHeight()) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides rememberNearestEdgeBringIntoView(Tv.FocusRoom)) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .bleed(Tv.FocusRoom, 0.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Tv.FocusRoom, vertical = Tv.Space2),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                // Only a mismatch on this console, still current (it is dropped once the pinned
                // certificate is presented again).
                val alert = consoleCertificateChange(certificateAlert, initial.host, includeStream = true)
                if (alert != null && onReviewCertificate != null) {
                    TvActionRow(
                        title = "Console identity changed",
                        subtitle = "The console is presenting a different security certificate. Review it before reconnecting.",
                        action = "Review",
                        onClick = { onReviewCertificate(alert) },
                    )
                }
                TvLabel("CONNECTION")
                Row(horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
                    TextEntryBox(
                        label = "CONSOLE IP ADDRESS",
                        action = "OK to edit",
                        editing = editingHost,
                        onEditingChange = { editingHost = it },
                        onFocusChange = { hostFocused = it },
                        isError = hostError != null,
                        rowRequester = hostRow,
                        fieldRequester = firstField,
                        modifier = Modifier.weight(1f),
                    ) { fieldModifier ->
                        BasicTextField(
                            value = host,
                            onValueChange = { host = it; hostError = null },
                            singleLine = true,
                            textStyle = Tv.Field,
                            cursorBrush = SolidColor(Tv.AccentText),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                            // Closing the keyboard hands focus back to the box, so the D-pad moves on from there.
                            keyboardActions = KeyboardActions(onDone = { runCatching { hostRow.requestFocus() } }),
                            modifier = fieldModifier,
                            decorationBox = { inner ->
                                if (host.isEmpty()) TvText("192.168.1.1", Tv.Field, color = Tv.TextMuted)
                                inner()
                            },
                        )
                    }
                    TextEntryBox(
                        label = "API KEY",
                        action = if (initial.apiKey.isBlank()) "OK to enter" else "OK to replace",
                        editing = editingKey,
                        onEditingChange = { editingKey = it },
                        onFocusChange = { keyFocused = it },
                        isError = keyError != null,
                        rowRequester = keyRow,
                        fieldRequester = keyField,
                        modifier = Modifier.weight(1f),
                    ) { fieldModifier ->
                        BasicTextField(
                            value = key,
                            onValueChange = { key = it; keyError = null },
                            singleLine = true,
                            textStyle = Tv.Field,
                            cursorBrush = SolidColor(Tv.AccentText),
                            // Only ever holds what is being typed now. Hidden except for the last 4
                            // characters unless "Show key while typing" is on; the password keyboard type
                            // makes Fire TV's full-screen keyboard hide it as well.
                            visualTransformation = if (showKey) VisualTransformation.None else MaskAllButLast(4),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (showKey) KeyboardType.Ascii else KeyboardType.Password,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { runCatching { keyRow.requestFocus() } }),
                            modifier = fieldModifier,
                            decorationBox = { inner ->
                                // The saved key itself is never drawn: dots, and its last four characters when it is long.
                                if (key.isEmpty()) {
                                    val saved = maskedKeyDisplay(initial.apiKey)
                                    TvText(saved ?: "Not set", Tv.Field, color = if (saved != null && !editingKey) Tv.Text else Tv.TextMuted)
                                }
                                inner()
                            },
                        )
                    }
                }
                // Fixed sentences from the validator: they never repeat what was typed.
                hostError?.let { TvText(it, Tv.Small, color = Tv.Error, maxLines = 2) }
                keyError?.let { TvText(it, Tv.Small, color = Tv.Error, maxLines = 2) }
                TvText(
                    when {
                        editingHost || editingKey -> "Press Up or Down when done."
                        key.isNotBlank() -> "New key typed. It replaces the saved key when you choose Save & connect."
                        keyFocused -> savedKeyHint(initial.apiKey) ?: "Press OK to enter the API key."
                        hostFocused -> "Press OK to change the address."
                        else -> "OK on a box starts typing. A key that is already saved is never shown."
                    },
                    Tv.Small,
                    maxLines = 2,
                )
                TvToggleRow(
                    title = "Show key while typing",
                    subtitle = "Shows the key you are typing in full",
                    checked = showKey,
                    onChange = { showKey = it },
                )

                TvLabel("DISPLAY", Modifier.padding(top = 7.dp))
                TvToggleRow(
                    title = "Live video in grid",
                    subtitle = "Off shows snapshots, easier on the stick · live plays up to ${AppSettings.MAX_LIVE_GRID_CAMERAS} cameras",
                    checked = liveGrid,
                    onChange = { liveGrid = it },
                    modifier = Modifier.focusRequester(firstSetting),
                )
                val intervals = AppSettings.SNAPSHOT_INTERVALS
                fun stepInterval(delta: Int) {
                    snapshotSeconds = intervals[Math.floorMod(intervals.indexOf(snapshotSeconds) + delta, intervals.size)]
                }
                TvCycleRow(
                    title = "Snapshot refresh",
                    subtitle = if (snapshotSeconds < 5) "When a camera isn't live · faster refresh loads the console more" else "When a camera isn't live",
                    value = snapshotIntervalLabel(snapshotSeconds),
                    onNext = { stepInterval(1) },
                    onPrevious = { stepInterval(-1) },
                )
                TvToggleRow(
                    title = "Show network status",
                    subtitle = "Off hides Wall, Network and Clients · needs a key with Network access",
                    checked = showNetwork,
                    onChange = { showNetwork = it },
                )
                TvToggleRow(
                    title = "Camera audio",
                    subtitle = "Full screen only · can make full screen slower to start",
                    checked = audio,
                    onChange = { audio = it },
                )
                TvToggleRow(
                    title = "Encrypted streams",
                    subtitle = "RTSPS from the console on port 7441 · off uses RTSP on port 7447",
                    checked = useRtsps,
                    onChange = { useRtsps = it },
                )
                TvCycleRow(
                    title = "Open at startup",
                    subtitle = if (!showNetwork && startScreen != StartScreen.CAMERAS) "Opens on Cameras while network status is off" else null,
                    value = startScreenLabel(startScreen),
                    onNext = { startScreen = nextStartScreen(startScreen) },
                    onPrevious = {
                        val all = StartScreen.entries
                        startScreen = all[Math.floorMod(startScreen.ordinal - 1, all.size)]
                    },
                )

                TvLabel("UPDATES", Modifier.padding(top = 7.dp))
                TvToggleRow(
                    title = UpdateText.TOGGLE_TITLE,
                    subtitle = UpdateText.TOGGLE_SUBTITLE,
                    checked = checkUpdates,
                    onChange = { checkUpdates = it },
                )
                if (updates != null) UpdateSettingsRows(updates)

                if (pinned != null || streamPinned != null) {
                    Row(Modifier.padding(top = 7.dp), horizontalArrangement = Arrangement.spacedBy(Tv.Space6)) {
                        if (pinned != null) Column {
                            TvText("Console certificate, first seen", Tv.Caption)
                            TvText(shortFingerprint(pinned), Tv.BodyStrong)
                        }
                        if (streamPinned != null) Column {
                            TvText("Video stream certificate, first seen", Tv.Caption)
                            TvText(shortFingerprint(streamPinned), Tv.BodyStrong)
                        }
                    }
                }
                TvText(
                    listOfNotNull(
                        appVersion?.let { "Protect TV $it" },
                        "This TV must be on the same network as the console",
                        "Needs UniFi Protect 5.3 or later",
                    ).joinToString(" · "),
                    Tv.Caption,
                    maxLines = 2,
                    modifier = Modifier.padding(top = Tv.Space1),
                )
            }
            }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(start = Tv.Space1, top = Tv.FocusRoom, bottom = Tv.Space1)) {
                    TvButton(
                        text = "Save & connect",
                        primary = true,
                        onClick = {
                            val checkedHost = ConsoleInput.validateHost(host)
                            // An empty key box keeps the saved key, but only for the same console.
                            val hostChanged = checkedHost.value != null &&
                                checkedHost.value != ConsoleInput.validateHost(initial.host).value
                            val checkedKey = chooseApiKey(key, initial.apiKey, hostChanged)
                            hostError = checkedHost.error
                            keyError = checkedKey.error
                            val cleanHost = checkedHost.value
                            val cleanKey = checkedKey.value
                            if (cleanHost != null && cleanKey != null) {
                                onSave(
                                    AppSettings(
                                        host = cleanHost,
                                        apiKey = cleanKey,
                                        liveGrid = liveGrid,
                                        snapshotSeconds = snapshotSeconds,
                                        useRtsps = useRtsps,
                                        audio = audio,
                                        showNetwork = showNetwork,
                                        startScreen = startScreen,
                                        checkUpdates = checkUpdates,
                                    )
                                )
                            }
                        },
                    )
                    if (canCancel) TvButton(text = if (embedded) "Discard changes" else "Cancel", onClick = onCancel)
                    if (hostError != null || keyError != null) {
                        TvText("Check the boxes marked above.", Tv.Small, color = Tv.Error, modifier = Modifier.align(Alignment.CenterVertically))
                    }
                }
            }
        }
    }
}

/**
 * "Console identity changed": the console presented a different certificate from the one this
 * TV pinned on first use. Cancel has focus by default, so a stray OK never trusts a certificate,
 * and Back does the same; only "Trust new certificate" replaces the pin (the caller then
 * retries). The shield is blue, not red: this is usually a routine console update.
 */
@Composable
fun ConsoleIdentityScreen(
    change: ConsoleCertificateChangedException,
    onCancel: () -> Unit,
    onTrust: (ConsoleCertificateChangedException) -> Unit,
    consoleName: String? = null,
    sections: List<Section> = emptyList(),
    current: Section? = null,
) {
    val cancel = remember { FocusRequester() }
    BackHandler(onBack = onCancel)
    LaunchedEffect(change) { runCatching { cancel.requestFocus() } }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Tv.Bg)
            .padding(horizontal = Tv.SafeX, vertical = Tv.SafeY),
    ) {
        // The header stays, so it is clear where this is; its tabs can't be reached until the choice is made.
        AppHeader(consoleName = consoleName, meta = "Not connected", sections = sections, current = current)
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .width(620.dp)
                    .clip(Tv.PanelShape)
                    .background(Tv.Panel)
                    .border(Tv.Stroke, Tv.Line, Tv.PanelShape)
                    .padding(horizontal = 28.dp, vertical = Tv.Space6),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
                    TvGlyph(Glyph.SHIELD, Tv.AccentText, 34.dp)
                    TvText("Console identity changed", Tv.TitleLarge)
                }
                val who = consoleName ?: "the console at ${change.host}"
                val where = if (change.port == Pins.HTTPS_PORT) who.replaceFirstChar { it.uppercase() } else "The video stream of $who (port ${change.port})"
                TvText(
                    "$where is showing a different security certificate from the one Protect TV saw at setup. " +
                        "This is normal after a console update, a reset or a replacement. If you did one of those, trust the new certificate. " +
                        "If you didn't, another device may be answering at this address: choose Cancel and check the console.",
                    Tv.BodyLong,
                    maxLines = 7,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Tv.Space4)) {
                    FingerprintBox("Saved at setup", shortFingerprint(change.expected), Modifier.weight(1f))
                    FingerprintBox("Seen now", shortFingerprint(change.presented), Modifier.weight(1f))
                }
                TvText(
                    "Each is the start and end of the certificate's SHA-256 fingerprint. " +
                        "You can compare \"Seen now\" with the certificate your browser shows for the console.",
                    Tv.Caption,
                    maxLines = 2,
                )
                Row(Modifier.padding(start = Tv.Space1, top = Tv.Space1), verticalAlignment = Alignment.CenterVertically) {
                    TvButton("Cancel", onClick = onCancel, focusRequester = cancel)
                    Spacer(Modifier.width(14.dp))
                    TvButton("Trust new certificate", primary = true, onClick = { onTrust(change) })
                    Spacer(Modifier.weight(1f))
                    TvText(
                        "Until you choose, cameras and network readings stay paused.",
                        Tv.Caption,
                        maxLines = 2,
                        modifier = Modifier.widthIn(max = 190.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FingerprintBox(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(Tv.InnerShape).background(Tv.Bg).padding(horizontal = Tv.Space4, vertical = Tv.FocusRoom),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        TvText(label, Tv.Caption)
        TvText(value, Tv.Field)
    }
}

/**
 * A labelled text box that the D-pad stops on as a whole: the text inside can only take focus
 * after OK on the box ([editing]), which is when the keyboard may appear. When the text loses
 * focus again, editing ends.
 */
@Composable
private fun TextEntryBox(
    label: String,
    action: String,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    isError: Boolean,
    rowRequester: FocusRequester,
    fieldRequester: FocusRequester,
    modifier: Modifier = Modifier,
    field: @Composable (Modifier) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var fieldHadFocus by remember { mutableStateOf(false) }
    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { } // let the text become focusable first
            runCatching { fieldRequester.requestFocus() }
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Tv.Space1)) {
        TvText(label, Tv.ColumnHead)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(rowRequester)
                .onFocusChanged { onFocusChange(it.hasFocus) }
                // While typing, the ring stays on the box the text belongs to.
                .tvFocus(focused || editing, FocusScale.ROW)
                .height(38.dp)
                .clip(Tv.PanelShape)
                .background(if (focused || editing) Tv.FocusFill else Tv.Bg)
                .border(Tv.Stroke, if (isError) Tv.Error else Tv.LineStrong, Tv.PanelShape)
                .clickable(interactionSource = interaction, indication = null) { onEditingChange(true) }
                .padding(horizontal = Tv.Space4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                field(
                    Modifier
                        .fillMaxWidth()
                        .focusProperties { canFocus = editing }
                        .focusRequester(fieldRequester)
                        .onFocusChanged {
                            if (it.isFocused) {
                                fieldHadFocus = true
                            } else if (fieldHadFocus) {
                                fieldHadFocus = false
                                onEditingChange(false)
                            }
                        }
                )
            }
            if (!editing) {
                Spacer(Modifier.width(Tv.Space3))
                TvText(action, Tv.Caption)
            }
        }
    }
}

/** Shows a secret as dots except its last [visible] characters, e.g. "••••••••••CL_8". */
private class MaskAllButLast(private val visible: Int) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        // One masked character per original character, so cursor offsets map 1:1.
        return TransformedText(AnnotatedString(maskKey(text.text, visible)), OffsetMapping.Identity)
    }

    override fun equals(other: Any?): Boolean = other is MaskAllButLast && other.visible == visible
    override fun hashCode(): Int = visible
}
