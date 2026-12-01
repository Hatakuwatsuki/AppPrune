package local.appreclaim

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal enum class CommandState { EXITED, START_FAILED, IO_FAILED, TIMED_OUT, INTERRUPTED }

internal data class CommandResult(
    val state: CommandState,
    val exitCode: Int?,
    val stdout: String,
    val stderr: String,
    val truncated: Boolean,
    val failure: Throwable? = null,
) {
    fun reportedSuccess(): Boolean =
        state == CommandState.EXITED && exitCode == 0 && !truncated && stdout.trim() == "Success"
}

/** All potentially blocking work, including starting a remote process, shares one deadline. */
internal object DeadlineProcess {
    private const val OUTPUT_LIMIT = 8 * 1024
    private val threads = ThreadFactory { work -> Thread(work, "AppPrune command").apply { isDaemon = true } }

    fun run(timeoutMillis: Long, outputLimitBytes: Int = OUTPUT_LIMIT, start: () -> Process): CommandResult {
        require(timeoutMillis > 0 && outputLimitBytes > 0)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        val workers = Executors.newFixedThreadPool(3, threads)
        val process = AtomicReference<Process?>()
        val stopRequested = AtomicBoolean()
        val stdout = CapturedOutput(outputLimitBytes)
        val stderr = CapturedOutput(outputLimitBytes)
        var started = false
        var completed = false
        var exitCode: Int? = null

        fun abortProcess() {
            val running = process.getAndSet(null) ?: return
            // A dead transport can also block in destroy. Keep it out of the caller's deadline.
            threads.newThread { runCatching { running.destroyForcibly() } }.start()
        }
        fun result(state: CommandState, failure: Throwable? = null): CommandResult {
            val out = stdout.snapshot()
            val err = stderr.snapshot()
            return CommandResult(state, exitCode, out.first, err.first, out.second || err.second, failure)
        }

        try {
            val launch = workers.submit(Callable {
                start().also { running ->
                    process.set(running)
                    if (stopRequested.get()) abortProcess()
                }
            })
            val running = launch.await(deadline)
            started = true
            val out = workers.submit { stdout.drain(running.inputStream) }
            val err = workers.submit { stderr.drain(running.errorStream) }
            val exit = workers.submit(Callable { running.waitFor() })
            exitCode = exit.await(deadline)
            out.await(deadline)
            err.await(deadline)
            completed = true
            return result(CommandState.EXITED)
        } catch (_: TimeoutException) {
            return result(CommandState.TIMED_OUT)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            return result(CommandState.INTERRUPTED, error)
        } catch (error: ExecutionException) {
            val state = if (started) CommandState.IO_FAILED else CommandState.START_FAILED
            return result(state, error.cause ?: error)
        } finally {
            if (!completed) {
                stopRequested.set(true)
                abortProcess()
            }
            workers.shutdownNow()
        }
    }

    private fun <T> Future<T>.await(deadline: Long): T {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) throw TimeoutException()
        return get(remaining, TimeUnit.NANOSECONDS)
    }

    private class CapturedOutput(private val outputLimitBytes: Int) {
        private val retained = ByteArrayOutputStream(minOf(OUTPUT_LIMIT, outputLimitBytes))
        private var truncated = false

        fun drain(stream: InputStream) {
            val buffer = ByteArray(4096)
            stream.use { input ->
                while (true) {
                    val length = input.read(buffer)
                    if (length == -1) return
                    retain(buffer, length)
                }
            }
        }

        @Synchronized
        private fun retain(buffer: ByteArray, length: Int) {
            val capacity = outputLimitBytes - retained.size()
            retained.write(buffer, 0, minOf(length, capacity))
            if (length > capacity) truncated = true
        }

        @Synchronized
        fun snapshot(): Pair<String, Boolean> =
            retained.toByteArray().toString(Charsets.UTF_8) to truncated
    }
}

