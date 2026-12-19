package dev.cameramatch.lan

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor

sealed interface LanHotspotState {
    data object Starting : LanHotspotState
    class Ready(val networkName: String, val passphrase: String?) : LanHotspotState
    data object Stopped : LanHotspotState
    data class Failed(val reason: String) : LanHotspotState
}

/** Holds the reservation until room teardown. The caller requests runtime permission before starting. */
class LanHotspot internal constructor(
    private val backend: Backend,
    private val isMainThread: () -> Boolean,
    private val main: Executor,
    private val onState: (LanHotspotState) -> Unit,
) : AutoCloseable {
    constructor(context: Context, onState: (LanHotspotState) -> Unit) : this(
        AndroidBackend(context.applicationContext.getSystemService(WifiManager::class.java)),
        { Looper.myLooper() == Looper.getMainLooper() },
        context.applicationContext.mainExecutor,
        onState,
    )

    private var reservation: Reservation? = null
    private var requested = false
    private var closed = false

    @SuppressLint("MissingPermission")
    fun start() {
        checkMain()
        check(!closed)
        if (requested || reservation != null) return
        requested = true
        onState(LanHotspotState.Starting)
        if (closed) return
        try {
            backend.start(object : Callback {
                override fun onStarted(result: Reservation) {
                    requested = false
                    if (closed) {
                        result.close()
                        return
                    }
                    val next = credentials(result)
                    if (next is LanHotspotState.Ready) {
                        reservation?.close()
                        reservation = result
                    } else {
                        result.close()
                    }
                    onState(next)
                }

                override fun onStopped() {
                    requested = false
                    val current = reservation
                    reservation = null
                    runCatching { current?.close() }
                    if (!closed) onState(LanHotspotState.Stopped)
                }

                override fun onFailed(reason: Int) {
                    requested = false
                    if (!closed) onState(LanHotspotState.Failed("The hotspot could not start ($reason)."))
                }
            })
        } catch (_: SecurityException) {
            requested = false
            if (!closed) onState(LanHotspotState.Failed("Allow nearby Wi-Fi or precise location access to start a hotspot."))
        } catch (error: IllegalStateException) {
            requested = false
            if (!closed) onState(LanHotspotState.Failed("The hotspot is unavailable: ${error.javaClass.simpleName}."))
        }
    }

    override fun close() {
        if (!isMainThread()) {
            main.execute(::close)
            return
        }
        if (closed) return
        closed = true
        requested = false
        val current = reservation
        reservation = null
        current?.close()
    }

    private fun credentials(result: Reservation): LanHotspotState {
        val name = result.networkName()
        if (name != null) return LanHotspotState.Ready(name, result.passphrase())
        return LanHotspotState.Failed("The hotspot did not report a network name.")
    }

    private fun checkMain() {
        check(isMainThread()) { "Local hotspot requires the main thread" }
    }

    internal interface Reservation : AutoCloseable {
        fun networkName(): String?
        fun passphrase(): String?
    }

    internal interface Callback {
        fun onStarted(result: Reservation)
        fun onStopped()
        fun onFailed(reason: Int)
    }

    internal interface Backend {
        fun start(callback: Callback)
    }

    private class AndroidBackend(private val wifi: WifiManager?) : Backend {
        private val handler by lazy { Handler(Looper.getMainLooper()) }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        override fun start(callback: Callback) {
            val manager = wifi ?: throw IllegalStateException("WifiManagerUnavailable")
            manager.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(result: WifiManager.LocalOnlyHotspotReservation) {
                    callback.onStarted(object : Reservation {
                        override fun networkName(): String? = if (Build.VERSION.SDK_INT >= 30) {
                            result.softApConfiguration.ssid
                        } else {
                            result.wifiConfiguration?.SSID
                        }

                        override fun passphrase(): String? = if (Build.VERSION.SDK_INT >= 30) {
                            result.softApConfiguration.passphrase
                        } else {
                            result.wifiConfiguration?.preSharedKey
                        }

                        override fun close() {
                            result.close()
                        }
                    })
                }

                override fun onStopped() = callback.onStopped()
                override fun onFailed(reason: Int) = callback.onFailed(reason)
            }, handler)
        }
    }
}
