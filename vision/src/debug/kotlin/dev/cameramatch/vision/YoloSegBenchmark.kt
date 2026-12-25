package dev.cameramatch.vision

import android.os.SystemClock
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Debug-only benchmark for external YOLO26n-seg LiteRT files (no bundled AGPL weights). */
object YoloSegBenchmark {
    private fun buffer(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    @Suppress("DEPRECATION")
    fun run(modelFile: File, fixtureFile: File, backendName: String): String {
        val model = modelFile.readBytes()
        val gpu = if (backendName == "gpu") GpuDelegate() else null
        try {
            val options = Interpreter.Options()
                .setNumThreads(if (backendName == "cpu2") 2 else 4)
                .setUseXNNPACK(true)
            when (backendName) {
                "gpu" -> options.addDelegate(requireNotNull(gpu))
                "nnapi" -> options.setUseNNAPI(true)
                "cpu2", "cpu4" -> Unit
                else -> error("Unknown YOLO profile: $backendName")
            }
            val graph = buffer(model.size).apply { put(model); rewind() }
            Interpreter(graph, options).use { runtime ->
                val inShape = runtime.getInputTensor(0).shape()
                val height = inShape[1]
                val width = inShape[2]
                val fixture = fixtureFile.readBytes()
                require(fixture.size == width * height * 3) {
                    "Expected ${width * height * 3} RGB bytes, got ${fixture.size}"
                }
                val input = buffer(width * height * 3 * Float.SIZE_BYTES)
                val t0 = runtime.getOutputTensor(0)
                val t1 = runtime.getOutputTensor(1)
                val predIdx = if (t0.shape().size == 3) 0 else 1
                val protoIdx = if (predIdx == 0) 1 else 0
                val predShape = runtime.getOutputTensor(predIdx).shape()
                val protoShape = runtime.getOutputTensor(protoIdx).shape()
                val anchors = predShape[2]
                val protoNchw = protoShape[1] == YoloSegDecoder.Coefficients
                val maskH = if (protoNchw) protoShape[2] else protoShape[1]
                val maskW = if (protoNchw) protoShape[3] else protoShape[2]
                val predBuf = buffer(runtime.getOutputTensor(predIdx).numBytes())
                val protoBuf = buffer(runtime.getOutputTensor(protoIdx).numBytes())
                val predArr = FloatArray(predShape[1] * anchors)
                val protoArr = FloatArray(maskW * maskH * YoloSegDecoder.Coefficients)
                val outputs = mapOf(predIdx to predBuf, protoIdx to protoBuf)
                var lastDecoded = DecodedPeople(emptyList(), false)

                fun fill(rgb: ByteArray?) {
                    input.clear()
                    val floats = input.asFloatBuffer()
                    if (rgb == null) {
                        for (i in 0 until width * height * 3) floats.put(0f)
                    } else {
                        for (b in rgb) floats.put((b.toInt() and 0xff) / 255f)
                    }
                    input.rewind()
                }

                fun runOnce(): Pair<Long, Long> {
                    input.rewind()
                    predBuf.rewind()
                    protoBuf.rewind()
                    val tStart = SystemClock.elapsedRealtimeNanos()
                    runtime.runForMultipleInputsOutputs(arrayOf(input), outputs)
                    val tInfer = SystemClock.elapsedRealtimeNanos()
                    predBuf.rewind(); predBuf.asFloatBuffer().get(predArr)
                    protoBuf.rewind(); protoBuf.asFloatBuffer().get(protoArr)
                    lastDecoded = YoloSegDecoder.decode(
                        predArr, anchors, protoArr, maskW, maskH, protoNchw, width, height,
                    )
                    val tDone = SystemClock.elapsedRealtimeNanos()
                    return ((tInfer - tStart) / 1_000_000) to ((tDone - tInfer) / 1_000_000)
                }

                fill(null)
                runOnce()
                val blankCount = lastDecoded.masks.size

                fill(fixture)
                repeat(2) { runOnce() }
                val samples = List(10) { runOnce() }
                val inferMs = samples.map { it.first }
                val decodeMs = samples.map { it.second }
                val masks = lastDecoded.masks
                val score = masks.firstOrNull()?.confidence ?: 0f
                val area = masks.firstOrNull()?.let { m ->
                    var count = 0
                    for (y in 0 until m.height) for (x in 0 until m.width) if (m.contains(x, y)) count++
                    count
                } ?: 0
                return "yolo-$backendName file=${modelFile.name} input=${width}x$height nchw=$protoNchw " +
                    "blankMasks=$blankCount masks=${masks.size} score=$score area=$area " +
                    "infer_ms=$inferMs decode_ms=$decodeMs"
            }
        } finally {
            gpu?.close()
        }
    }
}
