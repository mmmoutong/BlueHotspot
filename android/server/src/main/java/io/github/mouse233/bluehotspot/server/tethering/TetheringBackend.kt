package io.github.mouse233.bluehotspot.server.tethering

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
internal data class TetheringBackendResult(
    val errorCode: Int,
    val uid: Int,
    val detail: String,
) : Parcelable {
    companion object {
        const val ERROR_OPERATION_UNCERTAIN = -10_000
        const val ERROR_NOT_ROOT = -3
        const val UNKNOWN_UID = -1
    }
}

internal suspend fun awaitTetheringResult(
    timeoutMillis: Long,
    operation: (ITetheringResultCallback) -> Unit,
): TetheringBackendResult {
    val result = CompletableDeferred<TetheringBackendResult>()
    operation(object : ITetheringResultCallback.Stub() {
        override fun onResult(errorCode: Int, uid: Int, detail: String) {
            result.complete(TetheringBackendResult(errorCode, uid, detail))
        }
    })
    return withTimeout(timeoutMillis) { result.await() }
}

internal interface TetheringBackend {
    val name: String

    suspend fun requestAuthorization(): TetheringBackendResult

    suspend fun checkAvailability(): TetheringBackendResult

    suspend fun start(): TetheringBackendResult

    suspend fun stop(): TetheringBackendResult
}
