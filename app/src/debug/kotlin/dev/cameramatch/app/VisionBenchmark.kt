package dev.cameramatch.app

import android.app.Instrumentation
import android.os.Bundle
import dev.cameramatch.vision.PersonModelBenchmark
import dev.cameramatch.vision.YuvPackingBenchmark

/** Explicit adb-only benchmark. No camera access or changes to gameplay. */
class VisionBenchmark : Instrumentation() {
    private lateinit var profile: String

    override fun onCreate(arguments: Bundle) {
        profile = arguments.getString("profile") ?: "4"
        start()
    }

    override fun onStart() {
        val result = runCatching {
            if (profile == "preprocess") YuvPackingBenchmark.run()
            else PersonModelBenchmark.run(targetContext.assets, profile.toInt(), targetContext.filesDir.resolve("people.bgr").readBytes())
        }
        finish(if (result.isSuccess) -1 else 0, Bundle().apply {
            putString("result", result.getOrElse { it.toString() })
        })
    }
}
