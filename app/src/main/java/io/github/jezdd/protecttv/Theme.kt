package io.github.jezdd.protecttv

import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

// The design system: every colour, text style, spacing, radius and stroke used by the screens,
// the one focus treatment, and the small drawn shapes (status glyphs, pills, badges).
//
// The design is drawn at 1920 x 1080; the app lays out at 960 x 540 dp, so every value here is
// the design's pixel value halved (24 px text is 12 sp, a 6 px ring is 3 dp).

/** Inter (SIL Open Font License 1.1, see NOTICE), bundled in the four weights the design uses. */
val Inter = FontFamily(
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_extrabold, FontWeight.ExtraBold),
)

object Tv {
    // ---- colour ----
    /** App background. */
    val Bg = Color(0xFF0B0E14)
    /** Panels, tiles, table body. */
    val Panel = Color(0xFF151A23)
    /** Rows inside panels, port blocks. */
    val PanelRaised = Color(0xFF1E2532)
    /** Background of the focused item. Panels never go lighter than this. */
    val FocusFill = Color(0xFF232B3A)
    /** A focused secondary button, which already rests on [FocusFill]. */
    val ButtonFocus = Color(0xFF2E3748)
    /** Dividers and empty tracks (decoration only). */
    val Line = Color(0xFF2A3343)
    /** Dashed "down" outlines and field borders. */
    val LineStrong = Color(0xFF4A5468)
    /** Primary text, numbers and the focus ring. */
    val Text = Color(0xFFFFFFFF)
    /** Table cells and long sentences. */
    val TextBody = Color(0xFFE6EAF0)
    /** Units, secondary values, the clock. */
    val TextSoft = Color(0xFFD5DBE5)
    /** Labels and captions. */
    val TextDim = Color(0xFFA6B0C2)
    /** Disabled text and placeholders only. */
    val TextMuted = Color(0xFF8A94A6)
    /** Brand blue for strokes; never behind small text. */
    val Accent = Color(0xFF1F8FFF)
    /** Active tab and primary button fill (white text on it passes contrast). */
    val AccentStrong = Color(0xFF1670E0)
    /** Blue text, icons and the download line on dark. */
    val AccentText = Color(0xFF4DA6FF)
    val Live = Color(0xFFFF4D4F)
    val Online = Color(0xFF3DDC84)
    val Warning = Color(0xFFFFB020)
    val Error = Color(0xFFFF6B6B)
    /** Behind a camera picture that hasn't arrived. */
    val Tile = Color(0xFF1A2130)
    /** Behind full-screen video (letterbox bars). */
    val Video = Color(0xFF000000)
    /** Bars and chips drawn over a picture: the background at 85%. */
    val Scrim = Color(0xD90B0E14)
    /** Status banner while a device is offline. */
    val ErrorPanel = Color(0xFF2A1C22)
    /** Status banner for a warning or old data. */
    val WarningPanel = Color(0xFF2A2416)
    /** A port the console says nothing about. */
    val PortUnknown = Color(0xFF12161E)

    // ---- type: Inter, 500 minimum, tabular numbers everywhere so changing numbers don't jiggle ----
    private fun type(sizeSp: Float, weight: FontWeight, lineEm: Float, color: Color = Text, spacingSp: Float = 0f) = TextStyle(
        fontFamily = Inter,
        fontSize = sizeSp.sp,
        fontWeight = weight,
        lineHeight = lineEm.em,
        letterSpacing = spacingSp.sp,
        color = color,
        fontFeatureSettings = "tnum",
        // The line box is exactly the line height on every line, first and last included, as
        // in the design's CSS; otherwise a one-line number is as tall as the font's full ascent
        // and descent and the tiles' rows no longer fit.
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )

    /** Wall numbers (throughput, clients). */
    val Display = type(36f, FontWeight.ExtraBold, 1.05f)
    /** Key numbers on Network and the detail screens: 64, 60 and 56 px in the design. */
    val HeroLarge = type(32f, FontWeight.ExtraBold, 1.05f)
    val Hero = type(30f, FontWeight.ExtraBold, 1.05f)
    /** Two [Hero] numbers stacked in a 105 dp tile: the same size on a line box with no slack. */
    val HeroTight = type(30f, FontWeight.ExtraBold, 1f)
    val HeroSmall = type(28f, FontWeight.ExtraBold, 1.1f)
    /** Camera name in full screen, dialog titles. */
    val TitleLarge = type(26f, FontWeight.ExtraBold, 1.1f)
    /** State screen titles. */
    val TitleMedium = type(24f, FontWeight.ExtraBold, 1.1f)
    /** The status line. */
    val Title = type(22f, FontWeight.ExtraBold, 1.1f)
    /** Two-line banners. */
    val TitleSmall = type(19f, FontWeight.ExtraBold, 1.15f)
    /** Port numbers, load averages. */
    val Number = type(18f, FontWeight.ExtraBold, 1.1f)
    /** Group headings, camera names in the grid. */
    val Heading = type(16f, FontWeight.ExtraBold, 1.2f)
    val CameraName = type(16f, FontWeight.Bold, 1.2f)
    /** Device and client names, setting labels. */
    val Row = type(15f, FontWeight.Bold, 1.1f)
    val RowStrong = type(15f, FontWeight.ExtraBold, 1.1f)
    /** Explanations. */
    val BodyLong = type(15f, FontWeight.Medium, 1.45f, TextBody)
    /** Body text, table cells, hints. */
    val Body = type(14f, FontWeight.SemiBold, 1.35f, TextBody)
    val BodyStrong = type(14f, FontWeight.Bold, 1.2f, TextSoft)
    /** Values in cycle controls. */
    val Value = type(14f, FontWeight.ExtraBold, 1.2f)
    val Small = type(13f, FontWeight.SemiBold, 1.35f, TextDim)
    val SmallStrong = type(13f, FontWeight.Bold, 1.2f)
    /** The minimum size. */
    val Caption = type(12f, FontWeight.SemiBold, 1.2f, TextDim)
    val CaptionStrong = type(12f, FontWeight.Bold, 1.2f)
    /** Section labels: capitals, letter-spaced. */
    val Label = type(12f, FontWeight.Bold, 1.2f, TextDim, spacingSp = 1f)
    val ColumnHead = type(12f, FontWeight.Bold, 1.2f, TextDim, spacingSp = 0.5f)
    val Pill = type(12f, FontWeight.ExtraBold, 1.2f, spacingSp = 0.5f)
    val PillLarge = type(13f, FontWeight.ExtraBold, 1.2f, spacingSp = 0.5f)
    val Brand = type(17f, FontWeight.ExtraBold, 1.1f, spacingSp = -0.25f)
    val Clock = type(20f, FontWeight.Bold, 1.1f, TextSoft)
    val Tab = type(14f, FontWeight.Bold, 1.1f)
    val Button = type(15f, FontWeight.ExtraBold, 1.1f)
    val ButtonSmall = type(14f, FontWeight.ExtraBold, 1.1f)
    /** The address and key boxes. */
    val Field = type(16f, FontWeight.Bold, 1.2f, spacingSp = 0.5f)

    // ---- spacing ----
    /** Icon to label. */
    val Space1 = 4.dp
    /** Inside pills, between stacked labels. */
    val Space2 = 6.dp
    /** Between rows of tiles, list gaps. */
    val Space3 = 8.dp
    /** Between panels, header to content. */
    val Space4 = 12.dp
    /** Panel padding. */
    val Space5 = 16.dp
    /** Dialog padding. */
    val Space6 = 24.dp
    /** Overscan margins: left and right, top and bottom. */
    val SafeX = 48.dp
    val SafeY = 27.dp
    val HeaderHeight = 44.dp

    // ---- shape and stroke ----
    /** Pills, port blocks, inner rows. */
    val RadiusInner = 5.dp
    /** Panels, tiles, buttons, dialogs. */
    val RadiusPanel = 6.dp
    val InnerShape = RoundedCornerShape(RadiusInner)
    val PanelShape = RoundedCornerShape(RadiusPanel)
    /** Fully rounded ends: switch tracks, meters, step bars. */
    val RoundShape = RoundedCornerShape(50)
    /** Loading placeholders. */
    val PlaceholderShape = RoundedCornerShape(4.dp)
    /** Minimum stroke; dividers. */
    val Stroke = 1.5.dp
    val ChartStroke = 2.5.dp
    /** The focus ring: white, this thick, with a gap of whatever is behind. */
    val Ring = 3.dp
    val RingGap = 2.dp
    /** Room a scaled, ringed item needs beyond its own bounds. */
    val FocusRoom = 10.dp
    /** Focus fades and scales in over this long; nothing else animates. */
    const val FocusMs = 120
    /** The full-screen overlay's fade. */
    const val FadeMs = 300
}

/** How many ten-minute periods the app has been on screen: drives the pixel shift and the badge's corner. */
val LocalBurnInStep = compositionLocalOf { 0L }

/** Single-line text by default, ending in an ellipsis: nothing on a TV screen should wrap by accident. */
@Composable
fun TvText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    maxLines: Int = 1,
    align: TextAlign? = null,
) {
    Text(
        text,
        modifier = modifier,
        color = color,
        style = style,
        maxLines = maxLines,
        softWrap = maxLines > 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = align,
    )
}

/** A capital, letter-spaced section label. */
@Composable
fun TvLabel(text: String, modifier: Modifier = Modifier) = TvText(text, Tv.Label, modifier)

// ---------------------------------------------------------------------------------------------
// Focus
// ---------------------------------------------------------------------------------------------

/** How much a focused item grows. Table rows take the ring without growing. */
enum class FocusScale(val factor: Float) { TILE(1.04f), TAB(1.06f), ROW(1.02f), NONE(1f) }

/**
 * The one focus treatment: a white [Tv.Ring] around the item with a [Tv.RingGap] gap, and a
 * slight growth, both arriving in [Tv.FocusMs] (ease-out) and leaving at once, so two rings are
 * never on screen together. Callers add the fill ([Tv.FocusFill]) themselves.
 *
 * The ring is drawn outside the item's bounds, so a clipping parent (a list, a scrolling column)
 * needs [Tv.FocusRoom] of padding; see [bleed]. With [inset] the ring is drawn just inside
 * instead, for table rows that sit edge to edge.
 */
fun Modifier.tvFocus(
    focused: Boolean,
    scale: FocusScale = FocusScale.TILE,
    radius: Dp = Tv.RadiusPanel,
    inset: Boolean = false,
): Modifier = composed {
    val progress by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = if (focused) tween(Tv.FocusMs, easing = EaseOut) else snap(),
        label = "focus",
    )
    this
        .zIndex(if (focused) 1f else 0f)
        .graphicsLayer {
            val s = 1f + (scale.factor - 1f) * progress
            scaleX = s
            scaleY = s
        }
        .drawWithContent {
            drawContent()
            if (progress > 0f) {
                val ring = Tv.Ring.toPx()
                val grow = if (inset) -ring / 2 else Tv.RingGap.toPx() + ring / 2
                val corner = (radius.toPx() + grow).coerceAtLeast(0f)
                drawRoundRect(
                    color = Tv.Text.copy(alpha = progress),
                    topLeft = Offset(-grow, -grow),
                    size = Size(size.width + grow * 2, size.height + grow * 2),
                    cornerRadius = CornerRadius(corner, corner),
                    style = Stroke(ring),
                )
            }
        }
}

/**
 * Lets a clipping container reach [horizontal] / [vertical] beyond the space it was given, so
 * focus rings at its edges aren't cut off. Give the container's content the same padding and it
 * stays exactly where it would have been.
 */
fun Modifier.bleed(horizontal: Dp, vertical: Dp = horizontal): Modifier = layout { measurable, constraints ->
    val dx = horizontal.roundToPx()
    val dy = vertical.roundToPx()
    val placeable = measurable.measure(
        Constraints(
            minWidth = constraints.minWidth + dx * 2,
            maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + dx * 2 else Constraints.Infinity,
            minHeight = constraints.minHeight + dy * 2,
            maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight + dy * 2 else Constraints.Infinity,
        )
    )
    layout((placeable.width - dx * 2).coerceAtLeast(0), (placeable.height - dy * 2).coerceAtLeast(0)) {
        placeable.place(-dx, -dy)
    }
}

/** A dashed outline: how the design marks "down", "empty" and "disabled", never by dimming alone. */
fun Modifier.dashedBorder(color: Color, radius: Dp = Tv.RadiusInner, stroke: Dp = Tv.Stroke): Modifier = drawBehind {
    val w = stroke.toPx()
    val r = (radius.toPx() - w / 2).coerceAtLeast(0f)
    drawRoundRect(
        color = color,
        topLeft = Offset(w / 2, w / 2),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius(r, r),
        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx()))),
    )
}

// ---------------------------------------------------------------------------------------------
// Shapes
// ---------------------------------------------------------------------------------------------

enum class Glyph {
    CHECK, CROSS, TRIANGLE, HALF, ARROW_UP, DOT, DASH, BOLT, CHEVRON_LEFT, CHEVRON_RIGHT,
    WIFI, WIRED, CAMERA, SNAPSHOT, SHIELD, LOCK,
}

/** One of the design's small shapes, drawn in a square of [size]. */
@Composable
fun TvGlyph(glyph: Glyph, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawGlyph(glyph, color) }
}

/** Draws [glyph] on a 20 x 20 grid scaled to the canvas. */
private fun DrawScope.drawGlyph(glyph: Glyph, color: Color) {
    val u = size.minDimension / 20f
    fun at(x: Float, y: Float) = Offset(x * u, y * u)
    fun line(width: Float, cap: StrokeCap = StrokeCap.Round) = Stroke(width * u, cap = cap, join = StrokeJoin.Round)
    fun path(vararg points: Pair<Float, Float>, close: Boolean = false) = Path().apply {
        points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * u, y * u) else lineTo(x * u, y * u) }
        if (close) close()
    }
    when (glyph) {
        Glyph.CHECK -> drawPath(path(4f to 10.5f, 8.5f to 15f, 16f to 5.5f), color, style = line(3.5f))
        Glyph.CROSS -> {
            drawLine(color, at(4.5f, 4.5f), at(15.5f, 15.5f), 3.5f * u, StrokeCap.Round)
            drawLine(color, at(15.5f, 4.5f), at(4.5f, 15.5f), 3.5f * u, StrokeCap.Round)
        }
        Glyph.TRIANGLE -> drawPath(path(10f to 2.5f, 18.5f to 17f, 1.5f to 17f, close = true), color, style = line(2.8f))
        Glyph.HALF -> {
            drawCircle(color, 7.5f * u, at(10f, 10f), style = Stroke(3f * u))
            drawArc(color, -90f, 180f, true, at(2.5f, 2.5f), Size(15f * u, 15f * u))
        }
        Glyph.ARROW_UP -> {
            drawLine(color, at(10f, 17.5f), at(10f, 3.5f), 3.5f * u, StrokeCap.Round)
            drawPath(path(4.5f to 9f, 10f to 3.5f, 15.5f to 9f), color, style = line(3.5f))
        }
        Glyph.DOT -> drawCircle(color, 7.5f * u, at(10f, 10f))
        Glyph.DASH -> drawLine(color, at(5f, 10f), at(15f, 10f), 3.5f * u, StrokeCap.Round)
        Glyph.BOLT -> drawPath(
            path(11.8f to 0.9f, 4.5f to 11.8f, 10f to 11.8f, 8.2f to 19.1f, 15.5f to 7.3f, 10f to 7.3f, close = true),
            color,
        )
        Glyph.CHEVRON_LEFT -> drawPath(path(13f to 3.5f, 6f to 10f, 13f to 16.5f), color, style = line(3.5f))
        Glyph.CHEVRON_RIGHT -> drawPath(path(7f to 3.5f, 14f to 10f, 7f to 16.5f), color, style = line(3.5f))
        Glyph.WIFI -> {
            val outer = Path().apply { moveTo(2f * u, 8f * u); quadraticTo(10f * u, 0.5f * u, 18f * u, 8f * u) }
            val inner = Path().apply { moveTo(5.5f * u, 11.5f * u); quadraticTo(10f * u, 7.5f * u, 14.5f * u, 11.5f * u) }
            drawPath(outer, color, style = line(2.6f))
            drawPath(inner, color, style = line(2.6f))
            drawCircle(color, 2.2f * u, at(10f, 16f))
        }
        Glyph.WIRED -> {
            drawRoundRect(color, at(4f, 3.5f), Size(12f * u, 8.5f * u), CornerRadius(2f * u, 2f * u), style = Stroke(2.6f * u))
            drawLine(color, at(10f, 12f), at(10f, 16.5f), 2.6f * u, StrokeCap.Round)
            drawLine(color, at(4.5f, 16.5f), at(15.5f, 16.5f), 2.6f * u, StrokeCap.Round)
        }
        Glyph.CAMERA -> {
            drawRoundRect(color, at(1f, 4.5f), Size(13f * u, 11f * u), CornerRadius(2f * u, 2f * u), style = Stroke(1.3f * u))
            drawPath(path(14f to 8.5f, 19f to 5.5f, 19f to 14.5f, 14f to 11.5f), color, style = line(1.3f))
        }
        Glyph.SNAPSHOT -> {
            drawRoundRect(color, at(1.5f, 5.5f), Size(17f * u, 11.5f * u), CornerRadius(2.2f * u, 2.2f * u), style = Stroke(2.2f * u))
            drawCircle(color, 3.2f * u, at(10f, 11.2f), style = Stroke(2.2f * u))
            drawPath(path(6.5f to 5.5f, 8f to 2.6f, 12f to 2.6f, 13.5f to 5.5f), color, style = line(2.2f))
        }
        Glyph.SHIELD -> {
            val shield = Path().apply {
                moveTo(10f * u, 1.2f * u)
                lineTo(17.8f * u, 4f * u)
                lineTo(17.8f * u, 9.6f * u)
                cubicTo(17.8f * u, 14.6f * u, 14.2f * u, 17.6f * u, 10f * u, 19f * u)
                cubicTo(5.8f * u, 17.6f * u, 2.2f * u, 14.6f * u, 2.2f * u, 9.6f * u)
                lineTo(2.2f * u, 4f * u)
                close()
            }
            drawPath(shield, color, style = line(1.5f))
            drawLine(color, at(10f, 6.6f), at(10f, 11.2f), 1.8f * u, StrokeCap.Round)
            drawCircle(color, 1.2f * u, at(10f, 14f))
        }
        Glyph.LOCK -> {
            drawRoundRect(color, at(2.8f, 9f), Size(14.4f * u, 9.6f * u), CornerRadius(1.8f * u, 1.8f * u), style = Stroke(1.5f * u))
            val shackle = Path().apply {
                moveTo(5.8f * u, 9f * u)
                lineTo(5.8f * u, 6f * u)
                arcTo(Rect(5.8f * u, 1.8f * u, 14.2f * u, 10.2f * u), 180f, 180f, false)
                lineTo(14.2f * u, 9f * u)
            }
            drawPath(shackle, color, style = line(1.5f))
            drawCircle(color, 1.2f * u, at(10f, 13.8f))
        }
    }
}

/**
 * The large mark in front of a status line: a green disc with a check, an amber triangle with
 * an exclamation mark, or a red rounded square with an X. The shape alone tells them apart.
 */
@Composable
fun StatusBadge(level: StatusLevel, size: Dp = 28.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 56f
        val dark = Tv.Bg
        when (level) {
            StatusLevel.OK -> {
                drawCircle(Tv.Online, 26f * u, Offset(28f * u, 28f * u))
                val check = Path().apply { moveTo(16f * u, 29f * u); lineTo(24.5f * u, 37.5f * u); lineTo(40f * u, 20f * u) }
                drawPath(check, dark, style = Stroke(6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            StatusLevel.WARNING -> {
                val triangle = Path().apply { moveTo(28f * u, 4f * u); lineTo(54f * u, 51f * u); lineTo(2f * u, 51f * u); close() }
                drawPath(triangle, Tv.Warning)
                drawPath(triangle, Tv.Warning, style = Stroke(4f * u, join = StrokeJoin.Round))
                drawLine(dark, Offset(28f * u, 21f * u), Offset(28f * u, 36f * u), 6f * u, StrokeCap.Round)
                drawCircle(dark, 3.5f * u, Offset(28f * u, 44f * u))
            }
            StatusLevel.CRITICAL -> {
                drawRoundRect(Tv.Error, Offset(2f * u, 2f * u), Size(52f * u, 52f * u), CornerRadius(10f * u, 10f * u))
                drawLine(dark, Offset(18f * u, 18f * u), Offset(38f * u, 38f * u), 6f * u, StrokeCap.Round)
                drawLine(dark, Offset(38f * u, 18f * u), Offset(18f * u, 38f * u), 6f * u, StrokeCap.Round)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Pills, key caps and other small parts
// ---------------------------------------------------------------------------------------------

private class PillLook(val fill: Color, val content: Color, val border: Color?, val glyph: Glyph?)

private fun PillStyle.look(): PillLook = when (this) {
    PillStyle.ONLINE, PillStyle.GOOD -> PillLook(Tv.Online, Tv.Bg, null, Glyph.CHECK)
    PillStyle.OFFLINE, PillStyle.POOR -> PillLook(Tv.Error, Tv.Bg, null, Glyph.CROSS)
    PillStyle.WARNING -> PillLook(Tv.Warning, Tv.Bg, null, Glyph.TRIANGLE)
    PillStyle.FAIR -> PillLook(Tv.Warning, Tv.Bg, null, Glyph.HALF)
    PillStyle.UPDATE -> PillLook(Color.Transparent, Tv.AccentText, Tv.AccentText, Glyph.ARROW_UP)
    PillStyle.LIVE -> PillLook(Tv.Live, Tv.Bg, null, Glyph.DOT)
    PillStyle.AGE -> PillLook(Tv.Line, Tv.TextBody, Tv.TextDim, null)
    PillStyle.UNKNOWN -> PillLook(Color.Transparent, Tv.TextDim, Tv.LineStrong, Glyph.DASH)
}

/**
 * A status pill: dark text on a colour fill, always with the shape that goes with the colour and
 * a word. Pills are status, not controls, so they have no focus state.
 */
@Composable
fun StatusPill(text: String, style: PillStyle, modifier: Modifier = Modifier, large: Boolean = false) {
    val look = style.look()
    Row(
        modifier
            .height(if (large) 24.dp else 20.dp)
            .clip(Tv.InnerShape)
            .background(look.fill)
            .then(if (look.border != null) Modifier.border(Tv.Stroke, look.border, Tv.InnerShape) else Modifier)
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tv.Space1),
    ) {
        if (look.glyph != null) TvGlyph(look.glyph, look.content, if (look.glyph == Glyph.DOT) 8.dp else 10.dp)
        TvText(text, if (large) Tv.PillLarge else Tv.Pill, color = look.content)
    }
}

/**
 * A remote key drawn as a key: an outlined cap with its name or an arrow.
 *
 * @param onPicture the larger, brighter cap of the full-screen overlay, which sits over video.
 */
@Composable
fun KeyCap(text: String? = null, glyph: Glyph? = null, onPicture: Boolean = false) {
    Box(
        Modifier
            .height(if (onPicture) 24.dp else 22.dp)
            .then(if (onPicture) Modifier.widthIn(min = 26.dp) else Modifier)
            .border(Tv.Stroke, if (onPicture) Tv.TextSoft else Tv.TextDim, Tv.InnerShape)
            .padding(horizontal = Tv.Space2),
        contentAlignment = Alignment.Center,
    ) {
        if (glyph != null) TvGlyph(glyph, Tv.Text, 10.dp)
        if (text != null) TvText(text, Tv.Pill.copy(letterSpacing = 0.sp))
    }
}

/** A progress bar that changes in whole steps: [step] of [total] segments lit. Never animated. */
@Composable
fun StepBars(step: Int, total: Int = 3, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Tv.Space1)) {
        repeat(total) { i ->
            Box(Modifier.width(28.dp).height(7.dp).clip(Tv.RoundShape).background(if (i < step) Tv.AccentText else Tv.Line))
        }
    }
}

/** A still block standing in for content that is loading. No shimmer. */
@Composable
fun Placeholder(width: Dp, height: Dp, modifier: Modifier = Modifier) {
    Box(modifier.width(width).height(height).clip(Tv.PlaceholderShape).background(Tv.PanelRaised))
}

/** A 1.5 dp divider. */
@Composable
fun Divider(modifier: Modifier = Modifier, color: Color = Tv.FocusFill) {
    Box(modifier.height(Tv.Stroke).background(color))
}

/** A horizontal meter: [fraction] of the track filled. */
@Composable
fun Meter(fraction: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 6.dp) {
    Box(modifier.height(height).clip(Tv.RoundShape).background(Tv.Line)) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width * fraction.coerceIn(0f, 1f)
            if (w > 0f) drawRoundRect(color, size = Size(w, size.height), cornerRadius = CornerRadius(size.height / 2, size.height / 2))
        }
    }
}

fun StatusLevel.color(): Color = when (this) {
    StatusLevel.OK -> Tv.Online
    StatusLevel.WARNING -> Tv.Warning
    StatusLevel.CRITICAL -> Tv.Error
}

/** The tint behind a status banner: plain panel when all is well. */
fun StatusLevel.panel(): Color = when (this) {
    StatusLevel.OK -> Tv.Panel
    StatusLevel.WARNING -> Tv.WarningPanel
    StatusLevel.CRITICAL -> Tv.ErrorPanel
}
