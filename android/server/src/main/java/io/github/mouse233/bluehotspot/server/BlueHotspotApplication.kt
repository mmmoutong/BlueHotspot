package io.github.mouse233.bluehotspot.server

import android.app.Application
import io.github.mouse233.bluehotspot.server.battery.BatteryLevelProvider
import io.github.mouse233.bluehotspot.server.ble.BleGattServer
import io.github.mouse233.bluehotspot.server.privilege.PrivilegeController
import io.github.mouse233.bluehotspot.server.settings.PrivilegeSettingsRepository
import io.github.mouse233.bluehotspot.server.tethering.AndroidTetheringController
import io.github.mouse233.bluehotspot.server.tethering.TetheringController

class BlueHotspotApplication : Application() {
    lateinit var tetheringController: TetheringController
        private set

    lateinit var privilegeController: PrivilegeController
        private set

    internal lateinit var bleGattServer: BleGattServer
        private set

    override fun onCreate() {
        super.onCreate()
        if (getProcessName() != packageName) return

        val settings = PrivilegeSettingsRepository(this)
        privilegeController = PrivilegeController(this, settings)
        tetheringController = AndroidTetheringController(this, privilegeController)
        bleGattServer = BleGattServer(this, tetheringController, BatteryLevelProvider.fromSystem(this))
    }
}


