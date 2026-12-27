package dev.analogforest

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import fpvlight.MaterialRules
import fpvlight.SceneLighting

/**
 * GPU side of an imported GLB model: one GpuMesh per chunk, one texture per embedded image.
 * Everything is created once at start-up; draw() does no allocation.
 */
class GlbRender private constructor(
    private val chunks: List<GlbChunk>,
    private val meshes: List<GpuMesh>,
    private val tex: IntArray
) {
    /**
     * Lit pass: base colour (unit 0), normal map (unit 1), metallic-roughness
     * (unit 2, G=roughness B=metallic) per chunk. [contactAO] 1 darkens low
     * fragments of a vehicle towards the ground it stands on.
     */
    fun draw(p: Prog, contactAO: Float = 0f) {
        p.f("uContactAO", contactAO)
        for (i in chunks.indices) {
            val c = chunks[i]
            fun texId(img: Int) = if (img >= 0 && img < tex.size) tex[img] else 0
            val id = texId(c.image); val nId = texId(c.normalImage); val mrId = texId(c.mrImage)
            p.f3("uBaseColor", c.color[0], c.color[1], c.color[2])
            p.f("uHasTex", if (id != 0) 1f else 0f)
            p.f("uHasNor", if (nId != 0) 1f else 0f)
            p.f("uHasMR", if (mrId != 0) 1f else 0f)
            p.f("uRough", c.roughness); p.f("uMetal", c.metallic)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, nId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mrId)
            meshes[i].draw()
        }
    }

    /**
     * Flat pass for a program without textures (the first-person viewmodel). Sets only the base colour.
     * Chunks that were textured in the file have no factor of their own, so they get a steel tone
     * instead of the white that a missing factor would give; the viewmodel shader makes them metal.
     */
    fun drawFlat(p: Prog) {
        for (i in chunks.indices) {
            val c = chunks[i]
            if (c.image >= 0) p.f3("uBaseColor", TEXTURED_FALLBACK, TEXTURED_FALLBACK, TEXTURED_FALLBACK + 0.02f)
            else p.f3("uBaseColor", c.color[0], c.color[1], c.color[2])
            meshes[i].draw()
        }
    }

    fun firstTex(): Int = tex.firstOrNull { it != 0 } ?: 0

    /** Sonnet fpvlight ground pass: map chunks, chunk texture on unit 0. */
    fun drawGround(light: SceneLighting) {
        for (i in chunks.indices) {
            val c = chunks[i]
            val id = if (c.image >= 0 && c.image < tex.size) tex[c.image] else 0
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            meshes[i].draw()
        }
    }

    /** Sonnet fpvlight armor pass: MaterialRules per chunk (merged chunks have no material name). */
    fun drawArmor(light: SceneLighting) {
        for (i in chunks.indices) {
            val c = chunks[i]
            fun texId(img: Int) = if (img >= 0 && img < tex.size) tex[img] else 0
            val mat = MaterialRules.build("armor", texId(c.image), texId(c.normalImage), texId(c.mrImage),
                floatArrayOf(c.color[0], c.color[1], c.color[2], 1f), c.roughness, c.metallic,
                "OPAQUE", 0f, 1f)
            light.setMaterial(mat)
            meshes[i].draw()
        }
    }

    /** Geometry only, for the shadow pass (the program already holds the light matrix). */
    fun drawGeometry() {
        for (m in meshes) m.draw()
    }

    companion object {
        /** Base colour for textured chunks in the flat pass: a cool steel tone, read as metal by the shader. */
        const val TEXTURED_FALLBACK = 0.32f

        /**
         * Loads and uploads the model. Returns null and logs when the asset cannot be read or parsed,
         * so a broken model never stops the game.
         * @param textures false skips decoding the embedded images (keeps memory down for small props
         * drawn with [drawFlat]).
         * @param prepare transforms the parsed model before chunking (skin baking, primitive
         * filtering); [place] then receives the prepared model.
         */
        fun load(
            ctx: Context, path: String, textures: Boolean = true,
            prepare: (GlbModel) -> GlbModel = { it },
            place: (GlbModel) -> FloatArray
        ): GlbRender? = try {
            val bytes = ctx.assets.open(path).use { it.readBytes() }
            val model = prepare(Glb.parse(bytes))
            val chunks = GlbConvert.mergeChunks(GlbConvert.toChunks(model, place(model)))
            val tex = IntArray(model.images.size) { i ->
                if (!textures || model.images[i].isEmpty()) 0 else uploadImage(model.images[i])
            }
            GlbRender(chunks, chunks.map { GpuMesh(it.md) }, tex)
        } catch (e: Exception) {
            Log.e("GlbRender", "model $path not loaded: ${e.message}")
            null
        }

        /** Decodes PNG/JPEG on the CPU, downsamples above 2048 px, uploads with mipmaps. Returns 0 on failure. */
        private fun uploadImage(bytes: ByteArray): Int {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val big = maxOf(opts.outWidth, opts.outHeight)
            if (big <= 0) return 0
            var sample = 1
            while (big / sample > 2048) sample *= 2
            val decode = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decode) ?: return 0
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
            bmp.recycle()
            return t[0]
        }
    }
}
