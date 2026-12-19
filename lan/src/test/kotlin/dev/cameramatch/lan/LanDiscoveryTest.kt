package dev.cameramatch.lan

import android.net.Network
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.Executor

class LanDiscoveryTest {
    private val mainExecutor = Executor { it.run() }

    private class FakeBackend : LanDiscovery.Backend {
        var lastRoomId: String? = null
        var lastPort: Int = 0
        var lastMajor: Int = 0
        var unregisterCount = 0
        var onRegistered: (() -> Unit)? = null
        var onRegistrationFailed: ((Int) -> Unit)? = null

        var stopCount = 0
        var trackingEnabled = false
        val updates = mutableListOf<(LanDiscovery.ServiceRecord) -> Unit>()
        val losses = mutableListOf<() -> Unit>()
        var onDiscoveryStarted: (() -> Unit)? = null
        var onDiscoveryFailed: ((Int) -> Unit)? = null
        var onFound: ((String) -> Unit)? = null
        var onLost: ((String) -> Unit)? = null
        val resolveCallbacks = mutableMapOf<String, Pair<(LanDiscovery.ServiceRecord) -> Unit, (Int) -> Unit>>()

        override fun register(
            roomId: String,
            port: Int,
            protocolMajor: Int,
            network: Network?,
            onRegistered: () -> Unit,
            onFailed: (Int) -> Unit,
        ): LanDiscovery.RegistrationHandle {
            lastRoomId = roomId
            lastPort = port
            lastMajor = protocolMajor
            this.onRegistered = onRegistered
            this.onRegistrationFailed = onFailed
            return object : LanDiscovery.RegistrationHandle {
                override fun unregister() {
                    unregisterCount++
                }
            }
        }

        override fun discover(
            network: Network?,
            onStarted: () -> Unit,
            onStartFailed: (Int) -> Unit,
            onFound: (String) -> Unit,
            onLost: (String) -> Unit,
        ): LanDiscovery.DiscoveryHandle {
            this.onDiscoveryStarted = onStarted
            this.onDiscoveryFailed = onStartFailed
            this.onFound = onFound
            this.onLost = onLost
            return object : LanDiscovery.DiscoveryHandle {
                override fun stop() {
                    stopCount++
                }

                override fun resolve(
                    serviceName: String,
                    onResolved: (LanDiscovery.ServiceRecord) -> Unit,
                    onFailed: (Int) -> Unit,
                ) {
                    resolveCallbacks[serviceName] = onResolved to onFailed
                }

                override fun track(
                    serviceName: String,
                    onUpdated: (LanDiscovery.ServiceRecord) -> Unit,
                    onLost: () -> Unit,
                ): AutoCloseable? {
                    if (!trackingEnabled) return null
                    updates.add(onUpdated)
                    losses.add(onLost)
                    return AutoCloseable {}
                }
            }
        }
    }

    @Test
    fun advertiseRegistersAndUnregistersOnTeardownEvenWhenClosedBeforeCallback() {
        val backend = FakeBackend()
        val discovery = LanDiscovery(backend, mainExecutor) { true }
        val errors = mutableListOf<String>()

        val reg = discovery.advertise(null, "room_1", 4097, 1, errors::add)
        assertEquals("room_1", backend.lastRoomId)
        assertEquals(4097, backend.lastPort)
        assertEquals(1, backend.lastMajor)

        backend.onRegistered!!.invoke()
        reg.close()
        reg.close()
        assertEquals(1, backend.unregisterCount)
        assertTrue(errors.isEmpty())

        // Closing before onRegistered fires still unregisters once callback arrives.
        val earlyClosed = discovery.advertise(null, "room_2", 4098, 1, errors::add)
        earlyClosed.close()
        assertEquals(1, backend.unregisterCount)
        backend.onRegistered!!.invoke()
        assertEquals(2, backend.unregisterCount)

        // Late failure after close is suppressed.
        backend.onRegistrationFailed!!.invoke(7)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun advertiseRejectsInvalidParameters() {
        val backend = FakeBackend()
        val discovery = LanDiscovery(backend, mainExecutor) { true }
        assertThrows(IllegalArgumentException::class.java) { discovery.advertise(null, "bad room!", 4097, 1) {} }
        assertThrows(IllegalArgumentException::class.java) { discovery.advertise(null, "room_1", 0, 1) {} }
        assertThrows(IllegalArgumentException::class.java) { discovery.advertise(null, "room_1", 4097, 0) {} }
    }

    @Test
    fun discoverResolvesValidRoomsFiltersInvalidAndRemovesLostServices() {
        val backend = FakeBackend()
        val discovery = LanDiscovery(backend, mainExecutor) { true }
        val snapshots = mutableListOf<List<LanDiscoveredRoom>>()
        val errors = mutableListOf<String>()

        val handle = discovery.discover(null, snapshots::add, errors::add)
        backend.onDiscoveryStarted!!.invoke()

        backend.onFound!!.invoke("svc-valid")
        backend.onFound!!.invoke("svc-invalid")
        backend.resolveCallbacks.getValue("svc-valid").first.invoke(
            LanDiscovery.ServiceRecord(
                hosts = listOf(InetAddress.getByName("192.168.1.25")),
                port = 5001,
                attributes = mapOf(
                    "room" to "room_alpha".encodeToByteArray(),
                    "major" to "1".encodeToByteArray(),
                    "open" to "1".encodeToByteArray(),
                ),
                network = null,
            ),
        )
        assertEquals(1, snapshots.size)
        val room = snapshots.single().single()
        assertEquals("room_alpha", room.roomId)
        assertEquals(5001, room.port)
        assertEquals(1, room.protocolMajor)
        assertTrue(room.available)

        // Malformed record (port 0) does not publish.
        backend.resolveCallbacks.getValue("svc-invalid").first.invoke(
            LanDiscovery.ServiceRecord(
                hosts = listOf(InetAddress.getByName("192.168.1.26")),
                port = 0,
                attributes = mapOf("room" to "room_bad".encodeToByteArray(), "major" to "1".encodeToByteArray()),
                network = null,
            ),
        )
        assertEquals(1, snapshots.size)

        // Service lost removes the room and notifies listeners.
        backend.onLost!!.invoke("svc-valid")
        assertEquals(2, snapshots.size)
        assertTrue(snapshots.last().isEmpty())

        handle.close()
        assertEquals(1, backend.stopCount)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun callbacksFromPreviousTrackerCannotChangeRecreatedRoom() {
        val backend = FakeBackend().apply { trackingEnabled = true }
        val snapshots = mutableListOf<List<LanDiscoveredRoom>>()
        val handle = LanDiscovery(backend, mainExecutor) { true }.discover(null, snapshots::add, { error(it) })
        backend.onFound!!.invoke("same")
        backend.onLost!!.invoke("same")
        backend.onFound!!.invoke("same")
        val record = LanDiscovery.ServiceRecord(
            listOf(InetAddress.getLoopbackAddress()), 5001,
            mapOf("room" to "new".encodeToByteArray(), "major" to "1".encodeToByteArray()), null,
        )
        backend.updates[1](record)
        backend.losses[0]()
        backend.updates[0](record)
        assertEquals("new", snapshots.single().single().roomId)
        handle.close()
    }

    @Test
    fun discoverReportsFailureAndSuppressesCallbacksAfterClose() {
        val backend = FakeBackend()
        val discovery = LanDiscovery(backend, mainExecutor) { true }
        val snapshots = mutableListOf<List<LanDiscoveredRoom>>()
        val errors = mutableListOf<String>()

        val handle = discovery.discover(null, snapshots::add, errors::add)
        backend.onDiscoveryFailed!!.invoke(4)
        assertEquals(1, errors.size)
        assertTrue(errors.single().contains("invitation"))

        handle.close()
        backend.onFound!!.invoke("svc-after-close")
        backend.onDiscoveryFailed!!.invoke(5)
        assertTrue(snapshots.isEmpty())
        assertEquals(1, errors.size)
    }
}
