package dev.cameramatch.app

import dev.cameramatch.vision.ShotMatch

/**
 * Fired rounds waiting for the camera frame their player saw.
 *
 * The player hears the round at once. The authority receives it after the frame is judged, in firing order and
 * no faster than the gun's fire rate, because the authority checks cadence when a shot arrives.
 */
internal class DelayedShots<T> {
    private class Waiting<T>(val shot: T, val firedAtNanos: Long, val generation: Long, val spacingNanos: Long) {
        var frame: ShotMatch = ShotMatch.Waiting
    }

    /** [frame] is never [ShotMatch.Waiting]. */
    class Judged<T>(val shot: T, val frame: ShotMatch, val generation: Long)

    private val waiting = ArrayDeque<Waiting<T>>()
    private var firedAt = Long.MIN_VALUE
    private var releasedAt = Long.MIN_VALUE

    val size: Int get() = waiting.size

    /** Returns false when the previous round was fired less than [spacingNanos] ago. */
    fun fire(shot: T, nowNanos: Long, generation: Long, spacingNanos: Long): Boolean {
        if (firedAt != Long.MIN_VALUE && nowNanos - firedAt < spacingNanos) return false
        firedAt = nowNanos
        waiting.addLast(Waiting(shot, nowNanos, generation, spacingNanos))
        return true
    }

    /** Releases the oldest round once its frame is known. Later rounds never overtake it. */
    fun next(nowNanos: Long, match: (firedAtNanos: Long, generation: Long) -> ShotMatch): Judged<T>? {
        // Match every round now, because the short frame history may drop its frame before its turn comes.
        for (round in waiting) if (round.frame == ShotMatch.Waiting) round.frame = match(round.firedAtNanos, round.generation)
        val oldest = waiting.firstOrNull() ?: return null
        if (oldest.frame == ShotMatch.Waiting) return null
        if (releasedAt != Long.MIN_VALUE && nowNanos - releasedAt < oldest.spacingNanos) return null
        waiting.removeFirst()
        releasedAt = nowNanos
        return Judged(oldest.shot, oldest.frame, oldest.generation)
    }

    fun clear() = waiting.clear()
}
