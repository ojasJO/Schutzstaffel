package dev.cameramatch.vision

import java.nio.ByteBuffer

internal object NativeNcnn {
    init { System.loadLibrary("camera_match_ncnn") }

    @JvmStatic external fun create(graph: ByteArray, weights: ByteArray, threads: Int): Long
    @JvmStatic external fun run(handle: Long, pixels: ByteBuffer, width: Int, height: Int, outputs: Array<FloatArray>): Boolean
    @JvmStatic external fun destroy(handle: Long)
}

/** Runs the RTMDet-Ins graph on the processor and holds its latest outputs. Use one instance on one thread. */
internal class PersonNetwork(
    graph: ByteArray,
    weights: ByteArray,
    private val width: Int,
    private val height: Int,
    threads: Int,
) : AutoCloseable {
    private val places = PersonDecoder(width, height).places
    val scores = FloatArray(places)
    val reach = FloatArray(places * 4)
    val kernels = FloatArray(places * PersonDecoder.KernelSize)
    val features = FloatArray(width / 8 * (height / 8) * PersonDecoder.FeatureSize)
    private val outputs = arrayOf(scores, reach, kernels, features)
    private var handle = NativeNcnn.create(graph, weights, threads)

    init { check(handle != 0L) { "NCNN cannot read the camera model" } }

    /** @param pixels 8-bit blue, green and red values in rows */
    fun run(pixels: ByteBuffer) {
        check(NativeNcnn.run(handle, pixels, width, height, outputs)) { "The camera model failed" }
    }

    override fun close() {
        NativeNcnn.destroy(handle)
        handle = 0
    }
}
