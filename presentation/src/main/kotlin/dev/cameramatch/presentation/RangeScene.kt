package dev.cameramatch.presentation

import android.opengl.Matrix
import com.google.android.filament.Camera
import com.google.android.filament.Viewport
import com.google.android.filament.View as FilamentView
import java.nio.ByteBuffer
import kotlin.math.atan
import kotlin.math.tan

/** Where the player looks in the virtual range and what its target does. Angles are in degrees. */
data class RangeScene(
    val yaw: Float,
    val pitch: Float,
    val targetDown: Boolean,
    val hitAtMs: Long,
    val targetX: Float = 0f,
) {
    companion object {
        const val TARGET_DISTANCE = 6f
        const val TARGET_RADIUS = 0.55f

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
        Matrix.translateM(place, 0, range.targetX, if (range.targetDown) -1.03f else 0f, -RangeScene.TARGET_DISTANCE)
        if (range.targetDown) Matrix.rotateM(place, 0, 65f, 1f, 0f, 0f)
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
