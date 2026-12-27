package dev.cameramatch.camera

import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.camera.view.transform.OutputTransform
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** Owns the analysis and preview use cases for one PreviewView. Create and close on the main thread. */
@OptIn(markerClass = [TransformExperimental::class, ExperimentalCamera2Interop::class])
class CameraSession @MainThread constructor(
    private val preview: PreviewView,
    private val owner: LifecycleOwner,
    private val onStatus: (CameraStatus) -> Unit,
    // The owner closes a supplied worker after releasing thread-affine GPU resources.
    analysisWorker: ExecutorService? = null,
    private val onFrame: (CameraFrame) -> Unit,
) : AutoCloseable, View.OnAttachStateChangeListener {
    private val ownsExecutor = analysisWorker == null
    private val executor = analysisWorker ?: Executors.newSingleThreadExecutor()
    private val sourceTransform = ImageProxyTransformFactory()
    private var provider: ProcessCameraProvider? = null
    private var binding: Binding? = null
    private var closed = false
    private var failed = false
    private var status: CameraStatus? = null
    private var frameId = 0L
    private var zoom = 1f
    private var viewportDirty = true
    private var cachedViewport: ViewportKey? = null
    private val windowLocation = IntArray(2)
    private val referencePoints = FloatArray(6)
    private val updatedPoints = FloatArray(6)
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        viewportDirty = true
    }
    private val updatePreview = ViewTreeObserver.OnPreDrawListener {
        bindIfReady()
        refreshTarget()
        true
    }
    private val streamObserver = Observer<PreviewView.StreamState> {
        viewportDirty = true
        refreshTarget()
    }
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> {
                viewportDirty = true
                bindIfReady()
                refreshTarget()
            }
            Lifecycle.Event.ON_STOP -> {
                unbind()
                if (!failed) updateStatus(CameraStatus.Starting)
            }
            Lifecycle.Event.ON_DESTROY -> close()
            else -> Unit
        }
    }

    @Volatile
    private var activeBinding = 0L

    @Volatile
    private var timestampDomain = CameraTimestampDomain.UNKNOWN

    @Volatile
    private var target: Target? = null

    /** Null while the preview is unavailable; observations from a prior generation are stale. */
    val previewGeneration: Long? get() = target?.generation

    init {
        checkMainThread()
        preview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        preview.scaleType = PreviewView.ScaleType.FILL_CENTER
        owner.lifecycle.addObserver(lifecycleObserver)
        preview.addOnAttachStateChangeListener(this)
        preview.previewStreamState.observe(owner, streamObserver)
        if (preview.isAttachedToWindow) onViewAttachedToWindow(preview)
        updateStatus(CameraStatus.Starting)

        val future = ProcessCameraProvider.getInstance(preview.context)
        future.addListener({
            if (!closed) {
                try {
                    provider = future.get()
                    bindIfReady()
                } catch (failure: Exception) {
                    fail(failure.cause?.javaClass?.simpleName ?: failure.javaClass.simpleName)
                }
            }
        }, preview.context.mainExecutor)
    }

    override fun onViewAttachedToWindow(view: View) {
        viewportDirty = true
        preview.addOnLayoutChangeListener(layoutListener)
        preview.viewTreeObserver.addOnPreDrawListener(updatePreview)
        bindIfReady()
    }

    override fun onViewDetachedFromWindow(view: View) {
        preview.removeOnLayoutChangeListener(layoutListener)
        if (preview.viewTreeObserver.isAlive) preview.viewTreeObserver.removeOnPreDrawListener(updatePreview)
        unbind()
        if (!failed) updateStatus(CameraStatus.Starting)
    }

    /** Magnifies the preview and the analysed frames together. The centre of the picture stays where it is. */
    @MainThread
    fun zoomTo(ratio: Float) {
        checkMainThread()
        if (zoom == ratio) return
        zoom = ratio
        applyZoom()
    }

    private fun applyZoom() {
        val camera = binding?.camera ?: return
        val limits = camera.cameraInfo.zoomState.value ?: return
        camera.cameraControl.setZoomRatio(zoom.coerceIn(limits.minZoomRatio, limits.maxZoomRatio))
    }

    @MainThread
    override fun close() {
        checkMainThread()
        if (closed) return
        closed = true
        preview.removeOnAttachStateChangeListener(this)
        preview.removeOnLayoutChangeListener(layoutListener)
        if (preview.viewTreeObserver.isAlive) preview.viewTreeObserver.removeOnPreDrawListener(updatePreview)
        preview.previewStreamState.removeObserver(streamObserver)
        owner.lifecycle.removeObserver(lifecycleObserver)
        unbind()
        if (ownsExecutor) executor.shutdown()
    }

    private fun bindIfReady() {
        val service = provider ?: return
        if (closed || failed || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val display = preview.display ?: return
        val width = preview.width
        val height = preview.height
        val rotation = display.rotation
        val layoutDirection = preview.layoutDirection
        val existing = binding?.geometry
        if (existing != null &&
            existing.width == width &&
            existing.height == height &&
            existing.rotation == rotation &&
            existing.layoutDirection == layoutDirection
        ) {
            return
        }
        val viewport = preview.viewPort ?: return
        val geometry = Geometry(width, height, rotation, layoutDirection)

        unbind()
        updateStatus(CameraStatus.Starting)
        val cameraPreview = Preview.Builder()
            .setTargetRotation(geometry.rotation)
            .setTargetFrameRate(Range(30, 30))
            .setResolutionSelector(resolution(1280, 720))
            .build()
        val analysis = ImageAnalysis.Builder()
            .setTargetRotation(geometry.rotation)
            .setResolutionSelector(resolution(640, 360))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
        val bindingId = ids.incrementAndGet()
        cameraPreview.setSurfaceProvider(preview.surfaceProvider)
        analysis.setAnalyzer(executor) { image -> analyze(image, bindingId) }
        val group = UseCaseGroup.Builder().setViewPort(viewport)
            .addUseCase(cameraPreview).addUseCase(analysis).build()

        try {
            val camera = service.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group)
            val cameraInfo = Camera2CameraInfo.from(camera.cameraInfo)
            val source = cameraInfo.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
            timestampDomain = if (source == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
                CameraTimestampDomain.REALTIME
            } else {
                CameraTimestampDomain.UNKNOWN
            }
            val observer = Observer<CameraState> { state ->
                if (activeBinding == bindingId && state.error != null) {
                    target = null
                    updateStatus(CameraStatus.Failed("Camera error ${state.error?.code}"))
                }
            }
            binding = Binding(bindingId, geometry, cameraPreview, analysis, camera, observer)
            activeBinding = bindingId
            camera.cameraInfo.cameraState.observe(owner, observer)
            if (zoom != 1f) applyZoom()
        } catch (failure: RuntimeException) {
            analysis.clearAnalyzer()
            service.unbind(cameraPreview, analysis)
            fail(failure.javaClass.simpleName)
        }
    }

    private fun refreshTarget() {
        val current = binding
        if (closed || failed || current == null || current.camera.cameraInfo.cameraState.value?.error != null ||
            preview.previewStreamState.value != PreviewView.StreamState.STREAMING
        ) {
            target = null
            cachedViewport = null
            viewportDirty = true
            return
        }
        preview.getLocationInWindow(windowLocation)
        val previous = target
        val cached = cachedViewport
        if (!viewportDirty && previous != null && previous.bindingId == current.id && cached != null &&
            cached.matches(
                current.id, current.geometry.width, current.geometry.height,
                current.geometry.rotation, current.geometry.layoutDirection,
                windowLocation[0], windowLocation[1], preview.scaleX, preview.scaleY,
            )
        ) {
            return
        }
        val output = preview.outputTransform ?: run {
            target = null
            cachedViewport = null
            viewportDirty = true
            return
        }
        if (previous == null || previous.bindingId != current.id || !sameViewport(previous.output, output, current.geometry)) {
            target = Target(current.id, ids.incrementAndGet(), current.geometry, output)
        }
        cachedViewport = ViewportKey(
            current.id, current.geometry.width, current.geometry.height,
            current.geometry.rotation, current.geometry.layoutDirection,
            windowLocation[0], windowLocation[1], preview.scaleX, preview.scaleY,
        )
        viewportDirty = false
        updateStatus(CameraStatus.Streaming)
    }

    private fun sameViewport(before: OutputTransform, after: OutputTransform, geometry: Geometry): Boolean {
        val width = geometry.width.toFloat()
        val height = geometry.height.toFloat()
        referencePoints[0] = 0f
        referencePoints[1] = 0f
        referencePoints[2] = width
        referencePoints[3] = 0f
        referencePoints[4] = 0f
        referencePoints[5] = height
        referencePoints.copyInto(updatedPoints)
        CoordinateTransform(before, after).mapPoints(updatedPoints)
        for (i in referencePoints.indices) {
            if (abs(referencePoints[i] - updatedPoints[i]) >= 0.01f) return false
        }
        return true
    }

    private fun analyze(image: ImageProxy, bindingId: Long) {
        val arrival = SystemClock.elapsedRealtimeNanos()
        try {
            if (activeBinding != bindingId) return
            val crop = image.cropRect
            val transform = target?.takeIf { it.bindingId == bindingId }?.let { snapshot ->
                val matrix = Matrix()
                CoordinateTransform(sourceTransform.getOutputTransform(image), snapshot.output).transform(matrix)
                CameraPreviewTransform(snapshot.geometry.width, snapshot.geometry.height, snapshot.generation, matrix)
            }
            if (activeBinding != bindingId) return
            onFrame(
                CameraFrame(
                    id = ++frameId,
                    width = image.width,
                    height = image.height,
                    crop = CameraCrop(crop.left, crop.top, crop.right, crop.bottom),
                    rotationDegrees = image.imageInfo.rotationDegrees,
                    arrivedAtNanos = arrival,
                    capturedAtNanos = image.imageInfo.timestamp,
                    timestampDomain = timestampDomain,
                    planes = image.planes.map { CameraPlane(it.buffer.asReadOnlyBuffer(), it.rowStride, it.pixelStride) },
                    preview = transform,
                ),
            )
        } catch (failure: RuntimeException) {
            preview.context.mainExecutor.execute {
                if (activeBinding == bindingId) fail("Camera analysis failed: ${failure.javaClass.simpleName}")
            }
        } finally {
            image.close()
        }
    }

    private fun unbind() {
        activeBinding = 0L
        target = null
        cachedViewport = null
        viewportDirty = true
        val bound = binding ?: return
        binding = null
        bound.camera.cameraInfo.cameraState.removeObserver(bound.observer)
        bound.analysis.clearAnalyzer()
        provider?.unbind(bound.preview, bound.analysis)
    }

    private fun fail(reason: String) {
        failed = true
        unbind()
        updateStatus(CameraStatus.Failed(reason))
    }

    private fun updateStatus(next: CameraStatus) {
        if (!closed && status != next) {
            status = next
            onStatus(next)
        }
    }

    private data class Geometry(val width: Int, val height: Int, val rotation: Int, val layoutDirection: Int)

    private data class ViewportKey(
        val bindingId: Long,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val layoutDirection: Int,
        val windowX: Int,
        val windowY: Int,
        val scaleX: Float,
        val scaleY: Float,
    ) {
        fun matches(
            bindingId: Long,
            width: Int,
            height: Int,
            rotation: Int,
            layoutDirection: Int,
            windowX: Int,
            windowY: Int,
            scaleX: Float,
            scaleY: Float,
        ): Boolean =
            this.bindingId == bindingId &&
                this.width == width &&
                this.height == height &&
                this.rotation == rotation &&
                this.layoutDirection == layoutDirection &&
                this.windowX == windowX &&
                this.windowY == windowY &&
                this.scaleX == scaleX &&
                this.scaleY == scaleY
    }

    private data class Binding(
        val id: Long,
        val geometry: Geometry,
        val preview: Preview,
        val analysis: ImageAnalysis,
        val camera: Camera,
        val observer: Observer<CameraState>,
    )

    private data class Target(val bindingId: Long, val generation: Long, val geometry: Geometry, val output: OutputTransform)

    private companion object {
        val ids = AtomicLong()

        fun checkMainThread() {
            check(Looper.myLooper() == Looper.getMainLooper()) { "CameraSession requires the main thread" }
        }

        fun resolution(
            width: Int,
            height: Int,
            fallbackRule: Int = ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
        ): ResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy(Size(width, height), fallbackRule))
            .build()
    }
}
