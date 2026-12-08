package dev.analogforest

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.util.Random
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

class ForestRenderer(private val ctx: Context, private val game: Game) : GLSurfaceView.Renderer {

    private class Fbo(val fbo: Int, val color: Int, val depth: Int, val w: Int, val h: Int)

    // programs
    private lateinit var pTerrain: Prog
    private lateinit var pBark: Prog
    private lateinit var pFoliage: Prog
    private lateinit var pBuild: Prog
    private lateinit var pDepth: Prog
    private lateinit var pDepthI: Prog
    private lateinit var pDust: Prog
    private lateinit var pVol: Prog
    private lateinit var pPost: Prog

    // geometry
    private lateinit var terrain: GpuMesh
    private val trunkMesh = arrayOfNulls<GpuMesh>(3)
    private val leafMesh = arrayOfNulls<GpuMesh>(3)
    private lateinit var bushMesh: GpuMesh
    private val buildMesh = arrayOfNulls<GpuMesh>(Building.MATS)
    private val treeMain = arrayOfNulls<InstBuf>(3)
    private val treeShadow = arrayOfNulls<InstBuf>(3)
    private lateinit var bushMain: InstBuf
    private lateinit var bushShadow: InstBuf
    private var dustVao = 0
    private var rawSampler = 0   // plain (non-compare) view of the shadow map for the blocker search
    private var emptyVao = 0
    private val dustCount = 700
    private val drawDust = true    // soft faint motes lit by the beam, additive, shadowed by the geometry

    // textures
    private var groundA = 0; private var groundN = 0
    private var pathA = 0; private var pathN = 0
    private var barkA = 0; private var barkN = 0
    private var grassA = 0; private var grassN = 0; private var hasGrass = false
    private var leafTex = 0
    // building materials (albedo+rough, normal) indexed by Building.MAT_*, plus mold
    private val buildA = IntArray(Building.MATS); private val buildN = IntArray(Building.MATS)
    private var moldA = 0; private var moldN = 0
    private var plaster2A = 0; private var plaster2N = 0
    private val moldAmount = floatArrayOf(0.75f, 1.0f, 0.55f, 0.0f, 0.45f, 0.0f, 0.0f)
    private val matScale = floatArrayOf(0.5f, 0.5f, 0.6f, 0.7f, 0.45f, 1.0f, 1.0f)

    // targets
    private var sceneFbo: Fbo? = null
    private var volFbo: Fbo? = null
    private var shadowFbo: Fbo? = null
    private var flashFbo: Fbo? = null          // muzzle flash depth map, rendered once at the shot
    private val flashView = FloatArray(16); private val flashProj = FloatArray(16); private val flashVp = FloatArray(16)
    private var flashShadowDone = false
    private val lastLvp = FloatArray(16)       // light matrix of the last shadow-map render
    private var lastShadowFrame = -100
    private var overlay: Overlay? = null
    private lateinit var fx: FxRenderer
    private var hdr = true
    private var hdrScale = 1f
    private var sw = 0; private var sh = 0; private var vw = 0; private var vh = 0
    private var screenW = 1; private var screenH = 1

    // matrices
    private val view = FloatArray(16); private val proj = FloatArray(16)
    private val vp = FloatArray(16); private val invVp = FloatArray(16)
    private val lview = FloatArray(16); private val lproj = FloatArray(16)
    private val lvp = FloatArray(16)

    private var lastNs = 0L
    private var frame = 0

    // look constants
    private val outerDeg = 11f
    private val innerDeg = 7f   // hotspot width, see beamProfile()
    private val cosOuter = cos(Math.toRadians(outerDeg.toDouble())).toFloat()
    private val cosInner = cos(Math.toRadians(innerDeg.toDouble())).toFloat()
    private val fogDensity = 0.03f
    private val lightPower = 118f
    private val shadowSize = Shaders.SHADOW_SIZE

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Textures.init()
        val w = game.world

        pTerrain = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define MODE_TERRAIN 1")
        pBark = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define INSTANCED 1\n#define MODE_BARK 1")
        pFoliage = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define INSTANCED 1\n#define MODE_FOLIAGE 1")
        pBuild = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define MODE_BUILDING 1")
        pDepth = Prog(Shaders.VS_SCENE, Shaders.FS_DEPTH, "")
        pDepthI = Prog(Shaders.VS_SCENE, Shaders.FS_DEPTH, "#define INSTANCED 1")
        pDust = Prog(Shaders.VS_DUST, Shaders.FS_DUST)
        pVol = Prog(Shaders.VS_FULL, Shaders.FS_VOL)
        pPost = Prog(Shaders.VS_FULL, Shaders.FS_POST)

        for (p in listOf(pTerrain, pBark, pFoliage, pBuild)) {
            p.use()
            p.i("uAlbA", 0); p.i("uNorA", 1); p.i("uAlbB", 2); p.i("uNorB", 3); p.i("uShadow", 4); p.i("uAlbC", 5); p.i("uNorC", 6); p.i("uShadowRaw", 7); p.i("uFlashSh", 8)
        }
        for (p in listOf(pDepth, pDepthI)) { p.use(); p.i("uAlpha", 0) }
        pDust.use(); pDust.i("uShadow", 4)
        pVol.use(); pVol.i("uDepth", 0); pVol.i("uShadow", 1)
        pPost.use(); pPost.i("uScene", 0); pPost.i("uDepth", 1); pPost.i("uVol", 2); pPost.i("uOverlay", 3)

        terrain = GpuMesh(Meshes.terrain(w))
        for (v in 0 until 3) {
            val (bark, leaf) = Meshes.tree(100 + v * 7, v == 2)
            trunkMesh[v] = GpuMesh(bark)
            leafMesh[v] = if (leaf.isEmpty()) null else GpuMesh(leaf)
            val cnt = w.trees.count { it.variant == v }
            treeMain[v] = InstBuf(cnt)
            treeShadow[v] = InstBuf(cnt)
        }
        bushMesh = GpuMesh(Meshes.bush())
        bushMain = InstBuf(w.bushes.size)
        bushShadow = InstBuf(w.bushes.size)
        for (m in 0 until Building.MATS) {
            val md = w.building.meshes[m]
            buildMesh[m] = if (md.isEmpty()) null else GpuMesh(md)
        }

        val g = Textures.pbr(ctx, "ground", 0); groundA = g.first; groundN = g.second
        val pth = Textures.pbr(ctx, "path", 1); pathA = pth.first; pathN = pth.second
        val b = Textures.pbr(ctx, "bark", 2); barkA = b.first; barkN = b.second
        leafTex = Textures.leaf()
        if (Textures.exists(ctx, "grass")) { val gr = Textures.pbr(ctx, "grass", 0); grassA = gr.first; grassN = gr.second; hasGrass = true }
        val names = arrayOf("concrete", "plaster", "wood", "metal", "floor", "glass", "web")
        val fallbackKind = intArrayOf(3, 4, 5, 6, 3, 6, 6)   // procedural stand-ins when a Poly Haven set is missing
        for (m in 0 until Building.MATS) {
            if (m == Building.MAT_GLASS || m == Building.MAT_WEB) { buildA[m] = buildA[Building.MAT_METAL]; buildN[m] = buildN[Building.MAT_METAL]; continue }
            val t = Textures.pbr(ctx, names[m], fallbackKind[m]); buildA[m] = t.first; buildN[m] = t.second
        }
        val mo = Textures.pbr(ctx, "mold", 7); moldA = mo.first; moldN = mo.second
        val p2 = Textures.pbr(ctx, "plaster2", 4); plaster2A = p2.first; plaster2N = p2.second

        // dust
        val r = Random(3)
        val seeds = FloatArray(dustCount * 4) { r.nextFloat() }
        val a = IntArray(1)
        GLES30.glGenVertexArrays(1, a, 0); dustVao = a[0]
        GLES30.glBindVertexArray(dustVao)
        val vb = IntArray(1); GLES20.glGenBuffers(1, vb, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vb[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, seeds.size * 4, floatBuf(seeds), GLES20.GL_STATIC_DRAW)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 4, GLES20.GL_FLOAT, false, 16, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glGenVertexArrays(1, a, 0); emptyVao = a[0]

        shadowFbo = makeShadow(shadowSize)
        flashFbo = makeShadow(Shaders.FLASH_SHADOW_SIZE)
        val sm = IntArray(1)
        GLES30.glGenSamplers(1, sm, 0); rawSampler = sm[0]
        GLES30.glSamplerParameteri(rawSampler, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES30.glSamplerParameteri(rawSampler, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES30.glSamplerParameteri(rawSampler, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES30.glSamplerParameteri(rawSampler, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES30.glSamplerParameteri(rawSampler, GLES30.GL_TEXTURE_COMPARE_MODE, GLES20.GL_NONE)
        fx = FxRenderer(ctx).also { it.init() }
        lastNs = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenW = width; screenH = height
        sw = ((width * 0.75f).toInt() and 1.inv()).coerceAtLeast(2)
        sh = ((height * 0.75f).toInt() and 1.inv()).coerceAtLeast(2)
        vw = (sw / 3).coerceAtLeast(2)
        vh = (sh / 3).coerceAtLeast(2)
        sceneFbo = makeFbo(sw, sh, true, true)
        if (sceneFbo == null) { hdr = false; sceneFbo = makeFbo(sw, sh, false, true) } else hdr = true
        hdrScale = if (hdr) 1f else 0.25f
        volFbo = makeFbo(vw, vh, hdr, false)
        val ow = 1280
        val oh = (1280f * height / width).toInt().coerceAtLeast(64)
        overlay = Overlay(ow, oh).also { it.init() }
    }

    private fun tex(unit: Int, id: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
    }

    private fun makeFbo(w: Int, h: Int, hdrFmt: Boolean, withDepth: Boolean): Fbo? {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        val color = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, color)
        if (hdrFmt) {
            GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        } else {
            GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        var depth = 0
        if (withDepth) {
            GLES20.glGenTextures(1, t, 0)
            depth = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depth)
            GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, w, h, 0, GLES20.GL_DEPTH_COMPONENT, GLES20.GL_UNSIGNED_INT, null)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        val f = IntArray(1)
        GLES20.glGenFramebuffers(1, f, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, color, 0)
        if (withDepth) GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_TEXTURE_2D, depth, 0)
        val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (!ok) {
            GLES20.glDeleteFramebuffers(1, f, 0)
            GLES20.glDeleteTextures(1, intArrayOf(color), 0)
            if (withDepth) GLES20.glDeleteTextures(1, intArrayOf(depth), 0)
            return null
        }
        return Fbo(f[0], color, depth, w, h)
    }

    private fun makeShadow(size: Int): Fbo {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        val depth = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depth)
        GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, size, size, 0, GLES20.GL_DEPTH_COMPONENT, GLES20.GL_UNSIGNED_INT, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES20.GL_LEQUAL)
        val f = IntArray(1)
        GLES20.glGenFramebuffers(1, f, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_TEXTURE_2D, depth, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES20.GL_NONE), 0)
        GLES30.glReadBuffer(GLES20.GL_NONE)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return Fbo(f[0], 0, depth, size, size)
    }

    private fun computeMatrices() {
        val fx = game.fx; val fy = game.fy; val fz = game.fz
        // right = f x worldUp, up = right x f (was up x f, which put the camera upside down: issue #7)
        val bs = CameraMath.basis(fx, fy, fz, game.roll)
        val ux2 = bs[3]; val uy2 = bs[4]; val uz2 = bs[5]
        Matrix.setLookAtM(view, 0, game.ex, game.ey, game.ez, game.ex + fx, game.ey + fy, game.ez + fz, ux2, uy2, uz2)
        Matrix.perspectiveM(proj, 0, 52f, screenW.toFloat() / screenH, 0.1f, 120f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        Matrix.invertM(invVp, 0, vp, 0)

        val lux = if (abs(game.ldy) > 0.95f) 1f else 0f
        val luy = if (abs(game.ldy) > 0.95f) 0f else 1f
        Matrix.setLookAtM(lview, 0, game.lx, game.ly, game.lz, game.lx + game.ldx, game.ly + game.ldy, game.lz + game.ldz, lux, luy, 0f)
        Matrix.perspectiveM(lproj, 0, outerDeg * 2f + 4f, 1f, 0.25f, 60f)
        Matrix.multiplyMM(lvp, 0, lproj, 0, lview, 0)
    }

    private fun buildInstances() {
        val w = game.world
        for (v in 0 until 3) { treeMain[v]!!.begin(); treeShadow[v]!!.begin() }
        bushMain.begin(); bushShadow.begin()
        val ex = game.ex; val ez = game.ez
        var fhx = game.fx; var fhz = game.fz
        val fl = sqrt(fhx * fhx + fhz * fhz).coerceAtLeast(1e-4f)
        fhx /= fl; fhz /= fl
        val lit = game.lightLevel > 0.01f
        val lx = game.lx; val ly = game.ly; val lz = game.lz
        val ld = floatArrayOf(game.ldx, game.ldy, game.ldz)

        fun shadowTest(x: Float, y: Float, z: Float, tall: Float): Boolean {
            if (!lit) return false
            val dx = x - lx; val dy = y + tall - ly; val dz = z - lz
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            if (d < 3f) return true
            if (d > 55f) return false
            val cosA = (dx * ld[0] + dy * ld[1] + dz * ld[2]) / d
            val lim = cos(min(3.0f, Math.toRadians(outerDeg.toDouble()).toFloat() + 0.3f + 6f / d))
            return cosA > lim
        }

        for (t in w.trees) {
            val dx = t.x - ex; val dz = t.z - ez
            val d2 = dx * dx + dz * dz
            if (d2 > 55f * 55f) continue
            if (d2 < 100f || dx * fhx + dz * fhz > -4f) treeMain[t.variant]!!.add(t.x, t.y, t.z, t.rot, t.scale, t.seed)
            if (shadowTest(t.x, t.y, t.z, 5f * t.scale)) treeShadow[t.variant]!!.add(t.x, t.y, t.z, t.rot, t.scale, t.seed)
        }
        for (b in w.bushes) {
            val dx = b.x - ex; val dz = b.z - ez
            val d2 = dx * dx + dz * dz
            if (d2 > 45f * 45f) continue
            if (d2 < 64f || dx * fhx + dz * fhz > -3f) bushMain.add(b.x, b.y, b.z, b.rot, b.scale, b.seed)
            if (shadowTest(b.x, b.y, b.z, 0.5f)) bushShadow.add(b.x, b.y, b.z, b.rot, b.scale, b.seed)
        }
        for (v in 0 until 3) { treeMain[v]!!.upload(); treeShadow[v]!!.upload() }
        bushMain.upload(); bushShadow.upload()
    }

    private fun lightUniforms(p: Prog) {
        val li = game.lightLevel * lightPower
        val gs = game.gunshot
        val fl = gs.flash * FxRenderer.FLASH_POWER
        p.f3("uFlashPos", gs.muzzle.x, gs.muzzle.y, gs.muzzle.z)
        p.f3("uFlashCol", 1.0f * fl, 0.82f * fl, 0.55f * fl)
        p.mat("uLightVP", lvp)
        p.f3("uCam", game.ex, game.ey, game.ez)
        p.f3("uLightPos", game.lx, game.ly, game.lz)
        p.f3("uLightDir", game.ldx, game.ldy, game.ldz)
        p.f3("uLightCol", 1.0f * li, 0.80f * li, 0.55f * li)
        p.f("uCosOuter", cosOuter)
        p.f("uCosInner", cosInner)
        p.f("uAmbient", 0.0008f)
        p.f("uMoon", 0.006f)
        p.f("uWet", 0.85f)
        p.f("uHdr", hdrScale)
        p.f("uTime", game.time)
        p.f("uShadowK", 2f * tan(Math.toRadians(outerDeg * 1.0 + 2.0)).toFloat() / shadowSize)
        p.mat("uFlashVP", flashVp)
    }

    /** True when the flashlight shadow map no longer matches the light: it moved, or the swaying leaves need a refresh. */
    private fun shadowNeedsRedraw(): Boolean {
        if (frame - lastShadowFrame >= 3) return true
        for (i in 0 until 16) if (abs(lvp[i] - lastLvp[i]) > 1e-4f) return true
        return false
    }

    /**
     * The one and only shadow computation for the shot's effects (muzzle flash light, plaster, dust, blood): a 512x512
     * depth map of the static building and ground seen from the muzzle, rendered on the frame the shot is fired and
     * never again. Foliage is left out (it is outside the house).
     */
    private fun renderFlashShadow() {
        val fbo = flashFbo ?: return
        val gs = game.gunshot
        Matrix.setLookAtM(flashView, 0, gs.muzzle.x, gs.muzzle.y, gs.muzzle.z, gs.impact.x, gs.impact.y, gs.impact.z, 0f, 1f, 0f)
        Matrix.perspectiveM(flashProj, 0, 120f, 1f, 0.15f, 16f)
        Matrix.multiplyMM(flashVp, 0, flashProj, 0, flashView, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo.fbo)
        GLES20.glViewport(0, 0, fbo.w, fbo.h)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glPolygonOffset(2f, 4f)
        pDepth.use()
        pDepth.mat("uVP", flashVp); pDepth.f("uTime", game.time); pDepth.f("uSway", 0f); pDepth.i("uUseAlpha", 0)
        terrain.draw()
        for (i in 0 until Building.MATS) if (i != Building.MAT_WEB) buildMesh[i]?.draw()
        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
    }

    override fun onDrawFrame(gl: GL10?) {
        val scene = sceneFbo ?: return
        val vol = volFbo ?: return
        val shadow = shadowFbo ?: return
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) * 1e-9f)
        lastNs = now
        game.update(dt.coerceIn(0.001f, 0.05f))
        frame++
        computeMatrices()
        buildInstances()
        val lit = game.lightLevel > 0.005f

        GLES20.glDisable(GLES20.GL_BLEND)

        if (game.gunshot.fired && !flashShadowDone) { flashShadowDone = true; renderFlashShadow() }

        // ---- shadow pass (skipped while the light has not moved) ----
        if (!lit || shadowNeedsRedraw()) {
        lastShadowFrame = frame
        System.arraycopy(lvp, 0, lastLvp, 0, 16)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, shadow.fbo)
        GLES20.glViewport(0, 0, shadow.w, shadow.h)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        if (lit) {
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(2f, 4f)
            pDepth.use()
            pDepth.mat("uVP", lvp); pDepth.f("uTime", game.time); pDepth.f("uSway", 0f); pDepth.i("uUseAlpha", 0)
            terrain.draw()
            for (i in 0 until Building.MATS) if (i != Building.MAT_WEB) buildMesh[i]?.draw()   // webs cast no solid shadow
            pDepthI.use()
            pDepthI.mat("uVP", lvp); pDepthI.f("uTime", game.time)
            tex(0, leafTex)
            for (v in 0 until 3) {
                pDepthI.f("uSway", 0.25f); pDepthI.i("uUseAlpha", 0)
                trunkMesh[v]!!.drawInstanced(treeShadow[v]!!)
                leafMesh[v]?.let {
                    pDepthI.f("uSway", 1.0f); pDepthI.i("uUseAlpha", 1)
                    it.drawInstanced(treeShadow[v]!!)
                }
            }
            pDepthI.f("uSway", 0.5f); pDepthI.i("uUseAlpha", 1)
            bushMesh.drawInstanced(bushShadow)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        }
        }

        // ---- scene pass ----
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, scene.fbo)
        GLES20.glViewport(0, 0, scene.w, scene.h)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)
        tex(4, shadow.depth)
        tex(7, shadow.depth); GLES30.glBindSampler(7, rawSampler)
        flashFbo?.let { tex(8, it.depth) }

        pTerrain.use()
        pTerrain.mat("uVP", vp)
        lightUniforms(pTerrain)
        pTerrain.f("uSway", 0f)
        pTerrain.f2("uTexScale", 0.5f, 0.45f)
        tex(0, groundA); tex(1, groundN); tex(2, pathA); tex(3, pathN)
        pTerrain.f("uSecond", if (hasGrass) 1f else 0f)
        if (hasGrass) { tex(5, grassA); tex(6, grassN) }
        terrain.draw()

        pBark.use()
        pBark.mat("uVP", vp)
        lightUniforms(pBark)
        pBark.f("uSway", 0.25f)
        tex(0, barkA); tex(1, barkN)
        for (v in 0 until 3) trunkMesh[v]!!.drawInstanced(treeMain[v]!!)

        // abandoned building (issue #3)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        pBuild.use()
        pBuild.mat("uVP", vp)
        lightUniforms(pBuild)
        pBuild.f("uSway", 0f)
        pBuild.f("uFloorY", game.world.building.floorY)
        val bld = game.world.building
        val bax = bld.localAxes()
        pBuild.f2("uBldO", bld.ox, bld.oz)
        pBuild.f2("uBldEx", bax[0], bax[1])
        pBuild.f2("uBldEz", bax[2], bax[3])
        tex(2, moldA); tex(3, moldN)
        for (m in 0 until Building.MATS) {
            val mesh = buildMesh[m] ?: continue
            pBuild.f("uKind", m.toFloat())
            pBuild.f("uMold", moldAmount[m])
            pBuild.f2("uTexScale", matScale[m], 0.45f)
            tex(0, buildA[m]); tex(1, buildN[m])
            val plaster = m == Building.MAT_PLASTER
            pBuild.f("uSecond", if (plaster) 1f else 0f)
            tex(5, if (plaster) plaster2A else buildA[m]); tex(6, if (plaster) plaster2N else buildN[m])
            mesh.draw()
        }

        GLES20.glDisable(GLES20.GL_CULL_FACE)
        pFoliage.use()
        pFoliage.mat("uVP", vp)
        lightUniforms(pFoliage)
        tex(0, leafTex)
        pFoliage.f("uSway", 1.0f)
        for (v in 0 until 3) leafMesh[v]?.drawInstanced(treeMain[v]!!)
        pFoliage.f("uSway", 0.5f)
        bushMesh.drawInstanced(bushMain)

        fx.draw(game, FxRenderer.Light(cosOuter, cosInner, game.lightLevel * lightPower, hdrScale, view, vp, flashVp))

        if (lit && drawDust) {
            val li = game.lightLevel * lightPower
            pDust.use()
            pDust.mat("uVP", vp); pDust.mat("uLightVP", lvp)
            pDust.f3("uCam", game.ex, game.ey, game.ez)
            pDust.f3("uLightPos", game.lx, game.ly, game.lz)
            pDust.f3("uLightDir", game.ldx, game.ldy, game.ldz)
            pDust.f3("uLightCol", 1.0f * li, 0.80f * li, 0.55f * li)
            pDust.f("uCosOuter", cosOuter); pDust.f("uCosInner", cosInner)
            pDust.f("uTime", game.time); pDust.f("uHdr", hdrScale)
            pDust.f("uPx", scene.h * 0.012f)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
            GLES20.glDepthMask(false)
            GLES30.glBindVertexArray(dustVao)
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, dustCount)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        // ---- volumetric fog / beam (1/3 res) ----
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES30.glBindVertexArray(emptyVao)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, vol.fbo)
        GLES20.glViewport(0, 0, vol.w, vol.h)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (lit) {
            val li = game.lightLevel * lightPower
            pVol.use()
            tex(0, scene.depth); tex(1, shadow.depth)
            pVol.mat("uInvVP", invVp); pVol.mat("uLightVP", lvp)
            pVol.f3("uCam", game.ex, game.ey, game.ez)
            pVol.f3("uLightPos", game.lx, game.ly, game.lz)
            pVol.f3("uLightDir", game.ldx, game.ldy, game.ldz)
            pVol.f3("uLightCol", 1.0f * li, 0.80f * li, 0.55f * li)
            pVol.f("uCosOuter", cosOuter); pVol.f("uCosInner", cosInner)
            pVol.f("uTime", game.time); pVol.f("uFog", fogDensity * game.fogK)
            pVol.f("uHdr", hdrScale); pVol.f("uFrame", (frame % 64).toFloat())
            pVol.f("uScat", 0.22f)   // faint shaft in the fog; surfaces dominate
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        }

        // ---- camera / post ----
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, screenW, screenH)
        overlay?.let { tex(3, it.tex); it.update(game) }
        pPost.use()
        tex(0, scene.color); tex(1, scene.depth); tex(2, vol.color); tex(3, overlay!!.tex)
        pPost.mat("uInvVP", invVp)
        pPost.f3("uCam", game.ex, game.ey, game.ez)
        pPost.f2("uRes", screenW.toFloat(), screenH.toFloat())
        pPost.f("uAspect", screenW.toFloat() / screenH)
        pPost.f("uTime", game.time)
        pPost.f("uFog", fogDensity * game.fogK)
        pPost.f("uInvHdr", 1f / hdrScale)
        pPost.f("uExposure", 2.0f)
        pPost.f("uGlitch", game.glitch)
        pPost.f("uGlitchSeed", game.glitchSeed)
        pPost.f("uShake", (game.shakeAmount + game.gunshot.shakePost).coerceIn(-1f, 1f))
        pPost.f("uFlash", game.gunshot.flash)
        pPost.f("uBlur", game.gunshot.defocus)
        pPost.f("uBlink", game.blink())
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
    }
}
