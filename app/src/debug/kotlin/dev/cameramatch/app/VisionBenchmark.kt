package dev.cameramatch.app

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import dev.cameramatch.vision.YoloSegBenchmark
import dev.cameramatch.vision.YuvPackingBenchmark
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Explicit adb-only benchmark. No camera access or changes to gameplay. */
class VisionBenchmark : Instrumentation() {
    private lateinit var profile: String
    private var candidate: String? = null

    override fun onCreate(arguments: Bundle) {
        profile = arguments.getString("profile") ?: "cpu2"
        candidate = arguments.getString("candidate")
        start()
    }

    override fun onStart() {
        val result = runCatching {
            when {
                profile == "preprocess" -> YuvPackingBenchmark.run()
                profile.startsWith("yolo-") -> YoloSegBenchmark.run(
                    targetContext.filesDir.resolve(candidate ?: "yolo26n-seg-320_float32.tflite"),
                    targetContext.filesDir.resolve("person_yolo.rgb"),
                    profile.removePrefix("yolo-"),
                )
                else -> measure()
            }
        }
        finish(if (result.isSuccess) -1 else 0, Bundle().apply {
            putString("result", result.getOrElse { it.toString() })
        })
    }

    private fun buffer(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    @Suppress("DEPRECATION")
    private fun measure(): String {
        val size = candidate
        val model = if (size == null) targetContext.assets.open("models/yolact-edge.tflite").use { it.readBytes() }
        else targetContext.filesDir.resolve("yolact-edge-$size.tflite").readBytes()
        val (width, height) = size?.split("x")?.map(String::toInt) ?: listOf(550, 550)
        val fixture = targetContext.filesDir.resolve("person.bgr").readBytes()
        require(fixture.size == width * height * 3)
        val input = buffer(fixture.size)
        val gpu = if (profile == "gpu") GpuDelegate() else null
        try {
            val options = Interpreter.Options().setNumThreads(if (profile == "cpu2") 2 else 4)
                .setUseXNNPACK(profile != "plain")
            when (profile) {
                "gpu" -> options.addDelegate(requireNotNull(gpu))
                "nnapi" -> options.setUseNNAPI(true)
                "cpu2", "cpu4", "plain" -> Unit
                else -> error("Unknown profile")
            }
            val graph = buffer(model.size).apply { put(model); rewind() }
            Interpreter(graph, options).use { runtime ->
                val outputs = (0..3).associateWith { buffer(runtime.getOutputTensor(it).numBytes()) }
                fun invoke(): Long {
                    input.rewind()
                    outputs.values.forEach { it.rewind() }
                    val start = SystemClock.elapsedRealtimeNanos()
                    runtime.runForMultipleInputsOutputs(arrayOf(input), outputs)
                    val elapsed = SystemClock.elapsedRealtimeNanos() - start
                    outputs.values.forEach { it.rewind() }
                    return elapsed / 1_000_000
                }
                input.put(ByteArray(fixture.size) { -128 })
                invoke()
                val anchors = runtime.getOutputTensor(0).shape()[1]
                val (_, maskHeight, maskWidth) = runtime.getOutputTensor(2).shape()
                val scores = outputs.getValue(1).asFloatBuffer()
                val blank = (0 until anchors).maxOf { scores[it] }
                input.rewind()
                input.put(fixture)
                invoke()
                val times = List(10) { invoke() }
                val best = (0 until anchors).maxBy { scores[it] }
                val boxes = outputs.getValue(0).asFloatBuffer()
                val proto = outputs.getValue(2).asFloatBuffer()
                val coeff = outputs.getValue(3).asFloatBuffer()
                // Boxes are pixels divided by 550 at every input size.
                val (left, top, right, bottom) = List(4) {
                    val (input, mask) = if (it % 2 == 0) width to maskWidth else height to maskHeight
                    (boxes[best * 4 + it] * 550 / input * mask).toInt().coerceIn(0, mask)
                }
                fun inside(x: Int, y: Int): Boolean {
                    if (x !in left until right || y !in top until bottom) return false
                    var sum = 0f
                    for (k in 0..31) sum += proto[(y * maskWidth + x) * 32 + k] * coeff[best * 32 + k]
                    return sum > 0
                }
                val area = (top until bottom).sumOf { y -> (left until right).count { x -> inside(x, y) } }
                val person = blank < .2f && (1..79).none { scores[it * anchors + best] > scores[best] }
                // The computer compares a candidate's score and area with its own run of the same model.
                val valid = person && (size != null || scores[best] >= .9f && area in 7300..8300 &&
                    inside(70, 55) && !inside(130, 5))
                return "$profile input=${width}x$height valid=$valid score=${scores[best]} area=$area blank=$blank ms=$times"
            }
        } finally {
            gpu?.close()
        }
    }
}
