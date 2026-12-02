package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The emblem's own colours: the same in every theme, like a seal. */
private object Compass {
    val GoldLight = Color(0xFFF7DC7A)
    val Gold = Color(0xFFD4A537)
    val GoldDark = Color(0xFF8A6414)
    val Indigo = Color(0xFF2B3078)
    val Night = Color(0xFF14173F)
    val Sapphire = Color(0xFF1E2F8F)
    val Glow = Color(0xFF41D9FF)
}

/**
 * The refresh spinner: a gold compass rose on night indigo, after the Grok Imagine design, with a cyan arc that
 * sweeps the ring while mail is fetched. [progress] (0 to 1) draws the arc as far as a pull has gone; null spins.
 */
@Composable
fun CompassSpinner(modifier: Modifier = Modifier, size: Dp = 48.dp, progress: Float? = null) {
    val spin = rememberInfiniteTransition(label = "compass")
    val arcTurn by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(ArcTurnMs, easing = LinearEasing)), label = "arc")
    val arcLength by spin.animateFloat(
        MinSweep, MaxSweep, infiniteRepeatable(tween(ArcBreathMs), RepeatMode.Reverse), label = "sweep",
    )
    val roseTurn by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(RoseTurnMs, easing = LinearEasing)), label = "rose")
    val semantics = if (progress == null) Modifier.progressSemantics() else Modifier.progressSemantics(progress.coerceIn(0f, 1f))
    Canvas(modifier.size(size).then(semantics)) {
        if (progress == null) {
            drawCompass(arcStart = arcTurn - 90f, arcSweep = arcLength, roseAngle = roseTurn)
        } else {
            val p = progress.coerceIn(0f, 1f)
            drawCompass(arcStart = -90f, arcSweep = p * MaxPullSweep, roseAngle = p * QuarterTurn)
        }
    }
}

/** For PullToRefreshBox: the compass comes down with the pull, then spins while refreshing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompassRefreshIndicator(state: PullToRefreshState, isRefreshing: Boolean, modifier: Modifier = Modifier) {
    val fraction = state.distanceFraction
    if (!isRefreshing && fraction <= 0f) return
    Box(
        modifier.graphicsLayer {
            val reach = (PullToRefreshDefaults.PositionalThreshold + RestingDrop).toPx()
            // The compass still travels the usual distance; only the pull needed to set it off is shorter.
            val pulled = if (isRefreshing) reach else min(fraction, 1f) * reach
            translationY = pulled - size.height * Half
            val grow = if (isRefreshing) 1f else min(fraction, 1f)
            scaleX = grow
            scaleY = grow
            alpha = grow
        },
    ) {
        CompassSpinner(size = IndicatorSize, progress = if (isRefreshing) null else fraction)
    }
}

private fun DrawScope.drawCompass(arcStart: Float, arcSweep: Float, roseAngle: Float) {
    val r = min(size.width, size.height) / 2f
    val c = center
    val gold = Brush.sweepGradient(listOf(Compass.GoldLight, Compass.Gold, Compass.GoldDark, Compass.Gold, Compass.GoldLight), c)

    // Night-indigo face and the gold rim.
    drawCircle(Brush.radialGradient(listOf(Compass.Indigo, Compass.Night), c, r * Face), r * Face, c)
    drawCircle(gold, r * Rim, c, style = Stroke(r * RimWidth))
    drawCircle(gold, r * InnerRing, c, style = Stroke(r * Thin))

    // The cyan arc, with a soft glow under it, in the channel between the rim and the inner ring.
    val track = r * Track
    val box = Size(track * 2, track * 2)
    val topLeft = Offset(c.x - track, c.y - track)
    for ((width, alpha) in Glow) {
        drawArc(Compass.Glow.copy(alpha = alpha), arcStart, arcSweep, false, topLeft, box, style = Stroke(r * width, cap = StrokeCap.Round))
    }

    // The eight-point rose, turning slowly: four long points, four short.
    rotate(roseAngle, c) {
        // Fine spokes between the points, as in the design's wheel.
        for (i in 0 until Spokes) {
            val dir = unit(i * (360f / Spokes) + 360f / Spokes / 2)
            drawLine(Compass.Gold.copy(alpha = SpokeAlpha), c + dir * (r * Hub), c + dir * (r * InnerRing), strokeWidth = r * SpokeWidth)
        }
        for (i in 0 until Points) {
            val long = i % 2 == 0
            drawPoint(c, angle = i * (360f / Points), reach = r * (if (long) LongPoint else ShortPoint), half = r * (if (long) LongHalf else ShortHalf))
        }
    }
    drawCircle(Compass.Night, r * Hub, c)
    drawCircle(gold, r * Hub, c, style = Stroke(r * HubRim))

    // Four sapphire-set diamonds on the rim, fixed like the cardinal marks of a compass.
    for (i in 0 until Cardinals) drawDiamond(c, angle = i * (360f / Cardinals), at = r * Rim, half = r * Diamond)
}

/** One point of the rose: a kite from the hub to [reach], light on one side and shaded on the other. */
private fun DrawScope.drawPoint(c: Offset, angle: Float, reach: Float, half: Float) {
    val dir = unit(angle)
    val side = unit(angle + QuarterTurn)
    val tip = c + dir * reach
    val base = c + dir * (half * BaseOffset)
    val left = base + side * half
    val right = base - side * half
    drawPath(Path().apply { moveTo(c.x, c.y); lineTo(left.x, left.y); lineTo(tip.x, tip.y); close() }, Compass.GoldLight)
    drawPath(Path().apply { moveTo(c.x, c.y); lineTo(right.x, right.y); lineTo(tip.x, tip.y); close() }, Compass.GoldDark)
}

/** A gold diamond with a sapphire set in it, on the rim. */
private fun DrawScope.drawDiamond(c: Offset, angle: Float, at: Float, half: Float) {
    val dir = unit(angle)
    val side = unit(angle + QuarterTurn)
    val mid = c + dir * at
    fun diamond(h: Float) = Path().apply {
        val out = mid + dir * (h * DiamondLength)
        val inn = mid - dir * (h * DiamondLength)
        moveTo(out.x, out.y)
        (mid + side * h).let { lineTo(it.x, it.y) }
        lineTo(inn.x, inn.y)
        (mid - side * h).let { lineTo(it.x, it.y) }
        close()
    }
    drawPath(diamond(half), Brush.linearGradient(listOf(Compass.GoldLight, Compass.GoldDark), mid - side * half, mid + side * half))
    drawPath(diamond(half * Gem), Compass.Sapphire)
}

private fun unit(degrees: Float): Offset {
    val a = Math.toRadians(degrees.toDouble() - QuarterTurn)
    return Offset(cos(a).toFloat(), sin(a).toFloat())
}

private const val ArcTurnMs = 1100
private const val ArcBreathMs = 900
private const val RoseTurnMs = 9000
private const val MinSweep = 40f
private const val MaxSweep = 200f
private const val MaxPullSweep = 300f
private const val QuarterTurn = 90f
private const val Half = 0.5f
private val IndicatorSize = 88.dp

/**
 * How far the list must be pulled down to check for mail. Material's own distance (80dp, which is twice that under
 * the finger) was easy to fall short of with a thumb, and a short pull then did nothing.
 */
val EasyPullThreshold = 48.dp

/** How far below the top the compass rests while refreshing: the pull distance plus a little, so all of it shows. */
private val RestingDrop = 32.dp

// Proportions of the radius, measured off the design.
private const val Face = 0.86f
private const val Rim = 0.86f
private const val RimWidth = 0.08f
private const val InnerRing = 0.70f
private const val Thin = 0.025f
private const val Track = 0.78f
private val Glow = listOf(0.16f to 0.18f, 0.10f to 0.35f, 0.055f to 1f)
private const val Points = 8
private const val Spokes = 16
private const val SpokeAlpha = 0.55f
private const val SpokeWidth = 0.014f
private const val LongPoint = 0.68f
private const val ShortPoint = 0.48f
private const val LongHalf = 0.10f
private const val ShortHalf = 0.07f
private const val BaseOffset = 1.6f
private const val Hub = 0.19f
private const val HubRim = 0.04f
private const val Cardinals = 4
private const val Diamond = 0.09f
private const val DiamondLength = 1.5f
private const val Gem = 0.5f
