@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package local.appreclaim

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val filters = listOf(R.string.filter_all, R.string.filter_regular, R.string.filter_system)
private val listSidePadding = 20.dp
private val listRowGap = 6.dp
private val listBottomPadding = 24.dp
private val sectionMinHeight = 48.dp

private suspend fun LazyListState.scrollToListEdge(bottom: Boolean) {
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0) return
    scrollToItem(if (bottom) last else 0)
    if (bottom && canScrollForward) {
        scrollBy((layoutInfo.visibleItemsInfo.last().size + layoutInfo.afterContentPadding).toFloat())
    }
}

private suspend fun LazyListState.animateBackToTop() {
    if (!canScrollBackward) return
    // From far down the list, finish with a short animation through the header.
    if (firstVisibleItemIndex > layoutInfo.visibleItemsInfo.size) scrollToItem(1)
    animateScrollToItem(0)
}

/** Built once per changed package snapshot, off the UI thread. */
internal class Catalog(val apps: List<InstalledApp>) {
    val userCount = apps.count { !it.system }
    val sections = listOf(
        buildSections(apps, showUser = true, showSystem = true),
        buildSections(apps, showUser = true, showSystem = false),
        buildSections(apps, showUser = false, showSystem = true),
    )
    val byPackage = apps.associateBy { it.pkg }
    val firstIcons = sections.first().asSequence().flatMap { it.apps.asSequence() }.take(30)
        .map { it.iconKey }.toList()
}

private val Section.foldKey: String
    get() = if (apps.first().system) "s:${title.removePrefix("系统 · ")}" else "u:$title"

@Composable
internal fun ListScreen(
    catalog: Catalog?,
    self: String,
    mode: Mode,
    availability: Availability,
    catalogState: CatalogState?,
    refreshing: Boolean,
    busy: Boolean,
    batchReceipt: UninstallPlan?,
    snackbar: SnackbarHostState,
    canRemoveSystem: Boolean,
    privileged: Boolean,
    striking: Set<String>,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    onMonitor: () -> Unit,
    onGrantList: () -> Unit,
    onOpen: (InstalledApp) -> Unit,
    onUninstall: (InstalledApp) -> Unit,
    onBatchUninstall: (List<InstalledApp>) -> Unit,
    selectionBackEnabled: Boolean = true,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var collapsed by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var selection by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var handledBatch by rememberSaveable { mutableStateOf<String?>(null) }
    val catalogComplete = catalogState == CatalogState.AVAILABLE || catalogState == CatalogState.EMPTY
    val canSubmit = catalogComplete && !refreshing && !busy
    LaunchedEffect(catalog, catalogComplete) {
        if (catalogComplete && catalog != null) {
            val current = selection.filter { it in catalog.byPackage }
            if (current.size != selection.size) {
                selection = ArrayList(current)
                if (current.isEmpty()) selectMode = false
            }
        }
    }
    LaunchedEffect(batchReceipt?.id) {
        if (batchReceipt != null && handledBatch != batchReceipt.id) {
            val accepted = batchReceipt.targets.map { it.pkg }.toSet()
            selection = ArrayList(selection.filterNot { it in accepted })
            handledBatch = batchReceipt.id
            if (selection.isEmpty()) selectMode = false
        }
    }
    val term = query.trim()
    // Start every search expanded so an existing fold cannot hide a matching app.
    var searchCollapsed by rememberSaveable(term) { mutableStateOf(arrayListOf<String>()) }
    val currentCollapsed = if (term.isEmpty()) collapsed else searchCollapsed
    val sections = catalog?.sections?.get(filter).orEmpty()
    val visible = remember(sections, term) {
        if (term.isEmpty()) sections else sections.mapNotNull { section ->
            val hits = section.apps.filter { it.label.contains(term, true) || it.pkg.contains(term, true) }
            if (hits.isEmpty()) null else section.copy(apps = hits)
        }
    }
    val groupedSections = remember(visible) { visible.filterNot { it.isFlat } }
    val groupKeys = remember(groupedSections) { groupedSections.map { it.foldKey }.toSet() }
    val collapsedSet = remember(currentCollapsed) { currentCollapsed.toHashSet() }
    val selectedSet = remember(selection) { selection.toHashSet() }
    val listState = rememberLazyListState()
    var scrubbingLongList by remember { mutableStateOf(false) }
    val railText = rememberTextMeasurer(cacheSize = 160)
    val viewport by remember(listState) { derivedStateOf { listState.layoutInfo.viewportSize } }
    val viewportWidth = viewport.width
    val density = LocalDensity.current
    val listPaddingPx = with(density) { 2 * listSidePadding.roundToPx() }
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val folds = remember(visible, filter) { mutableStateMapOf<String, SectionFold>() }
    val nominalRowHeight = with(LocalDensity.current) { 64.dp.roundToPx() }

    fun setCollapsed(target: Set<String>) {
        val before = if (term.isEmpty()) collapsed.toSet() else searchCollapsed.toSet()
        val layout = listState.layoutInfo
        val inViewport = layout.visibleItemsInfo.map { it.key }.toSet()
        // Share one viewport of preview rows across the groups being opened.
        var openingRowsLeft = foldPreviewLimit(layout.viewportSize.height, nominalRowHeight)
        for (section in groupedSections) {
            val key = section.foldKey
            val opening = key !in target
            if ((key !in before) == opening) continue
            val previous = folds[key]
            val nearbyOpening = opening && (previous != null || "section-$key" in inViewport)
            val rows = when {
                !opening -> section.apps.filter { it.pkg in inViewport }
                nearbyOpening -> section.apps.take(openingRowsLeft)
                else -> emptyList()
            }
            if (rows.isEmpty() && !nearbyOpening) {
                folds.remove(key)
                continue
            }
            if (nearbyOpening) openingRowsLeft -= rows.size

            val progress = previous?.progress ?: Animatable(if (opening) 0f else 1f)
            val motion = SectionFold(progress, rows, closing = !opening)
            folds[key] = motion
            scope.launch {
                if (folds[key] !== motion) return@launch
                val end = if (opening) 1f else 0f
                val duration = foldDuration(progress.value, end)
                try {
                    if (duration == 0) progress.snapTo(end)
                    else progress.animateTo(end, tween(duration, easing = FastOutSlowInEasing))
                } finally {
                    if (folds[key] === motion) folds.remove(key)
                }
            }
        }
        if (term.isEmpty()) collapsed = ArrayList(target) else searchCollapsed = ArrayList(target)
    }

    val listScrollable by remember(listState) {
        derivedStateOf { listState.canScrollBackward || listState.canScrollForward }
    }

    val footer = if (catalog == null) null else when {
        canRemoveSystem -> stringResource(R.string.footer_system_protected)
        !availability.ownerUser -> stringResource(R.string.mode_use_main_space)
        mode == Mode.SHIZUKU -> stringResource(R.string.footer_shizuku_status, availability.shizukuState.statusLabel())
        mode == Mode.ROOT -> stringResource(R.string.footer_root_missing)
        else -> stringResource(R.string.footer_system_need_access)
    }
    val type = MaterialTheme.typography
    var measuredHeaderHeight by remember(viewportWidth, density) { mutableIntStateOf(0) }
    // Use the rows belonging to this filter and fold state. Reading just the
    // visible rows would change the estimate while scrolling past taller headers.
    val listBodyHeight = remember(visible, collapsedSet, density, type, canRemoveSystem, selectMode, self) {
        with(density) {
            val gap = listRowGap.roundToPx()
            val groupHeight = maxOf(sectionMinHeight.roundToPx(), type.titleSmall.lineHeight.roundToPx()) + gap
            val icon = appRowIconSize.roundToPx()
            val padding = 2 * appRowPadding.roundToPx() + gap
            val primaryText = type.titleMedium.lineHeight.roundToPx()
            val secondaryText = type.bodySmall.lineHeight.roundToPx()
            val actionMinimum = appRowMinActionHeight.roundToPx()
            val actionHeight = if (selectMode) actionMinimum else maxOf(
                actionMinimum,
                type.labelLarge.lineHeight.roundToPx() + 2 * appRowButtonVerticalPadding.roundToPx(),
            )
            visible.sumOf { section ->
                val header = if (section.isFlat) 0 else groupHeight
                val cards = if (!section.isFlat && section.foldKey in collapsedSet) 0 else section.apps.sumOf { app ->
                    val tier = Protection.tier(app, self)
                    val canSelect = tier == Tier.USER || (canRemoveSystem && tier == Tier.SYSTEM)
                    val lines = primaryText + secondaryText * if (app.enabled) 1 else 2
                    padding + maxOf(icon, lines, if (canSelect) actionHeight else 0)
                }
                header + cards
            }
        }
    }
    val footerHeight = remember(footer, viewportWidth, listPaddingPx, type.bodySmall, density, railText) {
        if (footer == null || viewportWidth <= 0) 0 else with(density) {
            12.dp.roundToPx() + railText.measure(
                footer, type.bodySmall, constraints = Constraints(maxWidth = (viewportWidth - listPaddingPx).coerceAtLeast(1)),
            ).size.height
        }
    }
    val estimatedHeight = with(density) {
        (if (measuredHeaderHeight > 0) measuredHeaderHeight else 200.dp.roundToPx()) +
            listBodyHeight + footerHeight + listBottomPadding.roundToPx()
    }
    val thumbLength = if (listScrollable) fastScrollThumbLengthDp(estimatedHeight, viewport.height)?.dp else null
    val jumpTop = stringResource(R.string.list_top)

    fun clearSelection() {
        selection = arrayListOf()
        selectMode = false
    }

    val acceptSelectionGestures = selectMode && selectionBackEnabled
    BackHandler(enabled = acceptSelectionGestures, onBack = ::clearSelection)
    LaunchedEffect(acceptSelectionGestures, privileged) {
        if (!acceptSelectionGestures || privileged) return@LaunchedEffect
        val message = context.getString(if (availability.ownerUser) R.string.batch_requires_permission
            else R.string.batch_main_space)
        val action = snackbar.showSnackbar(
            message,
            actionLabel = if (availability.ownerUser) context.getString(R.string.open_settings) else null,
            duration = SnackbarDuration.Long,
        )
        if (action == SnackbarResult.ActionPerformed) {
            clearSelection()
            onSettings()
        }
    }

    fun returnToTop() {
        scope.launch { listState.animateBackToTop() }
    }

    Scaffold(
        modifier = Modifier.dismissSelectionOnUnclaimedTap(acceptSelectionGestures, ::clearSelection),
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.app_name),
                            modifier = Modifier.weight(1f, fill = false).testTag("list-title")
                                .pointerInput(listState, scope) {
                                    detectTapGestures(onDoubleTap = { returnToTop() })
                                }
                                .semantics {
                                    onClick(label = jumpTop) {
                                        returnToTop()
                                        true
                                    }
                                },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ModeChip(mode, availability)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onRefresh, enabled = !refreshing && !busy,
                        modifier = Modifier.testTag("refresh")) {
                        Icon(Icons.Filled.Refresh, stringResource(if (refreshing) R.string.list_loading else R.string.refresh_apps))
                    }
                },
                actions = {
                    IconButton(
                        onClick = onMonitor, enabled = !busy,
                        modifier = Modifier.testTag("open-running-monitor"),
                    ) {
                        Icon(Icons.Filled.List, stringResource(R.string.open_running_monitor))
                    }
                    IconButton(onClick = onSettings, modifier = Modifier.testTag("settings")) {
                        Icon(Icons.Filled.Settings, stringResource(R.string.settings_title))
                    }
                },
            )
        },
    ) { insets ->
        val showSelectionBar = selection.isNotEmpty()
        val selectionSpace = if (showSelectionBar) 84.dp else 0.dp
        val snackbarSpace = if (snackbar.currentSnackbarData != null) 64.dp else 0.dp
        val jumpBottom = stringResource(R.string.list_bottom)
        ListWithScrollRail(
            state = listState,
            thumbLength = thumbLength,
            sidePadding = listSidePadding,
            bottomSpace = selectionSpace + snackbarSpace,
            onLongDrag = { scrubbingLongList = it },
            modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("app-list").semantics {
                if (listScrollable) {
                    customActions = listOf(
                        CustomAccessibilityAction(jumpTop) {
                            scope.launch { listState.scrollToListEdge(bottom = false) }
                            true
                        },
                        CustomAccessibilityAction(jumpBottom) {
                            scope.launch { listState.scrollToListEdge(bottom = true) }
                            true
                        },
                    )
                }
            },
            state = listState,
            contentPadding = PaddingValues(start = listSidePadding, end = listSidePadding, bottom = listBottomPadding),
        ) {
            item(key = "header", contentType = "header") {
                Column(Modifier.onSizeChanged { measuredHeaderHeight = it.height }.padding(bottom = listRowGap)) {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.search_apps)) },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        trailingIcon = if (query.isEmpty()) null else ({
                            IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, stringResource(R.string.clear_search)) }
                        }),
                        shape = CircleShape,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth().testTag("app-search"),
                    )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp)) {
                        filters.forEachIndexed { index, labelRes ->
                            SegmentedButton(
                                selected = filter == index,
                                onClick = { filter = index },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = filters.size),
                            ) { Text(stringResource(labelRes)) }
                        }
                    }
                    if (catalogState == CatalogState.RESTRICTED) ListPermissionBanner(onGrantList)
                    if (busy) Text(stringResource(R.string.uninstall_loading), modifier = Modifier.testTag("uninstall-busy"),
                        style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = when (catalogState) {
                            null -> stringResource(R.string.list_loading)
                            CatalogState.FAILED -> stringResource(R.string.list_load_failed)
                            CatalogState.EMPTY -> stringResource(R.string.list_empty)
                            CatalogState.RESTRICTED -> stringResource(R.string.list_restricted_count, catalog?.apps?.size ?: 0)
                            CatalogState.AVAILABLE -> if (catalog == null) stringResource(R.string.list_loading) else
                                stringResource(R.string.list_count, catalog.apps.size, catalog.userCount, catalog.apps.size - catalog.userCount)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp).testTag("app-count"),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        if (visible.isNotEmpty()) {
                            Text(
                                stringResource(R.string.home_selection_hint),
                                modifier = Modifier.weight(1f).testTag("home-selection-hint"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val anyCollapsed = groupKeys.any { it in currentCollapsed }
                        val foldState = stringResource(R.string.groups_collapsed, groupKeys.count { it in collapsedSet })
                        TextButton(
                            onClick = {
                                setCollapsed(
                                    if (anyCollapsed) collapsedSet - groupKeys
                                    else collapsedSet + groupKeys,
                                )
                            },
                            enabled = groupKeys.isNotEmpty(),
                            modifier = Modifier.testTag("toggle-fold").semantics {
                                stateDescription = foldState
                            },
                        ) { Text(if (anyCollapsed) stringResource(R.string.expand) else stringResource(R.string.collapse)) }
                    }
                }
            }
            if (catalogState == CatalogState.AVAILABLE && visible.isEmpty()) item(key = "empty") {
                Text(
                    stringResource(R.string.list_no_match),
                    modifier = Modifier.padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            visible.forEach { section ->
                val key = section.foldKey
                val grouped = !section.isFlat
                val expanded = !grouped || key !in collapsedSet
                val fold = folds[key]
                if (grouped) item(key = "section-$key", contentType = "section") {
                    SectionHeader(section.title, section.apps.size, expanded,
                        modifier = Modifier.padding(bottom = listRowGap)) {
                        setCollapsed(if (expanded) collapsedSet + key else collapsedSet - key)
                    }
                }
                val rows = fold?.rows ?: if (expanded) section.apps else emptyList()
                items(rows, key = { it.pkg }, contentType = { "row" }) { app ->
                    val tier = Protection.tier(app, self)
                    val canSelect = tier == Tier.USER || (canRemoveSystem && tier == Tier.SYSTEM)
                    if (scrubbingLongList && leftToRight && !selectMode && fold == null && canSubmit && striking.isEmpty()) {
                        ScrollRow(app, tier, canSelect, viewportWidth - listPaddingPx,
                            railText, Modifier.padding(bottom = listRowGap))
                    } else AppRow(
                        app = app,
                        tier = tier,
                        canRemoveSystem = canRemoveSystem,
                        selectMode = selectMode,
                        selectable = canSelect,
                        selected = app.pkg in selectedSet,
                        struck = app.pkg in striking,
                        onToggleSelect = {
                            selection = if (app.pkg in selectedSet) {
                                ArrayList(selection.filter { it != app.pkg })
                            } else {
                                ArrayList(selection + app.pkg)
                            }
                        },
                        onOpen = { onOpen(app) },
                        onLongClick = if (selectMode) null else ({
                            if (!selectMode) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectMode = true
                                if (canSelect) selection = arrayListOf(app.pkg)
                            }
                        }),
                        onUninstall = { onUninstall(app) },
                        uninstallEnabled = canSubmit,
                        interactive = fold?.closing != true,
                        modifier = (if (fold != null) Modifier.sectionFold(fold) else Modifier)
                            .padding(bottom = listRowGap),
                    )
                }
            }
            item(key = "footer", contentType = "footer") {
                if (footer != null) Text(
                    footer,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp).testTag("app-footer"),
                )
            }
            if (selection.isNotEmpty()) item(key = "selection-space") {
                // Scroll room for the last row, without changing the list viewport.
                Spacer(Modifier.height(78.dp))
            }
        }
        var lastNonZeroCount by remember { mutableIntStateOf(0) }
        if (showSelectionBar) SideEffect { lastNonZeroCount = selection.size }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)
            .padding(bottom = if (showSelectionBar) 84.dp else 0.dp))
        AnimatedVisibility(
            visible = showSelectionBar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            enter = slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 2 } +
                scaleIn(tween(260), initialScale = .92f) + fadeIn(tween(180)),
            exit = slideOutVertically(tween(200)) { it / 2 } +
                scaleOut(tween(200), targetScale = .94f) + fadeOut(tween(180)),
        ) {
            SelectionBar(
                count = if (showSelectionBar) selection.size else lastNonZeroCount,
                interactive = showSelectionBar,
                canSubmit = canSubmit && privileged,
                onClear = ::clearSelection,
                onUninstall = {
                    onBatchUninstall(selection.mapNotNull { catalog?.byPackage?.get(it) })
                },
            )
        }
        }
    }
}

@Composable
internal fun Modifier.dismissSelectionOnUnclaimedTap(enabled: Boolean, onDismiss: () -> Unit): Modifier {
    if (!enabled) return this
    val dismiss by rememberUpdatedState(onDismiss)
    return pointerInput(Unit) {
        awaitEachGesture {
            // Inspect after descendants and scrolling have handled the event. Leave it untouched.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            if (down.isConsumed) return@awaitEachGesture
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull()
                    ?: return@awaitEachGesture
                if (change.id != down.id || change.isConsumed ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                ) return@awaitEachGesture
                if (!change.pressed) {
                    if (change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                        dismiss()
                    }
                    return@awaitEachGesture
                }
            }
        }
    }
}

@Composable
private fun SelectionBar(
    count: Int,
    interactive: Boolean,
    canSubmit: Boolean,
    onClear: () -> Unit,
    onUninstall: () -> Unit,
) {
    Surface(
        modifier = Modifier.widthIn(max = 400.dp).testTag("selection-capsule"),
        shape = CircleShape,
        shadowElevation = 5.dp,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            Modifier.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.selected_count, count), style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f, fill = false).testTag("selection-count"))
            TextButton(onClick = { if (interactive) onClear() }, modifier = Modifier.testTag("selection-clear")) {
                Text(stringResource(R.string.clear_selection))
            }
            Button(
                onClick = { if (interactive) onUninstall() },
                enabled = interactive && canSubmit,
                modifier = Modifier.testTag("selection-uninstall"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text(stringResource(R.string.uninstall)) }
        }
    }
}

@Composable
private fun ListPermissionBanner(onGrantList: () -> Unit) {
    Surface(
        color = missingSurface(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("list-permission-banner"),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                stringResource(R.string.list_allow_hint),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onGrantList, modifier = Modifier.testTag("grant-list")) {
                Text(stringResource(R.string.list_permission), color = missingColor())
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, count: Int, expanded: Boolean,
    modifier: Modifier = Modifier, onToggle: () -> Unit) {
    val action = stringResource(if (expanded) R.string.collapse else R.string.expand)
    val foldState = stringResource(if (expanded) R.string.group_expanded else R.string.group_collapsed)
    val actionLabel = stringResource(R.string.fold_group_action, action, title)
    val angle by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "分组箭头")
    Row(
        modifier.fillMaxWidth().testTag("section")
            .semantics { stateDescription = foldState }
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onToggle)
            .heightIn(min = sectionMinHeight).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary)
        Text("$count", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.rotate(angle), tint = MaterialTheme.colorScheme.primary)
    }
}

/** One word; green means the mode is in effect. */
@Composable
private fun ModeChip(mode: Mode, availability: Availability) {
    if (mode == Mode.NORMAL) return
    val ready = availability.usable(mode)
    Surface(
        color = if (ready) grantedSurface() else missingSurface(),
        shape = RoundedCornerShape(50),
        modifier = Modifier.testTag("mode-banner"),
    ) {
        Text(
            text = stringResource(if (mode == Mode.ROOT) R.string.root_name else R.string.shizuku_name),
            style = MaterialTheme.typography.labelLarge,
            color = if (ready) grantedColor() else missingColor(),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}
