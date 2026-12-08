package dev.analogforest

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*

/**
 * Draws the visible part of the gunshot scene into the HDR scene target: blood and the bullet hole on the wall,
 * plaster chips on the floor, dust clouds and motes in the air, the muzzle flash sprite. All sprites come from
 * assets/effects/ (CC0), see FxAssets. The flash light itself is applied by the building shader (uFlashPos/uFlashCol).
 */
class FxRenderer(private val ctx: Context) {
    /** Light state shared with the main renderer, so effects are lit by the same torch. */
    class Light(
        val cosOuter: Float, val cosInner: Float, val intensity: Float, val hdr: Float,
        val view: FloatArray, val vp: FloatArray, val flashVp: FloatArray,
    )

    private class Dyn(val floats: Int) {
        val fb: FloatBuffer = ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        var vbo = 0
        fun init() {
            val a = IntArray(1)
            GLES20.glGenBuffers(1, a, 0)
            vbo = a[0]
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, floats * 4, null, GLES20.GL_STREAM_DRAW)
        }
        fun upload(a: FloatArray, n: Int) {
            if (n <= 0) return
            fb.clear(); fb.put(a, 0, n); fb.position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, n * 4, fb)
        }
    }

    private lateinit var pShard: Prog
    private lateinit var pCloud: Prog
    private lateinit var pMote: Prog
    private lateinit var pFlash: Prog
    private lateinit var pDecal: Prog

    private var quadVbo = 0
    private var decalVao = 0
    private lateinit var bigDyn: Dyn
    private lateinit var smallDyn: Dyn
    private lateinit var cloudDyn: Dyn
    private lateinit var moteDyn: Dyn
    private lateinit var flashDyn: Dyn
    private var bigVao = 0
    private var smallVao = 0
    private var cloudVao = 0
    private var moteVao = 0
    private var flashVao = 0

    private var texDebris = 0; private var norDebris = 0
    private var texFlakes = 0; private var norFlakes = 0
    private var texClouds = 0
    private var texDust = 0
    private var texFlash = 0
    private var texHole = 0
    private var texSplatter = 0
    private var texSpray = 0
    private var texSplatterW = 1; private var texSplatterH = 1
    private var texSprayW = 1; private var texSprayH = 1
    private var texHoleW = 1; private var texHoleH = 1

    private val bigBuf = FloatArray(GunshotScene.BIG * 12)
    private val smallBuf = FloatArray(GunshotScene.SMALL * 12)
    private val cloudBuf = FloatArray(GunshotScene.CLOUDS * 8)
    private val moteBuf = FloatArray(GunshotScene.MOTES * 8)
    private val flashBuf = FloatArray(8)

    /** Must run on the GL thread after the context exists. */
    fun init() {
        pShard = Prog(Shaders.VS_FX, Shaders.FS_FX, "#define MODE_SHARD 1")
        pCloud = Prog(Shaders.VS_FX, Shaders.FS_FX, "#define MODE_CLOUD 1")
        pMote = Prog(Shaders.VS_FX, Shaders.FS_FX, "#define MODE_MOTE 1")
        pFlash = Prog(Shaders.VS_FX, Shaders.FS_FX, "#define MODE_FLASH 1")
        pDecal = Prog(Shaders.VS_FX, Shaders.FS_FX, "#define MODE_DECAL 1")
        for (p in listOf(pShard, pCloud, pMote, pFlash, pDecal)) { p.use(); p.i("uTex", 0); p.i("uNor", 1); p.i("uFlashSh", 8) }

        val a = IntArray(1)
        GLES20.glGenBuffers(1, a, 0)
        quadVbo = a[0]
        val q = floatArrayOf(-0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, q.size * 4, floatBuf(q), GLES20.GL_STATIC_DRAW)

        GLES30.glGenVertexArrays(1, a, 0); decalVao = a[0]
        GLES30.glBindVertexArray(decalVao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, 0)
        GLES30.glBindVertexArray(0)

        bigDyn = Dyn(bigBuf.size).also { it.init() }
        smallDyn = Dyn(smallBuf.size).also { it.init() }
        cloudDyn = Dyn(cloudBuf.size).also { it.init() }
        moteDyn = Dyn(moteBuf.size).also { it.init() }
        flashDyn = Dyn(flashBuf.size).also { it.init() }
        bigVao = makeVao(bigDyn, 48, 3)
        smallVao = makeVao(smallDyn, 48, 3)
        cloudVao = makeVao(cloudDyn, 32, 2)
        moteVao = makeVao(moteDyn, 32, 2)
        flashVao = makeVao(flashDyn, 32, 2)

        loadTextures()
    }

    private fun makeVao(d: Dyn, stride: Int, attribs: Int): Int {
        val a = IntArray(1)
        GLES30.glGenVertexArrays(1, a, 0)
        GLES30.glBindVertexArray(a[0])
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, d.vbo)
        for (k in 0 until attribs) {
            GLES20.glEnableVertexAttribArray(1 + k)
            GLES20.glVertexAttribPointer(1 + k, 4, GLES20.GL_FLOAT, false, stride, k * 16)
            GLES30.glVertexAttribDivisor(1 + k, 1)
        }
        GLES30.glBindVertexArray(0)
        return a[0]
    }

    private fun tex(unit: Int, id: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
    }

    private fun load(name: String, srgb: Boolean = true): Pair<Int, Img>? {
        val img = FxAssets.rgba(ctx, name) ?: return null
        if (srgb) FxAssets.bleed(img)
        return Pair(Textures.upload(img, srgb), img)
    }

    private fun clamp(id: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun loadTextures() {
        load("plaster/plaster_debris.png")?.let { texDebris = it.first; clamp(texDebris) }
        load("plaster/plaster_debris_normal.png", false)?.let { norDebris = it.first; clamp(norDebris) }
        load("plaster/plaster_flakes.png")?.let { texFlakes = it.first; clamp(texFlakes) }
        load("plaster/plaster_flakes_normal.png", false)?.let { norFlakes = it.first; clamp(norFlakes) }
        load("dust/dust_particle.png")?.let { texDust = it.first; clamp(texDust) }
        load("muzzle/muzzle_flash_sheet.png")?.let { texFlash = it.first; clamp(texFlash) }
        load("bullet/bullet_hole_01.png")?.let { texHole = it.first; texHoleW = it.second.w; texHoleH = it.second.h; clamp(texHole) }
        load("blood/blood_splatter_01.png")?.let { texSplatter = it.first; texSplatterW = it.second.w; texSplatterH = it.second.h; clamp(texSplatter) }
        load("blood/blood_spray_01.png")?.let { texSpray = it.first; texSprayW = it.second.w; texSprayH = it.second.h; clamp(texSpray) }
        // the three dust clouds go into one 2x2 atlas (cell 3 stays empty)
        val c = (1..3).mapNotNull { FxAssets.rgba(ctx, "dust/dust_cloud_0$it.png")?.let { im -> FxAssets.bleed(im) } }
        if (c.size == 3 && c.all { it.w == 512 && it.h == 512 }) {
            val atlas = ByteArray(1024 * 1024 * 4)
            for ((k, im) in c.withIndex()) {
                val ox = (k % 2) * 512; val oy = (k / 2) * 512
                for (y in 0 until 512) System.arraycopy(im.px, y * 512 * 4, atlas, ((oy + y) * 1024 + ox) * 4, 512 * 4)
            }
            texClouds = Textures.upload(Img(1024, 1024, atlas), true)
            clamp(texClouds)
        }
    }

    private fun common(p: Prog, g: Game, l: Light, sc: GunshotScene) {
        p.use()
        val bs = CameraMath.basis(g.fx, g.fy, g.fz, g.roll)
        p.mat("uVP", l.vp)
        p.mat("uFlashVP", l.flashVp)
        p.f3("uCam", g.ex, g.ey, g.ez)
        p.f3("uCamRight", bs[0], bs[1], bs[2])
        p.f3("uCamUp", bs[3], bs[4], bs[5])
        p.f3("uLightPos", g.lx, g.ly, g.lz)
        p.f3("uLightDir", g.ldx, g.ldy, g.ldz)
        val li = l.intensity
        p.f3("uLightCol", 1.0f * li, 0.80f * li, 0.55f * li)
        p.f("uCosOuter", l.cosOuter); p.f("uCosInner", l.cosInner)
        p.f("uHdr", l.hdr)
        p.f("uMoon", 0.006f)
        p.f("uTime", g.time)
        p.f("uAge", sc.age)
        val fl = sc.flash * FLASH_POWER
        p.f3("uFlashPos", sc.muzzle.x, sc.muzzle.y, sc.muzzle.z)
        p.f3("uFlashCol", 1.0f * fl, 0.82f * fl, 0.55f * fl)
    }

    /** Draws everything the shot leaves in the room. Call with the scene FBO bound, after the building and the foliage. */
    fun draw(g: Game, l: Light) {
        val sc = g.gunshot
        if (!sc.fired) return
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        drawDecals(g, l, sc)
        drawShards(g, l, sc)
        drawAir(g, l, sc)
        GLES30.glBindVertexArray(0)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
    }

    private fun drawDecals(g: Game, l: Light, sc: GunshotScene) {
        if (texSpray == 0 && texSplatter == 0 && texHole == 0) return
        val b = g.world.building
        val right = b.worldDir(-1f, 0f, 0f)       // looking at the back wall from the door, screen right is local -x
        val up = V3(0f, 1f, 0f)
        val n = sc.wallNormal
        val c = sc.impact
        common(pDecal, g, l, sc)
        pDecal.f3("uDR", right.x, right.y, right.z)
        pDecal.f3("uDU", up.x, up.y, up.z)
        pDecal.f3("uDN", n.x, n.y, n.z)
        pDecal.f("uGrow", smoothstep(0f, 0.09f, sc.age))
        GLES30.glBindVertexArray(decalVao)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glPolygonOffset(-1f, -2f)

        fun decal(tex: Int, w: Int, h: Int, ox: Float, oy: Float, sx: Float, sy: Float, off: Float, rough: Float, spec: Float, tint: Float) {
            if (tex == 0) return
            tex(0, tex)
            pDecal.f("uDrip", 0f)
            pDecal.f3("uDC", c.x + right.x * ox + n.x * off, c.y + oy, c.z + right.z * ox + n.z * off)
            pDecal.f2("uDS", sx, sy)
            pDecal.f2("uTexel", 1f / w, 1f / h)
            pDecal.f("uRough", rough); pDecal.f("uSpec", spec); pDecal.f("uTint", tint)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        // big fine spray first, then the heavy splatter, the hole on top
        decal(texSpray, texSprayW, texSprayH, 0.05f, c.y - 0.05f, 1.7f, 1.7f * texSprayH / texSprayW, 0.004f, 0.38f, 5f, 0.9f)
        decal(texSplatter, texSplatterW, texSplatterH, -0.02f, c.y + 0.02f, 0.62f, 0.62f, 0.006f, 0.3f, 6f, 1f)
        decal(texHole, texHoleW, texHoleH, 0f, c.y, 0.2f, 0.2f, 0.008f, 0.92f, 0f, 1f)

        // runs of blood going down the plaster for several seconds
        pDecal.f("uDrip", 1f)
        pDecal.f("uRough", 0.12f); pDecal.f("uSpec", 7f); pDecal.f("uTint", 1f)
        tex(0, if (texSplatter != 0) texSplatter else texSpray)
        for (d in DRIPS) {
            val len = d[3]
            val top = c.y + d[1]
            pDecal.f3("uDC", c.x + right.x * d[0] + n.x * 0.007f, top - len * 0.5f, c.z + right.z * d[0] + n.z * 0.007f)
            pDecal.f2("uDS", d[2], len)
            pDecal.f("uDripLen", len); pDecal.f("uDripW", d[2]); pDecal.f("uDripDelay", d[4]); pDecal.f("uDripSeed", d[5])
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
    }

    private fun drawShards(g: Game, l: Light, sc: GunshotScene) {
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        if (texDebris != 0) {
            common(pShard, g, l, sc)
            pShard.f("uGrid", 4f)
            tex(0, texDebris); tex(1, norDebris)
            val n = sc.shardData(bigBuf, true)
            bigDyn.upload(bigBuf, n * 12)
            GLES30.glBindVertexArray(bigVao)
            if (n > 0) GLES30.glDrawArraysInstanced(GLES20.GL_TRIANGLE_STRIP, 0, 4, n)
        }
        if (texFlakes != 0) {
            common(pShard, g, l, sc)
            pShard.f("uGrid", 8f)
            tex(0, texFlakes); tex(1, norFlakes)
            val n = sc.shardData(smallBuf, false)
            smallDyn.upload(smallBuf, n * 12)
            GLES30.glBindVertexArray(smallVao)
            if (n > 0) GLES30.glDrawArraysInstanced(GLES20.GL_TRIANGLE_STRIP, 0, 4, n)
        }
    }

    private fun drawAir(g: Game, l: Light, sc: GunshotScene) {
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glDepthMask(false)
        // dust clouds: normal alpha, sorted back to front by the simulation
        if (texClouds != 0 && sc.dustAlive()) {
            val n = sc.cloudData(cloudBuf, g.ex, g.ey, g.ez)
            if (n > 0) {
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                common(pCloud, g, l, sc)
                pCloud.f("uGrid", 2f)
                tex(0, texClouds)
                cloudDyn.upload(cloudBuf, n * 8)
                GLES30.glBindVertexArray(cloudVao)
                GLES30.glDrawArraysInstanced(GLES20.GL_TRIANGLE_STRIP, 0, 4, n)
            }
        }
        // motes and the muzzle flash: additive
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
        if (texDust != 0 && sc.dustAlive()) {
            val n = sc.moteData(moteBuf)
            if (n > 0) {
                common(pMote, g, l, sc)
                tex(0, texDust)
                moteDyn.upload(moteBuf, n * 8)
                GLES30.glBindVertexArray(moteVao)
                GLES30.glDrawArraysInstanced(GLES20.GL_TRIANGLE_STRIP, 0, 4, n)
            }
        }
        if (texFlash != 0 && sc.flash > 0.01f) {
            flashBuf[0] = sc.muzzle.x; flashBuf[1] = sc.muzzle.y; flashBuf[2] = sc.muzzle.z; flashBuf[3] = 1.5f
            flashBuf[4] = sc.muzzleFrame * 1.7f; flashBuf[5] = sc.flash; flashBuf[6] = sc.muzzleFrame.toFloat(); flashBuf[7] = 0f
            common(pFlash, g, l, sc)
            pFlash.f("uGrid", 4f)
            tex(0, texFlash)
            flashDyn.upload(flashBuf, 8)
            GLES30.glBindVertexArray(flashVao)
            GLES30.glDrawArraysInstanced(GLES20.GL_TRIANGLE_STRIP, 0, 4, 1)
        }
    }

    companion object {
        /** Radiance scale of the muzzle flash light: a pistol shot in a closed room is brighter than the torch beam. */
        const val FLASH_POWER = 420f

        /** Runs of blood: right offset (m), start height above the impact (m), width (m), length (m), delay (s), seed. */
        val DRIPS = arrayOf(
            floatArrayOf(-0.19f, -0.10f, 0.016f, 1.05f, 0.5f, 1f),
            floatArrayOf(-0.08f, -0.14f, 0.022f, 1.28f, 0.9f, 2f),
            floatArrayOf(0.03f, -0.08f, 0.014f, 0.82f, 0.4f, 3f),
            floatArrayOf(0.14f, -0.12f, 0.019f, 1.15f, 1.2f, 4f),
            floatArrayOf(0.26f, -0.05f, 0.012f, 0.6f, 0.7f, 5f),
        )
    }
}
