package local.appreclaim

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean

enum class UninstallStatus { SUCCESS, FAILED, UNKNOWN, SKIPPED }

data class ShellResult(val status: UninstallStatus, @get:StringRes val messageRes: Int) {
    val ok: Boolean get() = status == UninstallStatus.SUCCESS
}

enum class ShizukuState { NOT_INSTALLED, STOPPED, REQUESTABLE, DENIED, READY, UNSUPPORTED }

/** Permission and user-scope state used by the app's mode controls. */
data class Availability(
    val root: Boolean? = null,
    val rootAsked: Boolean = false,
    val shizukuState: ShizukuState = ShizukuState.NOT_INSTALLED,
    val ownerUser: Boolean = true,
) {
    val shizukuInstalled: Boolean get() = shizukuState != ShizukuState.NOT_INSTALLED
    val shizukuReady: Boolean get() = ownerUser && shizukuState == ShizukuState.READY

    fun usable(mode: Mode): Boolean = when (mode) {
        Mode.NORMAL -> true
        Mode.ROOT -> ownerUser && root == true
        Mode.SHIZUKU -> shizukuReady
    }

    fun checking(mode: Mode): Boolean = ownerUser && mode == Mode.ROOT && root == null && rootAsked
}

object RootAccess {
    /** Running su can raise the root manager's normal permission prompt. */
    suspend fun probe(timeoutSeconds: Long = 30): Boolean = withContext(Dispatchers.IO) {
        if (!UserScope.isOwner()) return@withContext false
        val result = DeadlineProcess.run(timeoutSeconds * 1000L) {
            ProcessBuilder("su", "-c", "id -u").start()
        }
        result.state == CommandState.EXITED && result.exitCode == 0 &&
            !result.truncated && result.stdout.trim() == "0"
    }
}

object ShizukuAccess {
    private const val PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 1401
    private val requestPending = AtomicBoolean()
    private val requestDenied = AtomicBoolean()

    // The 13.1.5 process wrapper's constructor is package-private.
    private val processConstructor by lazy {
        runCatching {
            ShizukuRemoteProcess::class.java.getDeclaredConstructor(IRemoteProcess::class.java)
                .apply { isAccessible = true }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    fun installed(pm: PackageManager): Boolean = runCatching {
        pm.getPackageInfo(PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun alive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun state(pm: PackageManager): ShizukuState =
        if (alive()) aliveState() else if (installed(pm)) ShizukuState.STOPPED else ShizukuState.NOT_INSTALLED

    private fun aliveState(): ShizukuState = try {
        if (Shizuku.isPreV11() || Shizuku.getVersion() !in 11..13 || processConstructor == null) {
            ShizukuState.UNSUPPORTED
        } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            requestDenied.set(false)
            ShizukuState.READY
        } else if (requestDenied.get() || Shizuku.shouldShowRequestPermissionRationale()) {
            ShizukuState.DENIED
        } else {
            ShizukuState.REQUESTABLE
        }
    } catch (_: RuntimeException) {
        if (alive()) ShizukuState.UNSUPPORTED else ShizukuState.STOPPED
    }

    /** Callbacks use Shizuku's main-thread default dispatcher. */
    fun observe(onChanged: () -> Unit): AutoCloseable {
        val received = Shizuku.OnBinderReceivedListener { onChanged() }
        val dead = Shizuku.OnBinderDeadListener {
            requestPending.set(false)
            onChanged()
        }
        val permission = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE) {
                requestPending.set(false)
                requestDenied.set(grantResult != PackageManager.PERMISSION_GRANTED)
                onChanged()
            }
        }
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addBinderReceivedListenerSticky(received)
        return AutoCloseable {
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(permission)
            requestPending.set(false)
        }
    }

    @StringRes
    fun request(): Int? {
        if (!UserScope.isOwner()) return R.string.uninstall_in_main_space
        if (!alive()) return R.string.shizuku_start_first
        when (val state = aliveState()) {
            ShizukuState.READY -> return null
            ShizukuState.REQUESTABLE -> Unit
            else -> return unavailable(state)
        }
        if (!requestPending.compareAndSet(false, true)) return R.string.shizuku_auth_pending
        return try {
            Shizuku.requestPermission(REQUEST_CODE)
            null
        } catch (_: RuntimeException) {
            requestPending.set(false)
            R.string.shizuku_auth_error
        }
    }

    @StringRes
    private fun unavailable(state: ShizukuState): Int = when (state) {
        ShizukuState.NOT_INSTALLED -> R.string.shizuku_install_first
        ShizukuState.STOPPED -> R.string.shizuku_start_first
        ShizukuState.REQUESTABLE -> R.string.shizuku_grant_first
        ShizukuState.DENIED -> R.string.shizuku_allow_in_app
        ShizukuState.UNSUPPORTED -> R.string.shizuku_update_first
        ShizukuState.READY -> R.string.shizuku_connection_changed
    }

    internal fun pinPackageCommands(): PackageCommands {
        check(UserScope.isOwner()) { "Shizuku commands require the owner profile" }
        val binder = checkNotNull(Shizuku.getBinder()) { "Shizuku service is disconnected" }
        check(binder.pingBinder()) { "Shizuku service is disconnected" }
        val service = IShizukuService.Stub.asInterface(binder)
        check(service.version in 11..13) { "Shizuku server version is unsupported" }
        check(service.checkSelfPermission()) { "Shizuku authorization is unavailable" }
        val constructor = checkNotNull(processConstructor) { "Shizuku process API is unavailable" }
        // The identity check, execution and result verification must use this same service.
        return PackageCommands(service.uid, service, constructor)
    }

    internal class PackageCommands(
        val uid: Int,
        private val service: IShizukuService,
        private val constructor: Constructor<ShizukuRemoteProcess>,
    ) {
        fun start(command: OwnerPackageCommand, pkg: String): Process =
            startProcess(command.arguments(pkg))

        fun startRunningApps(): Process {
            check(uid == 0 || uid == android.os.Process.SHELL_UID)
            return startProcess(RunningAppsProcessCommand.arguments())
        }

        private fun startProcess(arguments: Array<String>): Process {
            val remote = checkNotNull(service.newProcess(arguments, null, null))
            return try {
                constructor.newInstance(remote)
            } catch (error: InvocationTargetException) {
                throw IllegalStateException("Shizuku could not open the package command", error.targetException)
            } catch (error: ReflectiveOperationException) {
                throw IllegalStateException("Shizuku process API is unavailable", error)
            }
        }
    }
}

internal enum class OwnerPackageCommand {
    UNINSTALL, INSTALLED;

    fun arguments(pkg: String): Array<String> {
        require(isAppPackage(pkg))
        return when (this) {
            UNINSTALL -> arrayOf("/system/bin/cmd", "package", "uninstall", "--user", "0", pkg)
            INSTALLED -> arrayOf("/system/bin/cmd", "package", "list", "packages", "--user", "0", pkg)
        }
    }
}

internal enum class PackagePresence { INSTALLED, ABSENT, UNVERIFIED }

internal fun packagePresence(result: CommandResult, pkg: String): PackagePresence {
    if (result.state != CommandState.EXITED || result.exitCode != 0 ||
        result.truncated || result.stderr.isNotBlank()
    ) return PackagePresence.UNVERIFIED
    val packages = result.stdout.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (packages.any { !it.startsWith("package:") || !isAppPackage(it.removePrefix("package:")) }) {
        return PackagePresence.UNVERIFIED
    }
    return if ("package:$pkg" in packages) PackagePresence.INSTALLED else PackagePresence.ABSENT
}

internal fun assessUninstall(command: CommandResult, presence: PackagePresence): ShellResult {
    val success = command.reportedSuccess()
    val status = when {
        success && presence == PackagePresence.ABSENT -> UninstallStatus.SUCCESS
        command.state == CommandState.START_FAILED -> UninstallStatus.FAILED
        command.state == CommandState.EXITED && !success && presence == PackagePresence.INSTALLED -> UninstallStatus.FAILED
        else -> UninstallStatus.UNKNOWN
    }
    val message = when {
        status == UninstallStatus.SUCCESS -> R.string.uninstall_done
        command.state == CommandState.START_FAILED -> R.string.uninstall_could_not_start
        presence == PackagePresence.INSTALLED -> R.string.uninstall_still_installed
        presence == PackagePresence.ABSENT -> R.string.uninstall_absent_unconfirmed
        command.state == CommandState.TIMED_OUT -> R.string.uninstall_timed_out
        else -> R.string.uninstall_unverified
    }
    return ShellResult(status, message)
}

object PrivilegedUninstall {
    private val active = Mutex()

    internal suspend fun run(
        context: Context, mode: Mode, app: InstalledApp,
        pinnedShizuku: ShizukuAccess.PackageCommands? = null,
    ): ShellResult = withContext(Dispatchers.IO) {
        if (!active.tryLock()) return@withContext ShellResult(UninstallStatus.SKIPPED, R.string.uninstall_busy)
        try {
            guarded(
                isOwner = UserScope.isOwner(),
                rejection = { Protection.rejection(context, app) },
                execute = { execute(mode, app.pkg, pinnedShizuku) },
            )
        } finally {
            active.unlock()
        }
    }

    internal fun guarded(isOwner: Boolean, rejection: () -> Int?, execute: () -> ShellResult): ShellResult {
        if (!isOwner) return ShellResult(UninstallStatus.SKIPPED, R.string.uninstall_in_main_space)
        val reason = rejection()
        if (reason != null) return ShellResult(UninstallStatus.SKIPPED, reason)
        return execute()
    }

    private fun execute(mode: Mode, pkg: String, pinnedShizuku: ShizukuAccess.PackageCommands?): ShellResult {
        if (mode == Mode.NORMAL) return ShellResult(UninstallStatus.SKIPPED, R.string.uninstall_use_system_dialog)
        val shizuku by lazy { pinnedShizuku ?: ShizukuAccess.pinPackageCommands() }
        fun launch(command: OwnerPackageCommand) = when (mode) {
            Mode.ROOT -> {
                check(UserScope.isOwner()) { "Root uninstall requires the owner profile" }
                ProcessBuilder("su", "-c", command.arguments(pkg).joinToString(" ")).start()
            }
            Mode.SHIZUKU -> shizuku.start(command, pkg)
            Mode.NORMAL -> error("Normal mode does not start privileged commands")
        }
        val result = DeadlineProcess.run(60_000L) { launch(OwnerPackageCommand.UNINSTALL) }
        val presence = if (result.state == CommandState.START_FAILED || result.state == CommandState.INTERRUPTED) {
            PackagePresence.UNVERIFIED
        } else {
            val readback = DeadlineProcess.run(5_000L) { launch(OwnerPackageCommand.INSTALLED) }
            packagePresence(readback, pkg)
        }
        return assessUninstall(result, presence)
    }
}

/** Respect both Android package visibility and an installed HyperOS permission declaration. */
object Visibility {
    private const val HYPER_OS_PERMISSION = "com.android.permission.GET_INSTALLED_APPS"

    @Suppress("DEPRECATION")
    internal fun explicitlyRestricted(context: Context): Boolean {
        if (context.checkSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES) != PackageManager.PERMISSION_GRANTED) {
            return true
        }
        val hasVendorPermission = try {
            context.packageManager.getPermissionInfo(HYPER_OS_PERMISSION, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
        return hasVendorPermission && context.checkSelfPermission(HYPER_OS_PERMISSION) != PackageManager.PERMISSION_GRANTED
    }

    fun openPermissionScreen(context: Context) {
        val pkg = context.packageName
        val candidates = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                .putExtra("extra_pkgname", pkg),
            Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", pkg),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)),
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
    }
}

