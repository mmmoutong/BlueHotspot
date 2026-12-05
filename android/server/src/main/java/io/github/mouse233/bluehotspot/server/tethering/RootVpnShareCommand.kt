package io.github.mouse233.bluehotspot.server.tethering

import android.os.Process
import android.util.Log
import be.mygod.librootkotlinx.RootCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize

@Parcelize
internal class RootVpnShareCommand(
    private val script: String,
    private val arguments: List<String>,
) : RootCommand<TetheringBackendResult> {
    override suspend fun execute(): TetheringBackendResult = withContext(Dispatchers.IO) {
        val uid = Process.myUid()
        if (uid != 0) {
            return@withContext TetheringBackendResult(TetheringBackendResult.ERROR_NOT_ROOT, uid, "Root required")
        }
        val child = ProcessBuilder(listOf("/system/bin/timeout", "15", "/system/bin/sh", "-s", "--") + arguments)
            .redirectErrorStream(true)
            .start()
        try {
            child.outputStream.bufferedWriter().use { it.write(script) }
            val output = child.inputStream.bufferedReader().use { it.readText() }
            val exitCode = child.waitFor()
            if (exitCode != 0) Log.w("BlueHotspotVpnShare", "Routing ${arguments.first()} failed ($exitCode): $output")
            TetheringBackendResult(exitCode, uid, "VPN routing status $exitCode")
        } finally {
            child.destroy()
        }
    }
}
