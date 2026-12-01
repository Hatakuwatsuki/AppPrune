package local.appreclaim

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UninstallWorkTest {
    private fun app(id: String) = InstalledApp(id, "local.test.$id", "1", 1, false, false, 10, 10)

    @Test fun awaitingResultKeepsSecondSubmissionAndRetainsPerTargetOutcomes() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val targets = listOf(app("first"), app("second"), app("third"))
        val calls = mutableListOf<String>()
        val queue = UninstallQueue(this) { route, target ->
            assertEquals(Mode.ROOT, route)
            calls += target.pkg
            if (target == targets[0]) release.await()
            val status = if (target == targets[0]) UninstallStatus.SUCCESS else UninstallStatus.FAILED
            ShellResult(status, if (status == UninstallStatus.SUCCESS) R.string.uninstall_done
                else R.string.uninstall_still_installed)
        }
        val plan = UninstallPlan(Mode.ROOT, targets, batch = true)
        assertTrue(queue.submit(plan))
        assertFalse(queue.submit(UninstallPlan(Mode.ROOT, listOf(app("later")))))
        assertEquals(plan, (queue.work.value as UninstallWork.Running).plan)
        release.complete(Unit)
        val report = queue.work.filterIsInstance<UninstallWork.Finished>().first()
        assertEquals(targets.map { it.pkg }, calls)
        assertEquals(listOf(UninstallStatus.SUCCESS, UninstallStatus.FAILED, UninstallStatus.FAILED),
            report.outcomes.map { it.status })
        assertEquals(listOf(R.string.uninstall_done, R.string.uninstall_still_installed, R.string.uninstall_still_installed),
            report.outcomes.map { it.messageRes })
        assertEquals(report, queue.work.value)
        queue.acknowledge(report)
        assertEquals(UninstallWork.Idle, queue.work.value)
    }

    @Test fun uncertainCommandLeavesRemainingConfirmedTargetsUnchanged() = runBlocking {
        val targets = listOf(app("first"), app("second"))
        val calls = mutableListOf<InstalledApp>()
        val queue = UninstallQueue(this) { _, target ->
            calls += target
            ShellResult(UninstallStatus.UNKNOWN, R.string.uninstall_unverified)
        }
        assertTrue(queue.submit(UninstallPlan(Mode.SHIZUKU, targets, batch = true)))
        val report = queue.work.filterIsInstance<UninstallWork.Finished>().first()
        assertEquals(targets.take(1), calls)
        assertEquals(listOf(UninstallStatus.UNKNOWN, UninstallStatus.SKIPPED), report.outcomes.map { it.status })
        assertEquals(R.string.uninstall_batch_stopped, report.outcomes.last().messageRes)
    }

    @Test fun directAndSystemConfirmationCopyShareTheActualRoute() {
        assertNull(uninstallRoute(Tier.CRITICAL, Mode.ROOT, Availability(root = true, ownerUser = true)))
        assertEquals(Mode.NORMAL, uninstallRoute(Tier.USER, Mode.ROOT, Availability(root = true, ownerUser = false)))
        assertNull(uninstallRoute(Tier.SYSTEM, Mode.ROOT, Availability(root = true, ownerUser = false)))
        assertEquals(Mode.ROOT, uninstallRoute(Tier.SYSTEM, Mode.ROOT, Availability(root = true, ownerUser = true)))
        assertEquals(R.string.uninstall_system_confirm, uninstallDescription(Mode.NORMAL, false))
        assertEquals(R.string.uninstall_built_in_confirm, uninstallDescription(Mode.ROOT, true))
        assertEquals(R.string.uninstall_direct_confirm, uninstallDescription(Mode.SHIZUKU, false))
    }

    @Test fun laterModeSelectionAndDismissalRejectLatePermissionResults() {
        val requests = ModeRequests()
        val firstRoot = requests.next()
        val normal = requests.next()
        assertFalse(requests.accepts(firstRoot))
        assertTrue(requests.accepts(normal))
        val permissionTutorial = requests.next()
        val dismissed = requests.next()
        assertFalse(requests.accepts(permissionTutorial))
        assertTrue(requests.accepts(dismissed))
    }
}

