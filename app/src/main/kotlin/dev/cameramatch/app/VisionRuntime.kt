package dev.cameramatch.app

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.cameramatch.vision.PersonModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Owns the camera model for the whole app. Opening it takes long enough to notice, so it is opened once in the
 * background and stays ready while the player moves between practice and matches.
 *
 * The model opens, runs and closes on [executor] only. This way it cannot close in the middle of a frame.
 */
internal object VisionRuntime {
    val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "alt-reality-vision").apply { isDaemon = true }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var model: PersonModel? = null

    /** The model if it is open already. */
    fun current(): PersonModel? = model

    /** Opens the model in the background, so that the first camera screen does not wait for it. */
    fun prewarm(context: Context) = ensureReady(context) {}

    /** Opens the model if needed and reports it on the main thread. A failed attempt is tried again next time. */
    fun ensureReady(context: Context, onResult: (Result<PersonModel>) -> Unit) {
        val assets = context.applicationContext.assets
        val nativePacking = !(BuildConfig.DEBUG && context is Activity &&
            context.intent.getBooleanExtra("benchmark_kotlin_yuv", false))
        executor.execute {
            val result = runCatching { model ?: PersonModel.open(assets, nativePacking).also { model = it } }
                .onFailure { Log.e("VisionRuntime", "The camera model did not open", it) }
            main.post { onResult(result) }
        }
    }

    /** Frees the model's memory while the app is in the background. */
    fun release() = executor.execute {
        model?.close()
        model = null
    }
}
