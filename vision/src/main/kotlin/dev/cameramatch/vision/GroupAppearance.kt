package dev.cameramatch.vision

import kotlin.math.hypot
import kotlin.math.min

enum class TorsoView { FRONT, SIDE, BACK }
enum class EnrollmentSample { TRAIN, HELD_OUT }

data class GroupCalibration(val missingSlots: Set<Int>, val conflictingSlots: Set<Int>, val ready: Boolean)
data class VisiblePerson(val mask: PersonMask, val feature: TorsoFeature?)
data class LocalAttribution(val personIndex: Int, val trackId: Long, val slot: Int?)

/** Thread-safe, room-scoped local appearance gallery and short-lived visible tracks. */
class GroupAppearance(
    private val localSlot: Int,
    private val maximumDistance: Double = 0.32,
    private val minimumMargin: Double = 0.12,
) {
    init {
        require(localSlot in 1..8)
        require(maximumDistance in 0.0..1.0 && minimumMargin in 0.0..1.0)
    }

    private var rosterRevision: Long? = null
    private var roster = emptySet<Int>()
    private var subject: Int? = null
    private var lastEnrollmentFrame = -1L
    private val gallery = mutableMapOf<Int, Enrollment>()
    private var evaluatedGallery: EvaluatedGallery? = null
    private val tracks = mutableMapOf<Long, Track>()
    private var nextTrackId = 1L
    private var lastSceneTime = -1L

    @Synchronized
    fun resetRoster(revision: Long, slots: Set<Int>) {
        require(revision >= 0 && localSlot in slots && slots.all { it in 1..8 })
        if (rosterRevision == revision && roster == slots) return
        clear()
        rosterRevision = revision
        roster = slots.toSet()
    }

    @Synchronized
    fun beginEnrollment(revision: Long, subjectSlot: Int): Boolean {
        if (rosterRevision != revision || subjectSlot !in roster) return false
        if (subject != subjectSlot) clearTracking()
        subject = subjectSlot
        return true
    }

    /**
     * Call only for unambiguous scenes with one valid subject in the guide.
     * A capture ID can supply either a training sample or a held-out sample.
     */
    @Synchronized
    fun enroll(
        revision: Long,
        subjectSlot: Int,
        frameId: Long,
        view: TorsoView,
        sample: EnrollmentSample,
        feature: TorsoFeature,
    ): Boolean {
        if (revision != rosterRevision || subjectSlot != subject || subjectSlot == localSlot ||
            frameId <= lastEnrollmentFrame
        ) return false
        val enrollment = gallery.getOrPut(subjectSlot, ::Enrollment)
        val samples = (if (sample == EnrollmentSample.TRAIN) enrollment.training else enrollment.heldOut)
            .getOrPut(view) { ArrayDeque() }
        if (samples.size == SamplesPerView) samples.removeFirst()
        samples.addLast(feature)
        lastEnrollmentFrame = frameId
        evaluatedGallery = null
        clearTracking()
        return true
    }

    @Synchronized
    fun calibration(): GroupCalibration = evaluateGallery().status

    /**
     * Evaluates only observations from this scene, with one track per visible
     * mask and at most one assignment per slot. A fresh streak is required
     * after any missing observation, overlap, or ambiguous association.
     */
    @Synchronized
    fun associate(revision: Long, sceneTimeNanos: Long, people: List<VisiblePerson>): List<LocalAttribution> {
        if (revision != rosterRevision || sceneTimeNanos <= lastSceneTime) return emptyList()
        lastSceneTime = sceneTimeNanos
        if (people.size > MaximumPeople) {
            tracks.clear()
            return emptyList()
        }
        val evaluated = evaluateGallery()
        if (!evaluated.status.ready) return emptyList()
        tracks.values.removeAll { sceneTimeNanos - it.at > MaximumLossNanos }
        val detections = people.mapIndexedNotNull { index, person ->
            person.mask.bounds?.let { Detection(index, it, person.feature) }
        }
        val blocked = overlapping(detections)
        val scores = tracks.values.associate { track ->
            track.id to detections.mapNotNull { detection ->
                motionScore(track, detection.bounds, sceneTimeNanos)?.let { it to detection.index }
            }.sortedByDescending { it.first }
        }
        val matches = unambiguousMatches(scores, blocked)
        scores.filterValues { candidates -> candidates.any { it.second in blocked } }.keys
            .filterNot { it in matches }.forEach { tracks.remove(it) }
        val matchesByDetection = matches.entries.associate { (track, index) -> index to track }

        val pending = detections.map { detection ->
            val previous = matchesByDetection[detection.index]?.let(tracks::get)
            val track = if (previous == null) {
                Track(nextTrackId++, detection.bounds, sceneTimeNanos)
            } else {
                previous.observe(detection.bounds, sceneTimeNanos)
            }
            val slot = if (detection.index in blocked) null
                else detection.feature?.let { matchingSlot(it, evaluated.profiles) }
            track to (detection.index to slot)
        }
        val duplicateSlots = pending.mapNotNull { it.second.second }.groupingBy { it }.eachCount()
            .filterValues { it > 1 }.keys
        val observedTracks = pending.filter { it.second.first !in blocked }.map { it.first.id }.toSet()
        tracks.values.filter { it.id !in observedTracks }.forEach { it.resetEvidence() }
        val results = pending.map { (track, identification) ->
            val (index, candidate) = identification
            track.confirm(candidate?.takeUnless { it in duplicateSlots }, sceneTimeNanos)
            if (index !in blocked) tracks[track.id] = track
            LocalAttribution(index, track.id, track.stableSlot)
        }
        // Refused overlaps may create new tracks every frame. Cap stale history
        // independently of frame rate and retain current detections first.
        if (tracks.size > MaximumTracks) {
            tracks.values.filter { it.id !in observedTracks }.sortedBy { it.at }
                .take(tracks.size - MaximumTracks).forEach { tracks.remove(it.id) }
        }
        return results
    }

    @Synchronized
    fun clearTracking() {
        tracks.clear()
        lastSceneTime = -1
    }

    @Synchronized
    fun clear() {
        rosterRevision = null
        roster = emptySet()
        subject = null
        lastEnrollmentFrame = -1
        gallery.clear()
        evaluatedGallery = null
        clearTracking()
    }

    private fun evaluateGallery(): EvaluatedGallery {
        evaluatedGallery?.let { return it }
        val peers = roster - localSlot
        val missing = peers.filterTo(mutableSetOf()) { gallery[it]?.complete != true }
        val profiles = peers.filter { it !in missing }.associateWith { slot ->
            TorsoFeature.average(gallery.getValue(slot).training.values.flatten())
        }
        val conflicts = mutableSetOf<Int>()
        for ((slot, profile) in profiles) {
            val others = profiles.filterKeys { it != slot }
            for (sample in gallery.getValue(slot).heldOut.values.flatten()) {
                val self = sample.distanceTo(profile)
                val other = others.minByOrNull { (_, value) -> sample.distanceTo(value) }
                if (self > maximumDistance) conflicts += slot
                if (other != null && sample.distanceTo(other.value) - self < minimumMargin) {
                    conflicts += slot
                    conflicts += other.key
                }
            }
        }
        val status = GroupCalibration(missing.toSet(), conflicts.toSet(), roster.size >= 3 &&
            missing.isEmpty() && conflicts.isEmpty())
        return EvaluatedGallery(status, profiles).also { evaluatedGallery = it }
    }

    private fun matchingSlot(feature: TorsoFeature, profiles: Map<Int, TorsoFeature>): Int? {
        val ordered = profiles.map { (slot, profile) -> slot to feature.distanceTo(profile) }.sortedBy { it.second }
        val best = ordered.firstOrNull() ?: return null
        val alternative = ordered.getOrNull(1)
        if (best.second > maximumDistance || (alternative != null && alternative.second - best.second < minimumMargin)) {
            return null
        }
        return best.first
    }

    private fun overlapping(detections: List<Detection>): MutableSet<Int> {
        val blocked = mutableSetOf<Int>()
        for (i in detections.indices) for (j in i + 1 until detections.size) {
            if (detections[i].bounds.overlap(detections[j].bounds) >= 0.15) {
                blocked += detections[i].index
                blocked += detections[j].index
            }
        }
        return blocked
    }

    private fun motionScore(track: Track, bounds: Bounds, time: Long): Double? {
        val predicted = track.predict(time)
        val overlap = predicted.overlap(bounds)
        val distance = hypot(predicted.centerX - bounds.centerX, predicted.centerY - bounds.centerY)
        val relativeDistance = distance / maxOf(predicted.width, predicted.height, bounds.width, bounds.height)
        if (overlap < 0.08 && relativeDistance > 0.45) return null
        return 0.7 * overlap + 0.3 * (1.0 - relativeDistance).coerceIn(0.0, 1.0)
    }

    private fun unambiguousMatches(
        scores: Map<Long, List<Pair<Double, Int>>>,
        blocked: MutableSet<Int>,
    ): Map<Long, Int> {
        val best = mutableMapOf<Long, Int>()
        for ((track, candidates) in scores) {
            val first = candidates.firstOrNull() ?: continue
            val second = candidates.getOrNull(1)
            if (second != null && first.first - second.first < TrackMargin) {
                blocked += first.second
                blocked += second.second
            } else {
                best[track] = first.second
            }
        }
        best.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach(blocked::add)
        return best.filterValues { it !in blocked }
    }

    private class Enrollment {
        val training = mutableMapOf<TorsoView, ArrayDeque<TorsoFeature>>()
        val heldOut = mutableMapOf<TorsoView, ArrayDeque<TorsoFeature>>()
        val complete: Boolean get() = TorsoView.entries.all { !training[it].isNullOrEmpty() && !heldOut[it].isNullOrEmpty() }
    }

    private data class EvaluatedGallery(val status: GroupCalibration, val profiles: Map<Int, TorsoFeature>)
    private data class Detection(val index: Int, val bounds: Bounds, val feature: TorsoFeature?)

    private class Track(
        val id: Long,
        var bounds: Bounds,
        var at: Long,
    ) {
        private var speedX = 0.0
        private var speedY = 0.0
        private var candidate: Int? = null
        private var streak = 0
        private var evidenceAt = -1L
        val stableSlot: Int? get() = candidate?.takeIf { streak >= RequiredObservations }

        fun predict(time: Long): Bounds {
            val elapsedMs = min(time - at, 150_000_000L) / 1_000_000.0
            return bounds.shifted(speedX * elapsedMs, speedY * elapsedMs)
        }

        fun observe(next: Bounds, now: Long): Track {
            val elapsedMs = (now - at) / 1_000_000.0
            if (elapsedMs > 0) {
                speedX = (next.centerX - bounds.centerX) / elapsedMs
                speedY = (next.centerY - bounds.centerY) / elapsedMs
            }
            bounds = next
            at = now
            return this
        }

        fun confirm(slot: Int?, now: Long) {
            if (slot == null) {
                resetEvidence()
                return
            }
            streak = if (slot == candidate && now - evidenceAt <= MaximumEvidenceGapNanos) {
                (streak + 1).coerceAtMost(RequiredObservations)
            } else {
                1
            }
            candidate = slot
            evidenceAt = now
        }

        fun resetEvidence() {
            candidate = null
            streak = 0
            evidenceAt = -1
        }
    }

    private companion object {
        const val RequiredObservations = 3
        const val SamplesPerView = 4
        const val MaximumPeople = 8
        const val MaximumTracks = 16
        const val TrackMargin = 0.10
        const val MaximumLossNanos = 400_000_000L
        const val MaximumEvidenceGapNanos = 250_000_000L
    }
}
