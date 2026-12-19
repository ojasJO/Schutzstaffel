package dev.cameramatch.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.Executor
import javax.net.SocketFactory

class LanNetworksTest {
    private data class FakeNet(
        val id: String,
        val wifi: Boolean,
        var alive: Boolean = true,
        val addresses: List<InetAddress> = emptyList(),
        val routePrefixes: List<Pair<Int, (InetAddress) -> Boolean>> = emptyList(),
        val ifIndex: Int? = null,
    )

    private class FakeBackend(
        var active: FakeNet?,
        val networks: List<FakeNet>,
    ) : LanNetworks.Backend<FakeNet> {
        var unregisteredCount = 0
        var lossListener: ((FakeNet) -> Unit)? = null

        override fun activeNetwork(): FakeNet? = active
        override fun allNetworks(): List<FakeNet> = networks
        override fun isWifi(network: FakeNet): Boolean = network.wifi
        override fun hasCapabilities(network: FakeNet): Boolean = network.alive
        override fun linkAddresses(network: FakeNet): List<InetAddress> = network.addresses
        override fun routes(network: FakeNet): List<LanNetworks.RouteMatcher> = network.routePrefixes.map { (len, fn) ->
            object : LanNetworks.RouteMatcher {
                override val prefixLength: Int = len
                override fun contains(address: InetAddress): Boolean = fn(address)
            }
        }

        override fun interfaceIndex(network: FakeNet): Int? = network.ifIndex
        override fun socketFactory(network: FakeNet): SocketFactory = SocketFactory.getDefault()
        override fun registerWifiLoss(onLostNetwork: (FakeNet) -> Unit): AutoCloseable {
            lossListener = onLostNetwork
            return AutoCloseable { unregisteredCount++ }
        }
    }

    private val mainExecutor = Executor { it.run() }

    @Test
    fun selectFindsWifiWhenCellularIsActiveAndRespectsRoutes() {
        val cellular = FakeNet("cell", wifi = false)
        val wifiOther = FakeNet(
            "wifi-other",
            wifi = true,
            routePrefixes = listOf(24 to { it.hostAddress?.startsWith("10.0.0.") == true }),
        )
        val wifiHost = FakeNet(
            "wifi-host",
            wifi = true,
            routePrefixes = listOf(24 to { it.hostAddress?.startsWith("192.168.4.") == true }),
        )
        val backend = FakeBackend(active = cellular, networks = listOf(cellular, wifiOther, wifiHost))
        val engine = LanNetworks.NetworkEngine(backend, mainExecutor, InetAddress::getByName)

        assertEquals(wifiOther, engine.select())
        assertEquals(wifiHost, engine.select(InetAddress.getByName("192.168.4.1")))
        assertNull(engine.select(InetAddress.getByName("172.16.0.5")))
        // Link-local IPv6 is allowed without a route table match.
        assertEquals(wifiOther, engine.select(InetAddress.getByName("fe80::1234")))

        // Prefers active network when it is Wi-Fi.
        backend.active = wifiHost
        assertEquals(wifiHost, engine.select())
    }

    @Test
    fun listenerAddressSkipsLoopbackAndWildcardAndPrefersIpv4() {
        val net = FakeNet(
            id = "wifi",
            wifi = true,
            addresses = listOf(
                InetAddress.getByName("127.0.0.1"),
                InetAddress.getByName("0.0.0.0"),
                InetAddress.getByName("::"),
                InetAddress.getByName("fe80::42"),
                InetAddress.getByName("192.168.10.5"),
            ),
        )
        val engine = LanNetworks.NetworkEngine(FakeBackend(net, listOf(net)), mainExecutor, InetAddress::getByName)
        assertEquals("192.168.10.5", engine.listenerAddress(net)?.hostAddress)

        val v6Only = FakeNet(
            id = "wifi-v6",
            wifi = true,
            addresses = listOf(InetAddress.getByName("::1"), InetAddress.getByName("fd00::9")),
        )
        assertEquals(InetAddress.getByName("fd00::9"), engine.listenerAddress(v6Only))
    }

    @Test
    fun connectBindsViaNetworkSocketFactoryAndClosesOnFailure() {
        val net = FakeNet("wifi", wifi = true, ifIndex = null)
        val engine = LanNetworks.NetworkEngine(FakeBackend(net, listOf(net)), mainExecutor, InetAddress::getByName)

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            engine.connect(net, "127.0.0.1", server.localPort, 2_000).use { client ->
                server.accept().use { peer ->
                    assertTrue(client.isConnected)
                    assertTrue(peer.isConnected)
                }
            }
        }

        // Link-local IPv6 without an active interface fails cleanly.
        assertThrows(SocketException::class.java) {
            engine.connect(net, "fe80::1", 4097, 1_000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.connect(net, "127.0.0.1", 0, 1_000)
        }
    }

    @Test
    fun observeLossSignalsOnceAndUnregistersOnClose() {
        val wifi = FakeNet("wifi", wifi = true, alive = true)
        val other = FakeNet("other", wifi = true, alive = true)
        val backend = FakeBackend(wifi, listOf(wifi, other))
        val engine = LanNetworks.NetworkEngine(backend, mainExecutor, InetAddress::getByName)

        var lossCount = 0
        val handle = engine.observeLoss(wifi) { lossCount++ }

        backend.lossListener!!.invoke(other)
        assertEquals(0, lossCount)

        backend.lossListener!!.invoke(wifi)
        backend.lossListener!!.invoke(wifi)
        assertEquals(1, lossCount)

        handle.close()
        handle.close()
        assertEquals(1, backend.unregisteredCount)

        // Already-lost network signals immediately.
        val dead = FakeNet("dead", wifi = true, alive = false)
        var deadLosses = 0
        val deadHandle = engine.observeLoss(dead) { deadLosses++ }
        assertEquals(1, deadLosses)
        deadHandle.close()
        assertFalse(dead.alive)
    }
}
