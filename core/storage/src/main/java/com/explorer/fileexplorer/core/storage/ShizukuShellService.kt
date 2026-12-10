package com.explorer.fileexplorer.core.storage

import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Small Shizuku UserService used by the file repository. It intentionally exposes one
 * bounded command surface to the app process; all path validation and command construction
 * stays in [ShizukuFileRepository].
 */
class ShizukuShellService : IShizukuShellService.Stub() {
    override fun execute(command: String, timeoutMillis: Long): String {
        require(command.length <= MAX_COMMAND_LENGTH) { "Shizuku command is too long" }
        require(timeoutMillis > 0) { "Shizuku command timeout must be positive" }
        val process = ProcessBuilder("sh", "-c", command)
            .redirectErrorStream(true)
            .start()
        val finished = CountDownLatch(1)
        val timedOut = AtomicBoolean(false)
        // Best-effort: stops the shell itself. A child that is still blocked keeps the pipe open,
        // so the caller's own timeout (ShizukuManager.execute) is what keeps the UI responsive.
        val watchdog = Thread {
            if (!finished.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                timedOut.set(true)
                process.destroy()
            }
        }.apply {
            isDaemon = true
            start()
        }
        return try {
            val output = readBounded(process.inputStream, MAX_OUTPUT_BYTES)
            if (output.truncated) process.destroy()
            val exitCode = process.waitFor()
            if (timedOut.get()) {
                "$TIMEOUT_EXIT_CODE\nShizuku command timed out after ${timeoutMillis / 1000} seconds"
            } else {
                "$exitCode\n${output.text}"
            }
        } finally {
            finished.countDown()
            watchdog.interrupt()
            process.inputStream.close()
            process.destroy()
        }
    }

    private data class BoundedOutput(
        val text: String,
        val truncated: Boolean,
    )

    private fun readBounded(input: InputStream, maxBytes: Int): BoundedOutput {
        val output = StringBuilder()
        val buffer = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
            if (read < 0) break
            if (read == 0) continue
            output.append(String(buffer, 0, read, Charsets.UTF_8))
            total += read
        }
        return BoundedOutput(output.toString(), total >= maxBytes)
    }

    companion object {
        private const val MAX_COMMAND_LENGTH = 16 * 1024
        private const val MAX_OUTPUT_BYTES = 4 * 1024 * 1024
        /** Same exit code coreutils `timeout` uses. */
        const val TIMEOUT_EXIT_CODE = 124
    }
}
