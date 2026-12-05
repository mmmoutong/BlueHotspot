package io.github.mouse233.bluehotspot.server.tethering

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

internal class RootTetheringBackend(
    private val context: Context,
) : TetheringBackend {
    override val name: String = "root"

    private val operationMutex = Mutex()
    private var binding: RootServiceConnection? = null

    override suspend fun requestAuthorization(): TetheringBackendResult = checkAvailability()

    override suspend fun checkAvailability(): TetheringBackendResult =
        execute { remote, callback -> remote.check(callback) }

    override suspend fun start(): TetheringBackendResult =
        execute { remote, callback -> remote.start(callback) }

    override suspend fun stop(): TetheringBackendResult =
        execute { remote, callback -> remote.stop(callback) }

    suspend fun updateVpnShare(
        mode: String,
        downstream: String,
        upstream: String = "",
        dns: String = "",
        table: Int = 0,
        subnet: String = "",
    ): TetheringBackendResult = execute { remote, callback ->
        remote.updateVpnShare(mode, downstream, upstream, dns, table, subnet, callback)
    }

    private suspend fun execute(
        operation: (IRootTetheringService, ITetheringResultCallback) -> Unit,
    ): TetheringBackendResult = operationMutex.withLock {
        val connection = binding ?: bind()
        val remote = try {
            withTimeout(CONNECTION_TIMEOUT_MILLIS) { connection.connected.await() }
        } catch (error: Exception) {
            connection.release()
            throw error
        }
        val result = awaitTetheringResult(OPERATION_TIMEOUT_MILLIS) { operation(remote, it) }
        if (result.errorCode == TetheringBackendResult.ERROR_NOT_ROOT) {
            connection.retire(remote)
        }
        result
    }

    private fun bind(): RootServiceConnection {
        val connection = RootServiceConnection()
        val intent = Intent(context, RootTetheringService::class.java)
        check(context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            "Unable to bind the Root helper"
        }
        binding = connection
        return connection
    }

    private inner class RootServiceConnection : ServiceConnection {
        val connected = CompletableDeferred<IRootTetheringService>()

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            connected.complete(IRootTetheringService.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) = release()

        override fun onBindingDied(name: ComponentName) = release()

        override fun onNullBinding(name: ComponentName) = release()

        fun release() {
            connected.completeExceptionally(IllegalStateException("Root helper disconnected"))
            if (binding === this) {
                binding = null
                context.unbindService(this)
            }
        }

        suspend fun retire(remote: IRootTetheringService) {
            val binder = remote.asBinder()
            val exited = CompletableDeferred<Unit>()
            val deathRecipient = IBinder.DeathRecipient { exited.complete(Unit) }
            try {
                binder.linkToDeath(deathRecipient, 0)
                // Drop the binding before exit so Android does not rebind until the next check.
                release()
                remote.shutdown()
                withTimeoutOrNull(CONNECTION_TIMEOUT_MILLIS) { exited.await() }
            } catch (_: RemoteException) {
                // The helper has already died.
            } finally {
                binder.unlinkToDeath(deathRecipient, 0)
                release()
            }
        }
    }

    private companion object {
        const val CONNECTION_TIMEOUT_MILLIS = 5_000L
        const val OPERATION_TIMEOUT_MILLIS = 30_000L
    }
}
