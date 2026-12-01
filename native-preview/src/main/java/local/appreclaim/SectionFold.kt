package local.appreclaim

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import kotlin.math.abs
import kotlin.math.roundToInt

@Stable
internal class SectionFold(
    val progress: Animatable<Float, AnimationVector1D>,
    val rows: List<InstalledApp>,
    val closing: Boolean,
)

internal fun foldPreviewLimit(viewportHeightPx: Int, rowHeightPx: Int): Int =
    (viewportHeightPx.coerceAtLeast(0) / rowHeightPx.coerceAtLeast(1) + 2).coerceAtLeast(4)

internal fun foldDuration(current: Float, end: Float): Int =
    (abs(end - current) * if (end == 0f) 200 else 235).roundToInt()

internal fun foldRowHeight(fullHeight: Int, progress: Float): Int =
    (fullHeight * progress.coerceIn(0f, 1f)).roundToInt()

/** Report the animated height to LazyColumn, including each row's trailing spacing. */
internal fun Modifier.sectionFold(fold: SectionFold): Modifier = clipToBounds().layout { measurable, constraints ->
    val child = measurable.measure(constraints)
    val progress = fold.progress.value
    val height = foldRowHeight(child.height, progress).coerceAtLeast(constraints.minHeight)
    layout(child.width, height) {
        if (height > 0) child.placeRelativeWithLayer(0, 0) {
            val opacity = ((progress - .25f) / .67f).coerceIn(0f, 1f)
            alpha = opacity * opacity * (3f - 2f * opacity)
        }
    }
}
