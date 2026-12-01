package local.appreclaim

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.abs
import kotlin.math.roundToInt

private val drawerOpenEasing = CubicBezierEasing(.22f, .24f, .24f, .88f)
private val drawerCloseEasing = Easing { progress ->
    val remaining = 1f - progress
    1f - remaining * remaining
}

internal fun drawerSpec(distance: Float, open: Boolean): TweenSpec<Float> = tween(
    durationMillis = (distance * if (open) 290 else 185).roundToInt(),
    easing = if (open) drawerOpenEasing else drawerCloseEasing,
)

internal suspend fun seekDrawer(openness: Animatable<Float, AnimationVector1D>, open: Boolean) {
    val end = if (open) 1f else 0f
    val spec = drawerSpec(abs(end - openness.value), open)
    if (spec.durationMillis == 0) openness.snapTo(end)
    else openness.animateTo(end, spec)
}

internal object RemovalTiming {
    const val strikeMs = 135
    private const val foldMs = 225

    val totalMs get() = strikeMs + foldMs
    fun strike(elapsedMs: Float) = (elapsedMs / strikeMs).coerceIn(0f, 1f)
    fun shadeAlpha(elapsedMs: Float) = .26f * strike(elapsedMs)
    fun fold(elapsedMs: Float) = FastOutSlowInEasing.transform(((elapsedMs - strikeMs) / foldMs).coerceIn(0f, 1f))
}

internal class RemovalMotion(
    val clock: Animatable<Float, AnimationVector1D>,
) {
    val timing = RemovalTiming

    suspend fun play() {
        clock.snapTo(0f)
        clock.animateTo(timing.totalMs.toFloat(), tween(timing.totalMs, easing = LinearEasing))
    }
}

internal val LocalRemovalMotion = staticCompositionLocalOf<RemovalMotion?> { null }
