package io.github.mouse233.bluehotspot.server.tethering

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.TetheringManager
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import androidx.annotation.Keep
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executor
import java.util.function.Supplier
import kotlin.system.exitProcess

/** Runs as Shizuku's root or shell identity and owns the exact tethering request it starts. */
@Keep
class ShizukuTetheringUserService : IShizukuTetheringService.Stub {
    private val identity = ShizukuTetheringIdentity.fromUid(Process.myUid())
    private var tetheringContext: Context? = null
    private var initializationError: String? = "Shizuku v13+ context is unavailable"
    private var activeRequest: TetheringManager.TetheringRequest? = null
    private val directExecutor = Executor { command -> command.run() }

    constructor()

    @Keep
    constructor(context: Context) {
        runCatching {
            tetheringContext = identity?.let { TetheringOpPackageContext(context, it.packageName) }
            initializationError = null
        }.onFailure { error ->
            initializationError = error.message ?: error.javaClass.simpleName
        }
    }

    override fun getUid(): Int = Process.myUid()

    override fun getOpPackageName(): String = tetheringContext?.opPackageName.orEmpty()

    override fun hasTetheringPermission(): Boolean {
        val context = tetheringContext ?: return false
        return context.checkPermission(
            TETHER_PRIVILEGED_PERMISSION,
            Process.myPid(),
            Process.myUid(),
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun start(callback: ITetheringResultCallback) {
        val manager = managerOrReport(callback) ?: return
        val request = newRequest()
        try {
            manager.startTethering(
                request,
                directExecutor,
                object : TetheringManager.StartTetheringCallback {
                    override fun onTetheringStarted() {
                        activeRequest = request
                        callback.report(TetheringManager.TETHER_ERROR_NO_ERROR, "started")
                    }

                    override fun onTetheringFailed(error: Int) {
                        // A cached request may still be serving the hotspot, but it may also be
                        // stale (the system can stop tethering on its own, e.g. idle timeout).
                        // Only trust the cache when the system confirms a duplicate request.
                        if (error == TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST &&
                            activeRequest != null
                        ) {
                            callback.report(TetheringManager.TETHER_ERROR_NO_ERROR, "already active")
                        } else {
                            callback.report(error, "start failed")
                        }
                    }
                },
            )
        } catch (error: Throwable) {
            callback.report(ERROR_EXCEPTION, error.describe())
        }
    }

    override fun stop(callback: ITetheringResultCallback) {
        val manager = managerOrReport(callback) ?: return
        val cached = activeRequest
        stopWith(manager, cached, callback, retryWithoutCache = cached != null)
    }

    private fun stopWith(
        manager: TetheringManager,
        request: TetheringManager.TetheringRequest?,
        callback: ITetheringResultCallback,
        retryWithoutCache: Boolean,
    ) {
        try {
            manager.stopTethering(
                request ?: newRequest(),
                directExecutor,
                object : TetheringManager.StopTetheringCallback {
                    override fun onStopTetheringSucceeded() {
                        activeRequest = null
                        callback.report(TetheringManager.TETHER_ERROR_NO_ERROR, "stopped")
                    }

                    override fun onStopTetheringFailed(error: Int) {
                        if (error == TetheringManager.TETHER_ERROR_UNKNOWN_REQUEST) {
                            // The cached request no longer maps to an active session.
                            activeRequest = null
                            if (retryWithoutCache) {
                                stopWith(manager, null, callback, retryWithoutCache = false)
                                return
                            }
                        }
                        callback.report(error, "stop failed")
                    }
                },
            )
        } catch (error: Throwable) {
            callback.report(ERROR_EXCEPTION, error.describe())
        }
    }

    private fun newRequest(): TetheringManager.TetheringRequest =
        TetheringManager.TetheringRequest.Builder(
            TetheringManager.TETHERING_WIFI,
        ).build()

    override fun check(callback: ITetheringResultCallback) {
        val manager = managerOrReport(callback) ?: return
        try {
            val supported = manager.javaClass
                .getMethod("isTetheringSupported", String::class.java)
                .invoke(manager, opPackageName) as Boolean
            callback.report(
                if (supported) TetheringManager.TETHER_ERROR_NO_ERROR
                else TetheringManager.TETHER_ERROR_UNSUPPORTED,
                if (supported) "tethering supported" else "tethering unsupported",
            )
        } catch (error: Exception) {
            val cause = (error as? InvocationTargetException)?.targetException ?: error
            callback.report(ERROR_EXCEPTION, cause.describe())
        }
    }

    override fun destroy() {
        // Never stop by tethering type here: losing the request must fail closed.
        exitProcess(0)
    }

    private fun managerOrReport(
        callback: ITetheringResultCallback,
    ): TetheringManager? {
        if (identity == null) {
            callback.report(ERROR_WRONG_UID, "Shizuku UserService must run as root or ADB shell")
            return null
        }
        val context = tetheringContext
        if (context == null) {
            callback.report(ERROR_INITIALIZATION, initializationError ?: "Shizuku context unavailable")
            return null
        }
        if (!hasTetheringPermission()) {
            callback.report(ERROR_MISSING_PERMISSION, "Shizuku uid=$uid lacks TETHER_PRIVILEGED")
            return null
        }
        return createTetheringManager(context).also { manager ->
            if (manager == null) callback.report(ERROR_INITIALIZATION, "TetheringManager unavailable")
        }
    }

    private fun createTetheringManager(context: Context): TetheringManager? {
        val binder = runCatching {
            Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "tethering") as? IBinder
        }.getOrNull() ?: return null

        return runCatching {
            Class.forName("android.net.TetheringManager")
                .getConstructor(Context::class.java, Supplier::class.java)
                .newInstance(context, Supplier { binder }) as TetheringManager
        }.getOrNull()
    }

    private fun ITetheringResultCallback.report(errorCode: Int, detail: String) {
        try {
            onResult(errorCode, Process.myUid(), detail)
        } catch (_: RemoteException) {
            // The client disappeared; the owned request remains in this daemon service.
        }
    }

    private fun Throwable.describe(): String =
        "${javaClass.simpleName}: ${message ?: "no message"}"

    private class TetheringOpPackageContext(
        base: Context,
        private val callerPackage: String,
    ) : ContextWrapper(base) {
        override fun getOpPackageName(): String = callerPackage
    }

    private companion object {
        const val TETHER_PRIVILEGED_PERMISSION = "android.permission.TETHER_PRIVILEGED"
        const val ERROR_INITIALIZATION = -100
        const val ERROR_WRONG_UID = -101
        const val ERROR_MISSING_PERMISSION = -103
        const val ERROR_EXCEPTION = -104
    }
}
