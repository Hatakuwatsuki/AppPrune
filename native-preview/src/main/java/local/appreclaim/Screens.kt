@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)

package local.appreclaim

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ShizukuState.statusLabel(): String = when (this) {
    ShizukuState.NOT_INSTALLED -> stringResource(R.string.shizuku_not_installed)
    ShizukuState.STOPPED -> stringResource(R.string.shizuku_stopped)
    ShizukuState.REQUESTABLE -> stringResource(R.string.shizuku_requestable)
    ShizukuState.DENIED -> stringResource(R.string.shizuku_denied)
    ShizukuState.READY -> stringResource(R.string.shizuku_ready)
    ShizukuState.UNSUPPORTED -> stringResource(R.string.shizuku_unsupported)
}

/** Permission status is read from the active Android service. */
@Composable
private fun statusOf(mode: Mode, availability: Availability): Pair<String, Color> {
    if (mode != Mode.NORMAL && !availability.ownerUser) return stringResource(R.string.mode_use_main_space) to missingColor()
    return when (mode) {
        Mode.NORMAL -> stringResource(R.string.mode_available) to grantedColor()
        Mode.ROOT -> when {
            availability.root == true -> stringResource(R.string.access_granted) to grantedColor()
            availability.root == false -> stringResource(R.string.access_not_granted) to missingColor()
            availability.rootAsked -> stringResource(R.string.access_requesting) to MaterialTheme.colorScheme.onSurfaceVariant
            else -> stringResource(R.string.access_not_checked) to MaterialTheme.colorScheme.onSurfaceVariant
        }
        Mode.SHIZUKU -> availability.shizukuState.statusLabel() to
            if (availability.shizukuReady) grantedColor() else missingColor()
    }
}

@Composable
private fun StatusDot(color: Color) {
    Box(Modifier.size(9.dp).background(color, CircleShape))
}

@Composable
private fun ModeCard(
    mode: Mode,
    current: Mode,
    availability: Availability,
    onPick: (Mode) -> Unit,
    onNeedTutorial: (Mode) -> Unit,
    tag: String,
) {
    val usable = availability.usable(mode)
    val selected = mode == current
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().alpha(if (usable) 1f else .55f)
            .testTag(tag)
            .clickable(onClickLabel = stringResource(mode.titleRes)) {
                if (usable) onPick(mode) else onNeedTutorial(mode)
            },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected = selected, onClick = null)
            Column(Modifier.weight(1f)) {
                Text(stringResource(mode.titleRes), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(mode.summaryRes), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (mode != Mode.NORMAL) {
                    val (label, color) = statusOf(mode, availability)
                    Row(
                        Modifier.padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(color)
                        Text(label, style = MaterialTheme.typography.labelMedium, color = color)
                    }
                }
            }
            if (selected) Icon(Icons.Filled.Check, stringResource(R.string.mode_selected), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun SettingsScreen(
    current: Mode,
    availability: Availability,
    catalogState: CatalogState?,
    onBack: () -> Unit,
    onPick: (Mode) -> Unit,
    onNeedTutorial: (Mode) -> Unit,
    onOpenListPermission: () -> Unit,
) {
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.settings_title)) }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back_to_list)) }
        })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(stringResource(R.string.mode_settings), style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(vertical = 4.dp))
                }
                items(Mode.entries, key = { it.name }) { mode ->
                    ModeCard(mode, current, availability, onPick, onNeedTutorial, "mode-${mode.name}")
                }
                item {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text(stringResource(R.string.app_list_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.list_permission_settings),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (catalogState == CatalogState.RESTRICTED) {
                        TextButton(
                            onClick = onOpenListPermission,
                            modifier = Modifier.fillMaxWidth().testTag("list-permission"),
                        ) { Text(stringResource(R.string.list_permission)) }
                    } else {
                        val status = when (catalogState) {
                            CatalogState.AVAILABLE, CatalogState.EMPTY -> stringResource(R.string.list_permission_open)
                            CatalogState.FAILED -> stringResource(R.string.list_permission_read_error)
                            else -> stringResource(R.string.list_permission_checking)
                        }
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                            Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.testTag("list-permission-status"))
                        }
                    }
                }
            }
            val context = LocalContext.current
            val appName = stringResource(R.string.app_name)
            val repositoryUrl = stringResource(R.string.project_repository_url)
            val copyRepositoryLabel = stringResource(R.string.project_repository_copy)
            fun copyRepositoryUrl() {
                val copied = try {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText(appName, repositoryUrl))
                    clipboard != null
                } catch (_: SecurityException) {
                    false
                }
                if (!copied || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    val message = if (copied) R.string.project_repository_copied else R.string.project_repository_copy_failed
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            }

            val version = remember {
                runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull().orEmpty()
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    if (version.isBlank()) appName else stringResource(R.string.app_version, appName, version),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag("version"),
                )
                Text(
                    stringResource(R.string.developer_credit),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag("developer-credit"),
                )
                Text(
                    repositoryUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag("repository-url")
                        .semantics {
                            onLongClick(label = copyRepositoryLabel) {
                                copyRepositoryUrl()
                                true
                            }
                        }
                        .pointerInput(context, appName, repositoryUrl) {
                            detectTapGestures(onLongPress = { copyRepositoryUrl() })
                        }
                        .padding(vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun ModeChooserDialog(
    current: Mode,
    availability: Availability,
    firstRun: Boolean,
    onDismiss: () -> Unit,
    onPick: (Mode) -> Unit,
    onNeedTutorial: (Mode) -> Unit,
) {
    var picked by remember { mutableStateOf(if (availability.usable(current)) current else Mode.NORMAL) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mode_chooser_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.mode_chooser_hint), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Mode.entries.forEach { mode ->
                    val usable = availability.usable(mode)
                    val (label, color) = statusOf(mode, availability)
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp)
                            .alpha(if (usable) 1f else .55f)
                            .testTag("choose-${mode.name}")
                            .clickable { if (usable) picked = mode else onNeedTutorial(mode) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = picked == mode, onClick = { if (usable) picked = mode else onNeedTutorial(mode) })
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(stringResource(mode.titleRes), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(mode.summaryRes), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(
                                Modifier.padding(top = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StatusDot(color)
                                Text(label, style = MaterialTheme.typography.labelSmall, color = color)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onPick(picked) }, modifier = Modifier.testTag("confirm-mode")) {
                Text(if (firstRun) stringResource(R.string.begin_using) else stringResource(R.string.confirm))
            }
        },
        dismissButton = if (firstRun) null else ({ TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }),
    )
}

/** Small tappable row that opens the browser. Used for official Shizuku links. */
@Composable
private fun LinkLine(name: String, url: String) {
    val context = LocalContext.current
    TextButton(
        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        modifier = Modifier.testTag("link-$name"),
    ) {
        Text(name, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun TutorialDialog(
    mode: Mode,
    availability: Availability,
    onDismiss: () -> Unit,
    onRetryRoot: () -> Unit,
    onRequestShizuku: () -> Unit,
    @StringRes error: Int?,
) {
    val title = if (mode == Mode.ROOT) stringResource(R.string.root_authorize_title) else stringResource(R.string.shizuku_authorize_title)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!availability.ownerUser) {
                    Text(stringResource(R.string.limited_space_mode_hint))
                } else if (mode == Mode.ROOT) {
                    Text(
                        stringResource(R.string.root_intro),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val steps = listOf(
                        stringResource(R.string.root_step_request),
                        stringResource(R.string.root_step_allow),
                        stringResource(R.string.root_step_previously_denied),
                    )
                    steps.forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                    Text(
                        when {
                            availability.root == true -> stringResource(R.string.access_granted)
                            availability.root == null && availability.rootAsked -> stringResource(R.string.root_waiting)
                            availability.rootAsked -> stringResource(R.string.root_previous_denied)
                            else -> stringResource(R.string.root_not_requested)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (availability.root == true) grantedColor() else missingColor(),
                        modifier = Modifier.padding(top = 10.dp),
                    )
                } else {
                    Text(
                        stringResource(R.string.shizuku_intro),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        stringResource(R.string.shizuku_install_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Column(Modifier.padding(top = 4.dp)) {
                        LinkLine(stringResource(R.string.shizuku_play_link), "https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api")
                        LinkLine(stringResource(R.string.shizuku_github_link), "https://github.com/RikkaApps/Shizuku/releases")
                        LinkLine(stringResource(R.string.shizuku_coolapk_link), "https://www.coolapk.com/apk/moe.shizuku.privileged.api")
                    }
                    Text(
                        stringResource(R.string.shizuku_pair_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    val steps = listOf(
                        stringResource(R.string.shizuku_step_prepare),
                        stringResource(R.string.shizuku_step_debugging),
                        stringResource(R.string.shizuku_step_pair),
                        stringResource(R.string.shizuku_step_code),
                        stringResource(R.string.shizuku_step_start),
                        stringResource(R.string.shizuku_step_grant),
                    )
                    steps.forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                    Text(
                        stringResource(R.string.shizuku_mi_tip),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    LinkLine(stringResource(R.string.shizuku_guide_link), "https://shizuku.rikka.app/zh-hans/guide/setup/")
                    val (label, color) = statusOf(mode, availability)
                    Text(label, color = color, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 10.dp).testTag("shizuku-status"))
                }
                if (error != null) Text(stringResource(error), color = missingColor(), modifier = Modifier.padding(top = 10.dp))
            }
        },
        confirmButton = {
            if (availability.ownerUser && mode == Mode.ROOT) {
                Button(onClick = onRetryRoot, enabled = !availability.checking(Mode.ROOT),
                    modifier = Modifier.testTag("retry-root")) {
                    Text(stringResource(R.string.root_request_button))
                }
            } else if (availability.ownerUser) {
                Button(onClick = onRequestShizuku,
                    enabled = availability.shizukuState in setOf(ShizukuState.REQUESTABLE, ShizukuState.DENIED, ShizukuState.READY),
                    modifier = Modifier.testTag("request-shizuku")) {
                    Text(if (availability.shizukuReady) stringResource(R.string.shizuku_use_button) else stringResource(R.string.shizuku_request_button))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
internal fun DetailDialog(
    app: InstalledApp,
    tier: Tier,
    route: Mode?,
    canSubmit: Boolean,
    onDismiss: () -> Unit,
    onUninstall: () -> Unit,
) {
    val visibility = remember(app.pkg) { MutableTransitionState(false).apply { targetState = true } }
    val latestDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(visibility.isIdle, visibility.currentState) {
        if (visibility.isIdle && !visibility.currentState) latestDismiss()
    }
    val close = { visibility.targetState = false }
    val dates = remember(app.firstInstall, app.lastUpdate) {
        val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
        format.format(Date(app.firstInstall)) to format.format(Date(app.lastUpdate))
    }
    val removable = route != null
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(horizontal = 24.dp).widthIn(max = 520.dp).fillMaxWidth()
            .semantics { testTagsAsResourceId = true }) {
            val heightLimit = maxHeight * .85f
            AnimatedVisibility(
                visibleState = visibility,
                enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = .94f),
                exit = fadeOut(tween(140)) + scaleOut(tween(160), targetScale = .96f),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth().heightIn(max = heightLimit).testTag("detail-dialog"),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.extraLarge,
                ) {
                    Column(Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.app_details), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            IconButton(onClick = close, modifier = Modifier.testTag("detail-close")) {
                                Icon(Icons.Filled.Close, stringResource(R.string.close_details))
                            }
                        }
                        Column(
                            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                                .testTag("detail-scroll"),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            ) {
                                AppIcon(app, 58.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, style = MaterialTheme.typography.headlineSmall)
                                    Text(app.pkg, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = MaterialTheme.shapes.large) {
                                Column {
                                    InfoRow(stringResource(R.string.detail_type), when (tier) {
                                        Tier.USER -> stringResource(R.string.filter_regular)
                                        Tier.SYSTEM -> if (app.updated) stringResource(R.string.detail_system_updated) else stringResource(R.string.filter_system)
                                        Tier.CRITICAL -> stringResource(R.string.detail_system_important)
                                    })
                                    HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                                    InfoRow(stringResource(R.string.detail_version), app.versionName.ifBlank { app.versionCode.toString() })
                                    if (!app.enabled) {
                                        HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                                        InfoRow(stringResource(R.string.detail_status), stringResource(R.string.detail_disabled))
                                    }
                                    HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                                    InfoRow(stringResource(R.string.detail_installed_at), dates.first)
                                    HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                                    InfoRow(stringResource(R.string.detail_updated_at), dates.second)
                                }
                            }
                            Text(
                                when {
                                    tier == Tier.CRITICAL -> stringResource(R.string.protected_reason, stringResource(Protection.reason(app)))
                                    route != null -> stringResource(uninstallDescription(route, app.system))
                                    else -> stringResource(R.string.footer_system_need_access)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (removable) {
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = onUninstall,
                                enabled = canSubmit,
                                modifier = Modifier.align(Alignment.CenterHorizontally).testTag("detail-uninstall"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            ) { Text(stringResource(R.string.uninstall)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1.45f, fill = false), style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ConfirmUninstallDialog(
    plan: UninstallPlan,
    @StringRes blockedReason: Int?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val item = plan.targets.first()
    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("uninstall-confirmation"),
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Delete, null) },
        title = {
            Text(if (plan.batch) stringResource(R.string.uninstall_confirm_multiple, plan.targets.size)
                else stringResource(R.string.uninstall_confirm_single, item.label))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(uninstallDescription(plan.route, plan.targets.any { it.system })))
                if (!plan.batch) Text(item.pkg, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (plan.batch) {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 250.dp).testTag("batch-confirm-list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(plan.targets, key = { it.pkg }) { app ->
                            Column(Modifier.fillMaxWidth().testTag("batch-target-" + app.pkg)) {
                                Text(app.label, style = MaterialTheme.typography.titleSmall)
                                Text(app.pkg, style = MaterialTheme.typography.bodySmall)
                                Text(if (app.system) stringResource(R.string.filter_system) else stringResource(R.string.filter_regular),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (blockedReason != null) {
                    Text(stringResource(blockedReason), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("confirm-blocked-reason"))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            Button(onClick = onConfirm, enabled = blockedReason == null,
                modifier = Modifier.testTag(if (plan.batch) "confirm-batch-uninstall" else "confirm-uninstall"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text(stringResource(if (plan.route == Mode.NORMAL) R.string.continue_action else R.string.uninstall)) }
        },
    )
}

@Composable
internal fun UninstallReportDialog(result: UninstallWork.Finished, onDismiss: () -> Unit) {
    val successes = result.outcomes.count { it.status == UninstallStatus.SUCCESS }
    val single = result.outcomes.singleOrNull()?.takeUnless { result.plan.batch }
    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("uninstall-report"),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(single?.status?.labelRes() ?: R.string.uninstall_report)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (result.plan.batch) {
                    Text(stringResource(R.string.uninstall_report_summary, result.outcomes.size, successes))
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp).testTag("uninstall-result-list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(result.outcomes, key = { it.app.pkg }) { outcome ->
                        Column(Modifier.fillMaxWidth().testTag("uninstall-result-" + outcome.app.pkg)) {
                            val label = stringResource(outcome.status.labelRes())
                            Text(if (single == null) stringResource(R.string.uninstall_item_status, outcome.app.label, label)
                                else outcome.app.label, style = MaterialTheme.typography.titleSmall)
                            if (outcome.status != UninstallStatus.SUCCESS) {
                                Text(stringResource(outcome.messageRes), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@StringRes
private fun UninstallStatus.labelRes(): Int = when (this) {
    UninstallStatus.SUCCESS -> R.string.uninstall_done
    UninstallStatus.FAILED -> R.string.uninstall_failed
    UninstallStatus.UNKNOWN -> R.string.uninstall_unknown
    UninstallStatus.SKIPPED -> R.string.uninstall_skipped
}
