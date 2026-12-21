package io.github.jezdd.protecttv

import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// The design's components, each in its default and focused state. Focus always looks the same:
// see Modifier.tvFocus in Theme.kt.

/**
 * Links the tab bar and the section below it. The tab bar never moves focus by itself: Down on
 * a tab calls [enterContent], which focuses whatever the section registered (normally the item
 * that had focus last), and sections only take focus on their own while no tab has it.
 */
@Stable
class ContentFocus {
    /** True while a tab has focus. Plain field: read in event handlers, never drawn. */
    @Volatile
    var tabsFocused: Boolean = false

    internal var enter: (() -> Unit)? = null

    /** Focuses the section's entry item. False if there is none on screen (nothing was consumed). */
    fun enterContent(): Boolean {
        val action = enter ?: return false
        return try {
            action()
            true
        } catch (e: IllegalStateException) {
            // The entry item isn't on screen (its FocusRequester is unattached): let the
            // ordinary focus search handle the key press.
            false
        }
    }
}

/**
 * Registers [enter] as the way into the current section, and runs it once whenever [key] changes
 * (first appearance, list replaced by a detail screen, …) unless a tab has focus or [autoFocus]
 * says focus is already somewhere it should stay.
 */
@Composable
fun ContentEntry(focus: ContentFocus, key: Any?, autoFocus: () -> Boolean = { true }, enter: () -> Unit) {
    val current by rememberUpdatedState(enter)
    DisposableEffect(focus) {
        val action: () -> Unit = { current() }
        focus.enter = action
        onDispose { if (focus.enter === action) focus.enter = null }
    }
    // Read while composing, before the previous screen's items are removed. When the focused item
    // disappears (a list row replaced by its detail screen), focus falls back to the tab bar for a
    // moment; checking only after that would wrongly leave the new screen without focus.
    val userWasOnTabs = remember(focus, key) { focus.tabsFocused }
    LaunchedEffect(focus, key) {
        // Give lazy lists a moment to compose the item that will take focus.
        delay(100)
        if (!userWasOnTabs && autoFocus()) runCatching { current() }
    }
}

/**
 * A button: 40 dp tall (32 dp when [compact]), OK activates. Primary buttons are filled with the
 * strong accent; secondary ones rest on the focus fill and lift a step further when focused.
 */
@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    compact: Boolean = false,
    focusRequester: FocusRequester? = null,
    onFocusChange: (Boolean) -> Unit = {},
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val background = when {
        primary -> Tv.AccentStrong
        focused -> Tv.ButtonFocus
        else -> Tv.FocusFill
    }
    Box(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { onFocusChange(it.isFocused) }
            .tvFocus(focused, FocusScale.TILE)
            .height(if (compact) 32.dp else 40.dp)
            .clip(Tv.PanelShape)
            .background(background)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = if (compact) 14.dp else 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        TvText(text, if (compact) Tv.ButtonSmall else Tv.Button)
    }
}

/**
 * A control that shows its current value between two arrows ("Sort ‹ Name ›"); OK steps to the
 * next value. Used above the clients list.
 */
@Composable
fun TvCycleButton(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .tvFocus(focused, FocusScale.TILE)
            .height(36.dp)
            .clip(Tv.PanelShape)
            .background(if (focused) Tv.FocusFill else Tv.Panel)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        TvText(label, Tv.SmallStrong, color = Tv.TextDim)
        TvGlyph(Glyph.CHEVRON_LEFT, Tv.TextDim, 10.dp)
        TvText(value, Tv.Value, modifier = Modifier.widthIn(max = 170.dp))
        TvGlyph(Glyph.CHEVRON_RIGHT, Tv.TextDim, 10.dp)
    }
}

/** The frame shared by the full-width settings rows: 40 dp or taller, title and subtitle on the left. */
@Composable
private fun SettingRow(
    title: String,
    subtitle: String?,
    focused: Boolean,
    modifier: Modifier,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .tvFocus(focused, FocusScale.ROW)
            .heightIn(min = 40.dp)
            .clip(Tv.PanelShape)
            .background(if (focused) Tv.FocusFill else Tv.Panel)
            .padding(horizontal = Tv.Space4, vertical = Tv.Space1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            TvText(title, Tv.Row)
            if (subtitle != null) TvText(subtitle, Tv.Caption, maxLines = 2)
        }
        Spacer(Modifier.width(Tv.Space4))
        trailing()
    }
}

/** A settings row that flips with OK. The word ON / OFF carries the state; the switch repeats it. */
@Composable
fun TvToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    SettingRow(
        title, subtitle, focused,
        modifier.toggleable(value = checked, interactionSource = interaction, indication = null, onValueChange = onChange),
    ) {
        TvText(
            if (checked) "ON" else "OFF",
            Tv.SmallStrong.copy(fontWeight = Tv.Pill.fontWeight),
            color = if (checked) Tv.Online else Tv.TextDim,
            modifier = Modifier.width(30.dp),
            align = TextAlign.End,
        )
        Spacer(Modifier.width(7.dp))
        SwitchMark(checked)
    }
}

/** On: a green track with a dark knob at the right. Off: an outlined track with a grey knob at the left. */
@Composable
private fun SwitchMark(on: Boolean) {
    val track = Tv.RoundShape
    Box(
        Modifier
            .size(width = 48.dp, height = 24.dp)
            .clip(track)
            .background(if (on) Tv.Online else Tv.Line)
            .then(if (on) Modifier else Modifier.border(Tv.Stroke, Tv.LineStrong, track))
            .padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(18.dp).clip(CircleShape).background(if (on) Tv.Bg else Tv.TextDim))
    }
}

/**
 * A settings row with a value between two arrows. Left and Right step through the values, and
 * OK steps forward too; there is never text entry.
 */
@Composable
fun TvCycleRow(
    title: String,
    subtitle: String?,
    value: String,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    SettingRow(
        title, subtitle, focused,
        modifier
            .onKeyEvent { event ->
                val step = when (event.key) {
                    Key.DirectionLeft -> onPrevious
                    Key.DirectionRight -> onNext
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) step()
                true
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onNext),
    ) {
        TvGlyph(Glyph.CHEVRON_LEFT, Tv.TextDim, 10.dp)
        TvText(value, Tv.Value, modifier = Modifier.padding(horizontal = 7.dp).widthIn(min = 85.dp), align = TextAlign.Center)
        TvGlyph(Glyph.CHEVRON_RIGHT, Tv.TextDim, 10.dp)
    }
}

/** A settings row that does one thing when OK is pressed; [action] names it. */
@Composable
fun TvActionRow(title: String, subtitle: String?, action: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    SettingRow(title, subtitle, focused, modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)) {
        TvText(action, Tv.Value, color = Tv.AccentText)
        Spacer(Modifier.width(Tv.Space2))
        TvGlyph(Glyph.CHEVRON_RIGHT, Tv.AccentText, 10.dp)
    }
}

/**
 * One row of a table. Focusable so the list scrolls with the remote; clickable when [onClick] is
 * given. The focused row takes the focus fill and the ring, drawn just inside it, without growing.
 *
 * @param entry attached to this row when [isEntry] is true, so focus can be sent back to it.
 */
@Composable
fun TvTableRow(
    isEntry: Boolean,
    entry: FocusRequester,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
    minHeight: Dp = 30.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.(focused: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (isEntry) Modifier.focusRequester(entry) else Modifier)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .tvFocus(focused, FocusScale.NONE, radius = 2.dp, inset = true)
            .heightIn(min = minHeight)
            .background(if (focused) Tv.FocusFill else Color.Transparent)
            .drawBehind {
                // The line under every row; the focused row's ring covers its own.
                val y = size.height - Tv.Stroke.toPx() / 2
                drawLine(Tv.PanelRaised, Offset(0f, y), Offset(size.width, y), Tv.Stroke.toPx())
            }
            .then(
                if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                else Modifier.focusable(interactionSource = interaction)
            )
            .padding(horizontal = TableCellPadding, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content(focused)
    }
}

/**
 * How a scrolling page or table follows focus: it moves the least distance that brings the
 * focused item, plus [room] beyond it on either side, fully into view, and not at all when it
 * already is. (The television default instead pulls every focused item to a fixed line, which
 * scrolls far more than needed.) For tables, [room] of two rows keeps the focused row at least
 * two rows from the edge.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberNearestEdgeBringIntoView(room: Dp): BringIntoViewSpec {
    val roomPx = with(LocalDensity.current) { room.toPx() }
    return remember(roomPx) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                // Never ask for more room than the container can give around the item.
                val margin = roomPx.coerceAtMost(((containerSize - size) / 2).coerceAtLeast(0f))
                val leading = offset - margin
                val trailing = offset + size + margin
                return when {
                    leading >= 0f && trailing <= containerSize -> 0f
                    leading < 0f && trailing > containerSize -> 0f
                    leading < 0f -> leading
                    else -> trailing - containerSize
                }
            }
        }
    }
}

/** Two table rows: how far from the edge of a scrolling table the focused row is kept. */
val TableScrollRoom = 64.dp

/** Left and right padding of a table's rows and of its heading, so the columns line up. */
val TableCellPadding = 10.dp

/** The heading line of a table: capitals, dim, with the stronger divider below. */
@Composable
fun TvTableHeader(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .height(26.dp)
            .drawBehind {
                val y = size.height - Tv.Stroke.toPx() / 2
                drawLine(Tv.Line, Offset(0f, y), Offset(size.width, y), Tv.Stroke.toPx())
            }
            .padding(horizontal = TableCellPadding),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Numbered instructions: a filled disc with the number, then the sentence. */
@Composable
fun NumberedStep(number: Int, text: String, title: String? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(Tv.FocusRoom)) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(Tv.AccentStrong), contentAlignment = Alignment.Center) {
            TvText("$number", Tv.Value)
        }
        Column(Modifier.weight(1f).padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (title != null) TvText(title, Tv.RowStrong)
            TvText(text, if (title != null) Tv.Body.copy(fontWeight = Tv.BodyLong.fontWeight, color = Tv.TextSoft) else Tv.BodyLong, maxLines = 4)
        }
    }
}

/**
 * A panel in the middle of the screen for the states with nothing else to show: what happened in
 * one title, why in a sentence, numbered steps if there is something to do, and the buttons.
 */
@Composable
fun StatePanel(
    title: String,
    modifier: Modifier = Modifier,
    glyph: Glyph? = null,
    glyphColor: Color = Tv.TextDim,
    body: String? = null,
    steps: List<String> = emptyList(),
    detail: String? = null,
    progressStep: Int? = null,
    buttons: (@Composable RowScope.() -> Unit)? = null,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .clip(Tv.PanelShape)
                .background(Tv.Panel)
                .padding(horizontal = 28.dp, vertical = Tv.Space6),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            if (glyph != null) TvGlyph(glyph, glyphColor, 36.dp)
            TvText(title, Tv.TitleMedium, maxLines = 2)
            if (body != null) TvText(body, Tv.BodyLong, color = Tv.TextSoft, maxLines = 5)
            steps.forEachIndexed { i, step -> NumberedStep(i + 1, step) }
            if (progressStep != null) StepBars(progressStep)
            if (detail != null) TvText(detail, Tv.Small, maxLines = 3)
            if (buttons != null) {
                Row(
                    Modifier.padding(start = Tv.Space1, top = Tv.Space1),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    content = buttons,
                )
            }
        }
    }
}

/** The device's 12- or 24-hour time format; [short] leaves the AM/PM marker off, [seconds] adds them. */
@Composable
internal fun timeFormatter(short: Boolean = false, seconds: Boolean = false): DateTimeFormatter {
    val context = LocalContext.current
    return remember(short, seconds) {
        val s = if (seconds) ":ss" else ""
        DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm$s" else if (short) "h:mm$s" else "h:mm$s a")
    }
}

/** A moment on this TV's clock as the time of day. */
internal fun localTime(epochMs: Long): LocalTime = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalTime()

/** The current time, read again every [periodMs]: for "updated 20 s ago" lines, which change in steps. */
@Composable
fun rememberNowMs(periodMs: Long = 10_000L): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(periodMs) {
        while (true) {
            now = System.currentTimeMillis()
            delay(periodMs)
        }
    }
    return now
}

/** The clock in the header: soft white rather than pure white, since it is on screen all day. */
@Composable
fun Clock(modifier: Modifier = Modifier) {
    val formatter = timeFormatter()
    var now by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalTime.now()
            delay(1_000)
        }
    }
    TvText(now.format(formatter), Tv.Clock, modifier)
}
