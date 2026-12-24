package dev.cameramatch.app

import dev.cameramatch.protocol.MatchMode
import dev.cameramatch.protocol.PlayerState
import dev.cameramatch.protocol.RoomPhase
import dev.cameramatch.protocol.Snapshot
import dev.cameramatch.vision.EnrollmentSample
import dev.cameramatch.vision.GroupAppearance
import dev.cameramatch.vision.GroupCalibration
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.TorsoView
import dev.cameramatch.vision.VisiblePerson
import dev.cameramatch.vision.assessGroupReticle
import dev.cameramatch.vision.assessReticle

/**
 * Room-scoped, strictly in-memory bridge between [Snapshot] and [GroupAppearance].
 * Keeps all masks, tracks, and torso appearance features on-device.
 */
internal class GroupSessionBridge {
    private data class CachedFrame(
        val frameId: Long,
        val sceneTimeNanos: Long,
        val rosterRevision: Long,
        val slotsByPerson: Map<Int, Int?>,
    )

    private var localSlot: Int = 0
    private var gallery: GroupAppearance? = null
    private var lastCalibration: GroupCalibration? = null
    private var lastFrame: CachedFrame? = null

    fun sync(snapshot: Snapshot, ownSlot: Int): GroupCalibration? {
        if (ownSlot !in 1..8 ||
            snapshot.rules.mode == MatchMode.MATCH_MODE_DUEL ||
            snapshot.phase == RoomPhase.ROOM_PHASE_ABORTED ||
            snapshot.phase == RoomPhase.ROOM_PHASE_CLOSED
        ) {
            clear()
            return null
        }
        val active = if (gallery != null && localSlot == ownSlot) gallery!! else {
            clear()
            localSlot = ownSlot
            GroupAppearance(ownSlot).also { gallery = it }
        }
        val slots = snapshot.playersList.filter { !it.departed }.map { it.slot }.toSet()
        if (ownSlot in slots) {
            active.resetRoster(snapshot.rosterRevision, slots)
            if (lastFrame?.rosterRevision != snapshot.rosterRevision) lastFrame = null
            if (snapshot.phase == RoomPhase.ROOM_PHASE_CALIBRATION && snapshot.hasCalibrationSubject()) {
                active.beginEnrollment(snapshot.rosterRevision, snapshot.calibrationSubject)
            }
            lastCalibration = active.calibration()
        } else {
            clear()
        }
        return lastCalibration
    }

    fun enrollSample(
        snapshot: Snapshot,
        observation: LocalObservation,
        center: Point,
        nowNanos: Long,
        generation: Long,
        view: TorsoView,
        sample: EnrollmentSample,
        maxAgeNanos: Long = 100_000_000L,
    ): GroupCalibration? {
        val active = gallery ?: return null
        if (snapshot.phase != RoomPhase.ROOM_PHASE_CALIBRATION || !snapshot.hasCalibrationSubject()) return null
        val subject = snapshot.calibrationSubject
        if (subject == localSlot) return null
        if (assessReticle(observation, center, nowNanos, generation, maxAgeNanos) != ReticleResult.VISIBLE_PERSON) return null
        val feature = observation.features.singleOrNull() ?: return null
        if (!active.enroll(snapshot.rosterRevision, subject, observation.frameId, view, sample, feature)) return null
        lastFrame = null
        return active.calibration().also { lastCalibration = it }
    }

    fun attributeTarget(
        snapshot: Snapshot,
        observation: LocalObservation,
        center: Point,
        nowNanos: Long,
        generation: Long,
        maxAgeNanos: Long = 100_000_000L,
    ): PlayerState? {
        val active = gallery ?: return null
        val assessment = assessGroupReticle(observation, center, nowNanos, generation, maxAgeNanos)
        val maskIndex = assessment.maskIndex ?: return null
        if (assessment.result != ReticleResult.VISIBLE_PERSON) return null
        val cached = lastFrame?.takeIf {
            it.frameId == observation.frameId &&
                it.sceneTimeNanos == observation.sceneTimeNanos &&
                it.rosterRevision == snapshot.rosterRevision
        }
        val slotsByPerson = if (cached != null) {
            cached.slotsByPerson
        } else {
            val people = observation.masks.mapIndexed { index, mask ->
                VisiblePerson(mask, observation.features.getOrNull(index))
            }
            active.associate(snapshot.rosterRevision, observation.sceneTimeNanos, people)
                .associate { it.personIndex to it.slot }
                .also { lastFrame = CachedFrame(observation.frameId, observation.sceneTimeNanos, snapshot.rosterRevision, it) }
        }
        val attributedSlot = slotsByPerson[maskIndex] ?: return null
        return snapshot.playersList.firstOrNull { it.slot == attributedSlot && it.slot != localSlot && !it.departed }
    }

    fun clear() {
        gallery?.clear()
        gallery = null
        localSlot = 0
        lastCalibration = null
        lastFrame = null
    }
}
