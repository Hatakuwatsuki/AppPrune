package local.appreclaim

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.UserHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal enum class RunningAppsSource { LIMITED, ROOT, SHIZUKU, UNAVAILABLE }

internal data class RunningAppsSnapshot(
    val foreground: List<InstalledApp> = emptyList(),
    val visible: List<InstalledApp> = emptyList(),
    val background: List<InstalledApp> = emptyList(),
    val source: RunningAppsSource = RunningAppsSource.LIMITED,
    val refreshing: Boolean = false,
)

internal object RunningAppsMonitor {
    private const val COMMAND_TIMEOUT_MILLIS = 2_500L
    private const val PROCESS_OUTPUT_LIMIT = 128 * 1024

    suspend fun read(
        context: Context,
        installed: Collection<InstalledApp>,
        foregroundPackages: List<String>,
        mode: Mode,
        availability: Availability,
        allowRootRead: Boolean = false,
    ): RunningAppsSnapshot = runInterruptible(Dispatchers.IO) {
        val user = UserScope.current()
        val apps = installed.filter { it.sourceUser == user }.associateBy(InstalledApp::pkg)
        val source = when {
            !UserScope.isOwner() || !availability.ownerUser -> RunningAppsSource.LIMITED
            mode == Mode.SHIZUKU && availability.shizukuReady -> RunningAppsSource.SHIZUKU
            mode == Mode.ROOT && allowRootRead && availability.root == true -> RunningAppsSource.ROOT
            else -> RunningAppsSource.LIMITED
        }
        val privileged = if (source == RunningAppsSource.LIMITED) null else readOwnerProcesses(context, source)
        val processes = privileged ?: readFrameworkProcesses(context, user)
        val windows = foregroundPackages.toSet()

        RunningAppsSnapshot(
            foreground = listOfNotNull(foregroundPackages.firstOrNull()?.let(apps::get)),
            visible = foregroundPackages.drop(1).distinct()
                .filterNot { it == foregroundPackages.first() }.mapNotNull(apps::get),
            background = apps.values.filter { it.pkg in processes.orEmpty() && it.pkg !in windows },
            source = when {
                privileged != null -> source
                processes != null -> RunningAppsSource.LIMITED
                else -> RunningAppsSource.UNAVAILABLE
            },
        )
    }

    private fun readFrameworkProcesses(context: Context, user: UserHandle): Set<String>? {
        return try {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            val packageManager = context.packageManager
            val packagesByUid = mutableMapOf<Int, Set<String>>()
            buildSet {
                for (process in manager.runningAppProcesses.orEmpty()) {
                    if (process.uid < 0 || UserHandle.getUserHandleForUid(process.uid) != user) continue
                    if (process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE) continue
                    val reported = process.pkgList.orEmpty()
                    val associated = packagesByUid.getOrPut(process.uid) {
                        packageManager.getPackagesForUid(process.uid).orEmpty().toSet()
                    }
                    // Android can load multiple packages into a process with a shared UID.
                    // Only attribute the process when the package is unambiguous.
                    val pkg = if (associated.size == 1 && reported.size == 1) reported.single()
                        else processPackage(process.processName.orEmpty())
                    if (pkg != null && pkg in associated && pkg in reported) add(pkg)
                }
            }
        } catch (_: RuntimeException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun readOwnerProcesses(context: Context, source: RunningAppsSource): Set<String>? {
        val result = DeadlineProcess.run(COMMAND_TIMEOUT_MILLIS, PROCESS_OUTPUT_LIMIT) {
            check(UserScope.isOwner())
            when (source) {
                RunningAppsSource.ROOT -> RunningAppsProcessCommand.startAsRoot()
                RunningAppsSource.SHIZUKU -> ShizukuAccess.pinPackageCommands().startRunningApps()
                else -> error("A privileged process source is required")
            }
        }
        if (result.state != CommandState.EXITED || result.exitCode != 0 || result.truncated ||
            result.stderr.isNotBlank()
        ) return null

        val uids = try {
            context.packageManager.getInstalledApplications(0).associate { it.packageName to it.uid }
        } catch (_: RuntimeException) {
            return null
        }
        if (uids[context.packageName] != Process.myUid()) return null
        return ownerProcessPackages(result.stdout, uids, Process.myPid(), Process.myUid())
    }

    private val fieldSpacing = Regex("\\s+")
    private val privateProcessSuffix = Regex("[A-Za-z0-9_.]+")

    internal fun ownerProcessPackages(
        stdout: String,
        packageUids: Map<String, Int>,
        ownPid: Int,
        ownUid: Int,
    ): Set<String>? {
        val lines = stdout.lineSequence().iterator()
        if (!lines.hasNext() || lines.next().trim().split(fieldSpacing) != listOf("UID", "PID", "NAME")) {
            return null
        }
        val owner = UserHandle.getUserHandleForUid(0)
        var seesOwnProcess = false
        val found = buildSet {
            for (line in lines) {
                val columns = line.trim().split(fieldSpacing, limit = 3)
                if (columns.size != 3) continue
                val uid = columns[0].toIntOrNull()?.takeIf { it >= 0 } ?: continue
                val pid = columns[1].toIntOrNull()?.takeIf { it > 0 } ?: continue
                if (pid == ownPid && uid == ownUid) seesOwnProcess = true
                if (UserHandle.getUserHandleForUid(uid) != owner) continue
                val pkg = processPackage(columns[2]) ?: continue
                if (packageUids[pkg] == uid) add(pkg)
            }
        }
        return found.takeIf { seesOwnProcess }
    }

    private fun processPackage(name: String): String? {
        val pkg = name.substringBefore(':')
        if (pkg != "android" && !isAppPackage(pkg)) return null
        if (':' in name && !privateProcessSuffix.matches(name.substringAfter(':'))) return null
        return pkg
    }
}

internal object RunningAppsProcessCommand {
    fun arguments(): Array<String> = arrayOf("/system/bin/ps", "-A", "-w", "-o", "UID,PID,NAME")

    fun startAsRoot(): java.lang.Process {
        val command = "[ \"\$(/system/bin/id -u)\" = 0 ] && exec ${arguments().joinToString(" ")}"
        return ProcessBuilder("su", "-c", command).start()
    }
}
