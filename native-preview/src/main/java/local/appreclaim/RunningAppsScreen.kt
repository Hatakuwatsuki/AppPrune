@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)

package local.appreclaim

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun RunningAppsScreen(
    snapshot: RunningAppsSnapshot,
    locatorEnabled: Boolean,
    locatorAuthorized: Boolean,
    overlayEnabled: Boolean,
    onOverlayEnabled: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    snackbar: SnackbarHostState,
    onAppClick: (InstalledApp) -> Unit,
) {
    var showRefreshProgress by remember { mutableStateOf(false) }
    LaunchedEffect(snapshot.refreshing) {
        showRefreshProgress = false
        if (snapshot.refreshing) {
            delay(180)
            showRefreshProgress = true
        }
    }
    val displayRefreshProgress = snapshot.refreshing && showRefreshProgress
    val windowUnavailable = if (locatorAuthorized) R.string.monitor_wait_for_locator
    else R.string.monitor_needs_accessibility
    Scaffold(
        modifier = Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("running-apps-screen"),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.monitor_title),
                        modifier = Modifier.testTag("running-apps-title"),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.back_to_list),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { if (!snapshot.refreshing) onRefresh() },
                        enabled = !displayRefreshProgress,
                        modifier = Modifier.testTag("running-apps-refresh"),
                    ) {
                        if (displayRefreshProgress) {
                            val refreshing = stringResource(R.string.monitor_refreshing)
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp)
                                    .semantics { contentDescription = refreshing },
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(Icons.Filled.Refresh, stringResource(R.string.monitor_refresh))
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        ) {
            item(key = "locator-settings") {
                LocatorSettings(
                    locatorEnabled, locatorAuthorized, overlayEnabled, onOverlayEnabled, onOpenAccessibility,
                )
            }
            runningAppsSection(
                section = "foreground",
                title = R.string.monitor_foreground,
                apps = snapshot.foreground,
                emptyText = if (locatorEnabled) R.string.monitor_no_foreground
                else windowUnavailable,
                onAppClick = onAppClick,
            )
            runningAppsSection(
                section = "visible",
                title = R.string.monitor_visible,
                apps = snapshot.visible,
                emptyText = if (locatorEnabled) R.string.monitor_no_visible
                else windowUnavailable,
                onAppClick = onAppClick,
            )
            runningAppsSection(
                section = "background",
                title = if (locatorEnabled) R.string.monitor_background
                else R.string.monitor_app_processes,
                apps = snapshot.background,
                description = when (snapshot.source) {
                    RunningAppsSource.LIMITED -> R.string.monitor_source_limited
                    RunningAppsSource.ROOT -> R.string.monitor_source_root
                    RunningAppsSource.SHIZUKU -> R.string.monitor_source_shizuku
                    RunningAppsSource.UNAVAILABLE -> R.string.monitor_source_unavailable
                },
                emptyText = if (snapshot.source == RunningAppsSource.UNAVAILABLE) null
                else R.string.monitor_no_background,
                onAppClick = onAppClick,
            )
        }
    }
}

@Composable
private fun LocatorSettings(
    locatorEnabled: Boolean,
    locatorAuthorized: Boolean,
    overlayEnabled: Boolean,
    onOverlayEnabled: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val overlayLabel = stringResource(R.string.monitor_overlay)
                Column(Modifier.weight(1f)) {
                    Text(overlayLabel, style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.monitor_overlay_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = locatorAuthorized && overlayEnabled,
                    onCheckedChange = onOverlayEnabled,
                    enabled = locatorAuthorized,
                    modifier = Modifier
                        .testTag("running-apps-overlay")
                        .semantics { contentDescription = overlayLabel },
                )
            }
            Text(
                stringResource(R.string.monitor_accessibility_scope),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (locatorAuthorized) {
                    Column(
                        modifier = if (locatorEnabled) Modifier.padding(horizontal = 12.dp)
                        else Modifier.weight(1f).padding(end = 8.dp),
                    ) {
                        Text(
                            stringResource(R.string.monitor_accessibility_authorized),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("running-apps-accessibility"),
                        )
                        if (!locatorEnabled) {
                            Text(
                                stringResource(R.string.monitor_locator_disconnected),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (!locatorAuthorized || !locatorEnabled) {
                    val settingsTag = if (locatorAuthorized) "running-apps-open-accessibility"
                    else "running-apps-accessibility"
                    TextButton(onClick = onOpenAccessibility, modifier = Modifier.testTag(settingsTag)) {
                        Text(stringResource(R.string.monitor_open_accessibility))
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
                Text(
                    stringResource(R.string.monitor_locator_restart_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 4.dp).testTag("running-apps-restart-note"),
                )
            }
        }
    }
}

private fun LazyListScope.runningAppsSection(
    section: String,
    @StringRes title: Int,
    apps: List<InstalledApp>,
    @StringRes emptyText: Int?,
    @StringRes description: Int? = null,
    onAppClick: (InstalledApp) -> Unit,
) {
    item(key = "section-$section") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 20.dp, bottom = 6.dp)
                .testTag("running-apps-$section"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                if (apps.isNotEmpty()) {
                    Text(
                        stringResource(R.string.monitor_app_count, apps.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (description != null) {
                Text(
                    stringResource(description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (apps.isEmpty() && emptyText != null) {
                Text(
                    stringResource(emptyText),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    items(
        items = apps,
        key = { "$section:" + it.pkg },
        contentType = { "running-app" },
    ) { app ->
        RunningAppRow(
            app = app,
            tag = "running-apps-$section-app-" + app.pkg,
            onClick = { onAppClick(app) },
        )
    }
}

@Composable
private fun RunningAppRow(
    app: InstalledApp,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app, 36.dp)
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            if (app.label != app.pkg) {
                Text(app.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (app.system) {
            Text(
                stringResource(R.string.filter_system),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
