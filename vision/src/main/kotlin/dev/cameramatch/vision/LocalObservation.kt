package dev.cameramatch.vision

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

data class Point(val x: Double, val y: Double)

data class PixelTransform(
    val xx: Double, val xy: Double, val offsetX: Double,
    val yx: Double, val yy: Double, val offsetY: Double,
) {
    private val determinant: Double get() = xx * yy - xy * yx

    internal fun isInvertible(): Boolean = determinant.isFinite() &&
        kotlin.math.abs(determinant) >= 1e-10 && offsetX.isFinite() && offsetY.isFinite()

    fun map(point: Point) = Point(
        xx * point.x + xy * point.y + offsetX,
        yx * point.x + yy * point.y + offsetY,
    )

    fun then(next: PixelTransform) = PixelTransform(
        next.xx * xx + next.xy * yx,
        next.xx * xy + next.xy * yy,
        next.xx * offsetX + next.xy * offsetY + next.offsetX,
        next.yx * xx + next.yy * yx,
        next.yx * xy + next.yy * yy,
        next.yx * offsetX + next.yy * offsetY + next.offsetY,
    )

    fun inverse(): PixelTransform? {
        if (!isInvertible()) return null
        val determinant = determinant
        return PixelTransform(
            yy / determinant, -xy / determinant, (xy * offsetY - yy * offsetX) / determinant,
            -yx / determinant, xx / determinant, (yx * offsetX - xx * offsetY) / determinant,
        )
    }
}

/** A box in mask cells. Right and bottom lie outside it. */
internal data class Bounds(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun shifted(x: Double, y: Double) = Bounds(left + x, top + y, right + x, bottom + y)

    fun overlap(other: Bounds): Double {
        val common = maxOf(0.0, minOf(right, other.right) - maxOf(left, other.left)) *
            maxOf(0.0, minOf(bottom, other.bottom) - maxOf(top, other.top))
        return common / (width * height + other.width * other.height - common)
    }
}

class PersonMask private constructor(
    val width: Int,
    val height: Int,
    private val pixels: BooleanArray,
    val confidence: Float,
    @Suppress("UNUSED_PARAMETER") owned: Boolean,
) {
    constructor(width: Int, height: Int, cells: BooleanArray, confidence: Float) : this(
        width = width,
        height = height,
        pixels = cells.copyOf(),
        confidence = confidence,
        owned = true,
    )

    init {
        require(width > 0 && height > 0 && pixels.size.toLong() == width.toLong() * height)
    }

    internal companion object {
        fun wrap(width: Int, height: Int, cells: BooleanArray, confidence: Float): PersonMask =
            PersonMask(width, height, cells, confidence, owned = true)
    }

    fun contains(x: Int, y: Int): Boolean =
        x in 0 until width && y in 0 until height && pixels[y * width + x]

    fun contains(point: Point): Boolean = point.x.isFinite() && point.y.isFinite() &&
        contains(floor(point.x).toInt(), floor(point.y).toInt())

    /** The box around every visible part, or null for an empty mask. */
    internal val bounds: Bounds? by lazy {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) for (x in 0 until width) if (pixels[y * width + x]) {
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x)
            bottom = y
        }
        if (right < 0) null else Bounds(left.toDouble(), top.toDouble(), right + 1.0, bottom + 1.0)
    }

    fun boundaries(draw: (Int, Int) -> Unit) {
        for (y in 0 until height) for (x in 0 until width) {
            if (contains(x, y) && (!contains(x - 1, y) || !contains(x + 1, y) ||
                    !contains(x, y - 1) || !contains(x, y + 1))) draw(x, y)
        }
    }
}

data class VisionTiming(
    val beforeAnalysisNanos: Long,
    val preprocessNanos: Long,
    val decodeNanos: Long,
    val appearanceNanos: Long,
    val nativePacking: Boolean,
    val captureTimestampKnown: Boolean,
)

class LocalObservation(
    val frameId: Long,
    val sceneTimeNanos: Long,
    val completedAtNanos: Long,
    val inferenceNanos: Long,
    val transformGeneration: Long,
    val previewWidth: Int,
    val previewHeight: Int,
    val cropDescription: String,
    val previewToMask: PixelTransform,
    masks: List<PersonMask>,
    features: List<TorsoFeature?> = emptyList(),
    val timing: VisionTiming? = null,
    /** Indexes of the masks that show somebody other than the opponent. */
    val strangers: Set<Int> = emptySet(),
) {
    val masks = masks.toList()
    val features = features.toList()

    internal fun withStrangers(indexes: Set<Int>) = LocalObservation(
        frameId, sceneTimeNanos, completedAtNanos, inferenceNanos, transformGeneration, previewWidth, previewHeight,
        cropDescription, previewToMask, masks, features, timing, indexes,
    )

    /** The part of the mask that the player can see on the screen. */
    internal fun maskView(): Bounds {
        val a = previewToMask.map(Point(0.0, 0.0))
        val b = previewToMask.map(Point(previewWidth.toDouble(), previewHeight.toDouble()))
        return Bounds(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }

    /**
     * Index of the person at this preview point, or null. The decoder gives every cell to one person, so somebody who
     * stands behind another person owns only the parts that the camera sees.
     */
    internal fun personAt(at: Point): Int? {
        if (!inPreview(at) || !previewToMask.isInvertible()) return null
        return masks.indices.firstOrNull { maskSupportsReticle(this, masks[it], previewToMask, at) }
    }

    internal fun hasValidTimes(): Boolean = sceneTimeNanos >= 0 &&
        completedAtNanos >= sceneTimeNanos && inferenceNanos in 0..(completedAtNanos - sceneTimeNanos)

    internal fun isFreshAt(nowNanos: Long, maxAgeNanos: Long): Boolean = hasValidTimes() &&
        nowNanos >= completedAtNanos && nowNanos - sceneTimeNanos <= maxAgeNanos

    internal fun inPreview(x: Double, y: Double): Boolean = x in 0.0..<previewWidth.toDouble() &&
        y in 0.0..<previewHeight.toDouble()

    internal fun inPreview(at: Point): Boolean = inPreview(at.x, at.y)
}

enum class ReticleResult {
    /** The opponent, or anybody while no opponent is known. */
    VISIBLE_PERSON,

    /** Somebody else is in the crosshair, perhaps in front of the opponent. */
    OTHER_PERSON,
    NO_TARGET,
    STALE,
}

/** The camera frame that decides a fired round. */
sealed interface ShotMatch {
    /** The deciding frame may still be in the model. */
    data object Waiting : ShotMatch

    /** No frame shows the scene the player saw, so the round has no target. */
    data object Missed : ShotMatch

    class Found(val observation: LocalObservation) : ShotMatch
}

/** A bounded, scene-time ordered history shared by the frame worker and shot input. */
class ObservationRing(private val capacity: Int = 8) {
    init { require(capacity in 1..32) }

    private val observations = ArrayList<LocalObservation>(capacity)
    private var generation: Long? = null
    private var invalidatedThroughNanos = -1L
    private var settledAtNanos = 0L

    @Synchronized
    fun record(observation: LocalObservation, currentGeneration: Long?): Boolean {
        if (currentGeneration == null || observation.transformGeneration != currentGeneration ||
            !observation.hasValidTimes() || observation.sceneTimeNanos <= invalidatedThroughNanos ||
            observation.sceneTimeNanos < settledAtNanos
        ) return false

        if (generation?.let { currentGeneration < it } == true) return false
        if (generation != currentGeneration) {
            observations.clear()
            generation = currentGeneration
        }
        if (observations.any { it.frameId == observation.frameId }) return false
        val after = observations.indexOfFirst {
            it.sceneTimeNanos > observation.sceneTimeNanos ||
                (it.sceneTimeNanos == observation.sceneTimeNanos && it.frameId > observation.frameId)
        }
        val index = if (after < 0) observations.size else after
        if (observations.size == capacity) {
            if (index == 0) return false
            observations.removeAt(0)
            observations.add(index - 1, observation)
        } else {
            observations.add(index, observation)
        }
        return true
    }

    /**
     * Estimates a match to the displayed scene by rejecting frames captured
     * after its estimated scene time, even when inference already completed.
     */
    @Synchronized
    fun select(
        nowNanos: Long,
        currentGeneration: Long?,
        displayedSceneTimeNanos: Long = nowNanos,
        maxAgeNanos: Long = 100_000_000L,
    ): LocalObservation? {
        if (currentGeneration == null || generation != currentGeneration || nowNanos < settledAtNanos) return null
        return observations.lastOrNull {
            it.sceneTimeNanos >= settledAtNanos && it.sceneTimeNanos <= displayedSceneTimeNanos &&
                it.isFreshAt(nowNanos, maxAgeNanos)
        }
    }

    /**
     * Finds the frame closest to the scene on screen when a round was fired, for phones whose model finishes later.
     *
     * The preview trails the real scene by about [displayDelayNanos]. The frame must lie within [toleranceNanos] of
     * that displayed scene and can never be newer than the round. The wait ends at [deadlineNanos] after firing.
     * A rapid pan, pause or preview change before the decision cancels the target.
     */
    @Synchronized
    fun match(
        firedAtNanos: Long,
        firedGeneration: Long,
        nowNanos: Long,
        displayDelayNanos: Long = 80_000_000L,
        toleranceNanos: Long = 100_000_000L,
        deadlineNanos: Long = 500_000_000L,
    ): ShotMatch {
        if (firedAtNanos <= invalidatedThroughNanos || firedAtNanos < settledAtNanos) return ShotMatch.Missed
        if (generation?.let { it != firedGeneration } == true) return ShotMatch.Missed
        val displayed = firedAtNanos - displayDelayNanos
        // Frames finish in capture order, so nothing closer can follow the first one at or after the displayed scene.
        val decided = observations.any { it.sceneTimeNanos >= displayed && it.completedAtNanos <= nowNanos }
        if (!decided && nowNanos - firedAtNanos < deadlineNanos) return ShotMatch.Waiting
        return observations.filter {
            it.completedAtNanos <= nowNanos && it.sceneTimeNanos in settledAtNanos..firedAtNanos &&
                abs(it.sceneTimeNanos - displayed) <= toleranceNanos
        }.minByOrNull { abs(it.sceneTimeNanos - displayed) }?.let(ShotMatch::Found) ?: ShotMatch.Missed
    }

    /**
     * Finds the frame closest to a grenade's blast. A player has one grenade per life, so a phone that skips frames
     * may use one that is further away than a round allows, and also one from shortly after the blast.
     */
    fun matchBlast(atNanos: Long, currentGeneration: Long, nowNanos: Long): ShotMatch = match(
        atNanos + BLAST_WINDOW_NANOS, currentGeneration, nowNanos,
        displayDelayNanos = BLAST_WINDOW_NANOS + 80_000_000L,
        toleranceNanos = BLAST_WINDOW_NANOS,
        deadlineNanos = BLAST_DECISION_NANOS - BLAST_WINDOW_NANOS,
    )

    /** Also excludes in-flight observations captured before disposal or pause. */
    @Synchronized
    fun invalidate(atNanos: Long) {
        require(atNanos >= 0)
        invalidatedThroughNanos = maxOf(invalidatedThroughNanos, atNanos)
        observations.clear()
        generation = null
    }

    /** The motion source decides when a pan is rapid. Require a new post-settle scene. */
    @Synchronized
    fun markRapidMotion(atNanos: Long, settleNanos: Long = 150_000_000L) {
        require(atNanos >= 0 && settleNanos in 0..(Long.MAX_VALUE - atNanos))
        settledAtNanos = maxOf(settledAtNanos, atNanos + settleNanos)
    }
}

/** Radius of the in-game spread ring relative to the shorter viewport dimension. */
const val SHOTGUN_VIEWPORT_RADIUS = 0.085

private val spreadOffsets = listOf(
    Point(1.0, 0.0), Point(-1.0, 0.0), Point(0.0, 1.0), Point(0.0, -1.0),
    Point(0.7, 0.7), Point(0.7, -0.7), Point(-0.7, 0.7), Point(-0.7, -0.7),
)

/** A center hit or two outer samples on the same target are enough for one game hit. */
fun shotgunSpreadHits(radius: Double, targetAt: (Double, Double) -> Boolean): Boolean =
    targetAt(0.0, 0.0) ||
        spreadOffsets.count { targetAt(it.x * radius, it.y * radius) } >= 2

fun assessReticle(
    observation: LocalObservation?,
    at: Point,
    nowNanos: Long,
    currentGeneration: Long,
    maxAgeNanos: Long = 100_000_000L,
    shotgunSpread: Boolean = false,
): ReticleResult {
    if (observation == null || observation.transformGeneration != currentGeneration ||
        !observation.isFreshAt(nowNanos, maxAgeNanos)
    ) return ReticleResult.STALE
    val person = observation.personAt(at)
    if (person != null) {
        return if (person in observation.strangers) ReticleResult.OTHER_PERSON else ReticleResult.VISIBLE_PERSON
    }
    if (shotgunSpread) {
        val radius = minOf(observation.previewWidth, observation.previewHeight) * SHOTGUN_VIEWPORT_RADIUS
        val struck = spreadOffsets.mapNotNull { offset ->
            observation.personAt(Point(at.x + offset.x * radius, at.y + offset.y * radius))
        }.filterNot { it in observation.strangers }.groupingBy { it }.eachCount()
        if (struck.size == 1 && struck.values.single() >= 2) return ReticleResult.VISIBLE_PERSON
    }
    return ReticleResult.NO_TARGET
}

/** Judges a round on its matched frame. [ObservationRing.match] has already checked the frame's age. */
fun assessShot(match: ShotMatch, firedGeneration: Long, shotgunSpread: Boolean = false): ReticleResult {
    val frame = (match as? ShotMatch.Found)?.observation ?: return ReticleResult.STALE
    val center = Point(frame.previewWidth / 2.0, frame.previewHeight / 2.0)
    return assessReticle(frame, center, frame.completedAtNanos, firedGeneration, maxAgeNanos = Long.MAX_VALUE, shotgunSpread = shotgunSpread)
}

/** The blast is decided this long after it at the latest. The authority accepts the report for one second. */
const val BLAST_DECISION_NANOS = 750_000_000L
private const val BLAST_WINDOW_NANOS = 400_000_000L

/** Radius of a grenade's blast around the crosshair, relative to the shorter viewport dimension. */
const val BLAST_VIEWPORT_RADIUS = 0.3

/**
 * Judges a grenade on the frame of its blast. The opponent is hit when enough of them shows inside the blast circle.
 * Someone who hides behind furniture in time is safe, and one exposed hand is not enough.
 */
fun assessBlast(match: ShotMatch): ReticleResult {
    val frame = (match as? ShotMatch.Found)?.observation ?: return ReticleResult.STALE
    val step = minOf(frame.previewWidth, frame.previewHeight) * BLAST_VIEWPORT_RADIUS / BLAST_STEPS
    val seen = mutableMapOf<Int, Int>()
    for (y in -BLAST_STEPS..BLAST_STEPS) for (x in -BLAST_STEPS..BLAST_STEPS) {
        if (x * x + y * y > BLAST_STEPS * BLAST_STEPS) continue
        val person = frame.personAt(Point(frame.previewWidth / 2.0 + x * step, frame.previewHeight / 2.0 + y * step))
        if (person != null) seen[person] = (seen[person] ?: 0) + 1
    }
    val caught = seen.filterValues { it >= 3 }.keys
    return when {
        caught.isEmpty() -> ReticleResult.NO_TARGET
        frame.strangers.containsAll(caught) -> ReticleResult.OTHER_PERSON
        else -> ReticleResult.VISIBLE_PERSON
    }
}

private const val BLAST_STEPS = 6

data class GroupReticleAssessment(val result: ReticleResult, val maskIndex: Int? = null)

fun assessGroupReticle(
    observation: LocalObservation?,
    at: Point,
    nowNanos: Long,
    currentGeneration: Long,
    maxAgeNanos: Long = 100_000_000L,
): GroupReticleAssessment {
    if (observation == null || observation.transformGeneration != currentGeneration ||
        !observation.isFreshAt(nowNanos, maxAgeNanos)
    ) return GroupReticleAssessment(ReticleResult.STALE)
    val person = observation.personAt(at) ?: return GroupReticleAssessment(ReticleResult.NO_TARGET)
    return GroupReticleAssessment(ReticleResult.VISIBLE_PERSON, person)
}

private fun maskSupportsReticle(
    observation: LocalObservation,
    mask: PersonMask,
    transform: PixelTransform,
    at: Point,
): Boolean {
    val centerX = transform.xx * at.x + transform.xy * at.y + transform.offsetX
    val centerY = transform.yx * at.x + transform.yy * at.y + transform.offsetY
    if (!centerX.isFinite() || !centerY.isFinite() ||
        !mask.contains(floor(centerX).toInt(), floor(centerY).toInt())
    ) return false
    val radius = minOf(observation.previewWidth, observation.previewHeight) * 0.005
    val radiusInMask = radius * maxOf(
        hypot(transform.xx, transform.yx), hypot(transform.xy, transform.yy),
    )
    val samples = ceil(radiusInMask).toInt().coerceIn(1, 8)
    var inside = 0
    var total = 0
    for (y in -samples..samples) for (x in -samples..samples) {
        if (x * x + y * y > samples * samples) continue
        total++
        val px = at.x + x * radius / samples
        val py = at.y + y * radius / samples
        if (observation.inPreview(px, py)) {
            val mx = transform.xx * px + transform.xy * py + transform.offsetX
            val my = transform.yx * px + transform.yy * py + transform.offsetY
            if (mx.isFinite() && my.isFinite() &&
                mask.contains(floor(mx).toInt(), floor(my).toInt())
            ) inside++
        }
    }
    return inside * 100 >= total * 60
}
