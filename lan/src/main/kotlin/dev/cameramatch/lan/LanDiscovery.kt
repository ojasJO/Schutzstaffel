package dev.cameramatch.lan

import android.annotation.TargetApi
import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Looper
import java.net.InetAddress

data class LanDiscoveredRoom(
    val hosts: List<InetAddress>,
    val port: Int,
    val roomId: String,
    val protocolMajor: Int,
    val available: Boolean,
    val network: Network?,
)

/** DNS-SD records are connection hints. They never authenticate a room or carry a credential. */
@Suppress("DEPRECATION")
class LanDiscovery(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = context.mainExecutor

    fun advertise(
        network: Network?,
        roomId: String,
        port: Int,
        protocolMajor: Int,
        onError: (String) -> Unit,
    ): AutoCloseable {
        checkMain()
        require(roomId.matches(ROOM_ID) && port in 1..65535 && protocolMajor > 0)
        val info = NsdServiceInfo().apply {
            serviceName = "Camera Multiplayer ${roomId.take(8)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("room", roomId)
            setAttribute("major", protocolMajor.toString())
            setAttribute("open", "1")
            if (Build.VERSION.SDK_INT >= 33) setNetwork(network)
        }
        val registration = Registration(onError)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, main, registration)
            } else {
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration)
            }
        } catch (error: RuntimeException) {
            registration.close()
            onError("Local advertisement could not start (${error.javaClass.simpleName}).")
        }
        return registration
    }

    fun discover(
        network: Network?,
        onRooms: (List<LanDiscoveredRoom>) -> Unit,
        onError: (String) -> Unit,
    ): AutoCloseable {
        checkMain()
        val discovery = Discovery(network, onRooms, onError)
        try {
            if (Build.VERSION.SDK_INT >= 33 && network != null) {
                nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, network, main, discovery)
            } else {
                nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
            }
        } catch (error: RuntimeException) {
            discovery.close()
            onError("Local discovery could not start (${error.javaClass.simpleName}).")
        }
        return discovery
    }

    private inner class Registration(private val onError: (String) -> Unit) :
        NsdManager.RegistrationListener, AutoCloseable {
        private var closed = false
        private var registered = false

        override fun onServiceRegistered(service: NsdServiceInfo) = main.execute {
            if (closed) unregister() else registered = true
        }

        override fun onRegistrationFailed(service: NsdServiceInfo, code: Int) = main.execute {
            if (!closed) onError("Local advertisement failed ($code).")
        }

        override fun onUnregistrationFailed(service: NsdServiceInfo, code: Int) = Unit
        override fun onServiceUnregistered(service: NsdServiceInfo) = Unit

        override fun close() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                main.execute(::close)
                return
            }
            if (closed) return
            closed = true
            if (registered) unregister()
        }

        private fun unregister() {
            runCatching { nsd.unregisterService(this) }
            registered = false
        }
    }

    private inner class Discovery(
        private val network: Network?,
        private val onRooms: (List<LanDiscoveredRoom>) -> Unit,
        private val onError: (String) -> Unit,
    ) : NsdManager.DiscoveryListener, AutoCloseable {
        private var closed = false
        private var started = false
        private val visible = linkedMapOf<String, NsdServiceInfo>()
        private val rooms = linkedMapOf<String, LanDiscoveredRoom>()
        private val trackers = mutableMapOf<String, AutoCloseable>()
        private val resolveQueue = ArrayDeque<String>()
        private var resolving = false

        override fun onDiscoveryStarted(serviceType: String) = main.execute {
            if (closed) stop() else started = true
        }

        override fun onStartDiscoveryFailed(serviceType: String, code: Int) = main.execute {
            if (!closed) onError("Local discovery failed ($code). You can still join with an invitation.")
        }

        override fun onStopDiscoveryFailed(serviceType: String, code: Int) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onServiceFound(service: NsdServiceInfo) = main.execute {
            val name = service.serviceName
            if (closed || name in visible || visible.size >= MAX_RECORDS) return@execute
            visible[name] = service
            if (Build.VERSION.SDK_INT >= 34) {
                val tracker = track(service, onUpdate = { publish(name, it) }, onLost = { removeRoom(name) })
                if (tracker != null) trackers[name] = tracker else queueResolution(name)
            } else {
                queueResolution(name)
            }
        }

        override fun onServiceLost(service: NsdServiceInfo) = main.execute {
            val name = service.serviceName
            visible.remove(name)
            trackers.remove(name)?.close()
            resolveQueue.remove(name)
            removeRoom(name)
        }

        private fun queueResolution(name: String) {
            resolveQueue.addLast(name)
            resolveNext()
        }

        private fun resolveNext() {
            if (closed || resolving) return
            val name = resolveQueue.removeFirstOrNull() ?: return
            val service = visible[name]
            if (service == null) {
                resolveNext()
                return
            }
            resolving = true
            try {
                nsd.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onServiceResolved(resolved: NsdServiceInfo) = main.execute {
                        resolving = false
                        if (visible[name] === service) publish(name, resolved)
                        resolveNext()
                    }

                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = main.execute {
                        resolving = false
                        resolveNext()
                    }
                })
            } catch (_: RuntimeException) {
                resolving = false
                resolveNext()
            }
        }

        private fun publish(name: String, info: NsdServiceInfo) {
            if (closed || name !in visible) return
            val room = info.attributes["room"]?.decodeToString()?.takeIf { it.matches(ROOM_ID) }
            val major = info.attributes["major"]?.decodeToString()?.toIntOrNull()
            val hosts = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
            if (room == null || major == null || major < 1 || info.port !in 1..65535 || hosts.isEmpty()) {
                removeRoom(name)
                return
            }
            rooms[name] = LanDiscoveredRoom(
                hosts, info.port, room, major, info.attributes["open"]?.decodeToString() == "1",
                if (Build.VERSION.SDK_INT >= 33) info.network ?: network else network,
            )
            onRooms(rooms.values.toList())
        }

        private fun removeRoom(name: String) {
            if (rooms.remove(name) != null && !closed) onRooms(rooms.values.toList())
        }

        override fun close() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                main.execute(::close)
                return
            }
            if (closed) return
            closed = true
            if (started) stop()
            trackers.values.forEach { it.close() }
            trackers.clear()
            visible.clear()
            rooms.clear()
            resolveQueue.clear()
        }

        private fun stop() {
            runCatching { nsd.stopServiceDiscovery(this) }
            started = false
        }
    }

    @TargetApi(34)
    private fun track(
        service: NsdServiceInfo,
        onUpdate: (NsdServiceInfo) -> Unit,
        onLost: () -> Unit,
    ): AutoCloseable? {
        var active = true
        val tracker = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(code: Int) {
                if (active) onLost()
                active = false
            }
            override fun onServiceUpdated(info: NsdServiceInfo) {
                if (active) onUpdate(info)
            }
            override fun onServiceLost() {
                if (active) onLost()
            }
            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        return try {
            nsd.registerServiceInfoCallback(service, main, tracker)
            AutoCloseable {
                if (active) runCatching { nsd.unregisterServiceInfoCallback(tracker) }
                active = false
            }
        } catch (_: RuntimeException) {
            null
        }
    }

    companion object {
        const val SERVICE_TYPE = "_camgame._tcp."
        private const val MAX_RECORDS = 32
        private val ROOM_ID = Regex("[A-Za-z0-9_-]{1,128}")

        private fun checkMain() {
            check(Looper.myLooper() == Looper.getMainLooper()) { "LAN discovery requires the main thread" }
        }
    }
}
