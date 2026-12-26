package dev.cameramatch.presentation

/** Camera and target poses for the offline Filament range. Angles are in degrees. */
data class RangeScene(
    val yaw: Float,
    val pitch: Float,
    val targetDown: Boolean,
    val hitAtMs: Long,
) {
    companion object {
        const val TARGET_DISTANCE = 6f
        const val TARGET_RADIUS = 0.55f
    }
}
