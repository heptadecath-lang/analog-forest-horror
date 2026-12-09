package dev.analogforest

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

class ForestRenderer(private val ctx: Context, private val game: Game) : GLSurfaceView.Renderer {

    private class Fbo(val fbo: Int, val color: Int, val depth: Int, val w: Int, val h: Int)

    // programs
    private lateinit var pTerrain: Prog
    private lateinit var pBark: Prog
    private lateinit var pFoliage: Prog
    private lateinit var pTrench: Prog
    private lateinit var pSnow: Prog
    private lateinit var pPost: Prog

    // geometry
    private lateinit var terrain: GpuMesh
    private val trunkMesh = arrayOfNulls<GpuMesh>(5)
    private val leafMesh = arrayOfNulls<GpuMesh>(5)
    private lateinit var bushMesh: GpuMesh
    private val trenchMesh = arrayOfNulls<GpuMesh>(Trench.MATS)
    private lateinit var fallenMesh: GpuMesh
    private val treeMain = arrayOfNulls<InstBuf>(5)
    private lateinit var bushMain: InstBuf
    private var emptyVao = 0
    private var snowVao = 0
    private val snowCount = 600

    // textures
    private var groundA = 0; private var groundN = 0
    private var pathA = 0; private var pathN = 0
    private var barkA = 0; private var barkN = 0
    private var grassA = 0; private var grassN = 0; private var hasGrass = false
    private var leafTex = 0

    // shadows: one 1536 depth map from the sun, following the camera.
    // 2048 -> 1536 saves 44% of the shadow rasterization; the texel is 4.4 cm
    // over the 68 m ortho box, still crisp under PCF 3x3 (sunny 4/4 softened the penumbra).
    private val shadowRes = 1536
    private var shadowFbo = 0
    private var shadowDepth = 0
    private val lightView = FloatArray(16)
    private val lightProj = FloatArray(16)
    private val lightVp = FloatArray(16)
    private lateinit var pShadowTrunk: Prog
    private lateinit var pShadowLeaf: Prog
    private lateinit var pShadowSolid: Prog
    private lateinit var pModel: Prog
    private var glb: GlbRender? = null
    private var gun: GlbRender? = null
    private var armsMesh: GpuMesh? = null
    private var handsMesh: GpuMesh? = null
    // per-frame matrices of the first-person pass (preallocated, no allocation in draw)
    private val camBasis = FloatArray(6)
    private val gunFrame = FloatArray(16)
    private val gunVp = FloatArray(16)
    private val gunLs = FloatArray(16)
    private val gunSun = FloatArray(3)
    private val gunSway = FloatArray(16)
    private val gunWorld = FloatArray(16)
    private val sway = WeaponSway()

    // targets
    private var sceneFbo: Fbo? = null
    private var overlay: Overlay? = null
    private var hdr = true
    private var hdrScale = 1f
    private var sw = 0; private var sh = 0
    private var screenW = 1; private var screenH = 1

    // matrices
    private val view = FloatArray(16); private val proj = FloatArray(16)
    private val vp = FloatArray(16); private val invVp = FloatArray(16)

    private var lastNs = 0L
    private var frame = 0

    // adaptive resolution + perf logging (issue perf-25fps): the scene FBO scale
    // floats between 0.62 and 0.75 so the frame rate holds 20-25 FPS on Adreno 618.
    // The look is unchanged at 0.75; below that the picture only gets uniformly softer.
    private val dynRes = DynRes()
    private var sceneScale = DynRes.MAX
    private var emaMs = 0f
    private var sumShadowNs = 0L; private var sumSceneNs = 0L; private var sumPostNs = 0L

    companion object {
        /** Packed into the APK from the repository's assets/ folder. */
        const val MODEL_PATH = "effects/models/body/rocketbox.glb"
        /** First-person pistol (9 mm, 21 meshes, no skin). Loaded in step 1, drawn from step 2. */
        const val GUN_PATH = "effects/models/body/glock17.glb"
        /** Soldier height from the spec: 1.80 m, feet on the ground. */
        const val SOLDIER_HEIGHT = 1.80f
    }

    // look constants
    private val fogDensity = 0.0035f   // clear day: only the distant haze

    // sun: 38 degrees above the horizon, on the trench axis (+Z), so the light runs down the trench
    private val sunDirY = sin(38f * PI.toFloat() / 180f)
    private val sunDirZ = cos(38f * PI.toFloat() / 180f)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Textures.init()
        val w = game.world

        pTerrain = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define MODE_TERRAIN 1")
        pBark = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define INSTANCED 1\n#define MODE_BARK 1")
        pFoliage = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define INSTANCED 1\n#define MODE_FOLIAGE 1")
        pTrench = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define MODE_TRENCH 1")
        pSnow = Prog(Shaders.VS_SNOW, Shaders.FS_SNOW)
        pPost = Prog(Shaders.VS_FULL, Shaders.FS_POST)
        pShadowTrunk = Prog(Shaders.VS_SCENE, Shaders.FS_SHADOW, "#define INSTANCED 1")
        pShadowLeaf = Prog(Shaders.VS_SCENE, Shaders.FS_SHADOW, "#define INSTANCED 1\n#define MODE_FOLIAGE 1")
        pShadowSolid = Prog(Shaders.VS_SCENE, Shaders.FS_SHADOW, "")
        pModel = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define MODE_MODEL 1")

        for (p in listOf(pTerrain, pBark, pFoliage, pTrench, pModel)) {
            p.use()
            p.i("uAlbA", 0); p.i("uNorA", 1); p.i("uAlbB", 2); p.i("uNorB", 3); p.i("uAlbC", 5); p.i("uNorC", 6)
            p.i("uShadow", 7)
        }
        pShadowLeaf.use(); pShadowLeaf.i("uAlbA", 0)
        pPost.use(); pPost.i("uScene", 0); pPost.i("uDepth", 1); pPost.i("uOverlay", 3)

        terrain = GpuMesh(Meshes.terrain(w))
        for (v in 0 until 5) {
            // variants: 0 standard, 1 bushy, 2 dead, 3 wind-leaning, 4 tall thin
            val (bark, leaf) = when (v) {
                1 -> Meshes.tree(100 + v * 7, false, bushy = true)
                2 -> Meshes.tree(100 + v * 7, true)
                3 -> Meshes.tree(100 + v * 7, false, lean = 2.2f)
                4 -> Meshes.tree(100 + v * 7, false, tall = true)
                else -> Meshes.tree(100 + v * 7, false)
            }
            trunkMesh[v] = GpuMesh(bark)
            leafMesh[v] = if (leaf.isEmpty()) null else GpuMesh(leaf)
            val cnt = w.trees.count { it.variant == v }
            treeMain[v] = InstBuf(cnt)
        }
        bushMesh = GpuMesh(Meshes.bush())
        bushMain = InstBuf(w.bushes.size)
        fallenMesh = GpuMesh(w.fallenMesh)
        for (m in 0 until Trench.MATS) {
            val md = w.trench.meshes[m]
            trenchMesh[m] = if (md.isEmpty()) null else GpuMesh(md)
        }

        val g = Textures.pbr(ctx, "ground", 0); groundA = g.first; groundN = g.second
        val pth = Textures.pbr(ctx, "path", 1); pathA = pth.first; pathN = pth.second
        val b = Textures.pbr(ctx, "bark", 2); barkA = b.first; barkN = b.second
        leafTex = Textures.leaf()
        if (Textures.exists(ctx, "grass")) { val gr = Textures.pbr(ctx, "grass", 0); grassA = gr.first; grassN = gr.second; hasGrass = true }

        makeShadowMap()
        // soldier stands on the spawn side of the trench, 6 m west of its axis, facing the spawn (-X)
        val sx = Trench.TX - 6f
        val sz = game.world.trench.tz + 4f
        glb = GlbRender.load(ctx, MODEL_PATH) { m ->
            GlbConvert.placeOnGround(m, sx, sz, game.world.groundAt(sx, sz), SOLDIER_HEIGHT, -PI.toFloat() / 2f)
        }
        // first-person pistol: placed in camera space once, drawn every frame (see ViewModel)
        gun = GlbRender.load(ctx, GUN_PATH) { m -> ViewModel.placement(m) }
        val (sleeves, hands) = ViewModel.arms()
        armsMesh = GpuMesh(sleeves); handsMesh = GpuMesh(hands)

        val a = IntArray(1)
        GLES30.glGenVertexArrays(1, a, 0); emptyVao = a[0]

        // falling snow: random seeds in a box around the camera
        val sr = java.util.Random(11)
        val seeds = FloatArray(snowCount * 4) { sr.nextFloat() }
        GLES30.glGenVertexArrays(1, a, 0); snowVao = a[0]
        GLES30.glBindVertexArray(snowVao)
        val vb = IntArray(1); GLES20.glGenBuffers(1, vb, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vb[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, seeds.size * 4, floatBuf(seeds), GLES20.GL_STATIC_DRAW)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 4, GLES20.GL_FLOAT, false, 16, 0)
        GLES30.glBindVertexArray(0)

        lastNs = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenW = width; screenH = height
        sceneScale = DynRes.MAX
        emaMs = 0f
        rebuildSceneFbo()
        val ow = 1280
        val oh = (1280f * height / width).toInt().coerceAtLeast(64)
        overlay = Overlay(ow, oh).also { it.init() }
    }

    /** (Re)builds the scene FBO at the current [sceneScale]; deletes the old one. Runs on the GL thread. */
    private fun rebuildSceneFbo() {
        sceneFbo?.let { deleteFbo(it) }
        sw = ((screenW * sceneScale).toInt() and 1.inv()).coerceAtLeast(2)
        sh = ((screenH * sceneScale).toInt() and 1.inv()).coerceAtLeast(2)
        sceneFbo = makeFbo(sw, sh, true, true)
        if (sceneFbo == null) { hdr = false; sceneFbo = makeFbo(sw, sh, false, true) } else hdr = true
        hdrScale = if (hdr) 1f else 0.25f
    }

    private fun deleteFbo(f: Fbo) {
        GLES20.glDeleteFramebuffers(1, intArrayOf(f.fbo), 0)
        GLES20.glDeleteTextures(1, intArrayOf(f.color), 0)
        if (f.depth != 0) GLES20.glDeleteTextures(1, intArrayOf(f.depth), 0)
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
            GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, w, h, 0, GLES30.GL_DEPTH_COMPONENT, GLES20.GL_UNSIGNED_INT, null)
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

    /** Depth-only 1536 texture with hardware compare, attached to a framebuffer with no colour buffer. */
    private fun makeShadowMap() {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        shadowDepth = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, shadowDepth)
        GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, shadowRes, shadowRes, 0,
            GLES30.GL_DEPTH_COMPONENT, GLES20.GL_UNSIGNED_INT, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES20.GL_LEQUAL)
        GLES20.glGenFramebuffers(1, t, 0)
        shadowFbo = t[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, shadowFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_TEXTURE_2D, shadowDepth, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /**
     * Orthographic sun camera tight around the view: centred ~14 m ahead of the camera on the ground,
     * snapped to whole texels so the shadows do not shimmer while the camera moves.
     */
    private fun computeLightMatrix() {
        val half = 34f
        val texel = 2f * half / shadowRes
        val fx0 = game.ex + game.fx * 14f
        val fz0 = game.ez + game.fz * 14f
        val fy0 = game.world.groundAt(fx0, fz0)
        Matrix.setLookAtM(lightView, 0, fx0 + 0f, fy0 + sunDirY * 80f, fz0 + sunDirZ * 80f, fx0, fy0, fz0, 0f, 1f, 0f)
        // focus point in light view space (column-major: x = m0*x + m4*y + m8*z + m12)
        val cx = lightView[0] * fx0 + lightView[4] * fy0 + lightView[8] * fz0 + lightView[12]
        val cy = lightView[1] * fx0 + lightView[5] * fy0 + lightView[9] * fz0 + lightView[13]
        lightView[12] += round(cx / texel) * texel - cx
        lightView[13] += round(cy / texel) * texel - cy
        Matrix.orthoM(lightProj, 0, -half, half, -half, half, 1f, 200f)
        Matrix.multiplyMM(lightVp, 0, lightProj, 0, lightView, 0)
    }

    private fun computeMatrices() {
        val fx = game.fx; val fy = game.fy; val fz = game.fz
        // right = f x worldUp, up = right x f (was up x f, which put the camera upside down: issue #7)
        val bs = CameraMath.basis(fx, fy, fz, game.roll)
        bs.copyInto(camBasis)
        val ux2 = bs[3]; val uy2 = bs[4]; val uz2 = bs[5]
        Matrix.setLookAtM(view, 0, game.ex, game.ey, game.ez, game.ex + fx, game.ey + fy, game.ez + fz, ux2, uy2, uz2)
        Matrix.perspectiveM(proj, 0, 64f, screenW.toFloat() / screenH, 0.1f, 120f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        Matrix.invertM(invVp, 0, vp, 0)
    }

    private fun buildInstances() {
        val w = game.world
        for (v in 0 until 5) treeMain[v]!!.begin()
        bushMain.begin()
        val ex = game.ex; val ez = game.ez
        var fhx = game.fx; var fhz = game.fz
        val fl = sqrt(fhx * fhx + fhz * fhz).coerceAtLeast(1e-4f)
        fhx /= fl; fhz /= fl

        for (t in w.trees) {
            val dx = t.x - ex; val dz = t.z - ez
            val d2 = dx * dx + dz * dz
            if (d2 > 55f * 55f) continue
            if (d2 < 100f || dx * fhx + dz * fhz > -4f) treeMain[t.variant]!!.add(t.x, t.y, t.z, t.rot, t.scale, t.seed)
        }
        for (b in w.bushes) {
            val dx = b.x - ex; val dz = b.z - ez
            val d2 = dx * dx + dz * dz
            if (d2 > 45f * 45f) continue
            if (d2 < 64f || dx * fhx + dz * fhz > -3f) bushMain.add(b.x, b.y, b.z, b.rot, b.scale, b.seed)
        }
        for (v in 0 until 5) treeMain[v]!!.upload()
        bushMain.upload()
    }

    /** How close the body is to a trench or bunker wall: 0 in the open, 1 pressed against it. */
    private fun coverAt(): Float {
        val t = game.world.trench
        val x = game.px; val z = game.pz
        val inTrenchZ = abs(z - t.tz) < Trench.HALF_LEN
        val wall = if (inTrenchZ && abs(x - Trench.TX) < 0.9f) 0.9f - abs(x - Trench.TX)
                   else min(t.trenchDist(x, z), t.bunkerDist(x, z))
        val u = ((wall - 0.1f) / 0.7f).coerceIn(0f, 1f)
        return 1f - u * u * (3f - 2f * u)
    }

    private fun lightUniforms(p: Prog) {
        p.f3("uCam", game.ex, game.ey, game.ez)
        // clear winter day: a warm low sun plus the blue sky as fill light
        p.f3("uSunDir", 0f, sunDirY, sunDirZ)
        p.f3("uSunCol", 0.85f, 0.79f, 0.68f)
        p.mat("uLightVP", lightVp)
        p.f("uShadowTexel", 1f / shadowRes)
        p.f("uAmbient", 0.18f)
        p.f("uSky", 0.22f)
        p.f("uWet", 0.0f)
        p.f("uHdr", hdrScale)
        p.f("uTime", game.time)
    }

    override fun onDrawFrame(gl: GL10?) {
        val scene = sceneFbo ?: return
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) * 1e-9f)
        lastNs = now
        // rolling average frame time (raw dt, not the gameplay-clamped one): the load signal
        val dtMs = dt * 1000f
        emaMs = if (emaMs == 0f) dtMs else emaMs * 0.9f + dtMs * 0.1f
        game.update(dt.coerceIn(0.001f, 0.05f))
        sway.update(dt.coerceIn(0.001f, 0.05f), game.yaw, game.pitch, game.moveSpeed, 2.1f, game.movePhase, game.time, coverAt())
        frame++
        computeMatrices()
        computeLightMatrix()
        buildInstances()

        GLES20.glDisable(GLES20.GL_BLEND)

        // ---- shadow pass: depth from the sun. Casters are the same culled instances the scene draws
        // (trees and bushes near the camera), the trench and the fallen trees. Distant trees only receive.
        val tShadow0 = System.nanoTime()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, shadowFbo)
        GLES20.glViewport(0, 0, shadowRes, shadowRes)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        pShadowTrunk.use()
        pShadowTrunk.mat("uVP", lightVp)
        pShadowTrunk.f("uTime", game.time)
        pShadowTrunk.f("uSway", 0.25f)
        for (v in 0 until 5) trunkMesh[v]!!.drawInstanced(treeMain[v]!!)
        pShadowLeaf.use()
        pShadowLeaf.mat("uVP", lightVp)
        pShadowLeaf.f("uTime", game.time)
        tex(0, leafTex)
        pShadowLeaf.f("uSway", 1.0f)
        for (v in 0 until 5) leafMesh[v]?.drawInstanced(treeMain[v]!!)
        pShadowLeaf.f("uSway", 0.5f)
        bushMesh.drawInstanced(bushMain)
        pShadowSolid.use()
        pShadowSolid.mat("uVP", lightVp)
        pShadowSolid.f("uTime", game.time)
        pShadowSolid.f("uSway", 0f)
        for (m in 0 until Trench.MATS) trenchMesh[m]?.draw()
        fallenMesh.draw()
        glb?.drawGeometry()
        sumShadowNs += System.nanoTime() - tShadow0

        // ---- scene pass ----
        val tScene0 = System.nanoTime()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, scene.fbo)
        GLES20.glViewport(0, 0, scene.w, scene.h)
        // Depth test was never enabled: the depth texture stayed at 1.0,
        // so FS_POST treated every pixel as sky and painted the whole
        // screen grey. Enable it before the scene pass.
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(true)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)

        tex(7, shadowDepth)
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
        for (v in 0 until 5) trunkMesh[v]!!.drawInstanced(treeMain[v]!!)

        GLES20.glDisable(GLES20.GL_CULL_FACE)
        pFoliage.use()
        pFoliage.mat("uVP", vp)
        lightUniforms(pFoliage)
        tex(0, leafTex)
        pFoliage.f("uSway", 1.0f)
        for (v in 0 until 5) leafMesh[v]?.drawInstanced(treeMain[v]!!)
        pFoliage.f("uSway", 0.5f)
        bushMesh.drawInstanced(bushMain)

        // trench and bunker
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        pTrench.use()
        pTrench.mat("uVP", vp)
        lightUniforms(pTrench)
        pTrench.f("uSway", 0f)
        pTrench.f2("uTexScale", 0.5f, 0.5f)
        for (m in 0 until Trench.MATS) {
            val mesh = trenchMesh[m] ?: continue
            pTrench.f("uKind", m.toFloat())
            if (m == Trench.MAT_EARTH) { tex(0, groundA); tex(1, groundN) } else { tex(0, barkA); tex(1, barkN) }
            mesh.draw()
        }
        // fallen trees: static bark-textured mesh, same program, wood kind
        // (up-facing trunk tops catch the shader snow tint like the logs)
        pTrench.f("uKind", Trench.MAT_WOOD.toFloat())
        tex(0, barkA); tex(1, barkN)
        fallenMesh.draw()

        // imported soldier model (GLB), lit and shadowed like everything else
        pModel.use()
        pModel.mat("uVP", vp)
        lightUniforms(pModel)
        pModel.f("uSway", 0f)
        glb?.draw(pModel)

        // first-person pistol: camera-space pass. uVP and uLightVP carry the camera frame,
        // uCam is the eye at the origin, the sun is rotated into camera space.
        gun?.let { g ->
            ViewModel.frame(gunFrame, camBasis, game.fx, game.fy, game.fz, game.ex, game.ey, game.ez)
            ViewModel.swayMatrix(gunSway, sway.rotX, sway.rotY, sway.offX, sway.offY, 0f)
            Matrix.multiplyMM(gunWorld, 0, gunFrame, 0, gunSway, 0)
            Matrix.multiplyMM(gunVp, 0, vp, 0, gunWorld, 0)
            Matrix.multiplyMM(gunLs, 0, lightVp, 0, gunWorld, 0)
            ViewModel.sunInCamera(gunSun, camBasis, game.fx, game.fy, game.fz, 0f, sunDirY, sunDirZ)
            pModel.mat("uVP", gunVp)
            pModel.mat("uLightVP", gunLs)
            pModel.f3("uCam", 0f, 0f, 0f)
            pModel.f3("uSunDir", gunSun[0], gunSun[1], gunSun[2])
            // lighter than the scene's ambient so the black plastic and grey gloves read at night
            pModel.f("uAmbient", 0.40f)
            pModel.f("uSky", 0.30f)
            g.draw(pModel)
            // arms and hands: plain colour, no texture, dim like the rest of the scene
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            pModel.f("uHasTex", 0f)
            pModel.f3("uBaseColor", 0.50f, 0.50f, 0.48f)
            armsMesh?.draw()
            pModel.f3("uBaseColor", 0.60f, 0.57f, 0.52f)
            handsMesh?.draw()
        }

        // falling snow
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        pSnow.use()
        pSnow.mat("uVP", vp)
        pSnow.f3("uCam", game.ex, game.ey, game.ez)
        pSnow.f("uTime", game.time)
        pSnow.f("uHdr", hdrScale)
        pSnow.f("uPx", scene.h * 0.008f)
        GLES30.glBindVertexArray(snowVao)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, snowCount)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        sumSceneNs += System.nanoTime() - tScene0

        // ---- camera / post ----
        val tPost0 = System.nanoTime()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, screenW, screenH)
        GLES30.glBindVertexArray(emptyVao)
        overlay?.let { tex(3, it.tex); it.update(game) }
        pPost.use()
        tex(0, scene.color); tex(1, scene.depth); tex(3, overlay!!.tex)
        pPost.mat("uInvVP", invVp)
        pPost.f3("uCam", game.ex, game.ey, game.ez)
        pPost.f2("uRes", screenW.toFloat(), screenH.toFloat())
        pPost.f("uAspect", screenW.toFloat() / screenH)
        pPost.f("uTime", game.time)
        pPost.f("uFog", fogDensity * game.fogK)
        pPost.f("uInvHdr", 1f / hdrScale)
        pPost.f("uExposure", 1.05f)
        pPost.f("uGlitch", game.glitch)
        pPost.f("uGlitchSeed", game.glitchSeed)
        pPost.f("uShake", game.shakeAmount.coerceIn(-1f, 1f))
        pPost.f("uBlink", game.blink())
        pPost.f("uFisheye", 0.14f)   // bodycam barrel, issue #14
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        sumPostNs += System.nanoTime() - tPost0

        // perf report + adaptive resolution, once per 60 frames. The log line is what
        // decides the next step: read it with `adb logcat | grep AFH_PERF`.
        if (frame % 60 == 0) {
            Log.i(
                "AFH_PERF",
                "fps=%.1f shadow=%.1fms scene=%.1fms post=%.1fms scale=%.2f".format(
                    1000f / emaMs.coerceAtLeast(0.1f),
                    sumShadowNs / 60f / 1e6f, sumSceneNs / 60f / 1e6f, sumPostNs / 60f / 1e6f, sceneScale
                )
            )
            sumShadowNs = 0L; sumSceneNs = 0L; sumPostNs = 0L
            val next = dynRes.step(emaMs, sceneScale)
            if (next != sceneScale) {
                sceneScale = next
                rebuildSceneFbo()
            }
        }
    }
}
