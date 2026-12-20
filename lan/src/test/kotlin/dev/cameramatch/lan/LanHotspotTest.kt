package dev.cameramatch.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanHotspotTest {
    private class FakeReservation(
        private val ssid: String?,
        private val pass: String?,
    ) : LanHotspot.Reservation {
        var closeCount = 0
            private set

        override fun networkName(): String? = ssid
        override fun passphrase(): String? = pass
        override fun close() {
            closeCount++
        }
    }

    private class FakeBackend : LanHotspot.Backend {
        var startCalls = 0
        var lastCallback: LanHotspot.Callback? = null
        var nextThrow: RuntimeException? = null

        override fun start(callback: LanHotspot.Callback) {
            startCalls++
            nextThrow?.let {
                nextThrow = null
                throw it
            }
            lastCallback = callback
        }
    }

    @Test
    fun readyReservationIsHeldUntilCloseAndClosedOnce() {
        val backend = FakeBackend()
        val states = mutableListOf<LanHotspotState>()
        val hotspot = LanHotspot(backend, { true }, Runnable::run, states::add)

        hotspot.start()
        assertEquals(listOf(LanHotspotState.Starting), states)
        assertEquals(1, backend.startCalls)

        // Duplicate start while Starting is a no-op.
        hotspot.start()
        assertEquals(1, backend.startCalls)

        val reservation = FakeReservation("Direct-Camera", "secret123")
        backend.lastCallback!!.onStarted(reservation)
        val ready = states.last() as LanHotspotState.Ready
        assertEquals("Direct-Camera", ready.networkName)
        assertEquals("secret123", ready.passphrase)
        assertEquals(0, reservation.closeCount)

        // Duplicate start while Ready is a no-op.
        hotspot.start()
        assertEquals(1, backend.startCalls)

        hotspot.close()
        hotspot.close()
        assertEquals(1, reservation.closeCount)
        assertThrows(IllegalStateException::class.java) { hotspot.start() }
    }

    @Test
    fun closeWhileStartingClosesLateReservationWithoutEmittingReady() {
        val backend = FakeBackend()
        val states = mutableListOf<LanHotspotState>()
        val hotspot = LanHotspot(backend, { true }, Runnable::run, states::add)

        hotspot.start()
        hotspot.close()

        val lateReservation = FakeReservation("Direct-Late", "pw")
        backend.lastCallback!!.onStarted(lateReservation)

        assertEquals(1, lateReservation.closeCount)
        assertEquals(listOf<LanHotspotState>(LanHotspotState.Starting), states)
    }

    @Test
    fun missingSsidClosesReservationImmediatelyAndEmitsFailed() {
        val backend = FakeBackend()
        val states = mutableListOf<LanHotspotState>()
        val hotspot = LanHotspot(backend, { true }, Runnable::run, states::add)

        hotspot.start()
        val badReservation = FakeReservation(null, "pw")
        backend.lastCallback!!.onStarted(badReservation)

        assertEquals(1, badReservation.closeCount)
        assertTrue(states.last() is LanHotspotState.Failed)

        hotspot.close()
        assertEquals(1, badReservation.closeCount)
    }

    @Test
    fun closeInsideStartingCallbackSkipsBackendStart() {
        val backend = FakeBackend()
        val states = mutableListOf<LanHotspotState>()
        lateinit var hotspot: LanHotspot
        hotspot = LanHotspot(backend, { true }, Runnable::run) { state ->
            states.add(state)
            if (state is LanHotspotState.Starting) hotspot.close()
        }

        hotspot.start()
        assertEquals(0, backend.startCalls)
        assertEquals(listOf<LanHotspotState>(LanHotspotState.Starting), states)
    }

    @Test
    fun stoppedAndFailedStatesCleanUpAndAllowRetry() {
        val backend = FakeBackend()
        val states = mutableListOf<LanHotspotState>()
        val hotspot = LanHotspot(backend, { true }, Runnable::run, states::add)

        backend.nextThrow = SecurityException("denied")
        hotspot.start()
        assertTrue(states.last() is LanHotspotState.Failed)

        hotspot.start()
        backend.lastCallback!!.onFailed(3)
        assertTrue(states.last() is LanHotspotState.Failed)

        hotspot.start()
        val reservation = FakeReservation("Direct-Retry", null)
        backend.lastCallback!!.onStarted(reservation)
        assertTrue(states.last() is LanHotspotState.Ready)

        backend.lastCallback!!.onStopped()
        assertEquals(LanHotspotState.Stopped, states.last())
        assertEquals(1, reservation.closeCount)

        // Can start again after system-initiated stop.
        hotspot.start()
        assertEquals(4, backend.startCalls)
        hotspot.close()
    }

    @Test
    fun requiresMainThreadForStartAndQueuesBackgroundCloseOncePerReservation() {
        val backend = FakeBackend()
        var isMain = false
        val pending = mutableListOf<Runnable>()
        val hotspot = LanHotspot(backend, { isMain }, { pending.add(it) }) {}
        assertThrows(IllegalStateException::class.java) { hotspot.start() }
        isMain = true
        hotspot.start()
        val reservation = FakeReservation("Direct-Camera", null)
        backend.lastCallback!!.onStarted(reservation)
        isMain = false
        hotspot.close()
        hotspot.close()
        assertEquals(0, reservation.closeCount)
        isMain = true
        pending.forEach { it.run() }
        assertEquals(1, reservation.closeCount)
    }
}
