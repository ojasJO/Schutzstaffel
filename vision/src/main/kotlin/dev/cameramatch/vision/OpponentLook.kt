package dev.cameramatch.vision

/** What the player can do to help a scan that is not moving on. */
enum class ScanHint { AIM_AT_OPPONENT, MOVE_CLOSER, SHOW_WHOLE_BODY, ONE_PERSON_ONLY, SOMEONE_ELSE }

data class LookScan(val progress: Float, val hint: ScanHint?)

/**
 * Knows the opponent by the clothes that a short scan showed before the match, so a round that reaches somebody else
 * counts as a miss. It keeps colour shares of the torso and no pictures, only in memory and only on this phone.
 *
 * People in the same clothes look the same to it.
 */
class OpponentLook {
    private class Track(val bounds: Bounds, val distance: Double, val at: Long)
    private class Running(var samples: Int, var sampledAt: Long, var last: Bounds?, var lastAt: Long, var hint: ScanHint?)

    private val looks = ArrayList<TorsoFeature>()

    /** Newer looks of an opponent who stayed in view, because light changes while they move around. */
    private val recentLooks = ArrayDeque<TorsoFeature>()
    private var tracks = emptyList<Track>()
    private var strangerAt: Long? = null
    private var running: Running? = null

    /** True once a scan is complete. */
    val ready: Boolean
        @Synchronized get() = running == null && looks.isNotEmpty()

    /** The scan in progress, or null. */
    val scan: LookScan?
        @Synchronized get() = running?.let { LookScan(it.samples.toFloat() / ScanSamples, it.hint) }

    /** Forgets the last opponent and learns the person in the crosshair from the next frames. */
    @Synchronized
    fun startScan() {
        clear()
        running = Running(0, Long.MIN_VALUE, null, Long.MIN_VALUE, ScanHint.AIM_AT_OPPONENT)
    }

    @Synchronized
    fun clear() {
        looks.clear()
        recentLooks.clear()
        tracks = emptyList()
        strangerAt = null
        running = null
    }

    /** Returns the frame with everybody marked who is not the opponent. Call it once for each frame, in order. */
    @Synchronized
    fun judge(frame: LocalObservation): LocalObservation {
        running?.let {
            learn(frame, it)
            return frame
        }
        // Without a scan nobody can be told apart, so only a person who is alone counts.
        if (looks.isEmpty()) return if (frame.masks.size > 1) frame.withStrangers(frame.masks.indices.toSet()) else frame
        val now = frame.sceneTimeNanos
        val view = frame.maskView()
        val calm = frame.masks.size == 1 && strangerAt.let { it == null || now - it > CalmNanos }
        val free = tracks.filterTo(ArrayList()) { now - it.at in 0..MemoryNanos }
        val distances = frame.masks.mapIndexed { index, mask ->
            val bounds = mask.bounds ?: return@mapIndexed null
            val earlier = free.maxByOrNull { it.bounds.overlap(bounds) }?.takeIf { it.bounds.overlap(bounds) > SamePersonOverlap }
            if (earlier != null) free.remove(earlier)
            val seen = frame.features.getOrNull(index)?.let(::distance)
            when {
                seen == null -> earlier?.distance
                earlier == null -> seen
                else -> {
                    // A body that is cut off by the edge shows trousers or a face where the torso should be.
                    val trust = if (bounds.showsTorso(view)) 0.5 else if (calm) 0.0 else 0.15
                    earlier.distance + (seen - earlier.distance) * trust
                }
            }
        }
        tracks = frame.masks.mapIndexedNotNull { index, mask ->
            distances[index]?.let { Track(checkNotNull(mask.bounds), it, now) }
        }
        val closest = distances.filterNotNull().minOrNull()
        val strangers = distances.indices.filterTo(mutableSetOf()) { index ->
            val distance = distances[index]
            // A lone figure that is too small to recognise counts while nobody else has been around.
            if (distance == null) !calm else distance > MaximumDistance || distance != closest
        }
        if (strangers.isNotEmpty()) strangerAt = now
        else if (calm) adapt(frame.features.singleOrNull(), distances.single(), frame.masks.single().bounds, view)
        return frame.withStrangers(strangers)
    }

    private fun adapt(feature: TorsoFeature?, distance: Double?, bounds: Bounds?, view: Bounds) {
        if (feature == null || distance == null || bounds == null || distance > SureDistance ||
            !bounds.showsTorso(view) || distance(feature) <= 0.05
        ) return
        if (recentLooks.size == RecentLooks) recentLooks.removeFirst()
        recentLooks.addLast(feature)
    }

    private fun learn(frame: LocalObservation, scan: Running) {
        val now = frame.sceneTimeNanos
        val index = frame.personAt(Point(frame.previewWidth / 2.0, frame.previewHeight / 2.0))
        val bounds = index?.let { frame.masks[it].bounds }
        if (bounds == null) {
            scan.hint = ScanHint.AIM_AT_OPPONENT
            return
        }
        val view = frame.maskView()
        val feature = frame.features.getOrNull(index)
        val followed = scan.last?.let { now - scan.lastAt <= MemoryNanos && it.overlap(bounds) > SamePersonOverlap } != false
        scan.hint = when {
            looks.isNotEmpty() && !followed && (feature == null || distance(feature) > MaximumDistance) ->
                ScanHint.SOMEONE_ELSE
            frame.masks.indices.any { it != index && (frame.masks[it].bounds?.overlap(bounds) ?: 0.0) > 0.02 } ->
                ScanHint.ONE_PERSON_ONLY
            bounds.height < ScanHeight * view.height -> ScanHint.MOVE_CLOSER
            feature == null || !bounds.showsTorso(view) -> ScanHint.SHOW_WHOLE_BODY
            else -> null
        }
        if (scan.hint == ScanHint.SOMEONE_ELSE) return
        scan.last = bounds
        scan.lastAt = now
        if (scan.hint != null || feature == null) return
        if (scan.samples > 0 && now - scan.sampledAt < ScanSpacingNanos) return
        if (looks.isEmpty() || distance(feature) > NewLookDistance) looks.add(feature)
        scan.samples++
        scan.sampledAt = now
        if (scan.samples == ScanSamples) running = null
    }

    private fun distance(feature: TorsoFeature): Double =
        (looks.asSequence() + recentLooks).minOfOrNull(feature::distanceTo) ?: 1.0

    /** The head is in the picture, nothing is cut off at the sides, and the person stands upright. */
    private fun Bounds.showsTorso(view: Bounds) = top > view.top + 1 && left > view.left + 1 &&
        right < view.right - 1 && height > 1.1 * width

    private companion object {
        const val ScanSamples = 12
        const val ScanSpacingNanos = 250_000_000L
        const val ScanHeight = 0.4
        const val NewLookDistance = 0.03
        const val MaximumDistance = 0.25
        const val SureDistance = 0.12
        const val RecentLooks = 8
        const val SamePersonOverlap = 0.3
        const val MemoryNanos = 1_000_000_000L
        const val CalmNanos = 5_000_000_000L
    }
}
