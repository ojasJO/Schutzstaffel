package dev.cameramatch.app

/** Oldest camera result that a group match accepts for the crosshair, readiness and calibration. */
internal const val LiveFrameNanos = 100_000_000L

/**
 * The same limit for a duel and for practice. Most phones finish a frame after the round that needs it, so a round
 * waits for the frame that was on the screen when it was fired. See ObservationRing.match.
 */
internal const val DelayedFrameNanos = 500_000_000L
