package io.github.mouse233.bluehotspot.server.tethering

import android.net.TetheringManager
import android.os.Parcelable
import android.os.Process
import be.mygod.librootkotlinx.RootCommand
import be.mygod.librootkotlinx.systemContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.parcelize.Parcelize
import java.util.concurrent.Executor
import kotlin.coroutines.resume

@Parcelize
data class RootTetheringResult(
    val errorCode: Int,
    val uid: Int,
) : Parcelable

/** Commands executed inside librootkotlinx's KernelSU-rooted app_process. */
object RootTetheringCommands {
    private val directExecutor = Executor { it.run() }
    private var activeRequest: TetheringManager.TetheringRequest? = null

    @Parcelize
    class Check : RootCommand<RootTetheringResult> {
        override suspend fun execute(): RootTetheringResult {
            val uid = Process.myUid()
            return RootTetheringResult(
                if (uid == 0) 0 else TetheringBackendResult.ERROR_NOT_ROOT,
                uid,
            )
        }
    }

    @Parcelize
    class Start : RootCommand<RootTetheringResult> {
        override suspend fun execute(): RootTetheringResult {
            val manager = systemContext.getSystemService(TetheringManager::class.java)
                ?: return RootTetheringResult(-1, Process.myUid())

            val request = newRequest()
            val result = startOnce(manager, request)
            // A cached request may still be serving the hotspot. Only trust it when the
            // system confirms a duplicate request; otherwise the cache was stale.
            return if (result.errorCode == TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST &&
                activeRequest != null
            ) {
                RootTetheringResult(0, Process.myUid())
            } else {
                result
            }
        }
    }

    @Parcelize
    class Stop : RootCommand<RootTetheringResult> {
        override suspend fun execute(): RootTetheringResult {
            val manager = systemContext.getSystemService(TetheringManager::class.java)
                ?: return RootTetheringResult(-1, Process.myUid())

            val cached = activeRequest
            var result = stopOnce(manager, cached ?: newRequest())
            if (result.errorCode == TetheringManager.TETHER_ERROR_UNKNOWN_REQUEST) {
                activeRequest = null
                if (cached != null) {
                    // The cached request no longer maps to an active session; retry by type.
                    result = stopOnce(manager, newRequest())
                }
            }
            if (result.errorCode == TetheringManager.TETHER_ERROR_NO_ERROR ||
                result.errorCode == TetheringManager.TETHER_ERROR_UNKNOWN_REQUEST
            ) {
                activeRequest = null
            }
            return result
        }
    }

    private fun newRequest(): TetheringManager.TetheringRequest =
        TetheringManager.TetheringRequest.Builder(
            TetheringManager.TETHERING_WIFI,
        ).build()

    private suspend fun startOnce(
        manager: TetheringManager,
        request: TetheringManager.TetheringRequest,
    ): RootTetheringResult = suspendCancellableCoroutine { continuation ->
        try {
            manager.startTethering(
                request,
                directExecutor,
                object : TetheringManager.StartTetheringCallback {
                    override fun onTetheringStarted() {
                        activeRequest = request
                        continuation.resume(RootTetheringResult(0, Process.myUid()))
                    }

                    override fun onTetheringFailed(error: Int) {
                        continuation.resume(RootTetheringResult(error, Process.myUid()))
                    }
                },
            )
        } catch (_: Throwable) {
            continuation.resume(RootTetheringResult(-2, Process.myUid()))
        }
    }

    private suspend fun stopOnce(
        manager: TetheringManager,
        request: TetheringManager.TetheringRequest,
    ): RootTetheringResult = suspendCancellableCoroutine { continuation ->
        try {
            manager.stopTethering(
                request,
                directExecutor,
                object : TetheringManager.StopTetheringCallback {
                    override fun onStopTetheringSucceeded() {
                        continuation.resume(RootTetheringResult(0, Process.myUid()))
                    }

                    override fun onStopTetheringFailed(error: Int) {
                        continuation.resume(RootTetheringResult(error, Process.myUid()))
                    }
                },
            )
        } catch (_: Throwable) {
            continuation.resume(RootTetheringResult(-2, Process.myUid()))
        }
    }

}
