package dev.cameramatch.lan

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper

sealed interface LanHotspotState {
    data object Starting : LanHotspotState
    class Ready(val networkName: String, val passphrase: String?) : LanHotspotState
    data object Stopped : LanHotspotState
    data class Failed(val reason: String) : LanHotspotState
}

/** Holds the reservation until room teardown. The caller requests runtime permission before starting. */
class LanHotspot(context: Context, private val onState: (LanHotspotState) -> Unit) : AutoCloseable {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var requested = false
    private var closed = false

    @SuppressLint("MissingPermission")
    fun start() {
        checkMain()
        check(!closed)
        if (requested || reservation != null) return
        requested = true
        onState(LanHotspotState.Starting)
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(result: WifiManager.LocalOnlyHotspotReservation) {
                    requested = false
                    if (closed) {
                        result.close()
                        return
                    }
                    reservation = result
                    onState(credentials(result))
                }

                override fun onStopped() {
                    requested = false
                    reservation = null
                    if (!closed) onState(LanHotspotState.Stopped)
                }

                override fun onFailed(reason: Int) {
                    requested = false
                    if (!closed) onState(LanHotspotState.Failed("The hotspot could not start ($reason)."))
                }
            }, handler)
        } catch (_: SecurityException) {
            requested = false
            onState(LanHotspotState.Failed("Allow nearby Wi-Fi or precise location access to start a hotspot."))
        } catch (error: IllegalStateException) {
            requested = false
            onState(LanHotspotState.Failed("The hotspot is unavailable: ${error.javaClass.simpleName}."))
        }
    }

    override fun close() {
        checkMain()
        if (closed) return
        closed = true
        reservation?.close()
        reservation = null
    }

    @Suppress("DEPRECATION")
    private fun credentials(result: WifiManager.LocalOnlyHotspotReservation): LanHotspotState {
        if (Build.VERSION.SDK_INT >= 30) {
            val config = result.softApConfiguration
            val name = config.ssid
            if (name != null) return LanHotspotState.Ready(name, config.passphrase)
        } else {
            val config = result.wifiConfiguration
            val name = config?.SSID
            if (name != null) return LanHotspotState.Ready(name, config.preSharedKey)
        }
        return LanHotspotState.Failed("The hotspot did not report a network name.")
    }

    private fun checkMain() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Local hotspot requires the main thread" }
    }
}
