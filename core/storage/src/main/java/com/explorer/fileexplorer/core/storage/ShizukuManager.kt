package com.explorer.fileexplorer.core.storage

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import javax.inject.Inject
import javax.inject.Singleton

enum class ShizukuAvailability {
    UNSUPPORTED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    READY,
}

data class ShizukuStatus(
    val availability: ShizukuAvailability,
    val uid: Int = -1,
) {
    val isReady: Boolean get() = availability == ShizukuAvailability.READY
}

data class ShizukuCommandResult(
    val exitCode: Int,
    val output: String,
) {
    val isSuccess: Boolean get() = exitCode == 0
}

/** Splits the "<exitCode>\n<output>" payload returned by [IShizukuShellService.execute]. */
internal fun parseShizukuResponse(response: String): ShizukuCommandResult {
    val separator = response.indexOf('\n')
    if (separator <= 0) return ShizukuCommandResult(1, response)
    return ShizukuCommandResult(
        response.substring(0, separator).toIntOrNull() ?: 1,
        response.substring(separator + 1),
    )
}

@Singleton
class ShizukuManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val lock = Any()
    // Binder calls block their thread, so they run here and the caller only waits up to a deadline.
    private val commandScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = kotlinx.coroutines.flow.MutableStateFlow(
        ShizukuStatus(ShizukuAvailability.NOT_RUNNING),
    )
    val status: kotlinx.coroutines.flow.StateFlow<ShizukuStatus> = _status

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context, ShizukuShellService::class.java),
    )
        .daemon(false)
        .version(USER_SERVICE_VERSION)
        .tag(USER_SERVICE_TAG)
        .processNameSuffix("shizuku-files")

    private var remoteService: IShizukuShellService? = null
    private var binding: CompletableDeferred<IShizukuShellService>? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val remote = service?.let { IShizukuShellService.Stub.asInterface(it) }
            synchronized(lock) {
                remoteService = remote
                binding?.let { deferred ->
                    if (remote == null) deferred.completeExceptionally(IllegalStateException("Shizuku service unavailable"))
                    else deferred.complete(remote)
                    binding = null
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) { remoteService = null }
            refresh()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refresh() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        synchronized(lock) { remoteService = null }
        refresh()
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == PERMISSION_REQUEST_CODE) refresh()
    }

    init {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        refresh()
    }

    fun refresh() {
        val next = try {
            when {
                Shizuku.isPreV11() -> ShizukuStatus(ShizukuAvailability.UNSUPPORTED)
                !Shizuku.pingBinder() -> ShizukuStatus(ShizukuAvailability.NOT_RUNNING)
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                    ShizukuStatus(ShizukuAvailability.PERMISSION_REQUIRED)
                else -> ShizukuStatus(ShizukuAvailability.READY, Shizuku.getUid())
            }
        } catch (_: Throwable) {
            ShizukuStatus(ShizukuAvailability.NOT_RUNNING)
        }
        _status.value = next
    }

    fun requestPermission() {
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            }
        } catch (_: Throwable) {
            refresh()
        }
    }

    /**
     * Runs [command] in the Shizuku service. Never waits longer than [timeoutMs]: a wedged
     * service yields a failed result instead of leaving the caller (and its loading state) hanging.
     */
    suspend fun execute(command: String, timeoutMs: Long = QUICK_TIMEOUT_MS): ShizukuCommandResult {
        if (!status.value.isReady) {
            return ShizukuCommandResult(1, "Shizuku permission is not ready")
        }
        val call = commandScope.async {
            try {
                parseShizukuResponse(service().execute(command, timeoutMs))
            } catch (error: Throwable) {
                refresh()
                ShizukuCommandResult(1, error.message ?: "Shizuku command failed")
            }
        }
        return withTimeoutOrNull(timeoutMs) { call.await() } ?: run {
            // The blocked binder thread cannot be interrupted; drop the connection so the next call rebinds.
            call.cancel()
            synchronized(lock) { remoteService = null }
            ShizukuCommandResult(
                ShizukuShellService.TIMEOUT_EXIT_CODE,
                "Shizuku did not respond within ${timeoutMs / 1000} seconds",
            )
        }
    }

    private suspend fun service(): IShizukuShellService {
        var shouldBind = false
        val deferred: CompletableDeferred<IShizukuShellService>
        synchronized(lock) {
            remoteService?.let { return it }
            deferred = binding ?: CompletableDeferred<IShizukuShellService>().also {
                binding = it
                shouldBind = true
            }
        }
        if (shouldBind) {
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            } catch (error: Throwable) {
                synchronized(lock) {
                    if (binding === deferred) binding = null
                }
                deferred.completeExceptionally(error)
            }
        }
        return withTimeout(BIND_TIMEOUT_MS) { deferred.await() }
    }

    companion object {
        private const val PERMISSION_REQUEST_CODE = 7401
        private const val USER_SERVICE_VERSION = 2
        private const val USER_SERVICE_TAG = "file-explorer-shizuku-files"
        private const val BIND_TIMEOUT_MS = 10_000L
        /** Listings, metadata and single-entry changes. */
        const val QUICK_TIMEOUT_MS = 30_000L
        /** Copies, deletes, recursive sizes, searches and checksums, which can legitimately take minutes. */
        const val LONG_TIMEOUT_MS = 10 * 60_000L
    }
}
