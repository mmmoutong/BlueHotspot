package io.github.mouse233.bluehotspot.server.tethering

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeBackend
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.coroutines.cancellation.CancellationException

internal enum class VpnShareState {
    OFF,
    ON,
    ROOT_REQUIRED,
    HOTSPOT_REQUIRED,
    OFFLOAD_ACTIVE,
    NO_VPN,
    WAITING_FOR_VPN,
    FAILED,
    CLEANUP_FAILED,
}

internal class VpnSharingController(
    context: Context,
    private val tethering: AndroidTetheringController,
    private val privileges: PrivilegeController,
) {
    private data class Journal(val downstream: String, val table: Int)

    private data class Upstream(val network: Network, val name: String, val dns: String, val table: Int)

    private val preferences = context.getSharedPreferences("vpn_share", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private val vpnNetworks = MutableStateFlow<Map<Network, LinkProperties>>(emptyMap())
    private var journal = preferences.getString("interface", null)?.let {
        Journal(it, preferences.getInt("table", 0))
    }
    private var upstream: Upstream? = null
    private val _state = MutableStateFlow(disabledState())
    val state = _state.asStateFlow()

    init {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .build()
        runCatching {
            manager.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    vpnNetworks.update { it + (network to linkProperties) }
                }

                override fun onLost(network: Network) {
                    vpnNetworks.update { it - network }
                }
            }, Handler(Looper.getMainLooper()))
        }.onFailure { Log.w(TAG, "Unable to monitor VPN networks", it) }

        scope.launch {
            lock.withLock {
                // Discard rules left by an interrupted process; sharing is enabled by explicit request.
                if (journal != null) _state.value = clear()
            }
            combine(tethering.wifiInterface, tethering.state, privileges.uiState, vpnNetworks) { _, _, _, _ -> Unit }
                .collect { lock.withLock { reconcile() } }
        }
    }

    suspend fun setEnabled(enabled: Boolean): VpnShareState = withContext(Dispatchers.Main.immediate) {
        lock.withLock {
            _state.value = if (enabled) enable() else clear()
            _state.value
        }
    }

    private fun disabledState(): VpnShareState = when {
        privileges.selectedBackend != PrivilegeBackend.ROOT -> VpnShareState.ROOT_REQUIRED
        tethering.wifiInterface.value == null || tethering.state.value !in
            setOf(TetheringState.Active, TetheringState.ExternalActive) -> VpnShareState.HOTSPOT_REQUIRED
        else -> VpnShareState.OFF
    }

    private suspend fun enable(): VpnShareState {
        if (journal != null) return _state.value
        val available = disabledState()
        if (available != VpnShareState.OFF) return available
        val downstream = tethering.wifiInterface.value ?: return VpnShareState.HOTSPOT_REQUIRED
        val selected = currentVpn() ?: return VpnShareState.NO_VPN
        val subnet = subnetFor(downstream) ?: return VpnShareState.HOTSPOT_REQUIRED
        val check = runRules("check", Journal(downstream, 0))
        if (check != 0) return when (check) {
            EXIT_OFFLOAD_ACTIVE -> VpnShareState.OFFLOAD_ACTIVE
            TetheringBackendResult.ERROR_NOT_ROOT -> VpnShareState.ROOT_REQUIRED
            else -> VpnShareState.FAILED
        }
        // Network callbacks can arrive while the Root helper is checking platform settings.
        if (tethering.wifiInterface.value != downstream || disabledState() != VpnShareState.OFF) {
            return disabledState()
        }
        if (selected != currentVpn()) return VpnShareState.NO_VPN
        val next = Journal(downstream, selected.table)
        if (!save(next)) return VpnShareState.FAILED
        val result = runRules("apply", next, selected, subnet)
        if (result == 0) {
            if (tethering.wifiInterface.value != downstream || privileges.selectedBackend != PrivilegeBackend.ROOT) {
                return clear()
            }
            if (selected != currentVpn()) return block(next)
            upstream = selected
            return VpnShareState.ON
        }
        return when {
            clear() == VpnShareState.CLEANUP_FAILED -> VpnShareState.CLEANUP_FAILED
            result == EXIT_OFFLOAD_ACTIVE -> VpnShareState.OFFLOAD_ACTIVE
            result == EXIT_VPN_ROUTE_MISSING -> VpnShareState.NO_VPN
            else -> VpnShareState.FAILED
        }
    }

    private suspend fun reconcile() {
        val current = journal
        if (current == null) {
            val available = disabledState()
            if (available != VpnShareState.OFF || _state.value in
                setOf(VpnShareState.ROOT_REQUIRED, VpnShareState.HOTSPOT_REQUIRED)
            ) {
                _state.value = available
            }
            return
        }
        if (tethering.wifiInterface.value != current.downstream || privileges.selectedBackend != PrivilegeBackend.ROOT) {
            _state.value = clear()
            return
        }
        if (_state.value == VpnShareState.CLEANUP_FAILED) return

        val candidate = currentVpn()
        if (candidate == upstream && _state.value == VpnShareState.ON) return
        if (candidate == null && current.table == 0) return

        // Drop forwarding before removing the old route and DNS rewrite.
        if (runRules("block", current) != 0) {
            _state.value = VpnShareState.CLEANUP_FAILED
            return
        }
        upstream = null
        val subnet = subnetFor(current.downstream)
        if (candidate == null || subnet == null) {
            _state.value = if (save(current.copy(table = 0))) {
                VpnShareState.WAITING_FOR_VPN
            } else {
                VpnShareState.CLEANUP_FAILED
            }
            return
        }
        val next = current.copy(table = candidate.table)
        if (!save(next)) {
            _state.value = VpnShareState.CLEANUP_FAILED
            return
        }
        if (runRules("apply", next, candidate, subnet) == 0 && candidate == currentVpn()) {
            upstream = candidate
            _state.value = VpnShareState.ON
        } else {
            _state.value = block(next)
        }
    }

    private suspend fun block(current: Journal): VpnShareState {
        return if (runRules("block", current) == 0 && save(current.copy(table = 0))) {
            upstream = null
            VpnShareState.WAITING_FOR_VPN
        } else {
            VpnShareState.CLEANUP_FAILED
        }
    }

    private suspend fun clear(): VpnShareState {
        val current = journal ?: return disabledState()
        if (runRules("clear", current) != 0 || !save(null)) return VpnShareState.CLEANUP_FAILED
        upstream = null
        return disabledState()
    }

    private fun currentVpn(): Upstream? {
        val entry = vpnNetworks.value.entries.singleOrNull() ?: return null
        val properties = entry.value
        val name = properties.interfaceName ?: return null
        if (properties.routes.none { it.isDefaultRoute && it.destination.address is Inet4Address }) return null
        val dns = properties.dnsServers.filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isAnyLocalAddress }?.hostAddress ?: return null
        // Android netd uses the VPN interface index plus 1000 for its routing table.
        val index = asNetworkInterface(name)?.index?.takeIf { it > 0 } ?: return null
        return Upstream(entry.key, name, dns, index + 1000)
    }

    private fun subnetFor(name: String): String? {
        val address = asNetworkInterface(name)?.interfaceAddresses
            ?.firstOrNull { it.address is Inet4Address } ?: return null
        return IpPrefix(address.address, address.networkPrefixLength.toInt()).toString()
    }

    private fun asNetworkInterface(name: String): NetworkInterface? = try {
        NetworkInterface.getByName(name)
    } catch (error: IOException) {
        Log.w(TAG, "Unable to read interface $name", error)
        null
    }

    private suspend fun save(next: Journal?): Boolean {
        val saved = withContext(Dispatchers.IO) {
            val editor = preferences.edit()
            if (next == null) editor.clear() else {
                editor.putString("interface", next.downstream).putInt("table", next.table)
            }
            editor.commit()
        }
        if (saved) journal = next
        return saved
    }

    private suspend fun runRules(
        mode: String,
        session: Journal,
        selected: Upstream? = null,
        subnet: String = "",
    ): Int = try {
        privileges.rootBackend.updateVpnShare(
            mode, session.downstream, selected?.name.orEmpty(), selected?.dns.orEmpty(), session.table, subnet,
        ).errorCode
    } catch (error: TimeoutCancellationException) {
        Log.w(TAG, "Root routing timed out", error)
        -1
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(TAG, "Root routing failed", error)
        -1
    }

    private companion object {
        const val TAG = "BlueHotspotVpnShare"
        const val EXIT_OFFLOAD_ACTIVE = 20
        const val EXIT_VPN_ROUTE_MISSING = 21
    }
}
