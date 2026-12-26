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

internal class Projector(context: Context, private val opaque: Boolean = false) : TextureView(context), TextureView.SurfaceTextureListener,
    Choreographer.FrameCallback {
    var active = true
        set(value) {
            if (field == value) return
            field = value
            if (value) raise()
            if (value && render != null) {
                lastFrame = 0
                clock.removeFrameCallback(this)
                clock.postFrameCallback(this)
            } else if (!value) {
                clock.removeFrameCallback(this)
            }
        }
    var gun = Gun.RIFLE
        set(value) {
            if (field == value) return
            field = value
            render?.show(value)
            raise()
        }
    var left = false
    var motion = true
    var shot: Long? = null
    var fired = -1000L
    var reloadEnd = 0L
    var reloadDurationMs = RELOAD_MS
    var range: RangeScene? = null
    private var lastRange: RangeScene? = null
    private var raised = -1000L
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
        isOpaque = opaque
        surfaceTextureListener = this
    }
    /** Bring the gun up from below. Used for a new gun and after a respawn. */
    private fun raise() {
        raised = SystemClock.elapsedRealtime()
        lastFrame = 0
    }
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) {
        configureBuffer(texture, w, h)
        val surface = Surface(texture)
        val overlay = try {
            Overlay(context, surface, gun, opaque)
        } catch (t: Throwable) {
            surface.release()
            throw t
        }
        render = overlay
        overlay.resize(bufferWidth, bufferHeight)
        raise()
        if (active) clock.postFrameCallback(this)
    }
    private fun configureBuffer(texture: SurfaceTexture, w: Int, h: Int) {
        // The transparent weapon occupies only one corner. Keep the HUD and
        // preview at their own resolutions on high-density screens.
        bufferWidth = w.coerceIn(1, if (opaque) 1280 else 1024)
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
        val action = now - fired in 0..FIRE_MS + 20 || now - raised in 0..RAISE_MS + 20 || reloadEnd > now
        val changed = lastFire != fired || lastSide != left || lastMotion != motion || lastRange != range ||
            (lastReload > 0) != (reloadEnd > 0)
        slowFrames = (slowFrames + if (time - previousTick > 24_000_000L) 1 else -1).coerceIn(0, 8)
        if (slowFrames >= 6) slowUntil = time + 3_000_000_000L
        previousTick = time
        val interval = if ((action || opaque) && time >= slowUntil) 15_000_000L else 31_000_000L
        if (changed || lastFrame == 0L || (motion && time - lastFrame >= interval)) {
            if (overlay.frame(time, motion, left, fired, reloadEnd, reloadDurationMs, raised, range)) {
                lastFrame = time
                lastFire = fired
                lastReload = reloadEnd
                lastSide = left
                lastMotion = motion
                lastRange = range
            }
        }
        clock.postFrameCallback(this)
    }
}

private const val RAISE_MS = 280L

private class Overlay(private val context: Context, private val surface: Surface, gun: Gun, private val opaque: Boolean) {
    init { Filament.init(); Gltfio.init() }
    private val engine = if (context.packageManager.hasSystemFeature("android.hardware.vulkan.version", 0x401000))
        Engine.create(Engine.Backend.VULKAN) else Engine.create()
    private val renderer = engine.createRenderer()
    private val scene = engine.createScene()
    private val view = engine.createView()
    private val entities = EntityManager.get()
    private val cameraId = entities.create()
    private val camera = engine.createCamera(cameraId)
    private val chain = engine.createSwapChain(surface, if (opaque) 0L else 1L)
    private val materials = UbershaderProvider(engine)
    private val loader = AssetLoader(engine, materials, entities)
    private val resources = ResourceLoader(engine)
    private var model: FilamentAsset? = null
    private val room = if (opaque) load("environments/training_bay.glb") else null
    private val target = if (opaque) load("targets/eye_drone.glb") else null
    private val targetClips = target?.let(::animationClips).orEmpty()
    private var clips = emptyMap<String, Int>()
    private val transform = FloatArray(16)
    private val targetTransform = FloatArray(16)
    init {
        show(gun)
        view.scene = scene
        view.camera = camera
        view.blendMode = if (opaque) View.BlendMode.OPAQUE else View.BlendMode.TRANSLUCENT
        view.isPostProcessingEnabled = false
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clear = true
            clearColor = doubleArrayOf(0.0, 0.0, 0.0, if (opaque) 1.0 else 0.0)
        }
    }
    fun resize(w: Int, h: Int) {
        view.viewport = Viewport(0, 0, w, h)
        camera.setProjection(57.0, w.toDouble() / h, 0.05, if (opaque) 32.0 else 10.0, Camera.Fov.VERTICAL)
    }
    fun show(gun: Gun) {
        remove()
        model = load(gun.asset).also { clips = animationClips(it) }
    }
    private fun load(path: String): FilamentAsset {
        val bytes = context.assets.open(path).use { it.readBytes() }
        val asset = checkNotNull(loader.createAsset(ByteBuffer.wrap(bytes)))
        resources.loadResources(asset)
        asset.releaseSourceData()
        scene.addEntities(asset.entities)
        return asset
    }
    private fun animationClips(asset: FilamentAsset) =
        asset.instance.animator.let { a -> (0 until a.animationCount).associateBy(a::getAnimationName) }
    private fun remove() {
        val asset = model ?: return
        destroy(asset)
        model = null
    }
    private fun destroy(asset: FilamentAsset?) {
        if (asset == null) return
        scene.removeEntities(asset.entities)
        loader.destroyAsset(asset)
    }
    fun frame(
        time: Long, motion: Boolean, left: Boolean, fired: Long, reloadEnd: Long, reloadDurationMs: Long,
        raised: Long, range: RangeScene?,
    ): Boolean {
        val asset = model ?: return false
        if (!renderer.beginFrame(chain, time)) return false
        val now = SystemClock.elapsedRealtime()
        // Each model carries its own position. Mirrored controls also mirror the gun.
        Matrix.setIdentityM(transform, 0)
        if (range != null) {
            Matrix.rotateM(transform, 0, -range.yaw, 0f, 1f, 0f)
            Matrix.rotateM(transform, 0, range.pitch, 1f, 0f, 0f)
            camera.lookAt(0.0, 0.0, 0.0, -transform[8].toDouble(), -transform[9].toDouble(),
                -transform[10].toDouble(), 0.0, 1.0, 0.0)
            poseTarget(range, motion, now)
        }
        Matrix.scaleM(transform, 0, if (left) -1f else 1f, 1f, 1f)
        val low = if (motion) (1f - (now - raised) / RAISE_MS.toFloat()).coerceIn(0f, 1f) else 0f
        Matrix.translateM(transform, 0, 0f, -0.45f * low * low, 0f)
        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), transform)
        val animation = asset.instance.animator
        fun play(clip: String, ms: Long) = clips[clip]?.let { animation.applyAnimation(it, ms / 1000f) }
        // Idle returns every part to rest, so a reload cancelled by death leaves nothing behind.
        play("Idle", if (motion) now % 2000 else 0)
        if (motion) {
            // The deadline comes from the authority. Reload clips hold still while the last shot's recoil ends.
            if (reloadEnd > now) play("Reload", (reloadDurationMs - (reloadEnd - now)).coerceAtLeast(0) *
                RELOAD_MS / reloadDurationMs)
            if (now - fired in 0..FIRE_MS) play("Fire", now - fired)
        }
        animation.updateBoneMatrices()
        renderer.render(view)
        renderer.endFrame()
        return true
    }
    private fun poseTarget(range: RangeScene, motion: Boolean, now: Long) {
        val asset = target ?: return
        val animation = asset.instance.animator
        val hitAge = now - range.hitAtMs
        val clip = if (motion && hitAge in 0..420) "Hit" else "Idle"
        targetClips[clip]?.let {
            val duration = animation.getAnimationDuration(it)
            val seconds = when {
                !motion || duration <= 0f -> 0f
                clip == "Hit" -> (hitAge / 1000f).coerceAtMost(duration)
                else -> (now % 10_000) / 1000f % duration
            }
            animation.applyAnimation(it, seconds)
        }
        animation.updateBoneMatrices()
        Matrix.setIdentityM(targetTransform, 0)
        Matrix.translateM(targetTransform, 0, 0f, if (range.targetDown) -1.03f else 0f,
            -RangeScene.TARGET_DISTANCE)
        if (range.targetDown) Matrix.rotateM(targetTransform, 0, 65f, 1f, 0f, 0f)
        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), targetTransform)
    }
    fun close() {
        remove()
        destroy(room)
        destroy(target)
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
