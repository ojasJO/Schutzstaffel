package dev.cameramatch.presentation

import android.opengl.Matrix
import com.google.android.filament.Camera
import com.google.android.filament.Viewport
import com.google.android.filament.View as FilamentView
import java.nio.ByteBuffer
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tan

/** Where the player looks in the virtual range and what its target does. Angles are in degrees. */
data class RangeScene(
    val yaw: Float,
    val pitch: Float,
    val targetDown: Boolean,
    val hitAtMs: Long,
    val targetX: Float = 0f,
    val downAtMs: Long = -1_000L,
    val respawnAtMs: Long = -1_000L,
) {
    companion object {
        const val TARGET_DISTANCE = 6f
        const val TARGET_RADIUS = 0.55f
        const val VERTICAL_FOV = HAND_FOV

        fun targetPlaneOffset(viewportFraction: Double, zoom: Float): Double =
            2 * TARGET_DISTANCE * tan(Math.toRadians(HAND_FOV / 2)) * viewportFraction / zoom
    }
}

/** The room of the virtual range with its drone. It has its own camera, so a sight can zoom the room but not the gun. */
internal class TrainingRoom(private val studio: Studio) {
    private val engine = studio.engine
    private val scene = engine.createScene()
    private val cameraId = studio.entities.create()
    private val camera = engine.createCamera(cameraId)
    val view: FilamentView = engine.createView()
    private var walls: Piece? = null
    private var target: Piece? = null
    private var entered = false
    private var closed = false
    private var clips = emptyMap<String, Int>()
    private var aspect = 1.0
    private val look = FloatArray(16)
    private val place = FloatArray(16)

    init {
        view.scene = scene
        view.camera = camera
        view.blendMode = FilamentView.BlendMode.OPAQUE
        // The room's light is painted on. It needs no effects.
        view.isPostProcessingEnabled = false
        view.setShadowingEnabled(false)
        Studio.reader.execute {
            fun bytes(path: String) = ByteBuffer.wrap(studio.assets.open(path).use { it.readBytes() })
            val room = bytes("environments/training_bay.glb")
            val drone = bytes("targets/eye_drone.glb")
            Studio.post {
                if (closed) return@post
                // The room has no textures, and an empty background load would never report that it finished.
                walls = Piece(studio, room, wait = true)
                target = Piece(studio, drone, wait = false).also { piece ->
                    val animator = piece.asset.instance.animator
                    clips = (0 until animator.animationCount).associateBy(animator::getAnimationName)
                }
            }
        }
    }

    fun resize(w: Int, h: Int) {
        aspect = w.toDouble() / h
        view.viewport = Viewport(0, 0, w, h)
    }

    private fun enter(): Boolean {
        val pieces = listOf(walls ?: return false, target ?: return false)
        if (!entered && pieces.count { !it.ready() } == 0) {
            pieces.forEach { scene.addEntities(it.asset.entities) }
            entered = true
        }
        return entered
    }

    fun pose(range: RangeScene, zoom: Float, motion: Boolean, now: Long) {
        val fov = 2 * Math.toDegrees(atan(tan(Math.toRadians(HAND_FOV / 2)) / zoom))
        camera.setProjection(fov, aspect, 0.05, 32.0, Camera.Fov.VERTICAL)
        Matrix.setIdentityM(look, 0)
        Matrix.rotateM(look, 0, -range.yaw, 0f, 1f, 0f)
        Matrix.rotateM(look, 0, range.pitch, 1f, 0f, 0f)
        camera.setModelMatrix(look)
        if (!enter()) return

        val drone = checkNotNull(target).asset
        val animator = drone.instance.animator
        val hitAge = now - range.hitAtMs
        val clip = if (motion && hitAge in 0..420) "Hit" else "Idle"
        clips[clip]?.let {
            val length = animator.getAnimationDuration(it)
            val seconds = when {
                !motion || length <= 0f -> 0f
                clip == "Hit" -> (hitAge / 1000f).coerceAtMost(length)
                else -> (now % 10_000) / 1000f % length
            }
            animator.applyAnimation(it, seconds)
        }
        animator.updateBoneMatrices()
        Matrix.setIdentityM(place, 0)
        var targetY = if (range.targetDown) -1.03f else 0f
        var targetZ = -RangeScene.TARGET_DISTANCE
        var tiltX = if (range.targetDown) 65f else 0f
        if (motion) {
            if (range.targetDown) {
                val downAge = now - range.downAtMs
                if (downAge in 0..260) {
                    val t = downAge / 260f
                    val fall = t * t * (3f - 2f * t)
                    val settle = sin(t * Math.PI).toFloat() * 0.06f
                    targetY = -1.03f * fall - settle
                    tiltX = 65f * fall + settle * 40f
                }
            } else {
                val respawnAge = now - range.respawnAtMs
                if (respawnAge in 0..280) {
                    val t = respawnAge / 280f
                    // Re-entry eases near the hit volume once the target is live again.
                    val c = 1.35f
                    val u = t - 1f
                    val rise = 1f + (c + 1f) * u * u * u + c * u * u
                    targetY = -0.12f * (1f - rise)
                    tiltX = 12f * (1f - rise)
                } else {
                    // Subtle hover keeps the drone alive without drifting outside TARGET_RADIUS.
                    targetY += 0.025f * sin(now * 2.0 * Math.PI / 2400.0).toFloat()
                }
                if (hitAge in 0..320) {
                    val k = exp(-hitAge / 95.0).toFloat() * sin(hitAge * Math.PI / 160.0).toFloat().coerceAtLeast(0f)
                    targetZ += 0.14f * k
                    targetY -= 0.05f * k
                    tiltX -= 11f * k
                }
            }
        }
        Matrix.translateM(place, 0, range.targetX, targetY, targetZ)
        if (tiltX != 0f) Matrix.rotateM(place, 0, tiltX, 1f, 0f, 0f)
        val transforms = engine.transformManager
        transforms.setTransform(transforms.getInstance(drone.root), place)
    }

    fun close() {
        closed = true
        for (piece in listOfNotNull(walls, target)) {
            if (entered) scene.removeEntities(piece.asset.entities)
            piece.destroy()
        }
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraId)
        studio.entities.destroy(cameraId)
    }
}
