package io.github.mouse233.bluehotspot.server.battery

import android.content.Context
import android.os.BatteryManager

/** Reads the device battery percentage reported to the system. */
internal fun interface BatteryLevelProvider {
    /** Returns the level from 0 to 100, or null when the platform has no reading. */
    fun read(): Int?

    companion object {
        fun fromSystem(context: Context): BatteryLevelProvider = BatteryLevelProvider {
            val manager = context.getSystemService(BatteryManager::class.java)
                ?: return@BatteryLevelProvider null
            manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
        }
    }
}
