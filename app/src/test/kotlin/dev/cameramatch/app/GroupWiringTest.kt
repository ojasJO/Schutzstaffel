package dev.cameramatch.app

import dev.cameramatch.protocol.MatchMode
import dev.cameramatch.protocol.PlayerState
import dev.cameramatch.protocol.RoomPhase
import dev.cameramatch.protocol.Rules
import dev.cameramatch.protocol.Snapshot
import dev.cameramatch.vision.EnrollmentSample
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.PersonMask
import dev.cameramatch.vision.PixelTransform
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.TorsoFeature
import dev.cameramatch.vision.TorsoView
import dev.cameramatch.vision.torsoFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupWiringTest {
    private val identity = PixelTransform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)

    @Test
    fun stagedGroupCalibrationEnrollsLocallyAndAttributesDistinctPlayers() {
        val bridge = GroupSessionBridge()
        val red = feature(0xffd02020.toInt())
        val blue = feature(0xff2040d0.toInt())
        val center = Point(50.0, 50.0)
        val singleMask = rectMask(40..60, 40..60)

        var frameId = 1L
        fun enrollSubject(subjectSlot: Int, feat: TorsoFeature) {
            val calibSnap = snapshot(
                phase = RoomPhase.ROOM_PHASE_CALIBRATION,
                revision = 10L,
                subject = subjectSlot,
                slots = listOf(1, 2, 3),
            )
            bridge.sync(calibSnap, ownSlot = 1)
            for (view in TorsoView.entries) {
                for (sample in EnrollmentSample.entries) {
                    val t = frameId * 20_000_000L
                    val obs = observation(frameId++, t, listOf(singleMask), listOf(feat))
                    bridge.enrollSample(calibSnap, obs, center, t, 1L, view, sample)
                }
            }
        }

        enrollSubject(2, red)
        val midCalibration = bridge.sync(
            snapshot(phase = RoomPhase.ROOM_PHASE_CALIBRATION, revision = 10L, subject = 2, slots = listOf(1, 2, 3)),
            ownSlot = 1,
        )
        assertNotNull(midCalibration)
        assertTrue(2 !in midCalibration!!.missingSlots)
        assertTrue(3 in midCalibration.missingSlots)

        enrollSubject(3, blue)

        val activeSnap = snapshot(
            phase = RoomPhase.ROOM_PHASE_ACTIVE,
            revision = 10L,
            subject = 0,
            slots = listOf(1, 2, 3),
        )
        val status = bridge.sync(activeSnap, ownSlot = 1)
        assertNotNull(status)
        assertTrue(status!!.ready)

        val leftMask = rectMask(10..30, 40..60)
        val rightMask = rectMask(40..60, 40..60)
        var target: PlayerState? = null
        repeat(3) {
            val t = frameId * 20_000_000L
            val obs = observation(frameId++, t, listOf(leftMask, rightMask), listOf(red, blue))
            target = bridge.attributeTarget(activeSnap, obs, center, t, 1L)
            // Repeated queries on the same frame (e.g. Compose HUD + shoot()) must keep the attribution.
            assertEquals(target?.slot, bridge.attributeTarget(activeSnap, obs, center, t, 1L)?.slot)
        }
        assertEquals(3, target?.slot)

        // Roster change clears stale gallery.
        val changed = snapshot(
            phase = RoomPhase.ROOM_PHASE_LOBBY,
            revision = 11L,
            subject = 0,
            slots = listOf(1, 2, 4),
        )
        val reset = bridge.sync(changed, ownSlot = 1)
        assertEquals(false, reset?.ready)
        assertNull(bridge.attributeTarget(changed, observation(frameId, frameId * 20_000_000L, listOf(rightMask), listOf(blue)), center, frameId * 20_000_000L, 1L))
    }

    private fun feature(rgb: Int): TorsoFeature =
        requireNotNull(torsoFeature(rectMask(0 until 100, 0 until 100)) { _, _ -> rgb })

    private fun rectMask(xs: IntRange, ys: IntRange): PersonMask =
        PersonMask(100, 100, BooleanArray(100 * 100) { idx -> (idx % 100) in xs && (idx / 100) in ys }, 0.95f)

    private fun observation(id: Long, timeNanos: Long, masks: List<PersonMask>, features: List<TorsoFeature?>) =
        LocalObservation(id, timeNanos - 5_000_000L, timeNanos, 5_000_000L, 1L, 100, 100, "test", identity, masks, false, features)

    private fun snapshot(phase: RoomPhase, revision: Long, subject: Int, slots: List<Int>): Snapshot {
        val builder = Snapshot.newBuilder()
            .setRevision(revision)
            .setRosterRevision(revision)
            .setPhase(phase)
            .setRules(Rules.newBuilder().setMode(MatchMode.MATCH_MODE_FREE_FOR_ALL).setDurationMs(300_000))
        if (subject > 0) builder.setCalibrationSubject(subject)
        slots.forEach { slot ->
            builder.addPlayers(PlayerState.newBuilder().setSlot(slot).setLifeId(1).setHealth(100).setAmmo(25).setConnected(true))
        }
        return builder.build()
    }
}
