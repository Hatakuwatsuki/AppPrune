package local.appreclaim

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

// Long seeks can replace an entire viewport every frame. Paint its real rows
// without creating buttons, ripples and icon-loading jobs for packages in transit.
// Use the normal row's text styles, padding and minimum heights so release keeps
// the same item and pixel offset.
@Composable
internal fun ScrollRow(app: InstalledApp, tier: Tier, selectable: Boolean, widthPx: Int,
    text: TextMeasurer, modifier: Modifier) {
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val pad = with(density) { appRowPadding.roundToPx() }
    val icon = with(density) { appRowIconSize.roundToPx() }
    val labelX = pad + icon + with(density) { 12.dp.roundToPx() }
    val action = when {
        tier == Tier.CRITICAL -> stringResource(R.string.app_protected)
        selectable -> stringResource(R.string.uninstall)
        else -> stringResource(R.string.filter_system)
    }
    fun line(value: String, style: TextStyle, width: Int = Constraints.Infinity): TextLayoutResult =
        text.measure(value, style, overflow = TextOverflow.Ellipsis, maxLines = 1,
            constraints = Constraints(maxWidth = width.coerceAtLeast(1)))
    val actionText = line(action, if (selectable) type.labelLarge else type.labelMedium)
    val actionArea = with(density) {
        if (selectable) maxOf(72.dp.roundToPx(), actionText.size.width + 2 * 14.dp.roundToPx())
        else actionText.size.width + if (tier == Tier.CRITICAL) 20.dp.roundToPx() else 0
    }
    val labelWidth = widthPx - pad - actionArea - with(density) { 6.dp.roundToPx() } - labelX
    val title = line(app.label, type.titleMedium, labelWidth)
    val pkg = line(app.pkg, type.bodySmall, labelWidth)
    val disabled = if (app.enabled) null else line(stringResource(R.string.detail_disabled), type.bodySmall, labelWidth)
    val lines = title.size.height + pkg.size.height + (disabled?.size?.height ?: 0)
    val buttonHeight = with(density) { maxOf(40.dp.roundToPx(), actionText.size.height + 2 * appRowButtonVerticalPadding.roundToPx()) }
    val actionHeight = with(density) { if (selectable) maxOf(appRowMinActionHeight.roundToPx(), buttonHeight) else actionText.size.height }
    val height = 2 * pad + maxOf(icon, lines, actionHeight)
    val bitmap = IconStore.cached(app.iconKey)
    val lock = if (tier == Tier.CRITICAL) rememberVectorPainter(Icons.Filled.Lock) else null
    val initial = if (bitmap == null) line(app.label.take(1).ifBlank { "?" }, type.titleMedium) else null
    Canvas(modifier.fillMaxWidth().height(with(density) { height.toDp() })) {
        val middle = size.height / 2
        drawRoundRect(colors.surfaceContainerLow, cornerRadius = CornerRadius(16.dp.toPx()))
        if (bitmap != null) {
            drawImage(bitmap, dstOffset = IntOffset(pad, (middle-icon/2f).toInt()), dstSize = IntSize(icon, icon))
        } else if (initial != null) {
            drawCircle(colors.surfaceContainerHighest, icon / 2f, Offset(pad + icon/2f, middle))
            drawText(initial, colors.onSurfaceVariant, Offset(pad+(icon-initial.size.width)/2f, middle-initial.size.height/2f))
        }
        val y = middle - lines / 2f
        drawText(title, colors.onSurface, Offset(labelX.toFloat(), y))
        drawText(pkg, colors.onSurfaceVariant, Offset(labelX.toFloat(), y + title.size.height))
        if (disabled != null) drawText(disabled, colors.onSurfaceVariant,
            Offset(labelX.toFloat(), y + title.size.height + pkg.size.height))
        val right = size.width - pad
        val cx = if (selectable) right - actionArea / 2f else right - actionText.size.width / 2f
        if (selectable) {
            val pillWidth = maxOf(58.dp.toPx(), actionText.size.width + 28.dp.toPx())
            drawRoundRect(colors.secondaryContainer, Offset(cx - pillWidth/2, middle - buttonHeight/2f),
                Size(pillWidth, buttonHeight.toFloat()), CornerRadius(buttonHeight/2f))
        }
        if (lock != null) {
            translate(right - actionArea, middle - 8.dp.toPx()) {
                with(lock) { draw(Size(16.dp.toPx(), 16.dp.toPx()), colorFilter = ColorFilter.tint(colors.onSurfaceVariant)) }
            }
        }
        drawText(actionText, if (selectable) colors.onSecondaryContainer else colors.onSurfaceVariant,
            Offset(cx - actionText.size.width/2f, middle - actionText.size.height/2f))
    }
}
