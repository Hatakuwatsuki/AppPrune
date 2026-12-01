package local.appreclaim

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

internal data class UninstallPlan(
    val route: Mode,
    val targets: List<InstalledApp>,
    val batch: Boolean = false,
    val id: String = UUID.randomUUID().toString(),
)

internal fun uninstallRoute(tier: Tier, mode: Mode, available: Availability): Mode? {
    if (tier == Tier.CRITICAL) return null
    if (mode != Mode.NORMAL && available.usable(mode)) return mode
    return if (tier == Tier.USER) Mode.NORMAL else null
}

@StringRes
internal fun uninstallDescription(route: Mode, system: Boolean): Int = when {
    route == Mode.NORMAL -> R.string.uninstall_system_confirm
    system -> R.string.uninstall_built_in_confirm
    else -> R.string.uninstall_direct_confirm
}

internal data class UninstallOutcome(
    val app: InstalledApp,
    val status: UninstallStatus,
    @get:StringRes val messageRes: Int,
)

internal sealed interface UninstallWork {
    data object Idle : UninstallWork
    data class Running(val plan: UninstallPlan) : UninstallWork
    data class Finished(val plan: UninstallPlan, val outcomes: List<UninstallOutcome>) : UninstallWork
}

internal class UninstallQueue(
    private val scope: CoroutineScope,
    private val execute: suspend (Mode, InstalledApp) -> ShellResult,
) {
    private val mutableWork = MutableStateFlow<UninstallWork>(UninstallWork.Idle)
    val work = mutableWork.asStateFlow()

    fun submit(plan: UninstallPlan): Boolean {
        if (plan.route == Mode.NORMAL || plan.targets.isEmpty()) return false
        val running = UninstallWork.Running(plan)
        if (!mutableWork.compareAndSet(UninstallWork.Idle, running)) return false

        scope.launch {
            try {
                val outcomes = mutableListOf<UninstallOutcome>()
                var uncertain = false
                for (target in plan.targets) {
                    val outcome = if (uncertain) {
                        UninstallOutcome(target, UninstallStatus.SKIPPED, R.string.uninstall_batch_stopped)
                    } else {
                        try {
                            val result = execute(plan.route, target)
                            UninstallOutcome(target, result.status, result.messageRes)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            UninstallOutcome(target, UninstallStatus.UNKNOWN, R.string.uninstall_unverified)
                        }
                    }
                    outcomes += outcome
                    uncertain = uncertain || outcome.status == UninstallStatus.UNKNOWN
                }
                mutableWork.value = UninstallWork.Finished(plan, outcomes)
            } finally {
                mutableWork.compareAndSet(running, UninstallWork.Idle)
            }
        }
        return true
    }

    fun acknowledge(result: UninstallWork.Finished) {
        mutableWork.compareAndSet(result, UninstallWork.Idle)
    }
}

internal class UninstallViewModel(application: Application) : AndroidViewModel(application) {
    val queue = UninstallQueue(viewModelScope) { route, target ->
        PrivilegedUninstall.run(application, route, target)
    }

    var confirmation by mutableStateOf<UninstallPlan?>(null)
}

internal class ModeRequests {
    private var revision = 0L
    fun next(): Long = ++revision
    fun accepts(ticket: Long): Boolean = ticket == revision
}

