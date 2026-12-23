@file:OptIn(ExperimentalTextApi::class)

package dev.buddyclip.app

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The design system's tokens: Paper for light, Graphite for dark, coral as the one accent. */
class Palette(
    val background: Color,
    val foreground: Color,
    val card: Color,
    val popover: Color,
    val secondary: Color,
    val accent: Color,
    val mutedForeground: Color,
    val metaForeground: Color,
    val border: Color,
    val input: Color,
    val primaryForeground: Color,
    val destructive: Color,
    val success: Color,
    val warning: Color,
    /** The beam's centre: the lightest colour on dark, coral on light. */
    val glowCore: Color,
    val glowRim: Color,
) {
    val primary = Color(0xFFE8654F)
}

private val Paper = Palette(
    background = Color(0xFFFFFFFF), foreground = Color(0xFF1D1C1A), card = Color(0xFFFFFFFF), popover = Color(0xFFFFFFFF),
    secondary = Color(0xFFF3F2EF), accent = Color(0xFFF0EFEB), mutedForeground = Color(0xFF5F5E59), metaForeground = Color(0xFF706E68),
    border = Color(0xFFE4E1DB), input = Color(0xFFDFDDD7), primaryForeground = Color(0xFF1D1C1A), destructive = Color(0xFFB4233C),
    success = Color(0xFF15804A), warning = Color(0xFF965F00), glowCore = Color(0xFFE8654F), glowRim = Color(0xFF706E68),
)

private val Graphite = Palette(
    background = Color(0xFF111214), foreground = Color(0xFFEEEFF1), card = Color(0xFF191A1E), popover = Color(0xFF1A1B1E),
    secondary = Color(0xFF232429), accent = Color(0xFF26272C), mutedForeground = Color(0xFF9A9CA3), metaForeground = Color(0xFF85878E),
    border = Color(0xFF27282D), input = Color(0xFF313238), primaryForeground = Color(0xFF0F1012), destructive = Color(0xFFF0607E),
    success = Color(0xFF5FC488), warning = Color(0xFFE6B062), glowCore = Color(0xFFEEEFF1), glowRim = Color(0xFF9A9CA3),
)

private val LocalPalette = staticCompositionLocalOf { Graphite }
private val LocalStill = staticCompositionLocalOf { false }

object Look {
    val colors @Composable get() = LocalPalette.current

    /** The person turned animations off. */
    val still @Composable get() = LocalStill.current
    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
}

private fun inter(size: Int, line: Int, weight: Int, tracking: Float = 0f) = TextStyle(
    fontFamily = FontFamily(Font(R.font.inter, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))),
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = (size * tracking).sp,
)

object Type {
    val Page = inter(20, 26, 600, -0.012f)
    val Heading = inter(15, 21, 600, -0.005f)
    val Body = inter(14, 20, 400)
    val Label = inter(14, 20, 500)
    val Small = inter(12, 16, 400)
    val SmallMedium = inter(12, 16, 500)
}

@Composable
fun BuddyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val c = if (dark) Graphite else Paper
    val context = LocalContext.current
    val still = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    // Material's own sheets, switches and fields read these.
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.primary, onPrimary = c.primaryForeground, background = c.background, onBackground = c.foreground,
        surface = c.background, onSurface = c.foreground, onSurfaceVariant = c.mutedForeground, outline = c.input,
        surfaceContainerLow = c.popover, surfaceContainer = c.popover, surfaceContainerHigh = c.popover,
        surfaceContainerHighest = c.secondary, outlineVariant = c.border, error = c.destructive,
    )
    CompositionLocalProvider(LocalPalette provides c, LocalStill provides still) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** The one corner: 10 dp, easing out of the straight edge so there is no visible kink. */
object Corner : Shape {
    private val radius = 10.dp

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { radius.toPx() }.coerceAtMost(minOf(size.width, size.height) / 3.2f)
        val p = r * 1.5f
        val k = p * 0.36f
        val w = size.width
        val h = size.height
        return Outline.Generic(
            Path().apply {
                moveTo(p, 0f)
                lineTo(w - p, 0f)
                cubicTo(w - k, 0f, w, k, w, p)
                lineTo(w, h - p)
                cubicTo(w, h - k, w - k, h, w - p, h)
                lineTo(p, h)
                cubicTo(k, h, 0f, h - k, 0f, h - p)
                lineTo(0f, p)
                cubicTo(0f, k, k, 0f, p, 0f)
                close()
            },
        )
    }
}

@Composable
fun Words(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Type.Body,
    color: Color = Look.colors.foreground,
    lines: Int = Int.MAX_VALUE,
) = BasicText(text, modifier, style.copy(color = color), maxLines = lines, overflow = TextOverflow.Ellipsis)

/** Drawn on a 24 grid with a 1.75 stroke and round ends. [detail] is the one coral part. */
enum class Glyph(val lines: String, val detail: String) {
    Settings("M4 7h9M19 7h1M4 17h1M11 17h9", "M13.5 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M5.5 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0"),
    Laptop("M6.5 5h11a2 2 0 0 1 2 2v8.5h-15V7a2 2 0 0 1 2-2ZM2.75 19h18.5", "M10.5 15.5h3"),
    Phone("M9 3h6a2.5 2.5 0 0 1 2.5 2.5v13A2.5 2.5 0 0 1 15 21H9a2.5 2.5 0 0 1-2.5-2.5v-13A2.5 2.5 0 0 1 9 3Z", "M10.75 17.75h2.5"),
    File("M13.5 3.5H8A2.25 2.25 0 0 0 5.75 5.75v12.5A2.25 2.25 0 0 0 8 20.5h8a2.25 2.25 0 0 0 2.25-2.25V8.25ZM13.5 3.5v4.75h4.75", "M9 13h6M9 16.5h4"),
    Close("M6.5 6.5l11 11M17.5 6.5l-11 11", ""),
}

@Composable
fun Mark(glyph: Glyph, modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = Look.colors.foreground) {
    val coral = Look.colors.primary
    val lines = remember(glyph) { PathParser().parsePathString(glyph.lines).toPath() }
    val detail = remember(glyph) { if (glyph.detail.isEmpty()) null else PathParser().parsePathString(glyph.detail).toPath() }
    Canvas(modifier.size(size)) {
        val stroke = Stroke(1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(this.size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(lines, color, style = stroke)
            detail?.let { drawPath(it, coral, style = stroke) }
        }
    }
}

enum class Kind { Primary, Secondary, Ghost, Destructive }

/** 36 dp tall inside a 44 dp touch area, and it shrinks to 0.97 under the finger. */
@Composable
fun Action(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: Kind = Kind.Secondary) {
    val c = Look.colors
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val spec = if (Look.still) snap() else tween<Float>(160, easing = Look.EaseOut)
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spec, label = "press")
    val fill = when (kind) {
        Kind.Primary -> c.primary
        Kind.Secondary -> c.secondary
        Kind.Ghost, Kind.Destructive -> Color.Transparent
    }
    val shown by animateColorAsState(if (pressed && kind != Kind.Primary) c.accent else fill, tween(160, easing = Look.EaseOut), label = "fill")
    Box(
        modifier.clickable(touch, null, role = Role.Button, onClick = onClick).padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
        propagateMinConstraints = true, // a full-width button fills its width
    ) {
        Row(
            Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(Corner).background(shown).height(40.dp).defaultMinSize(minWidth = 40.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val ink = when (kind) {
                Kind.Primary -> c.primaryForeground
                Kind.Destructive -> c.destructive
                else -> c.foreground
            }
            Words(text, style = Type.Label, color = ink, lines = 1)
        }
    }
}

@Composable
fun IconAction(glyph: Glyph, name: String, onClick: () -> Unit) = Box(
    Modifier.size(44.dp).clip(Corner).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = name },
    contentAlignment = Alignment.Center,
) { Mark(glyph) }
