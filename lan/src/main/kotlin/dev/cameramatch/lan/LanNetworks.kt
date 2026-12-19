package dev.cameramatch.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

class LanNetworks(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val engine = NetworkEngine(
        backend = AndroidBackend(connectivity),
        main = context.mainExecutor,
        parseNumeric = InetAddresses::parseNumericAddress,
    )

    /** Finds an attached Wi-Fi network even when cellular is the system default. */
    fun select(remote: InetAddress? = null): Network? = engine.select(remote)

    fun listenerAddress(network: Network): InetAddress? = engine.listenerAddress(network)

    /** Signals loss once on the main thread so the room can close or select a new socket. */
    fun observeLoss(network: Network, onLost: () -> Unit): AutoCloseable = engine.observeLoss(network, onLost)

    /** Run on an I/O thread. TLS still needs to verify the invitation's certificate. */
    fun connect(network: Network, host: String, port: Int, connectTimeoutMillis: Int = 4_000): Socket =
        engine.connect(network, host, port, connectTimeoutMillis)

    internal interface RouteMatcher {
        val prefixLength: Int
        fun contains(address: InetAddress): Boolean
    }

    internal interface Backend<N> {
        fun activeNetwork(): N?
        fun allNetworks(): List<N>
        fun isWifi(network: N): Boolean
        fun hasCapabilities(network: N): Boolean
        fun linkAddresses(network: N): List<InetAddress>
        fun routes(network: N): List<RouteMatcher>
        fun interfaceIndex(network: N): Int?
        fun socketFactory(network: N): SocketFactory
        fun registerWifiLoss(onLostNetwork: (N) -> Unit): AutoCloseable
    }

    internal class NetworkEngine<N>(
        private val backend: Backend<N>,
        private val main: Executor,
        private val parseNumeric: (String) -> InetAddress,
    ) {
        fun select(remote: InetAddress? = null): N? {
            val active = backend.activeNetwork()
            return backend.allNetworks().asSequence()
                .filter { backend.isWifi(it) }
                .filter { network ->
                    remote == null || (remote is Inet6Address && remote.isLinkLocalAddress) ||
                        backend.routes(network).any { it.prefixLength > 0 && it.contains(remote) }
                }
                .sortedByDescending { it == active }
                .firstOrNull()
        }

        fun listenerAddress(network: N): InetAddress? =
            backend.linkAddresses(network).asSequence()
                .filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }
                .sortedByDescending { it is Inet4Address }
                .firstOrNull()

        fun observeLoss(network: N, onLost: () -> Unit): AutoCloseable {
            val active = AtomicBoolean(true)
            val delivered = AtomicBoolean(false)
            fun lost() = main.execute {
                if (active.get() && delivered.compareAndSet(false, true)) onLost()
            }
            val registration = backend.registerWifiLoss { lostNetwork ->
                if (lostNetwork == network) lost()
            }
            if (!backend.hasCapabilities(network)) lost()
            return AutoCloseable {
                if (active.compareAndSet(true, false)) runCatching { registration.close() }
            }
        }

        fun connect(network: N, host: String, port: Int, connectTimeoutMillis: Int = 4_000): Socket {
            require(port in 1..65535 && connectTimeoutMillis > 0)
            val address = parseNumeric(host)
            val scoped = if (address is Inet6Address && address.isLinkLocalAddress) {
                val index = backend.interfaceIndex(network)
                    ?: throw SocketException("Wi-Fi interface is no longer available")
                Inet6Address.getByAddress(null, address.address, index)
            } else {
                address
            }
            val socket = backend.socketFactory(network).createSocket()
            try {
                socket.connect(InetSocketAddress(scoped, port), connectTimeoutMillis)
                return socket
            } catch (failure: Exception) {
                runCatching { socket.close() }
                throw failure
            }
        }
    }

    private class AndroidBackend(private val connectivity: ConnectivityManager) : Backend<Network> {
        override fun activeNetwork(): Network? = connectivity.activeNetwork

        @Suppress("DEPRECATION")
        override fun allNetworks(): List<Network> = connectivity.allNetworks.toList()

        override fun isWifi(network: Network): Boolean =
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

        override fun hasCapabilities(network: Network): Boolean =
            connectivity.getNetworkCapabilities(network) != null

        override fun linkAddresses(network: Network): List<InetAddress> =
            connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }

        override fun routes(network: Network): List<RouteMatcher> =
            connectivity.getLinkProperties(network)?.routes.orEmpty().map { route ->
                object : RouteMatcher {
                    override val prefixLength: Int = route.destination.prefixLength
                    override fun contains(address: InetAddress): Boolean = route.destination.contains(address)
                }
            }

        override fun interfaceIndex(network: Network): Int? {
            val interfaceName = connectivity.getLinkProperties(network)?.interfaceName
                ?: throw SocketException("Wi-Fi network is no longer available")
            return NetworkInterface.getByName(interfaceName)?.index
        }

        override fun socketFactory(network: Network): SocketFactory = network.socketFactory

        override fun registerWifiLoss(onLostNetwork: (Network) -> Unit): AutoCloseable {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onLost(lostNetwork: Network) = onLostNetwork(lostNetwork)
            }
            val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            connectivity.registerNetworkCallback(request, callback)
            return AutoCloseable { connectivity.unregisterNetworkCallback(callback) }
        }
    }
}
