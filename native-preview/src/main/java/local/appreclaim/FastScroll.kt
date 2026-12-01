@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package local.appreclaim

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyLayoutScrollScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutScrollScope
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private val railTouchWidth = 48.dp
private val railPressGrowth = 6.dp
private val railThumbWidth = 6.dp
private val railEdgeInset = 6.dp

/** Offer fast scrolling only when there is a full viewport of additional content. */
internal fun fastScrollThumbLengthDp(contentHeight: Int, viewportHeight: Int): Int? {
    if (viewportHeight <= 0 || contentHeight <= 0) return null
    val visibleShare = viewportHeight.toFloat() / contentHeight
    if (visibleShare > .5f) return null
    return (52f + 40f * visibleShare).roundToInt()
}

// Distances outside the viewport, in fractional rows. A clipped header, row or
// footer uses its own measured height. Both distances vary monotonically, even
// when a short list can scroll by less than the height of a single row.
internal data class ViewportPosition(
    val before: Float, val after: Float, val leadingHeight: Int, val trailingHeight: Int,
) {
    val fraction: Float get() = if (before + after > 0f) before / (before + after) else 0f
    fun errorInRows(target: Float) = target * after - (1f - target) * before
    fun correction(target: Float): Float =
        errorInRows(target) / ((1f - target) / leadingHeight + target / trailingHeight)
}

private fun LazyListState.position(): ViewportPosition {
    val info = layoutInfo
    val first = info.visibleItemsInfo.firstOrNull() ?: return ViewportPosition(0f, 0f, 1, 1)
    val last = info.visibleItemsInfo.last()
    val finalIndex = info.totalItemsCount - 1
    fun extent(index: Int, size: Int) =
        (size + if (index == finalIndex) info.afterContentPadding else 0).coerceAtLeast(1)
    val leading = extent(first.index, first.size)
    val trailing = extent(last.index, last.size)
    val before = if (canScrollBackward)
        first.index + ((info.viewportStartOffset - first.offset).toFloat() / leading).coerceIn(0f, 1f)
    else 0f
    val after = if (canScrollForward)
        finalIndex - last.index + ((last.offset + trailing - info.viewportEndOffset).toFloat() / trailing).coerceIn(0f, 1f)
    else 0f
    return ViewportPosition(before, after, leading, trailing)
}

private fun LazyLayoutScrollScope.seek(state: LazyListState, target: Float, travelPx: Float) {
    val lastIndex = state.layoutInfo.totalItemsCount - 1
    if (lastIndex < 0) return
    if (target == 0f || target == 1f) {
        if ((target == 0f && !state.canScrollBackward) || (target == 1f && !state.canScrollForward)) return
        snapToItem(if (target == 0f) 0 else lastIndex, 0)
        if (target == 1f && state.canScrollForward) scrollBy(
            (state.layoutInfo.visibleItemsInfo.last().size + state.layoutInfo.afterContentPadding).toFloat()
        )
        return
    }

    var position = state.position()
    val rows = position.errorInRows(target)
    if (abs(rows) >= 2f) {
        // Cross a long distance in one layout. Refine within the destination viewport.
        val estimated = (position.before + rows).coerceIn(0f, lastIndex.toFloat())
        val index = estimated.toInt()
        snapToItem(index, ((estimated - index) * position.leadingHeight).roundToInt())
        position = state.position()
        // A long jump may already be within half a display pixel. Avoid a
        // second measure of the destination when it cannot move the handle.
        if (abs(position.fraction - target) * travelPx < .5f) return
    }
    var moved = 0f
    var lower = Float.NEGATIVE_INFINITY
    var upper = Float.POSITIVE_INFINITY
    while (true) {
        val delta = position.correction(target)
        if (abs(delta) <= .5f) return
        if (delta > 0f) lower = moved else upper = moved
        if (upper - lower <= 1f) return
        val candidate = moved + delta
        val next = if (candidate > lower && candidate < upper) candidate else (lower + upper) / 2f
        val step = (next - moved).roundToInt()
        if (step == 0) return
        val consumed = scrollBy(step.toFloat())
        if (abs(consumed) < .5f) return
        moved += consumed
        position = state.position()
    }
}

private data class RailGrab(
    val id: PointerId,
    val downY: Float,
    val startY: Float,
    val top: Float,
    val height: Float,
    val seekToTouch: Boolean,
    val thumbLength: Dp,
)

private suspend fun AwaitPointerEventScope.awaitRailDrag(down: PointerInputChange): PointerInputChange? {
    val slop = viewConfiguration.touchSlop
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            ?: return null
        if (!change.pressed || change.isConsumed) return null
        val delta = change.position - down.position
        if (abs(delta.x) > slop && abs(delta.x) > abs(delta.y)) return null
        if (abs(delta.y) > slop) return change
    }
}

@Composable
internal fun ListWithScrollRail(
    state: LazyListState,
    thumbLength: Dp?,
    sidePadding: Dp,
    bottomSpace: Dp,
    onLongDrag: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val view = LocalView.current
    val direction = LocalLayoutDirection.current
    val notifyDrag by rememberUpdatedState(onLongDrag)
    val topInset = 12.dp
    val bottomInset = 16.dp + bottomSpace
    val enabled = thumbLength != null
    var grabbedLength by remember(state) { mutableStateOf<Dp?>(null) }
    val grabbed = grabbedLength != null
    // Draw and hit-test the same geometry throughout a grab.
    val idleLength = grabbedLength ?: thumbLength ?: 0.dp
    val slotLength = idleLength + railPressGrowth
    val latestLength = rememberUpdatedState(idleLength)
    var linger by remember(state) { mutableStateOf(false) }
    val active = grabbed || state.isScrollInProgress
    LaunchedEffect(enabled, active, linger) {
        if (!enabled) {
            linger = false
        } else if (active) {
            linger = true
        } else if (linger) {
            delay(1500)
            linger = false
        }
    }
    val shown = enabled && (active || linger)
    val gripVisible = rememberUpdatedState(shown)
    val opacity = animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) 80 else 160), label = "Thumb opacity")
    val growth by animateDpAsState(if (grabbed) railPressGrowth else 0.dp, tween(100), label = "Thumb press")

    // The input handler is on the list's parent. A tap within the cards reaches
    // their controls; only a vertical drag starting beside the visible thumb is captured there.
    val gestures = if (enabled) Modifier.pointerInput(state, view, direction, sidePadding, bottomInset) {
        while (true) {
            val grip = awaitPointerEventScope {
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                val endDistance = if (direction == LayoutDirection.Ltr) size.width - down.position.x else down.position.x
                if (endDistance !in 0f..railTouchWidth.toPx()) return@awaitPointerEventScope null

                val inset = topInset.roundToPx().toFloat()
                val height = size.height - bottomInset.roundToPx() - inset
                val idleThumb = latestLength.value
                val handle = (idleThumb + railPressGrowth).roundToPx().toFloat()
                val downY = down.position.y - inset
                if (height <= handle || downY !in 0f..height) return@awaitPointerEventScope null

                val thumbTop = (height - handle) * state.position().fraction
                val padding = 8.dp.toPx()
                val besideThumb = downY in (thumbTop - padding)..(thumbTop + handle + padding)
                val inMargin = endDistance <= sidePadding.roundToPx()
                if (!inMargin && (!gripVisible.value || !besideThumb)) return@awaitPointerEventScope null

                currentEvent.motionEvent?.let { view.requestUnbufferedDispatch(it) }
                val start = if (inMargin) down else awaitRailDrag(down) ?: return@awaitPointerEventScope null
                start.consume()
                RailGrab(down.id, downY, start.position.y - inset, inset, height, !besideThumb, idleThumb)
            } ?: continue

            val handle = (grip.thumbLength + railPressGrowth).roundToPx().toFloat()
            val distance = grip.height - handle
            grabbedLength = grip.thumbLength
            linger = true
            try {
                view.performHapticFeedback(
                    if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.GESTURE_START,
                )
                state.scroll(MutatePriority.UserInput) {
                    val scroll = LazyLayoutScrollScope(state, this)
                    var desired = state.position().fraction * distance
                    var previousY = grip.downY
                    if (grip.seekToTouch) {
                        desired = (previousY - handle / 2).coerceIn(0f, distance)
                        scroll.seek(state, desired / distance, distance)
                    }

                    // A long fling of the thumb can create several input samples per display frame.
                    // The thumb continues to read the laid out list as the newest sample is applied.
                    var pending = false
                    val longList = state.layoutInfo.totalItemsCount > 4 * state.layoutInfo.visibleItemsInfo.size
                    if (longList) notifyDrag(true)
                    val place = Runnable {
                        pending = false
                        scroll.seek(state, desired / distance, distance)
                    }
                    fun update(localY: Float) {
                        val y = localY.coerceIn(0f, grip.height)
                        val dy = y - previousY
                        previousY = y
                        if (dy == 0f) return
                        desired = when {
                            dy > 0 && y >= grip.height - 1 -> distance
                            dy < 0 && y <= 1 -> 0f
                            else -> (desired + dy).coerceIn(0f, distance)
                        }
                        if (!longList) {
                            scroll.seek(state, desired / distance, distance)
                        } else if (!pending) {
                            pending = true
                            view.postOnAnimation(place)
                        }
                    }
                    try {
                        update(grip.startY)
                        awaitPointerEventScope {
                            while (currentEvent.changes.any { it.id == grip.id && it.pressed }) {
                                val change = awaitPointerEvent(PointerEventPass.Initial).changes
                                    .firstOrNull { it.id == grip.id } ?: break
                                if (change.isConsumed) break
                                update(change.position.y - grip.top)
                                change.consume()
                                if (!change.pressed) {
                                    if (pending) {
                                        view.removeCallbacks(place)
                                        place.run()
                                    }
                                    break
                                }
                            }
                        }
                    } finally {
                        view.removeCallbacks(place)
                    }
                }
            } finally {
                grabbedLength = null
                notifyDrag(false)
            }
        }
    } else Modifier

    Box(modifier.then(gestures)) {
        content()
        if (enabled) {
            BoxWithConstraints(Modifier.matchParentSize().padding(top = topInset, bottom = bottomInset)) {
                if (maxHeight <= slotLength) return@BoxWithConstraints
                val travelPx = with(LocalDensity.current) { (maxHeight - slotLength).roundToPx() }
                fun thumbTop() = (travelPx * state.position().fraction).roundToInt()
                val color = MaterialTheme.colorScheme.primary
                val exclusion = if (shown) Modifier.systemGestureExclusion() else Modifier
                Box(
                    Modifier.align(Alignment.TopEnd).width(railTouchWidth).fillMaxHeight()
                        .testTag("list-scroll-rail")
                        .drawBehind {
                            val alpha = opacity.value * if (grabbed) 1f else .70f
                            if (alpha == 0f) return@drawBehind
                            val width = railThumbWidth.roundToPx().toFloat()
                            val length = (idleLength + growth).roundToPx().toFloat()
                            val inset = railEdgeInset.roundToPx().toFloat()
                            val left = if (direction == LayoutDirection.Ltr) size.width - inset - width else inset
                            // The list can move after placement. Paint against the latest laid-out position.
                            val top = thumbTop() + (slotLength.roundToPx() - length) / 2f
                            drawRoundRect(
                                color = color.copy(alpha = alpha),
                                topLeft = Offset(left, top),
                                size = Size(width, length),
                                cornerRadius = CornerRadius(width / 2),
                            )
                        },
                ) {
                    Box(
                        Modifier.align(Alignment.TopEnd).offset { IntOffset(0, thumbTop()) }
                            .width(railTouchWidth).height(slotLength).then(exclusion),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        val handleLabel = stringResource(R.string.scroll_handle)
                        val handleStatus = stringResource(if (grabbed) R.string.scroll_grabbed else R.string.scroll_drag_hint)
                        val description = if (shown) Modifier.semantics {
                            contentDescription = handleLabel
                            stateDescription = handleStatus
                        } else Modifier
                        Spacer(
                            Modifier.padding(end = railEdgeInset).width(railThumbWidth).height(slotLength)
                                .testTag("list-scroll-handle").then(description),
                        )
                    }
                }
            }
        }
    }
}
