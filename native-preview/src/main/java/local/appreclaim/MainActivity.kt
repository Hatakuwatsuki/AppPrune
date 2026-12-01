@file:OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalComposeUiApi::class,
)

package local.appreclaim

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val resumes = mutableIntStateOf(0)
    private val activityActive = mutableStateOf(false)
    private val uninstallModel by viewModels<UninstallViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context)
            else dynamicLightColorScheme(context)
            MaterialExpressiveTheme(colorScheme = scheme) {
                Box(Modifier.semantics { testTagsAsResourceId = true }) {
                    App(resumes.intValue, activityActive.value, uninstallModel)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activityActive.value = true
        resumes.intValue += 1
    }

    override fun onPause() {
        activityActive.value = false
        super.onPause()
    }
}

private enum class DrawerPage { SETTINGS, RUNNING_MONITOR }

@Composable
private fun App(resumeCount: Int, activityActive: Boolean, uninstallModel: UninstallViewModel) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val settings = remember { Settings(appContext) }
    val self = context.packageName
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val screenState = rememberSaveableStateHolder()

    var mode by remember { mutableStateOf(settings.mode) }
    var askMode by rememberSaveable { mutableStateOf(!settings.hasMode) }
    var catalog by remember { mutableStateOf<Catalog?>(null) }
    var catalogState by remember { mutableStateOf<CatalogState?>(null) }
    var signature by remember { mutableStateOf<String?>(null) }
    var drawerPage by rememberSaveable { mutableStateOf<DrawerPage?>(null) }
    var retainedDrawerPage by remember { mutableStateOf(drawerPage) }
    var runningRecords by remember(mode) { mutableStateOf(RunningAppsSnapshot()) }
    var detailPkg by rememberSaveable { mutableStateOf<String?>(null) }
    var tutorialMode by remember { mutableStateOf<Mode?>(null) }
    var permissionError by remember { mutableStateOf<Int?>(null) }
    var shizukuProbe by remember { mutableIntStateOf(0) }
    var pendingShizuku by remember { mutableStateOf<Long?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var availability by remember { mutableStateOf(Availability(ownerUser = UserScope.isOwner())) }
    val modeRequests = remember { ModeRequests() }
    var rootProbe by remember { mutableIntStateOf(0) }
    var striking by remember { mutableStateOf(setOf<String>()) }
    var report by remember { mutableStateOf<UninstallWork.Finished?>(null) }
    var openingSystemDialog by remember { mutableStateOf(false) }
    val catalogLock = remember { Mutex() }
    val removalMotion = remember { RemovalMotion(Animatable(0f)) }
    val drawerPosition = remember { Animatable(if (drawerPage == null) 0f else 1f) }
    LaunchedEffect(drawerPage) {
        val page = drawerPage
        if (page != null) retainedDrawerPage = page
        seekDrawer(drawerPosition, open = page != null)
        if (page == null) retainedDrawerPage = null
    }
    val shownDrawerPage = drawerPage ?: retainedDrawerPage

    val queue = uninstallModel.queue
    val work by queue.work.collectAsState()
    val busy = work != UninstallWork.Idle || openingSystemDialog
    val healthyCatalog = catalogState == CatalogState.AVAILABLE || catalogState == CatalogState.EMPTY
    val confirmation = uninstallModel.confirmation
    val batchReceipt = when (val active = work) {
        UninstallWork.Idle -> null
        is UninstallWork.Running -> active.plan.takeIf { it.batch }
        is UninstallWork.Finished -> active.plan.takeIf { it.batch }
    }

    suspend fun readCatalog(): Boolean {
        val prior = signature
        val (state, next, updated) = withContext(Dispatchers.IO) {
            val read = Apps.read(appContext)
            val next = Apps.signature(read.apps)
            val updated = if (read.state == CatalogState.FAILED || next == prior) null else Catalog(read.apps)
            Triple(read.state, next, updated)
        }
        catalogState = state
        if (updated != null) {
            catalog = updated
            signature = next
        }
        return updated != null
    }

    fun reload(notify: Boolean) {
        if (refreshing || openingSystemDialog || (queue.work.value != UninstallWork.Idle && catalog != null)) return
        refreshing = true
        scope.launch {
            val changed = try {
                catalogLock.withLock { readCatalog() }
            } finally {
                refreshing = false
            }
            if (notify) {
                snackbar.showSnackbar(
                    when (catalogState) {
                        CatalogState.RESTRICTED -> appContext.getString(R.string.list_allow_hint)
                        CatalogState.FAILED -> appContext.getString(R.string.list_refresh_failed)
                        CatalogState.EMPTY -> appContext.getString(R.string.list_empty)
                        else -> if (changed) appContext.getString(R.string.list_refreshed) else appContext.getString(R.string.list_unchanged)
                    },
                )
            }
        }
    }

    fun activate(target: Mode) {
        mode = target
        settings.mode = target
        askMode = false
        tutorialMode = null
        pendingShizuku = null
        permissionError = null
    }

    fun refreshShizuku() {
        val probe = ++shizukuProbe
        scope.launch {
            val state = withContext(Dispatchers.IO) { ShizukuAccess.state(appContext.packageManager) }
            if (probe != shizukuProbe) return@launch
            availability = availability.copy(shizukuState = state)
            val ticket = pendingShizuku
            if (state == ShizukuState.READY && tutorialMode == Mode.SHIZUKU &&
                ticket != null && modeRequests.accepts(ticket)) {
                activate(Mode.SHIZUKU)
            }
        }
    }

    val refreshShizukuLatest by rememberUpdatedState { refreshShizuku() }
    DisposableEffect(appContext) {
        val subscription = ShizukuAccess.observe { scope.launch { refreshShizukuLatest() } }
        onDispose { subscription.close() }
    }

    fun startRootProbe(ticket: Long? = null, silent: Boolean = false) {
        availability = availability.copy(root = null, rootAsked = true)
        val probe = ++rootProbe
        scope.launch {
            val ok = RootAccess.probe()
            if (probe != rootProbe) return@launch
            availability = availability.copy(root = ok)
            if (ticket != null && modeRequests.accepts(ticket) && tutorialMode == Mode.ROOT) {
                if (ok) activate(Mode.ROOT)
                else permissionError = R.string.root_missing
            } else if (!ok && silent && mode == Mode.ROOT) {
                snackbar.showSnackbar(appContext.getString(R.string.root_missing))
            }
        }
    }

    fun choose(target: Mode) {
        val ticket = modeRequests.next()
        pendingShizuku = null
        permissionError = null
        if (availability.usable(target)) {
            activate(target)
        } else {
            tutorialMode = target
            if (target == Mode.ROOT && availability.ownerUser) startRootProbe(ticket)
        }
    }

    fun closeTutorial() {
        modeRequests.next()
        pendingShizuku = null
        tutorialMode = null
        permissionError = null
    }

    LaunchedEffect(resumeCount) {
        reload(notify = false)
        refreshShizuku()
        if (mode == Mode.ROOT && availability.ownerUser &&
            (availability.root == true || (availability.root == null && !availability.rootAsked))) {
            startRootProbe(silent = true)
        }
    }
    LaunchedEffect(catalog) {
        catalog?.let { IconStore.warmStart(context.packageManager, it.firstIcons) }
    }
    LaunchedEffect(catalog, healthyCatalog, confirmation) {
        val snapshot = catalog
        if (healthyCatalog && snapshot != null) {
            detailPkg?.let { if (it !in snapshot.byPackage) detailPkg = null }
            if (confirmation != null && confirmation.targets.any { it.pkg !in snapshot.byPackage }) {
                uninstallModel.confirmation = null
                snackbar.showSnackbar(appContext.getString(R.string.uninstall_confirmation_changed))
            }
        }
    }

    val finished = work as? UninstallWork.Finished
    LaunchedEffect(finished) {
        if (finished == null) return@LaunchedEffect
        val removed = finished.outcomes.filter { it.status == UninstallStatus.SUCCESS }.map { it.app.pkg }.toSet()
        try {
            catalogLock.withLock {
                val visible = removed.filterTo(mutableSetOf()) { catalog?.byPackage?.containsKey(it) == true }
                if (visible.isNotEmpty()) {
                    removalMotion.clock.snapTo(0f)
                    striking = visible
                    removalMotion.play()
                }
                readCatalog()
            }
        } finally {
            striking = emptySet()
        }
        if (!finished.plan.batch && removed.size == 1) {
            queue.acknowledge(finished)
            snackbar.showSnackbar(appContext.getString(R.string.uninstall_done_app, finished.outcomes.single().app.label))
        } else {
            report = finished
        }
    }

    val privileged = mode != Mode.NORMAL && availability.usable(mode)

    fun prepareUninstall(targets: List<InstalledApp>, batch: Boolean) {
        if (queue.work.value != UninstallWork.Idle || openingSystemDialog || refreshing || !healthyCatalog) return
        if (uninstallModel.confirmation != null || targets.isEmpty()) return
        val route = if (batch) mode.takeIf { privileged }
        else uninstallRoute(Protection.tier(targets.single(), self), mode, availability)
        if (route != null) uninstallModel.confirmation = UninstallPlan(route, targets.distinctBy { it.pkg }, batch)
    }

    fun submit(plan: UninstallPlan) {
        if (queue.work.value != UninstallWork.Idle || openingSystemDialog || refreshing || !healthyCatalog) return
        if (plan.route != Mode.NORMAL) {
            if (mode == plan.route && availability.usable(plan.route) && queue.submit(plan)) {
                uninstallModel.confirmation = null
            }
            return
        }
        openingSystemDialog = true
        val target = plan.targets.single()
        scope.launch {
            try {
                val rejection = withContext(Dispatchers.IO) { Protection.rejection(appContext, target) }
                if (rejection == null) {
                    context.startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", target.pkg, null)))
                    uninstallModel.confirmation = null
                } else {
                    uninstallModel.confirmation = null
                    snackbar.showSnackbar(appContext.getString(rejection))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                uninstallModel.confirmation = null
                snackbar.showSnackbar(appContext.getString(R.string.uninstall_system_dialog_failed))
            } finally {
                openingSystemDialog = false
            }
        }
    }

    BackHandler(enabled = shownDrawerPage != null) { drawerPage = null }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalRemovalMotion provides removalMotion) {
            screenState.SaveableStateProvider("list") {
                ListScreen(
                    catalog = catalog,
                    catalogState = catalogState,
                    self = self,
                    mode = mode,
                    availability = availability,
                    refreshing = refreshing,
                    busy = busy,
                    batchReceipt = batchReceipt,
                    selectionBackEnabled = shownDrawerPage == null && detailPkg == null &&
                        confirmation == null && report == null && !askMode && tutorialMode == null,
                    snackbar = snackbar,
                    canRemoveSystem = privileged,
                    privileged = privileged,
                    striking = striking,
                    onRefresh = { reload(notify = true) },
                    onSettings = { drawerPage = DrawerPage.SETTINGS },
                    onMonitor = { drawerPage = DrawerPage.RUNNING_MONITOR },
                    onGrantList = { Visibility.openPermissionScreen(context) },
                    onOpen = { detailPkg = it.pkg },
                    onUninstall = { prepareUninstall(listOf(it), batch = false) },
                    onBatchUninstall = { prepareUninstall(it, batch = true) },
                )
            }
        }
        if (shownDrawerPage != null) {
            Box(Modifier.fillMaxSize()
                .graphicsLayer { alpha = drawerPosition.value * .14f }
                .background(Color.Black)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                })
            Surface(
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer { translationX = size.width * (1f - drawerPosition.value) }
                    .testTag(if (shownDrawerPage == DrawerPage.SETTINGS) "settings-page" else "monitor-page"),
                color = MaterialTheme.colorScheme.surface,
            ) {
                when (shownDrawerPage) {
                    DrawerPage.SETTINGS -> SettingsScreen(
                        current = mode,
                        availability = availability,
                        catalogState = catalogState,
                        onBack = { drawerPage = null },
                        onPick = { choose(it) },
                        onNeedTutorial = { choose(it) },
                        onOpenListPermission = { Visibility.openPermissionScreen(context) },
                    )
                    DrawerPage.RUNNING_MONITOR -> RunningMonitorRoute(
                        catalog = catalog,
                        catalogState = catalogState,
                        mode = mode,
                        availability = availability,
                        visible = drawerPage == DrawerPage.RUNNING_MONITOR,
                        active = activityActive,
                        resumeCount = resumeCount,
                        records = runningRecords,
                        snackbar = snackbar,
                        onRecords = { runningRecords = it },
                        onOpen = { detailPkg = it.pkg },
                        onBack = { drawerPage = null },
                    )
                }
            }
        }
    }

    val selected = detailPkg?.let { catalog?.byPackage?.get(it) }
    if (selected != null) {
        val tier = Protection.tier(selected, self)
        DetailDialog(
            app = selected,
            tier = tier,
            route = uninstallRoute(tier, mode, availability),
            canSubmit = !busy && !refreshing && healthyCatalog,
            onDismiss = { detailPkg = null },
            onUninstall = { prepareUninstall(listOf(selected), batch = false) },
        )
    }

    if (confirmation != null) {
        val reason = when {
            busy -> R.string.uninstall_busy
            refreshing -> R.string.uninstall_list_refreshing
            !healthyCatalog -> R.string.uninstall_list_not_ready
            confirmation.route != Mode.NORMAL &&
                (confirmation.route != mode || !availability.usable(confirmation.route)) ->
                R.string.uninstall_permission_changed
            else -> null
        }
        ConfirmUninstallDialog(
            plan = confirmation,
            blockedReason = reason,
            onDismiss = { uninstallModel.confirmation = null },
            onConfirm = { submit(confirmation) },
        )
    }

    report?.let { result ->
        UninstallReportDialog(result) {
            report = null
            queue.acknowledge(result)
        }
    }

    tutorialMode?.let { pending ->
        TutorialDialog(
            mode = pending,
            availability = availability,
            error = permissionError,
            onDismiss = { closeTutorial() },
            onRetryRoot = { choose(Mode.ROOT) },
            onRequestShizuku = {
                permissionError = null
                if (availability.shizukuReady) choose(Mode.SHIZUKU)
                else {
                    val ticket = modeRequests.next()
                    pendingShizuku = ticket
                    scope.launch {
                        val error = withContext(Dispatchers.IO) { ShizukuAccess.request() }
                        if (modeRequests.accepts(ticket) && tutorialMode == Mode.SHIZUKU) {
                            permissionError = error
                            if (error != null) pendingShizuku = null
                            refreshShizuku()
                        }
                    }
                }
            },
        )
    }

    if (askMode && tutorialMode == null) {
        ModeChooserDialog(
            current = mode,
            availability = availability,
            firstRun = true,
            onDismiss = { askMode = false },
            onPick = { choose(it) },
            onNeedTutorial = { choose(it) },
        )
    }
}

