package io.github.mouse233.bluehotspot.server.tethering

import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.mouse233.bluehotspot.server.BlueHotspotApplication
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Controls the device's existing Internet hotspot through the user-selected
 * Shizuku or Root backend. The app never reads or changes the SSID/password.
 *
 * All state lives on the main thread: requests from the BLE binder thread are posted
 * there, tethering events are delivered there, and backend results resume there.
 */
class AndroidTetheringController(
    private val context: android.content.Context,
    private val privileges: PrivilegeController,
) : TetheringController {
    private companion object {
        const val TAG = "BlueHotspotTether"
    }
    private val _state = MutableStateFlow<TetheringState>(initialState())
    override val state: StateFlow<TetheringState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val application = context.applicationContext as BlueHotspotApplication
    private val tetheringManager = context.getSystemService(TetheringManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tetheringExecutor = context.mainExecutor
    private var ownsHotspot = false
    private var externalActive = false
    private var activeBackend: TetheringBackend? = null

    private val tetheringEventCallback = object : TetheringManager.TetheringEventCallback {
        override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
            val wifiActive = interfaces.any { it.getType() == TetheringManager.TETHERING_WIFI }
            Log.i(TAG, "Tethering interfaces changed: wifiActive=" + wifiActive + ", count=" + interfaces.size)
            externalActive = wifiActive
            if (ownsHotspot) {
                if (!wifiActive) {
                    ownsHotspot = false
                    activeBackend = null
                    // The stop result can still arrive. Keep new requests blocked until it does.
                    if (_state.value != TetheringState.Stopping) {
                        _state.value = TetheringState.Idle
                    }
                }
                return
            }

            when {
                wifiActive &&
                    _state.value != TetheringState.Starting &&
                    _state.value != TetheringState.Stopping -> {
                    _state.value = TetheringState.ExternalActive
                }
                !wifiActive && _state.value == TetheringState.ExternalActive -> {
                    _state.value = TetheringState.Idle
                }
            }
        }
    }

    init {
        if (Build.VERSION.SDK_INT >= 36) {
            runCatching {
                tetheringManager?.registerTetheringEventCallback(
                    tetheringExecutor,
                    tetheringEventCallback,
                )
            }.onFailure { error ->
                Log.w(TAG, "Unable to register tethering callback", error)
            }
        }
    }

    override fun start() = onMainThread(::startOnMain)

    override fun stop() = onMainThread(::stopOnMain)

    private fun onMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    private fun startOnMain() {
        if (Build.VERSION.SDK_INT < 36) {
            _state.value = TetheringState.Unsupported
            return
        }
        if (
            _state.value == TetheringState.Starting ||
            _state.value == TetheringState.Active ||
            _state.value == TetheringState.Stopping
        ) {
            return
        }
        if (externalActive) {
            _state.value = TetheringState.ExternalActive
            return
        }

        _state.value = TetheringState.Starting
        scope.launch {
            val backend = privileges.backendFor(privileges.selectedBackend)
            val attempt = runCatching { backend.start() }
            val result = attempt.getOrNull()
            if (result == null) {
                _state.value = TetheringState.Failed(
                    "${backend.name}: ${attempt.exceptionOrNull().describe()}",
                )
                return@launch
            }
            Log.i(
                TAG,
                "${backend.name} tethering start: error=${result.errorCode}, uid=${result.uid}, detail=${result.detail}",
            )
            when {
                result.errorCode == TetheringManager.TETHER_ERROR_NO_ERROR -> {
                    ownsHotspot = true
                    activeBackend = backend
                    _state.value = TetheringState.Active
                }
                result.errorCode == TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST -> {
                    externalActive = true
                    activeBackend = null
                    _state.value = TetheringState.ExternalActive
                }
                result.errorCode == TetheringBackendResult.ERROR_OPERATION_UNCERTAIN -> {
                    _state.value = TetheringState.Failed(
                        "${backend.name}: ${result.detail}; check the hotspot before retrying",
                    )
                }
                else -> {
                    _state.value = TetheringState.Failed(
                        "${backend.name}: error=${result.errorCode} (${result.detail})",
                    )
                }
            }
        }
    }

    private fun stopOnMain() {
        val current = _state.value
        if (current != TetheringState.Active && current != TetheringState.ExternalActive) {
            return
        }

        _state.value = TetheringState.Stopping
        scope.launch {
            val backend = activeBackend ?: privileges.backendFor(privileges.selectedBackend)
            val attempt = runCatching { backend.stop() }
            val result = attempt.getOrNull()
            if (result == null) {
                Log.e(TAG, "${backend.name} tethering stop failed", attempt.exceptionOrNull())
                _state.value = stateAfterFailedStop()
                return@launch
            }
            Log.i(
                TAG,
                "${backend.name} tethering stop: error=${result.errorCode}, uid=${result.uid}, detail=${result.detail}",
            )
            _state.value = when {
                result.errorCode == TetheringManager.TETHER_ERROR_NO_ERROR -> {
                    ownsHotspot = false
                    externalActive = false
                    activeBackend = null
                    TetheringState.Idle
                }
                result.errorCode == TetheringManager.TETHER_ERROR_UNKNOWN_REQUEST -> {
                    ownsHotspot = false
                    activeBackend = null
                    if (externalActive) TetheringState.ExternalActive else TetheringState.Idle
                }
                else -> {
                    Log.e(TAG, "${backend.name} stop error=${result.errorCode}: ${result.detail}")
                    stateAfterFailedStop()
                }
            }
        }
    }

    /**
     * A failed stop leaves the hotspot as it was, but tethering events may have arrived
     * while stopping. Report the hotspot we still know about, not always our own: an
     * external hotspot reported as Active would never return to Idle when it goes away.
     */
    private fun stateAfterFailedStop(): TetheringState = when {
        ownsHotspot -> TetheringState.Active
        externalActive -> TetheringState.ExternalActive
        else -> TetheringState.Idle
    }

    private fun initialState(): TetheringState =
        if (Build.VERSION.SDK_INT >= 36) TetheringState.Idle else TetheringState.Unsupported

    private fun Throwable?.describe(): String =
        this?.let { "${it.javaClass.simpleName}: ${it.message ?: "no message"}" }
            ?: "unknown failure"
}
