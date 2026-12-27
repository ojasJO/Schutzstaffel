package dev.cameramatch.vision

import android.content.res.AssetManager
import java.nio.ByteBuffer

/** Runs the packaged model on a prepared picture. tools/phone_benchmark.py compares the result with a computer. */
object PersonModelBenchmark {
    /** @param pixels blue, green and red bytes at the model's own size */
    fun run(assets: AssetManager, threads: Int, pixels: ByteArray): String {
        val input = ByteBuffer.allocateDirect(PersonModel.Width * PersonModel.Height * 3).apply { put(pixels) }
        PersonModel.openNetwork(assets, threads).use { network ->
            val decoder = PersonDecoder(PersonModel.Width, PersonModel.Height)
            var people = emptyList<PersonMask>()
            fun times(action: () -> Unit) = List(35) {
                val start = System.nanoTime()
                action()
                (System.nanoTime() - start) / 1e6
            }.drop(5).sorted().let { "%.1f/%.1f".format(it[it.size / 2], it[it.size * 19 / 20]) }
            val inference = times { network.run(input) }
            val decoding = times { people = decoder.decode(network.scores, network.reach, network.kernels, network.features) }
            val found = people.joinToString(";") { mask ->
                "%.3f:%d".format(mask.confidence, (0 until mask.width * mask.height).count { mask.contains(it % mask.width, it / mask.width) })
            }
            return "threads=$threads people=$found inference_ms=$inference decode_ms=$decoding"
        }
    }
}
