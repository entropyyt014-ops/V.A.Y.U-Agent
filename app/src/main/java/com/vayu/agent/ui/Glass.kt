package com.vayu.agent.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** VAYU's palette: dusk air, and the light that moves through it. */
object Air {
    val Night = Color(0xFF0A1030)
    val Deep = Color(0xFF03040D)
    val Cyan = Color(0xFF46E1FF)
    val Violet = Color(0xFF8C7CFF)
    val Rose = Color(0xFFFF6FB5)
    val Amber = Color(0xFFFFC35C)
    val Mint = Color(0xFF4CF0B0)
    val Red = Color(0xFFFF5C69)
    val Ink = Color(0xFFF4F6FF)
    val Mist = Color(0xFFAEB6DA)
}

/**
 * The air behind the glass. The background and every glass lens draw the same scene, so a lens
 * can show it bent. Colors follow the agent's state; [phase] drifts the wind.
 */
@Stable
class AirState {
    var phase by mutableFloatStateOf(0f)
    var c1 by mutableStateOf(Air.Cyan)
    var c2 by mutableStateOf(Air.Violet)
    var c3 by mutableStateOf(Air.Rose)
    var screen by mutableStateOf(Size.Zero)

    private var linesFor: Pair<Size, Float>? = null
    private var lines: List<Path> = emptyList()

    /** Wind streamlines: thin slanted waves. Cached per (screen, phase): every lens reuses them. */
    fun streamlines(): List<Path> {
        val key = screen to phase
        if (key == linesFor) return lines
        val w = screen.width; val h = screen.height
        lines = if (w <= 0f || h <= 0f) emptyList() else List(13) { i ->
            val y0 = h * (i - 1.5f) / 10f
            val amp = w * (0.035f + 0.018f * (i % 3))
            val len = w * (0.85f + 0.1f * (i % 4))
            Path().apply {
                val steps = 40
                for (s in 0..steps) {
                    val x = -0.1f * w + 1.2f * w * s / steps
                    val y = y0 + x * 0.32f + amp * sin(2 * PI * (x / len) + phase * 2 * PI * 0.35 + i * 0.9).toFloat()
                    if (s == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
        }
        linesFor = key
        return lines
    }
}

/**
 * Draws the air in screen coordinates. [frost] renders it as seen through glass: softer glows,
 * wider and fainter streamlines (Android 11 has no blur, so the "blur" is in the drawing).
 */
fun DrawScope.drawAir(air: AirState, frost: Boolean) {
    val w = air.screen.width.takeIf { it > 0f } ?: size.width
    val h = air.screen.height.takeIf { it > 0f } ?: size.height
    drawRect(Brush.verticalGradient(listOf(Air.Night, Air.Deep), startY = 0f, endY = h), size = Size(w, h))
    val p = air.phase * 2 * PI.toFloat()
    val soft = if (frost) 1.18f else 1f
    // Three curtains of light, tall and slanted like aurora.
    curtain(air.c1, Offset(w * (0.18f + 0.05f * sin(p * 0.5f)), h * 0.16f), w * 0.62f * soft, 1.9f, if (frost) 0.5f else 0.55f)
    curtain(air.c2, Offset(w * (0.92f - 0.04f * sin(p * 0.4f + 1f)), h * 0.46f), w * 0.66f * soft, 1.6f, if (frost) 0.42f else 0.46f)
    curtain(air.c3, Offset(w * (0.3f + 0.06f * sin(p * 0.3f + 2f)), h * 0.88f), w * 0.72f * soft, 1.3f, if (frost) 0.36f else 0.4f)
    val stroke = Stroke(width = (if (frost) 2.6f else 1.1f) * density, cap = StrokeCap.Round)
    air.streamlines().forEachIndexed { i, path ->
        val tint = when (i % 3) { 0 -> Color.White; 1 -> air.c1; else -> air.c2 }
        drawPath(path, tint, alpha = (if (frost) 0.12f else 0.16f) * (0.6f + 0.4f * ((i * 37) % 10) / 10f), style = stroke)
    }
}

private fun DrawScope.curtain(c: Color, center: Offset, radius: Float, stretch: Float, alpha: Float) {
    withTransform({ rotate(-24f, center); scale(1f, stretch, center) }) {
        drawCircle(Brush.radialGradient(listOf(c.copy(alpha = alpha), c.copy(alpha = alpha * 0.35f), Color.Transparent), center, radius), radius, center)
    }
}

/** Full-screen moving air: put it behind everything. */
@Composable
fun AirBackground(air: AirState, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) { drawAir(air, frost = false) }
}

/**
 * Liquid glass. Inside the shape the air is redrawn magnified around the element's center
 * (refraction). Toward the rim the glass gets thicker, so the magnification climbs in thin
 * steps (a curved edge, not a bezel), then a frost tint, a top sheen, a bright specular rim and
 * a faint iridescent inner edge. Moving the element (scrolling) moves the lens over the air,
 * so the bending changes live.
 */
fun Modifier.liquidGlass(
    air: AirState,
    corner: Dp,
    tint: Color = Color.White,
    tintAlpha: Float = 0.07f,
    lens: Float = 1.12f,
    rim: Dp = 10.dp,
): Modifier = composed {
    var pos by remember { mutableStateOf(Offset.Zero) }
    this
        .onGloballyPositioned { pos = it.positionInRoot() }
        .drawWithCache {
            val r = corner.toPx().coerceAtMost(size.minDimension / 2)
            val rimPx = rim.toPx().coerceAtMost(size.minDimension / 3)
            fun inset(d: Float) = Path().apply {
                addRoundRect(RoundRect(Rect(d, d, size.width - d, size.height - d), CornerRadius((r - d).coerceAtLeast(0f))))
            }
            val outline = inset(0f)
            // Rim bands from the outer edge inward. Bands get thinner toward the edge and bend more,
            // like the curved edge of a thick lens: magnification grows with the square of depth.
            val steps = if (rimPx > 9.dp.toPx()) 4 else 3
            val edges = List(steps + 1) { k -> rimPx * (1f - k.toFloat() / steps).let { it * it } } // rimPx .. 0
            val bands = List(steps) { k ->
                val outer = inset(edges[k + 1]); val inner = inset(edges[k])
                val t = (k + 1f) / steps
                Path().apply { op(outer, inner, PathOperation.Difference) } to lens * (1f + 0.26f * t * t)
            }
            val sheen = Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.20f), 0.38f to Color.White.copy(alpha = 0.04f),
                0.8f to Color.Transparent, 1f to Color.White.copy(alpha = 0.06f),
            )
            val specular = Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.04f), Color.White.copy(alpha = 0.45f)),
                start = Offset.Zero, end = Offset(size.width, size.height),
            )
            val iris = Brush.sweepGradient(listOf(Air.Cyan, Air.Violet, Air.Rose, Air.Amber, Air.Cyan), center = size.center)
            val hair = 1.dp.toPx()
            onDrawBehind {
                val c = Offset(pos.x + size.width / 2, pos.y + size.height / 2)
                clipPath(outline) {
                    withTransform({ translate(-pos.x, -pos.y); scale(lens, lens, c) }) { drawAir(air, frost = true) }
                    for ((band, s) in bands) clipPath(band) {
                        withTransform({ translate(-pos.x, -pos.y); scale(s, s, c) }) { drawAir(air, frost = true) }
                    }
                    drawRect(tint.copy(alpha = tintAlpha))
                    drawRect(sheen)
                }
                drawRoundRect(specular, cornerRadius = CornerRadius(r), style = Stroke(hair * 1.2f))
                drawRoundRect(
                    iris, alpha = 0.28f, topLeft = Offset(hair * 1.6f, hair * 1.6f),
                    size = Size(size.width - hair * 3.2f, size.height - hair * 3.2f),
                    cornerRadius = CornerRadius((r - hair * 1.6f).coerceAtLeast(0f)), style = Stroke(hair),
                )
            }
        }
}

/** A glass capsule button. Pressing pushes it in slightly and brightens the glass. */
@Composable
fun GlassButton(
    air: AirState,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    tintAlpha: Float = 0.10f,
    corner: Dp = 50.dp,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier
            .scale(if (pressed) 0.96f else 1f)
            .liquidGlass(air, corner, tint, if (pressed) tintAlpha + 0.12f else tintAlpha, lens = 1.2f, rim = 7.dp)
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
        content = content,
    )
}
