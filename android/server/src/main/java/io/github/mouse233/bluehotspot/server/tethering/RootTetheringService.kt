package io.github.mouse233.bluehotspot.server.tethering

import android.app.Service
import android.content.Intent
import android.net.TetheringManager
import android.os.Process
import android.os.RemoteException
import android.util.Log
import io.github.mouse233.bluehotspot.server.R
import be.mygod.librootkotlinx.NoShellException
import be.mygod.librootkotlinx.RootCommand
import be.mygod.librootkotlinx.RootServer
import be.mygod.librootkotlinx.RootSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Starts su in a process separate from the BLE server and UI. */
internal class RootTetheringService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val rootSession = object : RootSession() {
        override suspend fun initServer(server: RootServer) {
            server.init(applicationContext)
        }
    }

    private val binder = object : IRootTetheringService.Stub() {
        override fun check(callback: ITetheringResultCallback) =
            execute(RootTetheringCommands.Check(), callback)

        override fun start(callback: ITetheringResultCallback) =
            execute(RootTetheringCommands.Start(), callback)

        override fun stop(callback: ITetheringResultCallback) =
            execute(RootTetheringCommands.Stop(), callback)

        override fun updateVpnShare(
            mode: String,
            downstream: String,
            upstream: String,
            dns: String,
            table: Int,
            subnet: String,
            callback: ITetheringResultCallback,
        ) {
            scope.launch {
                val result = try {
                    val script = resources.openRawResource(R.raw.vpn_share).bufferedReader().use {
                        it.lineSequence().joinToString(separator = "\n", postfix = "\n")
                    }
                    rootSession.use {
                        it.execute(RootVpnShareCommand(script, listOf(mode, downstream, upstream, dns, table.toString(), subnet)))
                    }
                } catch (error: NoShellException) {
                    failure(TetheringBackendResult.ERROR_NOT_ROOT, "Unable to open a root shell")
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "VPN sharing helper failed", error)
                    failure(TetheringManager.TETHER_ERROR_INTERNAL_ERROR, "VPN sharing helper failed")
                }
                report(result, callback)
            }
        }

        override fun shutdown() = Process.killProcess(Process.myPid())
    }

    override fun onBind(intent: Intent) = binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun execute(
        command: RootCommand<RootTetheringResult>,
        callback: ITetheringResultCallback,
    ) {
        scope.launch {
            val result = try {
                val remote = rootSession.use { it.execute(command) }
                TetheringBackendResult(remote.errorCode, remote.uid, "root uid=${remote.uid}")
            } catch (error: NoShellException) {
                Log.w(TAG, "Unable to open a root shell", error)
                failure(TetheringBackendResult.ERROR_NOT_ROOT, "Unable to open a root shell")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Root helper failed", error)
                failure(TetheringManager.TETHER_ERROR_INTERNAL_ERROR, error.message ?: "Root helper failed")
            }
            report(result, callback)
        }
    }

    private fun report(result: TetheringBackendResult, callback: ITetheringResultCallback) {
        try {
            callback.onResult(result.errorCode, result.uid, result.detail)
        } catch (_: RemoteException) {
            // The app process that requested the operation has exited.
        }
    }

    private fun failure(code: Int, detail: String) =
        TetheringBackendResult(code, TetheringBackendResult.UNKNOWN_UID, detail)

    private companion object {
        const val TAG = "BlueHotspotRoot"
    }
}
