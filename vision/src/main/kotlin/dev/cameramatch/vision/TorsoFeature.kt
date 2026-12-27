package dev.cameramatch.vision

import kotlin.math.sqrt

private const val LightBins = 5
private const val ColorBins = 8

/**
 * How the clothes on a torso share out over brightness, red-green and blue-yellow.
 * It exists only in memory and has no wire or storage form.
 */
class TorsoFeature internal constructor(private val shares: FloatArray) {
    private val roots = FloatArray(shares.size) { sqrt(shares[it]) }

    /** 0 for the same colours and 1 for nothing in common. */
    internal fun distanceTo(other: TorsoFeature): Double {
        var common = 0.0
        for (i in roots.indices) common += roots[i] * other.roots[i]
        return (1 - common).coerceAtLeast(0.0)
    }

    companion object {
        internal fun average(features: List<TorsoFeature>): TorsoFeature {
            val mean = FloatArray(LightBins * ColorBins * ColorBins)
            for (feature in features) for (i in mean.indices) mean[i] += feature.shares[i] / features.size
            return TorsoFeature(mean)
        }
    }
}

/**
 * Samples the middle of the visible torso, below the face.
 * Pixel access uses mask coordinates and packed RGB values (0x00RRGGBB).
 * Return null from the callback for pixels outside the camera crop.
 */
fun torsoFeature(mask: PersonMask, colorAt: (x: Int, y: Int) -> Int?): TorsoFeature? {
    val bounds = mask.bounds ?: return null
    if (bounds.width < 8 || bounds.height < 16) return null
    val left = (bounds.left + bounds.width * 0.25).toInt()
    val right = (bounds.left + bounds.width * 0.75).toInt()
    val top = (bounds.top + bounds.height * 0.25).toInt()
    val bottom = (bounds.top + bounds.height * 0.60).toInt()
    val shares = FloatArray(LightBins * ColorBins * ColorBins)
    var samples = 0
    for (y in top until bottom) for (x in left until right) {
        if (!mask.contains(x, y)) continue
        addColor(colorAt(x, y) ?: continue, shares)
        samples++
    }
    if (samples < 24 || samples < (bottom - top) * (right - left) * 0.45) return null
    for (i in shares.indices) shares[i] /= samples.toFloat()
    return TorsoFeature(shares)
}

/** Spreads each pixel over its neighbouring bins, so a small change of light moves only a small share. */
private fun addColor(rgb: Int, shares: FloatArray) {
    val red = (rgb ushr 16 and 0xff) / 255f
    val green = (rgb ushr 8 and 0xff) / 255f
    val blue = (rgb and 0xff) / 255f
    val light = ((red + green + blue) / 3 * 4).coerceIn(0f, LightBins - 1.001f)
    val redGreen = ((red - green) * 10 + 3.5f).coerceIn(0f, ColorBins - 1.001f)
    val blueYellow = (((red + green) / 2 - blue) * 10 + 3.5f).coerceIn(0f, ColorBins - 1.001f)
    val a = light.toInt()
    val b = redGreen.toInt()
    val c = blueYellow.toInt()
    for (i in 0..1) for (j in 0..1) for (k in 0..1) {
        val share = (if (i == 1) light - a else 1 - (light - a)) *
            (if (j == 1) redGreen - b else 1 - (redGreen - b)) *
            (if (k == 1) blueYellow - c else 1 - (blueYellow - c))
        shares[((a + i) * ColorBins + b + j) * ColorBins + c + k] += share
    }
}
