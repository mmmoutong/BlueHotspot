package io.github.mouse233.bluehotspot.server

import android.app.Application
import io.github.mouse233.bluehotspot.server.ble.BleGattServer
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeController
import io.github.mouse233.bluehotspot.server.settings.PrivilegeSettingsRepository
import io.github.mouse233.bluehotspot.server.tethering.AndroidTetheringController
import io.github.mouse233.bluehotspot.server.tethering.TetheringController
import io.github.mouse233.bluehotspot.server.tethering.VpnSharingController

class BlueHotspotApplication : Application() {
    lateinit var tetheringController: TetheringController
        private set

    lateinit var privilegeController: PrivilegeController
        private set

    internal lateinit var vpnSharing: VpnSharingController
        private set

    internal lateinit var bleGattServer: BleGattServer
        private set

    override fun onCreate() {
        super.onCreate()
        if (getProcessName() != packageName) return

        val settings = PrivilegeSettingsRepository(this)
        privilegeController = PrivilegeController(this, settings)
        val tethering = AndroidTetheringController(this, privilegeController)
        tetheringController = tethering
        vpnSharing = VpnSharingController(this, tethering, privilegeController)
        bleGattServer = BleGattServer(this, tethering, vpnSharing)
    }
}


