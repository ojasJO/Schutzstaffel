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
import java.util.concurrent.atomic.AtomicBoolean

class LanNetworks(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val main = context.mainExecutor

    /** Finds an attached Wi-Fi network even when cellular is the system default. */
    fun select(remote: InetAddress? = null): Network? {
        val active = connectivity.activeNetwork
        return connectivity.allNetworks.asSequence()
            .filter { connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            .filter { network ->
                remote == null || (remote is Inet6Address && remote.isLinkLocalAddress) ||
                    connectivity.getLinkProperties(network)?.routes.orEmpty().any {
                        it.destination.prefixLength > 0 && it.destination.contains(remote)
                    }
            }
            .sortedByDescending { it == active }
            .firstOrNull()
    }

    fun listenerAddress(network: Network): InetAddress? =
        connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }
            .filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }
            .sortedByDescending { it is Inet4Address }.firstOrNull()

    /** Signals loss once on the main thread so the room can close or select a new socket. */
    fun observeLoss(network: Network, onLost: () -> Unit): AutoCloseable {
        val active = AtomicBoolean(true)
        val delivered = AtomicBoolean(false)
        fun lost() = main.execute {
            if (active.get() && delivered.compareAndSet(false, true)) onLost()
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(lostNetwork: Network) {
                if (lostNetwork == network) lost()
            }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        connectivity.registerNetworkCallback(request, callback)
        if (connectivity.getNetworkCapabilities(network) == null) lost()
        return AutoCloseable {
            if (active.compareAndSet(true, false)) connectivity.unregisterNetworkCallback(callback)
        }
    }

    /** Run on an I/O thread. TLS still needs to verify the invitation's certificate. */
    fun connect(network: Network, host: String, port: Int, connectTimeoutMillis: Int = 4_000): Socket {
        require(port in 1..65535 && connectTimeoutMillis > 0)
        val address = InetAddresses.parseNumericAddress(host)
        val scoped = if (address is Inet6Address && address.isLinkLocalAddress) {
            val interfaceName = connectivity.getLinkProperties(network)?.interfaceName
                ?: throw SocketException("Wi-Fi network is no longer available")
            val networkInterface = NetworkInterface.getByName(interfaceName)
                ?: throw SocketException("Wi-Fi interface is no longer available")
            Inet6Address.getByAddress(null, address.address, networkInterface.index)
        } else {
            address
        }
        val socket = network.socketFactory.createSocket()
        try {
            socket.connect(InetSocketAddress(scoped, port), connectTimeoutMillis)
            return socket
        } catch (failure: Exception) {
            runCatching { socket.close() }
            throw failure
        }
    }
}
