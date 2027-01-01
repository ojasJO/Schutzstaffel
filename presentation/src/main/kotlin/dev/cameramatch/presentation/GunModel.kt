package dev.cameramatch.presentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.Matrix
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.android.TextureHelper
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer
import kotlin.math.atan2

/** One finish as decoded pictures. The surface holds occlusion, roughness and metal. */
internal class Paint(val color: Bitmap, val surface: Bitmap)

/** Everything a loadout needs from storage. Reading it does not touch the 3D engine. */
internal class GunFiles(val gun: ByteBuffer, val muzzle: ByteBuffer?, val sight: ByteBuffer?, val paint: Paint?) {
    companion object {
        fun read(studio: Studio, loadout: Loadout): GunFiles {
            fun bytes(path: String) = ByteBuffer.wrap(studio.assets.open(path).use { it.readBytes() })
            // The sniper rifle has its own 3x scope.
            val ownScope = loadout.gun == Gun.SNIPER && loadout.sight == Sight.SCOPE
            return GunFiles(
                bytes(loadout.gun.asset),
                loadout.muzzle.asset?.let(::bytes),
                loadout.sight.asset?.takeIf { !ownScope }?.let(::bytes),
                paint(studio, loadout),
            )
        }

        fun paint(studio: Studio, loadout: Loadout): Paint? {
            if (loadout.finish == Finish.FACTORY) return null
            val folder = "skins/${loadout.gun.name.lowercase()}"
            fun picture(name: String) = studio.assets.open("$folder/$name.jpg").use {
                checkNotNull(BitmapFactory.decodeStream(it)) { "$folder/$name.jpg is not a picture" }
            }
            return Paint(
                picture(loadout.finish.name.lowercase()),
                picture(if (loadout.finish.metal) "surface_metal" else "surface_paint"),
            )
        }
    }
}

/** A model whose textures are decoded in the background after it is created. */
internal class Piece(private val studio: Studio, bytes: ByteBuffer, wait: Boolean) {
    val asset: FilamentAsset = checkNotNull(studio.loader.createAsset(bytes)) { "Unreadable model" }
    private var resources: ResourceLoader? = ResourceLoader(studio.engine).also {
        if (wait) it.loadResources(asset) else it.asyncBeginLoad(asset)
    }
    private var loading = !wait

    fun ready(): Boolean {
        val loader = resources ?: return true
        if (loading) {
            loader.asyncUpdateLoad()
            if (loader.asyncGetLoadProgress() < 1f) return false
            loading = false
        }
        loader.destroy()
        resources = null
        asset.releaseSourceData()
        return true
    }

    fun find(name: String) = asset.getFirstEntityByName(name)

    fun destroy() {
        resources?.let {
            if (loading) it.asyncCancelLoad()
            it.destroy()
        }
        studio.loader.destroyAsset(asset)
    }
}

/** A gun with its attachments and finish. It can be drawn once [ready] has returned true. */
internal class GunModel(private val studio: Studio, var loadout: Loadout, files: GunFiles, staged: Boolean = false) {
    private val gun = Piece(studio, files.gun, wait = false)
    private var pendingMuzzle = files.muzzle.takeIf { staged }
    private var pendingSight = files.sight.takeIf { staged }
    private var muzzle = files.muzzle?.takeUnless { staged }?.let { Piece(studio, it, wait = false) }
    private var sight = files.sight?.takeUnless { staged }?.let { Piece(studio, it, wait = false) }
    private var paint = files.paint
    private val painted = mutableListOf<Texture>()
    private var assembled = false
    private var shown = intArrayOf()
    private val clips: Map<String, Int>
    private val mount = FloatArray(16)
    private val fromMount = FloatArray(16)
    private val scratch = FloatArray(16)
    private val root = FloatArray(16)

    /** The position of the eye behind the sight, relative to the mount. Null when the gun has no aiming pose. */
    private var eye: FloatArray? = null
    private val center = FloatArray(4)
    var halfLength = 0f
        private set
    var halfHeight = 0f
        private set
    private var yaw = 0f
    private var pitch = 0f

    init {
        val animator = gun.asset.instance.animator
        clips = (0 until animator.animationCount).associateBy(animator::getAnimationName)
    }

    fun ready(): Boolean {
        if (assembled) return true
        // On cold showcase entry, give Compose a frame between creating each model.
        pendingMuzzle?.let {
            muzzle = Piece(studio, it, wait = false)
            pendingMuzzle = null
            return false
        }
        pendingSight?.let {
            sight = Piece(studio, it, wait = false)
            pendingSight = null
            return false
        }
        val waiting = listOfNotNull(gun, muzzle, sight).count { !it.ready() }
        if (waiting > 0) return false
        assemble()
        assembled = true
        return true
    }

    private fun assemble() {
        val transforms = studio.engine.transformManager
        fun attach(piece: Piece?, anchor: String) {
            if (piece != null) {
                transforms.setParent(transforms.getInstance(piece.asset.root), transforms.getInstance(gun.find(anchor)))
            }
        }
        attach(muzzle, "Muzzle")
        attach(sight, "Optic")
        gun.asset.instance.animator.applyAnimation(clips.getValue("Idle"), 0f)

        fun world(entity: Int) = FloatArray(16).also { transforms.getWorldTransform(transforms.getInstance(entity), it) }
        world(gun.find("Mount")).copyInto(mount)
        Matrix.invertM(fromMount, 0, mount, 0)
        yaw = Math.toDegrees(atan2(-mount[2], mount[0]).toDouble()).toFloat()
        pitch = Math.toDegrees(atan2(-mount[9], mount[5]).toDouble()).toFloat()
        val eyeNode = sight?.find("Eye") ?: gun.find("Eye")
        if (eyeNode != 0) {
            val at = world(eyeNode)
            eye = FloatArray(4).also {
                Matrix.multiplyMV(it, 0, fromMount, 0, floatArrayOf(at[12], at[13], at[14], 1f), 0)
            }
        }
        val box = gun.asset.boundingBox
        Matrix.multiplyMV(center, 0, fromMount, 0, box.center + 1f, 0)
        halfLength = box.halfExtent[2]
        halfHeight = box.halfExtent[1]

        val hidden = buildSet {
            // A fitted sight replaces the iron sights, and the sniper rifle's own scope unless that is the choice.
            if (sight != null) add(gun.find("Irons"))
            if (loadout.sight != Sight.SCOPE) add(gun.find("Scope"))
        }
        shown = listOfNotNull(gun, muzzle, sight).flatMap { it.asset.entities.toList() }.filter { it !in hidden }.toIntArray()
        paint?.let(::coat)
        paint = null
    }

    /** Paints a finish over the gun's own colours. The factory surface needs a new model instead. */
    fun repaint(next: Loadout, pictures: Paint) {
        loadout = next
        if (assembled) coat(pictures) else paint = pictures
    }

    private fun coat(pictures: Paint) {
        val old = painted.toList()
        painted.clear()
        val sampler = TextureSampler(
            TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE,
        ).apply { anisotropy = 4f }
        fun texture(picture: Bitmap, format: Texture.InternalFormat) = Texture.Builder()
            .width(picture.width).height(picture.height).levels(32 - Integer.numberOfLeadingZeros(maxOf(picture.width, picture.height)))
            .sampler(Texture.Sampler.SAMPLER_2D).format(format)
            .usage(Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE).build(studio.engine).also {
                TextureHelper.setBitmap(studio.engine, it, 0, picture)
                it.generateMipmaps(studio.engine)
                painted += it
            }
        val color = texture(pictures.color, Texture.InternalFormat.SRGB8_A8)
        val surface = texture(pictures.surface, Texture.InternalFormat.RGBA8)
        for (material in gun.asset.instance.materialInstances) if (material.name == "Paint") {
            material.setParameter("baseColorMap", color, sampler)
            material.setParameter("baseColorFactor", 1f, 1f, 1f, 1f)
            material.setParameter("metallicRoughnessMap", surface, sampler)
            material.setParameter("occlusionMap", surface, sampler)
        }
        old.forEach(studio.engine::destroyTexture)
    }

    fun enter(scene: Scene) = scene.addEntities(shown)
    fun leave(scene: Scene) = scene.removeEntities(shown)

    fun play(clip: String, ms: Long) {
        clips[clip]?.let { gun.asset.instance.animator.applyAnimation(it, ms / 1000f) }
    }

    /**
     * Holds the gun at the hip, or with [aim] at 1 behind its sight. Mirrored controls also mirror the gun.
     * [low] lowers it out of sight, in metres.
     */
    fun hold(aim: Float, low: Float, mirrored: Boolean) {
        val at = eye
        val amount = if (at == null) 0f else aim
        Matrix.setIdentityM(root, 0)
        Matrix.scaleM(root, 0, if (mirrored) -1f else 1f, 1f, 1f)
        fun between(hip: Float, aimed: Float) = hip + (aimed - hip) * amount
        Matrix.translateM(
            root, 0,
            between(mount[12], -(at?.get(0) ?: 0f)),
            between(mount[13], -(at?.get(1) ?: 0f)) - low,
            between(mount[14], -EYE_RELIEF - (at?.get(2) ?: 0f)),
        )
        Matrix.rotateM(root, 0, yaw * (1 - amount), 0f, 1f, 0f)
        Matrix.rotateM(root, 0, pitch * (1 - amount), 1f, 0f, 0f)
        apply()
    }

    /** Shows the whole gun from the side, [distance] metres away. At a [turn] of 0 the muzzle points left. */
    fun present(turn: Float, tilt: Float, distance: Float) {
        Matrix.setIdentityM(root, 0)
        Matrix.translateM(root, 0, 0f, 0f, -distance)
        Matrix.rotateM(root, 0, tilt, 1f, 0f, 0f)
        Matrix.rotateM(root, 0, 90f + turn, 0f, 1f, 0f)
        Matrix.translateM(root, 0, -center[0], -center[1], -center[2])
        apply()
    }

    private fun apply() {
        Matrix.multiplyMM(scratch, 0, root, 0, fromMount, 0)
        val transforms = studio.engine.transformManager
        transforms.setTransform(transforms.getInstance(gun.asset.root), scratch)
    }

    fun destroy() {
        // Attachments hang from the gun, so they go first.
        muzzle?.destroy()
        sight?.destroy()
        gun.destroy()
        painted.forEach(studio.engine::destroyTexture)
    }

    private companion object {
        const val EYE_RELIEF = 0.17f
    }
}
