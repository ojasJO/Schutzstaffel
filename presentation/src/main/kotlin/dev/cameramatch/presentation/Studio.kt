package dev.cameramatch.presentation

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.Texture
import com.google.android.filament.ToneMapper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * The 3D engine, light and materials that every gun view shares. Starting them takes long enough to drop frames, so they
 * outlive a change of screen and close a little after the last view does. Use on the main thread only.
 */
internal class Studio private constructor(context: Context) {
    val assets = checkNotNull(context.applicationContext.assets)
    val engine: Engine = if (context.packageManager.hasSystemFeature("android.hardware.vulkan.version", 0x401000)) {
        Engine.create(Engine.Backend.VULKAN)
    } else {
        Engine.create()
    }
    val entities: EntityManager = EntityManager.get()
    private val materials = UbershaderProvider(engine)
    val loader = AssetLoader(engine, materials, entities)
    private val reflections: Texture
    val light: IndirectLight
    // This tone curve leaves ordinary colours as they are and only softens bright reflections.
    val grading: ColorGrading = ColorGrading.Builder().toneMapper(ToneMapper.PBRNeutralToneMapper()).build(engine)

    init {
        val data = ByteBuffer.wrap(assets.open("light/studio.bin").use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        val irradiance = FloatArray(27) { data.float }
        reflections = Texture.Builder().width(CUBE).height(CUBE).levels(CUBE_LEVELS)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP).format(Texture.InternalFormat.R11F_G11F_B10F).build(engine)
        for (level in 0 until CUBE_LEVELS) {
            val size = CUBE shr level
            val bytes = size * 6 * 4
            // One row of all six faces at a time. Filament 1.75 rejects taller parts of the smaller levels, because its
            // Java side halves their height a second time.
            for (row in 0 until size) {
                val part = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
                part.put(data.slice().limit(bytes) as ByteBuffer).flip()
                data.position(data.position() + bytes)
                reflections.setImage(
                    engine, level, 0, row, 0, size, 1, 6,
                    Texture.PixelBufferDescriptor(part, Texture.Format.RGB, Texture.Type.UINT_10F_11F_11F_REV),
                )
            }
        }
        light = IndirectLight.Builder().reflections(reflections).irradiance(3, irradiance).intensity(1.7f).build(engine)
    }

    private fun destroy() {
        loader.destroy()
        materials.destroyMaterials()
        materials.destroy()
        engine.destroyColorGrading(grading)
        engine.destroyIndirectLight(light)
        engine.destroyTexture(reflections)
        engine.flushAndWait()
        engine.destroy()
    }

    companion object {
        private const val CUBE = 128
        private const val CUBE_LEVELS = 6
        private const val LINGER_MS = 8_000L
        private val main = Handler(Looper.getMainLooper())
        /** Reads files and decodes pictures away from the screen. */
        val reader = Executors.newSingleThreadExecutor { Thread(it, "gun-reader") }
        private var shared: Studio? = null
        private var views = 0
        private val close = Runnable {
            shared?.destroy()
            shared = null
        }

        fun post(action: () -> Unit) = main.post(action)

        fun open(context: Context): Studio {
            Filament.init()
            Gltfio.init()
            main.removeCallbacks(close)
            val studio = shared ?: Studio(context).also { shared = it }
            views++
            return studio
        }

        fun leave() {
            if (--views == 0) main.postDelayed(close, LINGER_MS)
        }
    }
}
