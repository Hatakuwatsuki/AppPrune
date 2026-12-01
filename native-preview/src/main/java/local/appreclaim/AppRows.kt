package local.appreclaim

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal val appRowPadding = 10.dp
internal val appRowIconSize = 44.dp
internal val appRowMinActionHeight = 48.dp
internal val appRowButtonVerticalPadding = 8.dp

@Composable
internal fun AppIcon(app: InstalledApp, size: Dp) {
    val cacheKey = remember(app.pkg, app.lastUpdate) { app.iconKey }
    val pm = LocalContext.current.packageManager
    val icon = IconStore.cached(cacheKey) ?: key(cacheKey, pm) {
        val decoded by produceState<ImageBitmap?>(initialValue = null, cacheKey, pm) {
            value = IconStore.load(pm, cacheKey)
        }
        decoded
    }
    if (icon != null) {
        Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(size))
    } else {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.size(size)) {
            Box(contentAlignment = Alignment.Center) {
                Text(app.label.take(1).ifBlank { "?" }, style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean, pkg: String) {
    AnimatedVisibility(
        visible = selected,
        enter = scaleIn(tween(180), initialScale = .66f) + fadeIn(tween(140)),
        exit = scaleOut(tween(140), targetScale = .66f) + fadeOut(tween(120)),
    ) {
        Icon(Icons.Filled.Check, stringResource(R.string.selected), Modifier.size(20.dp).testTag("mark-$pkg"),
            tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun AppRow(
    app: InstalledApp,
    tier: Tier,
    canRemoveSystem: Boolean,
    selectMode: Boolean,
    selectable: Boolean,
    selected: Boolean,
    struck: Boolean,
    onToggleSelect: () -> Unit,
    onOpen: () -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
    uninstallEnabled: Boolean = true,
    interactive: Boolean = true,
    onLongClick: (() -> Unit)? = null,
) {
    // Selection mode taps tint the whole card; normal mode taps open the details.
    val removal = if (struck) LocalRemovalMotion.current else null
    val rowClick: (() -> Unit)? = when {
        struck || !interactive -> null
        selectMode && selectable -> onToggleSelect
        !selectMode -> onOpen
        else -> null
    }
    val rowLongClick = onLongClick.takeIf { !struck && interactive && !selectMode }
    val background by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow,
        animationSpec = tween(180),
        label = "选中",
    )
    Box(modifier.fillMaxWidth().then(if (removal == null) Modifier else Modifier.removalFold(removal))) {
        Row(
            modifier = Modifier.fillMaxWidth().testTag("row-${app.pkg}")
                .clip(MaterialTheme.shapes.large)
                .then(if (removal == null) Modifier else Modifier.drawWithContent {
                    drawContent()
                    val shade = removal.timing.shadeAlpha(removal.clock.value)
                    if (shade > 0f) drawRect(Color.Black.copy(alpha = shade))
                })
                .background(background)
                .combinedClickable(
                    enabled = rowClick != null || rowLongClick != null,
                    hapticFeedbackEnabled = false,
                    onClickLabel = when {
                        rowClick == null -> null
                        selectMode -> stringResource(if (selected) R.string.deselect_app else R.string.select_app, app.label)
                        else -> stringResource(R.string.view_app_details, app.label)
                    },
                    onClick = { rowClick?.invoke() },
                    onLongClickLabel = if (rowLongClick != null) stringResource(R.string.select_apps) else null,
                    onLongClick = rowLongClick,
                )
                .padding(appRowPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.weight(1f).testTag("row-content-${app.pkg}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AppIcon(app, appRowIconSize)
                Column(Modifier.weight(1f)) {
                    Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium)
                    Text(app.pkg, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!app.enabled) Text(stringResource(R.string.detail_disabled), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            when {
                tier == Tier.CRITICAL -> Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.Lock, null, modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.app_protected), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                !selectable -> Text(stringResource(R.string.filter_system), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Box(
                    Modifier.widthIn(min = 72.dp).heightIn(min = appRowMinActionHeight),
                    contentAlignment = Alignment.Center,
                ) {
                    // Keep the same text/icon column and row bounds in both modes.
                    if (selectMode) {
                        SelectionMark(selected, app.pkg)
                    } else {
                        FilledTonalButton(
                            onClick = onUninstall,
                            enabled = !struck && uninstallEnabled && interactive,
                            modifier = Modifier.testTag("uninstall-${app.pkg}"),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = appRowButtonVerticalPadding),
                        ) { Text(stringResource(R.string.uninstall), maxLines = 1) }
                    }
                }
            }
        }
        if (removal != null) {
            val gray = if (isSystemInDarkTheme()) Color(0xFF8A8A8A) else Color(0xFF7A7A7A)
            Canvas(Modifier.matchParentSize().padding(horizontal = 12.dp)) {
                val strike = removal.timing.strike(removal.clock.value)
                if (strike > 0f) {
                    val y = size.height * .5f
                    drawLine(gray, Offset(0f, y), Offset(size.width * strike, y),
                        strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
    }
}

/** The top edge acts as a hinge. Actual layout height follows the fold, pulling the next row up. */
private fun Modifier.removalFold(motion: RemovalMotion): Modifier = clipToBounds().layout { measurable, constraints ->
    val card = measurable.measure(constraints)
    val fold = motion.timing.fold(motion.clock.value)
    val height = (card.height * (1f - fold)).roundToInt().coerceAtLeast(constraints.minHeight)
    layout(card.width, height) {
        if (height > 0) card.placeRelativeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(.5f, 0f)
            scaleY = 1f - fold
            rotationX = -28f * fold
            alpha = 1f - .5f * fold
        }
    }
}
