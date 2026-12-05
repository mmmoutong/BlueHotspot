package io.github.mouse233.bluehotspot.server.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.mouse233.bluehotspot.server.ble.BleConnectedDevice
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeBackend
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeController
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeUiState
import io.github.mouse233.bluehotspot.server.tethering.TetheringController
import io.github.mouse233.bluehotspot.server.tethering.TetheringState
import io.github.mouse233.bluehotspot.server.tethering.VpnSharingController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class AppViewModel(
    private val controller: TetheringController,
    private val privileges: PrivilegeController,
    connectedDevices: StateFlow<List<BleConnectedDevice>>,
    private val vpnSharing: VpnSharingController,
) : ViewModel() {
    val state: StateFlow<TetheringState> = controller.state
    val privilegeState: StateFlow<PrivilegeUiState> = privileges.uiState
    val connectedDevices: StateFlow<List<BleConnectedDevice>> = connectedDevices

    val vpnShareState = vpnSharing.state
    private val _vpnSharePending = MutableStateFlow(false)
    val vpnSharePending = _vpnSharePending.asStateFlow()

    fun setVpnSharing(enabled: Boolean) {
        if (_vpnSharePending.value) return
        _vpnSharePending.value = true
        viewModelScope.launch {
            try {
                vpnSharing.setEnabled(enabled)
            } finally {
                _vpnSharePending.value = false
            }
        }
    }

    fun selectBackend(backend: PrivilegeBackend) {
        privileges.selectBackend(backend)
    }

    fun requestAuthorization(backend: PrivilegeBackend) {
        privileges.requestAuthorization(backend)
    }

    fun refreshPrivilege(backend: PrivilegeBackend) {
        privileges.refresh(backend)
    }

    fun start() {
        controller.start()
    }

    fun stop() {
        controller.stop()
    }
}
