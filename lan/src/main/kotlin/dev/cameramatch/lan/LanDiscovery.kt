package dev.cameramatch.lan

import android.annotation.TargetApi
import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Looper
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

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
class LanDiscovery internal constructor(
    private val backend: Backend,
    private val main: Executor,
    private val isMainThread: () -> Boolean,
) {
    constructor(context: Context) : this(
        AndroidBackend(context.getSystemService(NsdManager::class.java), context.mainExecutor),
        context.mainExecutor,
        { Looper.myLooper() == Looper.getMainLooper() },
    )

    fun advertise(
        network: Network?,
        roomId: String,
        port: Int,
        protocolMajor: Int,
        onError: (String) -> Unit,
    ): AutoCloseable {
        checkMain()
        require(roomId.matches(ROOM_ID) && port in 1..65535 && protocolMajor > 0)
        val registration = Registration(onError)
        try {
            registration.start(network, roomId, port, protocolMajor)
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
            discovery.start()
        } catch (error: RuntimeException) {
            discovery.close()
            onError("Local discovery could not start (${error.javaClass.simpleName}).")
        }
        return discovery
    }

    private inner class Registration(private val onError: (String) -> Unit) : AutoCloseable {
        private var closed = false
        private var registered = false
        private var handle: RegistrationHandle? = null

        fun start(network: Network?, roomId: String, port: Int, protocolMajor: Int) {
            handle = backend.register(
                roomId = roomId,
                port = port,
                protocolMajor = protocolMajor,
                network = network,
                onRegistered = {
                    main.execute {
                        if (closed) unregister() else registered = true
                    }
                },
                onFailed = { code ->
                    main.execute {
                        if (!closed) onError("Local advertisement failed ($code).")
                    }
                },
            )
        }

        override fun close() {
            if (!isMainThread()) {
                main.execute(::close)
                return
            }
            if (closed) return
            closed = true
            if (registered) unregister()
        }

        private fun unregister() {
            runCatching { handle?.unregister() }
            registered = false
        }
    }

    private inner class Discovery(
        private val network: Network?,
        private val onRooms: (List<LanDiscoveredRoom>) -> Unit,
        private val onError: (String) -> Unit,
    ) : AutoCloseable {
        private var closed = false
        private var started = false
        private var handle: DiscoveryHandle? = null
        private val visible = linkedMapOf<String, Long>()
        private val rooms = linkedMapOf<String, LanDiscoveredRoom>()
        private val trackers = mutableMapOf<String, AutoCloseable>()
        private val resolveQueue = ArrayDeque<String>()
        private var resolving = false
        private var nextGeneration = 0L

        fun start() {
            handle = backend.discover(
                network = network,
                onStarted = {
                    main.execute {
                        if (closed) stop() else started = true
                    }
                },
                onStartFailed = { code ->
                    main.execute {
                        if (!closed) onError("Local discovery failed ($code). You can still join with an invitation.")
                    }
                },
                onFound = { name ->
                    main.execute {
                        if (closed || name in visible || visible.size >= MAX_RECORDS) return@execute
                        val generation = ++nextGeneration
                        visible[name] = generation
                        val tracker = try {
                            handle?.track(
                                serviceName = name,
                                onUpdated = { record ->
                                    main.execute { if (visible[name] == generation) publish(name, record) }
                                },
                                onLost = {
                                    main.execute { if (visible[name] == generation) removeRoom(name) }
                                },
                                onFallback = {
                                    main.execute {
                                        if (visible[name] == generation) {
                                            trackers.remove(name)?.close()
                                            queueResolution(name)
                                        }
                                    }
                                },
                            )
                        } catch (_: RuntimeException) {
                            null // Fall back to one-shot resolution when tracking is unavailable.
                        }
                        if (tracker != null) trackers[name] = tracker else queueResolution(name)
                    }
                },
                onLost = { name ->
                    main.execute {
                        visible.remove(name)
                        trackers.remove(name)?.close()
                        resolveQueue.remove(name)
                        removeRoom(name)
                    }
                },
            )
        }

        private fun queueResolution(name: String) {
            if (name !in resolveQueue) resolveQueue.addLast(name)
            resolveNext()
        }

        private fun resolveNext() {
            if (closed || resolving) return
            val name = resolveQueue.removeFirstOrNull() ?: return
            val generation = visible[name]
            val activeHandle = handle
            if (generation == null || activeHandle == null) {
                resolveNext()
                return
            }
            resolving = true
            try {
                activeHandle.resolve(
                    serviceName = name,
                    onResolved = { resolved ->
                        main.execute {
                            resolving = false
                            if (visible[name] == generation) publish(name, resolved)
                            resolveNext()
                        }
                    },
                    onFailed = {
                        main.execute {
                            resolving = false
                            resolveNext()
                        }
                    },
                )
            } catch (_: RuntimeException) {
                resolving = false
                resolveNext()
            }
        }

        private fun publish(name: String, info: ServiceRecord) {
            if (closed || name !in visible) return
            val room = info.attributes["room"]?.decodeToString()?.takeIf { it.matches(ROOM_ID) }
            val major = info.attributes["major"]?.decodeToString()?.toIntOrNull()
            if (room == null || major == null || major < 1 || info.port !in 1..65535 || info.hosts.isEmpty()) {
                removeRoom(name)
                return
            }
            rooms[name] = LanDiscoveredRoom(
                info.hosts, info.port, room, major, info.attributes["open"]?.decodeToString() == "1",
                info.network ?: network,
            )
            onRooms(rooms.values.toList())
        }

        private fun removeRoom(name: String) {
            if (rooms.remove(name) != null && !closed) onRooms(rooms.values.toList())
        }

        override fun close() {
            if (!isMainThread()) {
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
            runCatching { handle?.stop() }
            started = false
        }
    }

    private fun checkMain() {
        check(isMainThread()) { "LAN discovery requires the main thread" }
    }

    internal data class ServiceRecord(
        val hosts: List<InetAddress>,
        val port: Int,
        val attributes: Map<String, ByteArray>,
        val network: Network?,
    )

    internal interface RegistrationHandle {
        fun unregister()
    }

    internal interface DiscoveryHandle {
        fun stop()
        fun resolve(serviceName: String, onResolved: (ServiceRecord) -> Unit, onFailed: (Int) -> Unit)
        fun track(serviceName: String, onUpdated: (ServiceRecord) -> Unit, onLost: () -> Unit): AutoCloseable?
        fun track(
            serviceName: String,
            onUpdated: (ServiceRecord) -> Unit,
            onLost: () -> Unit,
            onFallback: () -> Unit,
        ): AutoCloseable? = track(serviceName, onUpdated, onLost)
    }

    internal interface Backend {
        fun register(
            roomId: String,
            port: Int,
            protocolMajor: Int,
            network: Network?,
            onRegistered: () -> Unit,
            onFailed: (Int) -> Unit,
        ): RegistrationHandle

        fun discover(
            network: Network?,
            onStarted: () -> Unit,
            onStartFailed: (Int) -> Unit,
            onFound: (String) -> Unit,
            onLost: (String) -> Unit,
        ): DiscoveryHandle
    }

    private class AndroidBackend(
        private val nsd: NsdManager?,
        private val main: Executor,
    ) : Backend {
        override fun register(
            roomId: String,
            port: Int,
            protocolMajor: Int,
            network: Network?,
            onRegistered: () -> Unit,
            onFailed: (Int) -> Unit,
        ): RegistrationHandle {
            val manager = nsd ?: throw IllegalStateException("NsdManagerUnavailable")
            val info = NsdServiceInfo().apply {
                serviceName = "Camera Multiplayer ${roomId.take(8)}"
                serviceType = SERVICE_TYPE
                setPort(port)
                setAttribute("room", roomId)
                setAttribute("major", protocolMajor.toString())
                setAttribute("open", "1")
                if (Build.VERSION.SDK_INT >= 33) setNetwork(network)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(service: NsdServiceInfo) = onRegistered()
                override fun onRegistrationFailed(service: NsdServiceInfo, code: Int) = onFailed(code)
                override fun onUnregistrationFailed(service: NsdServiceInfo, code: Int) = Unit
                override fun onServiceUnregistered(service: NsdServiceInfo) = Unit
            }
            if (Build.VERSION.SDK_INT >= 33) {
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, main, listener)
            } else {
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            }
            return object : RegistrationHandle {
                override fun unregister() {
                    manager.unregisterService(listener)
                }
            }
        }

        override fun discover(
            network: Network?,
            onStarted: () -> Unit,
            onStartFailed: (Int) -> Unit,
            onFound: (String) -> Unit,
            onLost: (String) -> Unit,
        ): DiscoveryHandle {
            val manager = nsd ?: throw IllegalStateException("NsdManagerUnavailable")
            val found = ConcurrentHashMap<String, NsdServiceInfo>()
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) = onStarted()
                override fun onStartDiscoveryFailed(serviceType: String, code: Int) = onStartFailed(code)
                override fun onStopDiscoveryFailed(serviceType: String, code: Int) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onServiceFound(service: NsdServiceInfo) {
                    found[service.serviceName] = service
                    onFound(service.serviceName)
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    found.remove(service.serviceName)
                    onLost(service.serviceName)
                }
            }
            if (Build.VERSION.SDK_INT >= 33 && network != null) {
                manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, network, main, listener)
            } else {
                manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            }
            return object : DiscoveryHandle {
                override fun stop() {
                    found.clear()
                    manager.stopServiceDiscovery(listener)
                }

                override fun resolve(
                    serviceName: String,
                    onResolved: (ServiceRecord) -> Unit,
                    onFailed: (Int) -> Unit,
                ) {
                    val service = found[serviceName] ?: throw IllegalStateException("ServiceNotFound")
                    manager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(resolved: NsdServiceInfo) = onResolved(toRecord(resolved))
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = onFailed(errorCode)
                    })
                }

                override fun track(
                    serviceName: String,
                    onUpdated: (ServiceRecord) -> Unit,
                    onLost: () -> Unit,
                ): AutoCloseable? = track(serviceName, onUpdated, onLost) {}

                override fun track(
                    serviceName: String,
                    onUpdated: (ServiceRecord) -> Unit,
                    onLost: () -> Unit,
                    onFallback: () -> Unit,
                ): AutoCloseable? {
                    if (Build.VERSION.SDK_INT < 34) return null
                    val service = found[serviceName] ?: return null
                    return trackApi34(manager, service, onUpdated, onLost, onFallback)
                }
            }
        }

        private fun toRecord(info: NsdServiceInfo): ServiceRecord {
            val hosts = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
            val resolvedNetwork = if (Build.VERSION.SDK_INT >= 33) info.network else null
            return ServiceRecord(hosts, info.port, info.attributes, resolvedNetwork)
        }

        @TargetApi(34)
        private fun trackApi34(
            manager: NsdManager,
            service: NsdServiceInfo,
            onUpdated: (ServiceRecord) -> Unit,
            onLost: () -> Unit,
            onFallback: () -> Unit,
        ): AutoCloseable? {
            var active = true
            val tracker = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(code: Int) {
                    if (active) {
                        active = false
                        onFallback()
                    }
                }

                override fun onServiceUpdated(info: NsdServiceInfo) {
                    if (active) onUpdated(toRecord(info))
                }

                override fun onServiceLost() {
                    if (active) onLost()
                }

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            return try {
                manager.registerServiceInfoCallback(service, main, tracker)
                AutoCloseable {
                    if (active) {
                        active = false
                        runCatching { manager.unregisterServiceInfoCallback(tracker) }
                    }
                }
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    companion object {
        const val SERVICE_TYPE = "_camgame._tcp."
        private const val MAX_RECORDS = 32
        private val ROOM_ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}
