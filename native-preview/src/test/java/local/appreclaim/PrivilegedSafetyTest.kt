package local.appreclaim

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegedSafetyTest {
    private val app = InstalledApp("Fixture", "test.fixture", "1.0", 7L, false, false, 14L, 42L)

    @Test fun currentRolesAndReinstallationInvalidateAConfirmedTarget() {
        val oldRoles = ProtectedRoles(emptyMap(), emptySet(), reliable = true)
        val currentRoles = oldRoles.copy(reasons = mapOf(app.pkg to R.string.protected_home))
        val queued = app.copy(protectionReason = null)
        assertEquals(Tier.USER, Protection.tier(queued, "local.appreclaim"))
        assertEquals(Tier.CRITICAL, Protection.tier(queued.copy(protectionReason = R.string.protected_home), "local.appreclaim"))
        assertEquals(Tier.CRITICAL, Protection.tier(queued.copy(pkg = "com.miui.home"), "local.appreclaim"))
        var commands = 0
        val execute = {
            commands++
            ShellResult(UninstallStatus.SUCCESS, R.string.uninstall_done)
        }
        val becameHome = PrivilegedUninstall.guarded(
            true, { rejectionAfterRefresh(queued, currentRoles, true, 14, 7, 42) }, execute,
        )
        val reinstalled = PrivilegedUninstall.guarded(
            true, { rejectionAfterRefresh(queued, oldRoles, true, 18, 7, 42) }, execute,
        )
        val protectedIme = oldRoles.copy(reasons = mapOf(app.pkg to R.string.protected_ime))
        val becameIme = PrivilegedUninstall.guarded(
            true, { rejectionAfterRefresh(queued, protectedIme, true, 14, 7, 42) }, execute,
        )
        assertEquals(listOf(UninstallStatus.SKIPPED, UninstallStatus.SKIPPED, UninstallStatus.SKIPPED),
            listOf(becameHome.status, reinstalled.status, becameIme.status))
        assertEquals(0, commands)
        val unchanged = PrivilegedUninstall.guarded(
            true, { rejectionAfterRefresh(queued, oldRoles, true, 14, 7, 42) }, execute,
        )
        assertTrue(unchanged.ok)
        assertEquals(1, commands)
    }

    @Test fun otherUserCannotStartOwnerCommands() {
        val check = { error("Other-user requests must stop before reading owner package state") }
        val execute = { error("Other-user requests must not start owner package commands") }
        val result = PrivilegedUninstall.guarded(false, check, execute)
        assertEquals(UninstallStatus.SKIPPED, result.status)
        assertFalse(Availability(ownerUser = false, root = true).usable(Mode.ROOT))
        assertFalse(Availability(ownerUser = false, shizukuState = ShizukuState.READY).usable(Mode.SHIZUKU))
        assertTrue(Availability(ownerUser = false).usable(Mode.NORMAL))
    }

    @Test fun knownVisibilityRestrictionsDoNotDependOnCatalogSize() {
        val fullList = setOf("self", "home", "input")
        val partialList = setOf("self", "home") + (1..70).map { "other.pkg$it" }
        assertEquals(CatalogState.FAILED, classifyCatalog(null, emptySet(), restricted = false))
        assertEquals(CatalogState.EMPTY, classifyCatalog(emptySet(), emptySet(), restricted = false))
        assertEquals(CatalogState.RESTRICTED, classifyCatalog(emptySet(), emptySet(), restricted = true))
        assertEquals(CatalogState.RESTRICTED, classifyCatalog(partialList, fullList, restricted = false))
        assertEquals(CatalogState.RESTRICTED, classifyCatalog(fullList, fullList, restricted = true))
        assertEquals(CatalogState.AVAILABLE, classifyCatalog(fullList, fullList, restricted = false))
        assertEquals(CatalogState.AVAILABLE, classifyCatalog(setOf("self"), setOf("self"), restricted = false))
        assertNotEquals(Apps.signature(listOf(app)), Apps.signature(listOf(app.copy(enabled = false))))
        assertNotEquals(Apps.signature(listOf(app)), Apps.signature(listOf(app.copy(protectionReason = R.string.protected_home))))
    }

    @Test fun successfulExitAndExactOwnerReadbackAreBothRequired() {
        val success = CommandResult(CommandState.EXITED, 0, "Success\n", "", false)
        val nonZero = success.copy(exitCode = 1)
        val falseSuccess = success.copy(stdout = "Failure: fake Success")
        val absent = CommandResult(CommandState.EXITED, 0, "package:test.fixture.other\n", "", false)
        val actual = absent.copy(stdout = "package:test.fixture\n")
        val permissionFailure = absent.copy(stdout = "", stderr = "Permission denied")
        assertEquals(PackagePresence.ABSENT, packagePresence(absent, app.pkg))
        assertEquals(PackagePresence.INSTALLED, packagePresence(actual, app.pkg))
        assertEquals(PackagePresence.UNVERIFIED, packagePresence(permissionFailure, app.pkg))
        assertEquals(UninstallStatus.SUCCESS, assessUninstall(success, PackagePresence.ABSENT).status)
        assertEquals(UninstallStatus.UNKNOWN, assessUninstall(success, PackagePresence.INSTALLED).status)
        assertEquals(UninstallStatus.UNKNOWN, assessUninstall(success, PackagePresence.UNVERIFIED).status)
        assertEquals(UninstallStatus.FAILED, assessUninstall(nonZero, PackagePresence.INSTALLED).status)
        val blocked = assessUninstall(falseSuccess, PackagePresence.INSTALLED)
        assertEquals(UninstallStatus.FAILED, blocked.status)
        assertEquals(R.string.uninstall_still_installed, blocked.messageRes)
        assertEquals(UninstallStatus.UNKNOWN, assessUninstall(nonZero, PackagePresence.ABSENT).status)
        assertEquals(UninstallStatus.UNKNOWN, assessUninstall(success.copy(state = CommandState.TIMED_OUT), PackagePresence.ABSENT).status)
    }
}

class DeadlineProcessTest {
    @Test fun drainsBothPipesEvenWhenStderrFillsBeforeStdout() {
        val result = DeadlineProcess.run(4_000) {
            PipedProcess { output, error ->
                error.write(ByteArray(150_000) { '!'.code.toByte() })
                output.write("Success\n".toByteArray())
                0
            }
        }
        assertEquals(CommandState.EXITED, result.state)
        assertEquals(0, result.exitCode)
        assertEquals("Success\n", result.stdout)
        assertEquals(8 * 1024, result.stderr.length)
        assertTrue(result.truncated)
        assertFalse(result.reportedSuccess())
    }

    @Test fun aNonZeroProcessCannotClaimSuccessWithItsOutput() {
        val result = DeadlineProcess.run(4_000) {
            PipedProcess { output, _ ->
                output.write("Success\n".toByteArray())
                1
            }
        }
        assertEquals(CommandState.EXITED, result.state)
        assertEquals(1, result.exitCode)
        assertFalse(result.reportedSuccess())
    }

    @Test fun aNormallyExitedProcessReturnsExactSuccess() {
        val result = DeadlineProcess.run(4_000) {
            PipedProcess { output, _ ->
                output.write("Success\n".toByteArray())
                0
            }
        }
        assertTrue(result.reportedSuccess())
    }

    @Test fun aHungProcessAndItsBlockingCleanupDoNotExtendTheDeadline() {
        val unblock = CountDownLatch(1)
        val cleanupStarted = CountDownLatch(1)
        val fixture = object : Process() {
            override fun getInputStream() = ByteArrayInputStream(ByteArray(0))
            override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun waitFor(): Int { unblock.await(); return 9 }
            override fun exitValue(): Int = throw IllegalThreadStateException()
            override fun destroy() { cleanupStarted.countDown(); unblock.await() }
        }
        try {
            val begin = System.nanoTime()
            val result = DeadlineProcess.run(180) { fixture }
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
            assertEquals(CommandState.TIMED_OUT, result.state)
            assertTrue("Expected bounded return, got $elapsed ms", elapsed < 1_500)
            assertTrue(cleanupStarted.await(2, TimeUnit.SECONDS))
        } finally { unblock.countDown() }
    }

    @Test fun anExitedProcessWithAnOpenOutputPipeDoesNotHangTheCaller() {
        val unblock = CountDownLatch(1)
        val fixture = object : Process() {
            override fun getInputStream(): InputStream = object : InputStream() {
                override fun read(): Int { unblock.await(); return -1 }
            }
            override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun waitFor() = 0
            override fun exitValue() = 0
            override fun destroy() = unblock.countDown()
        }
        try {
            val result = DeadlineProcess.run(200) { fixture }
            assertEquals(CommandState.TIMED_OUT, result.state)
            assertEquals(0, result.exitCode)
            assertFalse(result.reportedSuccess())
        } finally { unblock.countDown() }
    }

    private class PipedProcess(work: (PipedOutputStream, PipedOutputStream) -> Int) : Process() {
        private val outputReader = PipedInputStream()
        private val errorReader = PipedInputStream()
        private val outputWriter = PipedOutputStream(outputReader)
        private val errorWriter = PipedOutputStream(errorReader)
        private val worker = FutureTask {
            outputWriter.use { output ->
                errorWriter.use { error -> work(output, error) }
            }
        }.also { task -> Thread(task, "AppPrune pipe fixture").apply { isDaemon = true }.start() }

        override fun getInputStream() = outputReader
        override fun getErrorStream() = errorReader
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun waitFor(): Int = worker.get()
        override fun exitValue(): Int = if (worker.isDone) worker.get() else throw IllegalThreadStateException()
        override fun destroy() {
            worker.cancel(true)
            outputReader.close()
            errorReader.close()
        }
    }
}

