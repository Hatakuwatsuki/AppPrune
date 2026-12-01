package local.appreclaim

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RunningMonitorRoute(
    catalog: Catalog?,
    catalogState: CatalogState?,
    mode: Mode,
    availability: Availability,
    visible: Boolean,
    active: Boolean,
    resumeCount: Int,
    records: RunningAppsSnapshot,
    snackbar: SnackbarHostState,
    onRecords: (RunningAppsSnapshot) -> Unit,
    onOpen: (InstalledApp) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val locatorUpdates = remember(appContext, visible, active) {
        if (visible && active) WindowLocatorClient.observe(appContext) else emptyFlow()
    }
    val locator by locatorUpdates.collectAsState(initial = WindowLocatorState())
    val authorization = remember(appContext, resumeCount) { WindowLocator.observeAuthorization(appContext) }
    val initialAuthorization = remember(appContext, resumeCount) { WindowLocator.isAuthorized(appContext) }
    val locatorAuthorized by authorization.collectAsState(initial = initialAuthorization)
    var refreshRequest by remember { mutableIntStateOf(0) }
    var reading by remember { mutableStateOf(false) }

    LaunchedEffect(visible, active, catalog, catalogState, mode, availability, refreshRequest) {
        if (!visible || !active) return@LaunchedEffect
        if (catalog == null) {
            if (catalogState != null) onRecords(RunningAppsSnapshot(source = RunningAppsSource.UNAVAILABLE))
            return@LaunchedEffect
        }
        if (mode == Mode.ROOT && availability.ownerUser && availability.root == null) return@LaunchedEffect

        reading = true
        try {
            do {
                // Window state updates separately from the process query.
                onRecords(RunningAppsMonitor.read(
                    appContext, catalog.apps, emptyList(), mode, availability,
                    allowRootRead = mode == Mode.ROOT,
                ))
                reading = false
                if (mode == Mode.ROOT) break
                delay(3000)
            } while (true)
        } finally {
            reading = false
        }
    }

    val windows = locator.foreground
    val known = catalog?.byPackage.orEmpty()
    val snapshot = records.copy(
        foreground = windows.take(1).mapNotNull(known::get),
        visible = windows.drop(1).mapNotNull(known::get),
        background = records.background.mapNotNull { known[it.pkg] }.filterNot { it.pkg in windows },
        refreshing = reading || catalogState == null,
    )
    RunningAppsScreen(
        snapshot = snapshot,
        snackbar = snackbar,
        locatorEnabled = locator.enabled,
        locatorAuthorized = locatorAuthorized,
        overlayEnabled = locator.overlayEnabled,
        onOverlayEnabled = { enabled ->
            scope.launch {
                val saved = withContext(Dispatchers.IO) { WindowLocatorClient.setOverlayEnabled(appContext, enabled) }
                if (!saved) snackbar.showSnackbar(appContext.getString(R.string.monitor_overlay_save_failed))
            }
        },
        onOpenAccessibility = {
            try {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.open_accessibility_failed, Toast.LENGTH_SHORT).show()
            }
        },
        onAppClick = onOpen,
        onRefresh = { refreshRequest++ },
        onBack = onBack,
    )
}
