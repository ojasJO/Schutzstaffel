package dev.cameramatch.vision

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Turns the raw outputs of RTMDet-Ins into one mask per person. tools/import_rtmdet.py holds the desktop reference.
 *
 * Every cell belongs to at most one person: the one whose mask is strongest there, which is the person in front.
 * The scratch arrays make one decoder usable by one thread only.
 */
internal class PersonDecoder(width: Int, height: Int) {
    private val columns = width / Stride
    private val rows = height / Stride
    private val levels = List(3) { Level(Stride shl it, columns shr it, rows shr it) }
    val places = levels.sumOf { it.columns * it.rows }
    val maskWidth = width / CellSize
    val maskHeight = height / CellSize

    private val coarse = FloatArray(columns * rows)
    private val planes = Array(MaximumPeople) { FloatArray(maskWidth * maskHeight) }
    private val strongest = FloatArray(maskWidth * maskHeight)
    private val owner = ByteArray(maskWidth * maskHeight)
    private val kernel = FloatArray(KernelSize)

    init { require(width % 32 == 0 && height % 32 == 0 && width > 0 && height > 0) }

    private class Level(val stride: Int, val columns: Int, val rows: Int)

    private class Detection(
        val place: Int,
        val logit: Float,
        val x: Float, val y: Float, val stride: Int,
        val left: Float, val top: Float, val right: Float, val bottom: Float,
    ) {
        fun overlap(other: Detection): Float {
            val common = max(0f, min(right, other.right) - max(left, other.left)) *
                max(0f, min(bottom, other.bottom) - max(top, other.top))
            return common / ((right - left) * (bottom - top) + (other.right - other.left) * (other.bottom - other.top) - common)
        }
    }

    /** The mask cells in which a person may own something. */
    private class Region(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /**
     * @param scores one person logit for each place
     * @param reach distances from each place to the left, top, right and bottom of the box, in strides
     * @param kernels the weights of a small network that draws the mask of the person at each place
     * @param features the picture that those networks read, [FeatureSize] values for every 8 x 8 pixels
     */
    fun decode(scores: FloatArray, reach: FloatArray, kernels: FloatArray, features: FloatArray): List<PersonMask> {
        val people = select(scores, reach)
        val drawn = ArrayList<Pair<Detection, Region>>(people.size)
        for (person in people) {
            val region = Region(
                floor((person.left - Margin) / CellSize).toInt().coerceIn(0, maskWidth),
                floor((person.top - Margin) / CellSize).toInt().coerceIn(0, maskHeight),
                ceil((person.right + Margin) / CellSize).toInt().coerceIn(0, maskWidth),
                ceil((person.bottom + Margin) / CellSize).toInt().coerceIn(0, maskHeight),
            )
            if (region.right <= region.left || region.bottom <= region.top) continue
            for (i in 0 until KernelSize) kernel[i] = kernels[person.place * KernelSize + i]
            draw(person, region, features, planes[drawn.size])
            if (!repeats(drawn.size, region, drawn)) drawn.add(person to region)
        }
        return separate(drawn)
    }

    private fun select(scores: FloatArray, reach: FloatArray): List<Detection> {
        val candidates = ArrayList<Detection>()
        var place = 0
        for (level in levels) for (row in 0 until level.rows) for (column in 0 until level.columns) {
            val at = place++
            val logit = scores[at]
            if (!(logit >= MinimumLogit)) continue
            val x = (column * level.stride).toFloat()
            val y = (row * level.stride).toFloat()
            val left = x - reach[at * 4] * level.stride
            val top = y - reach[at * 4 + 1] * level.stride
            val right = x + reach[at * 4 + 2] * level.stride
            val bottom = y + reach[at * 4 + 3] * level.stride
            // Comparisons with NaN are false, so a broken box never passes.
            if (right - left > 0f && bottom - top > 0f && right - left < Float.POSITIVE_INFINITY &&
                bottom - top < Float.POSITIVE_INFINITY
            ) candidates.add(Detection(at, logit, x, y, level.stride, left, top, right, bottom))
        }
        candidates.sortByDescending(Detection::logit)
        val kept = ArrayList<Detection>()
        for (candidate in candidates) {
            if (kept.any { it.overlap(candidate) > MaximumBoxOverlap }) continue
            kept.add(candidate)
            if (kept.size == MaximumPeople) break
        }
        return kept
    }

    /** Runs the person's own three-layer network and enlarges its result to mask cells. */
    private fun draw(person: Detection, region: Region, features: FloatArray, plane: FloatArray) {
        val ratio = Stride / CellSize
        fun coarseAt(cell: Int, limit: Int) = ((cell + 0.5f) / ratio - 0.5f).coerceIn(0f, limit - 1f)
        val firstColumn = coarseAt(region.left, columns).toInt()
        val lastColumn = min(coarseAt(region.right - 1, columns).toInt() + 1, columns - 1)
        val firstRow = coarseAt(region.top, rows).toInt()
        val lastRow = min(coarseAt(region.bottom - 1, rows).toInt() + 1, rows - 1)
        val reachOfPlace = (person.stride * 8).toFloat()
        val hidden = FloatArray(HiddenSize)
        for (row in firstRow..lastRow) for (column in firstColumn..lastColumn) {
            val dx = (person.x - column * Stride) / reachOfPlace
            val dy = (person.y - row * Stride) / reachOfPlace
            val feature = (row * columns + column) * FeatureSize
            for (unit in 0 until HiddenSize) {
                val weight = unit * (FeatureSize + 2)
                var sum = kernel[FirstBias + unit] + kernel[weight] * dx + kernel[weight + 1] * dy
                for (i in 0 until FeatureSize) sum += kernel[weight + 2 + i] * features[feature + i]
                hidden[unit] = max(0f, sum)
            }
            var logit = kernel[LastBias]
            for (unit in 0 until HiddenSize) {
                var sum = kernel[SecondBias + unit]
                for (i in 0 until HiddenSize) sum += kernel[SecondWeights + unit * HiddenSize + i] * hidden[i]
                if (sum > 0f) logit += kernel[LastWeights + unit] * sum
            }
            coarse[row * columns + column] = logit
        }
        for (y in region.top until region.bottom) {
            val sourceY = coarseAt(y, rows)
            val upper = sourceY.toInt()
            val lower = min(upper + 1, rows - 1)
            val downShare = sourceY - upper
            for (x in region.left until region.right) {
                val sourceX = coarseAt(x, columns)
                val left = sourceX.toInt()
                val right = min(left + 1, columns - 1)
                val rightShare = sourceX - left
                val above = coarse[upper * columns + left] * (1 - rightShare) + coarse[upper * columns + right] * rightShare
                val below = coarse[lower * columns + left] * (1 - rightShare) + coarse[lower * columns + right] * rightShare
                plane[y * maskWidth + x] = above * (1 - downShare) + below * downShare
            }
        }
    }

    /** True when the mask is only a speck or draws somebody who already has a mask. */
    private fun repeats(index: Int, region: Region, drawn: List<Pair<Detection, Region>>): Boolean {
        val size = count(planes[index], region) { true }
        if (size < MinimumCells) return true
        return drawn.indices.any { other ->
            val (_, area) = drawn[other]
            val shared = Region(max(region.left, area.left), max(region.top, area.top),
                min(region.right, area.right), min(region.bottom, area.bottom))
            val common = count(planes[index], shared) { planes[other][it] > 0f }
            common > MaximumMaskOverlap * min(size, count(planes[other], area) { true })
        }
    }

    private inline fun count(plane: FloatArray, region: Region, also: (Int) -> Boolean): Int {
        var total = 0
        for (y in region.top until region.bottom) for (x in region.left until region.right) {
            val cell = y * maskWidth + x
            if (plane[cell] > 0f && also(cell)) total++
        }
        return total
    }

    private fun separate(drawn: List<Pair<Detection, Region>>): List<PersonMask> {
        strongest.fill(0f)
        owner.fill(-1)
        for ((index, entry) in drawn.withIndex()) {
            val region = entry.second
            val plane = planes[index]
            for (y in region.top until region.bottom) for (x in region.left until region.right) {
                val cell = y * maskWidth + x
                if (plane[cell] > strongest[cell]) {
                    strongest[cell] = plane[cell]
                    owner[cell] = index.toByte()
                }
            }
        }
        return drawn.mapIndexedNotNull { index, (person, region) ->
            val cells = BooleanArray(maskWidth * maskHeight)
            var size = 0
            for (y in region.top until region.bottom) for (x in region.left until region.right) {
                val cell = y * maskWidth + x
                if (owner[cell].toInt() == index) {
                    cells[cell] = true
                    size++
                }
            }
            if (size < MinimumCells) null
            else PersonMask.wrap(maskWidth, maskHeight, cells, 1f / (1f + exp(-person.logit)))
        }
    }

    companion object {
        const val FeatureSize = 8
        const val KernelSize = 169
        const val MaximumPeople = 16

        /** Side of one mask cell in model pixels. */
        const val CellSize = 2
        private const val Stride = 8
        private const val HiddenSize = 8
        private const val SecondWeights = HiddenSize * (FeatureSize + 2)
        private const val LastWeights = SecondWeights + HiddenSize * HiddenSize
        private const val FirstBias = LastWeights + HiddenSize
        private const val SecondBias = FirstBias + HiddenSize
        private const val LastBias = SecondBias + HiddenSize

        private const val MinimumScore = 0.3f
        private val MinimumLogit = ln(MinimumScore / (1 - MinimumScore))
        private const val MaximumBoxOverlap = 0.6f
        private const val MaximumMaskOverlap = 0.6f
        private const val MinimumCells = 12

        /** Masks may leave their box a little, because boxes are less exact than masks. */
        private const val Margin = 8f
    }
}
