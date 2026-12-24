package dev.cameramatch.presentation

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.Matrix
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import com.google.android.filament.*
import com.google.android.filament.gltfio.*
import java.nio.ByteBuffer
import kotlin.math.sin

internal class Projector(context: Context) : TextureView(context), TextureView.SurfaceTextureListener,
    Choreographer.FrameCallback {
    var active = true
        set(value) {
            if (field == value) return
            field = value
            if (value && render != null) {
                lastFrame = 0
                clock.removeFrameCallback(this)
                clock.postFrameCallback(this)
            } else if (!value) {
                clock.removeFrameCallback(this)
            }
        }
    var left = false
    var motion = true
    var shot: Long? = null
    var fired = -1000L
    var reloadEnd = 0L
    private var render: Overlay? = null
    private var bufferWidth = 0
    private var bufferHeight = 0
    private var lastFrame = 0L
    private var lastFire = -1000L
    private var lastReload = 0L
    private var lastSide = false
    private var lastMotion = true
    private var slowFrames = 0
    private var slowUntil = 0L
    private var previousTick = 0L
    private val clock = Choreographer.getInstance()
    init {
        isOpaque = false
        surfaceTextureListener = this
    }
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) {
        configureBuffer(texture, w, h)
        val surface = Surface(texture)
        val overlay = try {
            Overlay(context, surface)
        } catch (t: Throwable) {
            surface.release()
            throw t
        }
        render = overlay
        overlay.resize(bufferWidth, bufferHeight)
        lastFrame = 0
        if (active) clock.postFrameCallback(this)
    }
    private fun configureBuffer(texture: SurfaceTexture, w: Int, h: Int) {
        // The transparent weapon occupies only one corner. Keep the HUD and
        // preview at their own resolutions on high-density screens.
        bufferWidth = w.coerceIn(1, 1024)
        bufferHeight = (h * bufferWidth / w.coerceAtLeast(1)).coerceAtLeast(1)
        texture.setDefaultBufferSize(bufferWidth, bufferHeight)
    }
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {
        configureBuffer(t, w, h)
        render?.resize(bufferWidth, bufferHeight)
        lastFrame = 0
    }
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
        clock.removeFrameCallback(this)
        render?.close()
        render = null
        return true
    }
    override fun doFrame(time: Long) {
        val overlay = render ?: return
        if (!active) return
        if (!isShown || windowVisibility != VISIBLE) {
            clock.postFrameCallback(this)
            return
        }
        val now = SystemClock.elapsedRealtime()
        val action = now - fired in 0..170 || reloadEnd > now
        val changed = lastFire != fired || lastSide != left || lastMotion != motion ||
            (lastReload > 0) != (reloadEnd > 0)
        slowFrames = (slowFrames + if (time - previousTick > 24_000_000L) 1 else -1).coerceIn(0, 8)
        if (slowFrames >= 6) slowUntil = time + 3_000_000_000L
        previousTick = time
        val interval = if (action && time >= slowUntil) 15_000_000L else 31_000_000L
        if (changed || lastFrame == 0L || (motion && time - lastFrame >= interval)) {
            if (overlay.frame(time, motion, left, fired, reloadEnd)) {
                lastFrame = time
                lastFire = fired
                lastReload = reloadEnd
                lastSide = left
                lastMotion = motion
            }
        }
        clock.postFrameCallback(this)
    }
}

private class Overlay(context: Context, private val surface: Surface) {
    init { Filament.init(); Gltfio.init() }
    private val engine = if (context.packageManager.hasSystemFeature("android.hardware.vulkan.version", 0x401000))
        Engine.create(Engine.Backend.VULKAN) else Engine.create()
    private val renderer = engine.createRenderer()
    private val scene = engine.createScene()
    private val view = engine.createView()
    private val entities = EntityManager.get()
    private val cameraId = entities.create()
    private val camera = engine.createCamera(cameraId)
    private val chain = engine.createSwapChain(surface, 1L)
    private val materials = UbershaderProvider(engine)
    private val loader = AssetLoader(engine, materials, entities)
    private val resources = ResourceLoader(engine)
    private val model = checkNotNull(loader.createAsset(ByteBuffer.wrap(context.assets.open("projector.glb").use { it.readBytes() })))
    private val animation: Animator
    private val transform = FloatArray(16)
    init {
        resources.loadResources(model)
        animation = model.instance.animator
        model.releaseSourceData()
        scene.addEntities(model.entities)
        view.scene = scene
        view.camera = camera
        view.blendMode = View.BlendMode.TRANSLUCENT
        view.isPostProcessingEnabled = false
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clear = true
            clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        }
    }
    fun resize(w: Int, h: Int) {
        view.viewport = Viewport(0, 0, w, h)
        camera.setProjection(57.0, w.toDouble() / h, 0.05, 10.0, Camera.Fov.VERTICAL)
    }
    fun frame(time: Long, motion: Boolean, left: Boolean, fired: Long, reloadEnd: Long): Boolean {
        if (!renderer.beginFrame(chain, time)) return false
        val now = SystemClock.elapsedRealtime()
        val age = (now - fired) / 1000f
        val reload = ((reloadEnd - now) / 1000f).coerceIn(0f, 2f)
        val side = if (left) -1f else 1f
        val tilt = if (motion) sin(reload * 1.5707963f) else 0f
        Matrix.setIdentityM(transform, 0)
        Matrix.translateM(transform, 0, 0.26f * side, -0.33f - tilt * 0.04f, -0.92f)
        Matrix.rotateM(transform, 0, side * 17f, 0f, 1f, 0f)
        Matrix.rotateM(transform, 0, 10f, 1f, 0f, 0f)
        Matrix.rotateM(transform, 0, side * tilt * 35f, 0f, 0f, 1f)
        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(model.root), transform)
        animation.applyAnimation(0, if (motion) (now % 2000) / 1000f else 0f)
        animation.applyAnimation(2, if (motion) 2f - reload else 0f)
        if (motion && age in 0f..0.16f) animation.applyAnimation(1, age)
        animation.updateBoneMatrices()
        renderer.render(view)
        renderer.endFrame()
        return true
    }
    fun close() {
        scene.removeEntities(model.entities)
        loader.destroyAsset(model)
        resources.destroy()
        loader.destroy()
        materials.destroyMaterials()
        materials.destroy()
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyRenderer(renderer)
        engine.destroyCameraComponent(cameraId)
        entities.destroy(cameraId)
        engine.destroySwapChain(chain)
        engine.flushAndWait()
        engine.destroy()
        surface.release()
    }
}
