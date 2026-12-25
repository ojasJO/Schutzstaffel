package dev.cameramatch.app

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.cameramatch.vision.FrameObserver
import dev.cameramatch.vision.YolactModel
import dev.cameramatch.vision.YoloNcnnModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * App-scoped single-thread owner for the verified on-device vision model.
 *
 * LiteRT's GPU delegate requires open, warm, observe, and close to run on the same thread.
 * Keeping one warmed model on this executor eliminates cold model/delegate init when the
 * user switches into Practice or Lobby while still freeing it on background memory trim.
 */
internal object VisionRuntime {
    val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "alt-reality-vision").apply { isDaemon = true }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var model: FrameObserver? = null
    @Volatile
    private var debugYolo: FrameObserver? = null
    private var warmScheduled = false

    /** Only call from [executor]. Opens via the verified contract or returns the warm instance. */
    fun getOrOpen(
        context: Context,
        allowNativePacking: Boolean = true,
        candidateSize: String? = null,
    ): FrameObserver {
        model?.let { return it }
        val appContext = context.applicationContext
        val opened = openPrimaryVisionModel(appContext, allowNativePacking, candidateSize)
        model = opened
        return opened
    }

    /** Returns the already-warmed model if available, without blocking or opening. */
    fun current(): FrameObserver? = model

    /** Starts background pre-warming once after the first UI frame renders. */
    fun prewarm(context: Context) {
        val appContext = context.applicationContext
        val allowNativePacking = if (BuildConfig.DEBUG && context is Activity) {
            !context.intent.getBooleanExtra("benchmark_kotlin_yuv", false)
        } else true
        val candidateSize = if (BuildConfig.DEBUG && context is Activity) {
            visionCandidate(context)
        } else null
        synchronized(this) {
            if (warmScheduled) return
            warmScheduled = true
        }
        executor.execute {
            runCatching { getOrOpen(appContext, allowNativePacking, candidateSize) }
                .onFailure {
                    android.util.Log.e("VisionRuntime", "Prewarm failed", it)
                    synchronized(this) { warmScheduled = false }
                }
        }
    }

    /** Ensures the model is opened on [executor] and delivers the result on the main thread. */
    fun ensureReady(context: Context, onResult: (Result<FrameObserver>) -> Unit) {
        val appContext = context.applicationContext
        val allowNativePacking = if (BuildConfig.DEBUG && context is Activity) {
            !context.intent.getBooleanExtra("benchmark_kotlin_yuv", false)
        } else true
        val candidateSize = if (BuildConfig.DEBUG && context is Activity) {
            visionCandidate(context)
        } else null
        executor.execute {
            val result = runCatching { getOrOpen(appContext, allowNativePacking, candidateSize) }
            if (result.isFailure) {
                android.util.Log.e("VisionRuntime", "ensureReady failed", result.exceptionOrNull())
                synchronized(this) { warmScheduled = false }
            }
            mainHandler.post { onResult(result) }
        }
    }

    /** Opens or reuses the debug-only YOLO26n-seg model (NCNN FP16 if built in, else external LiteRT). */
    fun openYoloDebug(context: Context, onResult: (Result<FrameObserver>) -> Unit) {
        if (!BuildConfig.DEBUG) {
            mainHandler.post { onResult(Result.failure(IllegalStateException("YOLO candidate is debug-only"))) }
            return
        }
        val appContext = context.applicationContext
        val allowNativePacking = if (context is Activity) {
            !context.intent.getBooleanExtra("benchmark_kotlin_yuv", false)
        } else true
        executor.execute {
            val result = runCatching {
                debugYolo ?: run {
                    val opened: FrameObserver = if (YoloNcnnModel.isAvailable) {
                        YoloNcnnModel.open(appContext.assets, threads = 4, allowNativePacking = allowNativePacking)
                    } else {
                        openYoloCandidate(appContext, allowNativePacking)
                    }
                    debugYolo = opened
                    opened
                }
            }
            mainHandler.post { onResult(result) }
        }
    }

    /** Closes the debug-only YOLO model on [executor] without disturbing the warm [YolactModel]. */
    fun closeYoloDebug() {
        if (!BuildConfig.DEBUG) return
        executor.execute {
            debugYolo?.close()
            debugYolo = null
        }
    }

    /** Releases the cached model/GPU delegate on the owning thread (executor remains reusable). */
    fun release() {
        synchronized(this) { warmScheduled = false }
        executor.execute {
            debugYolo?.close()
            debugYolo = null
            model?.close()
            model = null
        }
    }
}
