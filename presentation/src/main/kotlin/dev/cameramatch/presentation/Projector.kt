package dev.cameramatch.presentation

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import com.google.android.filament.Camera
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.View as FilamentView
import com.google.android.filament.Viewport
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/**
 * Draws a gun over whatever is behind this view, either in the player's hand or, when [showcase] is set, from the side.
 * With [training] it also draws the room of the virtual range.
 */
internal class Projector(context: Context, private val showcase: Boolean, private val training: Boolean) : TextureView(context),
    TextureView.SurfaceTextureListener, Choreographer.FrameCallback {
    var active = true
        set(value) {
            if (field == value) return
            field = value
            if (value && !showcase) raise()
            if (value && render != null) {
                lastFrame = 0
                clock.removeFrameCallback(this)
                clock.postFrameCallback(this)
            } else if (!value) {
                clock.removeFrameCallback(this)
            }
        }
    var loadout = Loadout()
        set(value) {
            if (field == value) return
            val sameGun = field.gun == value.gun
            field = value
            render?.show(value)
            if (!sameGun) raise()
        }
    var left = false
    var motion = true
    var aiming = false
    /** Degrees the player has turned the gun in the showcase. */
    var turn = 0f
    var onFirstFrame: ((Boolean) -> Unit)? = null
    private var firstFrameShown = false
    var homeShowcase = false
    var shot: Long? = null
    var fired = -1000L
    var reloadEnd = 0L
    var reloadDurationMs = RELOAD_MS
    var range: RangeScene? = null
    private var aim = 0f
    private var raised = -1000L
    private var render: Overlay? = null
    private var lastFrame = 0L
    private var lastState: Any? = null
    private var slowFrames = 0
    private var slowUntil = 0L
    private var previousTick = 0L
    private var showcaseMotionStart = 0L
    private val clock = Choreographer.getInstance()

    init {
        isOpaque = training
        surfaceTextureListener = this
    }

    /** Bring the gun up from below. Used for a new gun and after a respawn. */
    private fun raise() {
        raised = SystemClock.elapsedRealtime()
        lastFrame = 0
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) {
        val surface = Surface(texture)
        val overlay = try {
            Overlay(context, surface, showcase, training, ::raise)
        } catch (t: Throwable) {
            surface.release()
            throw t
        }
        render = overlay
        resize(overlay, texture, w, h)
        overlay.show(loadout)
        if (active) clock.postFrameCallback(this)
    }

    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {
        render?.let { resize(it, t, w, h) }
        lastFrame = 0
    }

    private fun resize(overlay: Overlay, texture: SurfaceTexture, width: Int, height: Int) {
        if (showcase) {
            // The menu composites the texture over a reticle in view coordinates.
            overlay.resize(width, height)
        } else {
            val bufferWidth = width.coerceIn(1, 1280)
            val bufferHeight = (height * bufferWidth / width.coerceAtLeast(1)).coerceAtLeast(1)
            texture.setDefaultBufferSize(bufferWidth, bufferHeight)
            overlay.resize(bufferWidth, bufferHeight)
        }
    }

    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {
        if (firstFrameShown || lastFrame == 0L) return
        firstFrameShown = true
        onFirstFrame?.invoke(true)
    }

    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
        clock.removeFrameCallback(this)
        render?.close()
        render = null
        if (firstFrameShown) onFirstFrame?.invoke(false)
        firstFrameShown = false
        lastFrame = 0L
        return true
    }

    override fun doFrame(time: Long) {
        val overlay = render ?: return
        if (!active) return
        clock.postFrameCallback(this)
        if (!isShown || windowVisibility != VISIBLE || !overlay.ready()) return
        val now = SystemClock.elapsedRealtime()
        val elapsed = if (previousTick == 0L) 0f else ((time - previousTick) / 1e6f).coerceAtMost(50f)
        val goal = if (aiming) 1f else 0f
        val moving = aim != goal
        aim = when {
            !motion -> goal
            goal > aim -> (aim + elapsed / AIM_MS).coerceAtMost(goal)
            else -> (aim - elapsed / AIM_MS).coerceAtLeast(goal)
        }
        val action = moving || now - fired in 0..(loadout.gun.cycleMs + 20) || now - raised in 0..RAISE_MS + 20 || reloadEnd > now
        val state = listOf(fired, left, motion, reloadEnd > 0, aiming, turn, homeShowcase, loadout, range)
        slowFrames = (slowFrames + if (time - previousTick > 24_000_000L) 1 else -1).coerceIn(0, 8)
        if (slowFrames >= 6) slowUntil = time + 3_000_000_000L
        previousTick = time
        // Standing still needs half the frames, which leaves more of the phone for the camera.
        val interval = if ((action || showcase || training) && time >= slowUntil) 0L else 31_000_000L
        if (moving || state != lastState || lastFrame == 0L || (motion && time - lastFrame >= interval)) {
            if (showcase && !motion) showcaseMotionStart = 0L
            if (showcase && motion && showcaseMotionStart == 0L) showcaseMotionStart = now
            val hold = Hold(motion, left, fired, reloadEnd, reloadDurationMs, raised, aim, turn, homeShowcase,
                range, now - showcaseMotionStart)
            if (overlay.frame(time, now, hold)) {
                lastFrame = time
                lastState = state
            }
        }
    }
}

/** How long the gun takes to come up to the eye. The camera's zoom and the scope picture follow the same time. */
const val AIM_MS = 170

private const val RAISE_MS = 280L

/** How much a player sees from top to bottom, in degrees. */
internal const val HAND_FOV = 57.0

/** What the player is doing with the gun in one frame. */
private class Hold(
    val motion: Boolean, val left: Boolean, val fired: Long, val reloadEnd: Long, val reloadMs: Long, val raised: Long,
    val aim: Float, val turn: Float, val homeShowcase: Boolean, val range: RangeScene?, val showcaseElapsed: Long,
)

private class Overlay(
    context: Context, private val surface: Surface, private val showcase: Boolean, training: Boolean, private val arrived: () -> Unit,
) {
    private val studio = Studio.open(context)
    private val engine = studio.engine
    private val renderer = engine.createRenderer()
    private val scene = engine.createScene()
    private val view = engine.createView()
    private val lampId = studio.entities.create()
    private val cameraId = studio.entities.create()
    private val camera = engine.createCamera(cameraId)
    private val chain = engine.createSwapChain(surface, if (training) 0L else 1L)
    private val room = if (training) TrainingRoom(studio) else null
    private var model: GunModel? = null
    private var next: GunModel? = null
    @Volatile private var ticket = 0
    private var closed = false
    private var aspect = 1f

    init {
        scene.indirectLight = studio.light
        // The studio lights the gun evenly. This lamp from the upper left gives metal its bright edges.
        val keyIntensity = when {
            showcase -> 5f
            training -> 1.65f
            else -> 2.2f
        }
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1f, if (showcase) 0.97f else 0.94f, if (showcase) 0.91f else 0.84f)
            .intensity(keyIntensity)
            .direction(0.45f, -0.75f, -0.55f).castShadows(false).build(engine, lampId)
        scene.addEntity(lampId)
        view.scene = scene
        view.camera = camera
        view.blendMode = FilamentView.BlendMode.TRANSLUCENT
        view.colorGrading = studio.grading
        view.antiAliasing = FilamentView.AntiAliasing.NONE
        view.multiSampleAntiAliasingOptions = FilamentView.MultiSampleAntiAliasingOptions().apply {
            enabled = true
            sampleCount = 4
        }
        view.dithering = FilamentView.Dithering.NONE
        view.setShadowingEnabled(false)
        camera.setExposure(1f)
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clear = true
            clearColor = doubleArrayOf(0.0, 0.0, 0.0, if (room != null) 1.0 else 0.0)
        }
    }

    fun resize(w: Int, h: Int) {
        // The viewport and swap chain must use the same pixel bounds.
        val width = w.coerceAtLeast(1)
        val height = h.coerceAtLeast(1)
        aspect = width.toFloat() / height
        view.viewport = Viewport(0, 0, width, height)
        camera.setProjection(if (showcase) SHOW_FOV else HAND_FOV, aspect.toDouble(), 0.02, 10.0, Camera.Fov.VERTICAL)
        room?.resize(w, h)
    }

    /** Loads the gun away from the screen. The previous one stays until the new one is complete. */
    fun show(loadout: Loadout) {
        val mine = ++ticket
        val current = next ?: model
        val repaint = current != null && loadout.finish != Finish.FACTORY &&
            current.loadout == loadout.copy(finish = current.loadout.finish)
        Studio.reader.execute {
            if (mine != ticket) return@execute
            val paint = if (repaint) GunFiles.paint(studio, loadout) else null
            val files = if (repaint) null else GunFiles.read(studio, loadout)
            Studio.post {
                if (closed || mine != ticket) return@post
                if (files == null) {
                    current!!.repaint(loadout, paint!!)
                } else {
                    next?.destroy()
                    next = GunModel(studio, loadout, files, staged = showcase && model == null)
                }
            }
        }
    }

    fun ready(): Boolean {
        val fresh = next ?: return model != null
        if (fresh.ready()) {
            val old = model
            old?.leave(scene)
            fresh.enter(scene)
            model = fresh
            next = null
            old?.destroy()
            if ((!showcase && old == null) || (old != null && old.loadout.gun != fresh.loadout.gun)) arrived()
        }
        return model != null
    }

    fun frame(time: Long, now: Long, hold: Hold): Boolean {
        val gun = model ?: return false
        if (!renderer.beginFrame(chain, time)) return false
        // Idle returns every part to rest, so a reload cancelled by death leaves nothing behind. Aiming holds it still.
        gun.play("Idle", if (hold.motion && !showcase && hold.aim == 0f) now % 2000 else 0)
        if (hold.motion) {
            // The deadline comes from the authority, and the clip is stretched to the gun's own reload time.
            // Reload clips hold still while the last shot's recoil ends.
            if (hold.reloadEnd > now && gun.loadout.gun != Gun.SHOTGUN) {
                gun.play("Reload", (hold.reloadMs - (hold.reloadEnd - now)).coerceAtLeast(0) * RELOAD_MS / hold.reloadMs)
            }
            val elapsed = now - hold.fired
            val kick = if (gun.loadout.gun == Gun.SMG) elapsed * 2 else elapsed
            if (kick in 0..FIRE_MS) gun.play("Fire", kick)
        }
        val low = if (hold.motion) (1f - (now - hold.raised) / RAISE_MS.toFloat()).coerceIn(0f, 1f) else 0f
        if (showcase) {
            val drift = if (hold.motion) {
                val sweep = if (hold.homeShowcase) 24f else 7f
                val period = if (hold.homeShowcase) 16_000 else 9_000
                sweep * sin(hold.showcaseElapsed % period / period.toDouble() * 2 * Math.PI).toFloat()
            } else 0f
            val half = tan(Math.toRadians(SHOW_FOV / 2)).toFloat()
            // Every gun leaves room for a silencer, so fitting one does not move the picture.
            val distance = max((gun.halfLength + SILENCER) * 1.03f / (half * aspect), gun.halfHeight * 1.25f / half) + 0.05f
            gun.present(hold.turn + drift - 40f * low * low, 6f, distance * (1f + 0.35f * low * low))
        } else {
            val eased = hold.aim * hold.aim * (3 - 2 * hold.aim)
            // Behind a 3x scope the eye sees only the scope picture, which the app draws. Lower the gun out of it.
            val scoped = if (gun.loadout.sight == Sight.SCOPE && hold.aim > 0.9f) 1f else 0f
            val weapon = gun.loadout.gun
            val sinceShot = now - hold.fired
            val cycle = when {
                !hold.motion -> 0f
                sinceShot in FIRE_MS..weapon.cycleMs && weapon.cycleMs > FIRE_MS ->
                    sin(Math.PI * (sinceShot - FIRE_MS) / (weapon.cycleMs - FIRE_MS)).toFloat() *
                        if (weapon == Gun.SHOTGUN) 0.10f else 0.14f
                weapon == Gun.SHOTGUN && hold.reloadEnd > now ->
                    sin(Math.PI * (1.0 - (hold.reloadEnd - now).toDouble() / hold.reloadMs).coerceIn(0.0, 1.0)).toFloat() * 0.15f
                else -> 0f
            }
            gun.hold(eased, 0.28f * low * low + scoped + cycle, hold.left)
            if (room != null && hold.range != null) {
                room.pose(hold.range, 1f + (gun.loadout.sight.zoom - 1f) * eased, hold.motion, now)
                renderer.render(room.view)
            }
        }
        renderer.render(view)
        renderer.endFrame()
        return true
    }

    fun close() {
        closed = true
        ticket++
        model?.let {
            it.leave(scene)
            it.destroy()
        }
        next?.destroy()
        room?.close()
        engine.destroyEntity(lampId)
        studio.entities.destroy(lampId)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyRenderer(renderer)
        engine.destroyCameraComponent(cameraId)
        studio.entities.destroy(cameraId)
        engine.destroySwapChain(chain)
        engine.flushAndWait()
        surface.release()
        Studio.leave()
    }

    private companion object {
        const val SHOW_FOV = 24.0
        const val SILENCER = 0.16f
    }
}
