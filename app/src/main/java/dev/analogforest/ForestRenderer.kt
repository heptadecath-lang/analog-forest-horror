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
import fpvlight.SceneLighting

/**
 * FPV drone renderer v1 (branch fpv-drone): dirt-road map + 5 target
 * vehicles (GLB, MODE_MODEL) + Cosmo's ExplosionSystem, in the existing
 * HDR scene FBO / post pipeline. The analog-forest world (terrain, trees,
 * trench, viewmodel, snow) is not drawn on this branch.
 */
class ForestRenderer(private val ctx: Context, private val game: Game) : GLSurfaceView.Renderer {

    private class Fbo(val fbo: Int, val color: Int, val depth: Int, val w: Int, val h: Int)
    private class Vehicle(
        val params: VehicleExplosionParams, val x: Float, val z: Float,
        val render: GlbRender?,
        val turret: GlbRender? = null,   // T-72 only: Tourelle_* subtree, tossed on ammo cook-off
    ) {
        // turret ballistic state (world, metres); inactive until onTurretEvent
        var turretFlying = false
        var tx = 0f; var ty = 0f; var tz = 0f
        var tvx = 0f; var tvy = 0f; var tvz = 0f
        var tSpin = 0f; var tAngle = 0f; var tRestY = 0f
    }

    private lateinit var light: SceneLighting
    private lateinit var pModel: Prog
    private val camera = CameraPipeline(ctx.assets)
    private val camParams = CameraPipeline.Params()
    private var videoFrame = intArrayOf(0, 0, 2, 2)
    private lateinit var pShadowSolid: Prog
    private var map: GlbRender? = null
    private val vehicles = ArrayList<Vehicle>()
    private val explosion = ExplosionSystem()

    private val shadowRes = 1536
    private var shadowFbo = 0
    private var shadowDepth = 0
    private val lightView = FloatArray(16)
    private val lightProj = FloatArray(16)
    private val lightVp = FloatArray(16)

    private var sceneFbo: Fbo? = null
    private var overlay: Overlay? = null
    private var hdr = true
    private var hdrScale = 1f
    private var sw = 0; private var sh = 0
    private var screenW = 1; private var screenH = 1
    private val view = FloatArray(16); private val proj = FloatArray(16)
    private val vp = FloatArray(16); private val invVp = FloatArray(16)

    private var lastNs = 0L
    private var frame = 0
    private val dynRes = DynRes()
    private var sceneScale = DynRes.MAX
    private var emaMs = 0f
    private var sumShadowNs = 0L; private var sumSceneNs = 0L; private var sumPostNs = 0L

    companion object {
        const val FOV_DEG = CameraOptics.FOV_Y_DEG
        const val NEAR_M = 0.5f          // raised with far to keep depth precision
        const val FAR_M = 700f           // 500 m road; fog hides the far end
        // vehicle spots from MAP.md (x, z), nose along +Z
        private val SPOTS = listOf(
            Triple(VehicleExplosionParams.T_72B3M, 1.64f, 120f),
            Triple(VehicleExplosionParams.BMP_2, 3.20f, 200f),
            Triple(VehicleExplosionParams.BMP_3M, 0.57f, 280f),
            Triple(VehicleExplosionParams.BMD_3, 1.32f, 360f),
            Triple(VehicleExplosionParams.MT_LBM, -1.34f, 440f),
        )
        private val PATHS = listOf(
            "fpv/vehicles/t72b3m.glb", "fpv/vehicles/bmp2.glb",
            "fpv/vehicles/bmp3m.glb", "fpv/vehicles/bmd3.glb",
            "fpv/vehicles/mtlbm.glb",
        )
    }

    private val fogDensity = 0.00115f   // 500 m road: far vehicles haze out, T-72 at 50 m stays clear
    // Sun front-left of the flight direction, ~42 deg up: vehicles are modelled
    // by side light and throw a visible shadow across the road. (Sun dead ahead
    // backlit every target into a flat dark silhouette.)
    private val sunDirX = -0.572f
    private val sunDirY = 0.666f
    private val sunDirZ = 0.479f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        light = SceneLighting(ctx.assets).also { it.init() }   // Sonnet fpvlight: shadow/ground/armor/sky
        pModel = Prog(Shaders.VS_SCENE, Shaders.FS_LIT, "#define MODE_MODEL 1")
        camera.init()
        pShadowSolid = Prog(Shaders.VS_SCENE, Shaders.FS_SHADOW, "")
        pModel.use()
        pModel.i("uAlbA", 0); pModel.i("uNorA", 1); pModel.i("uAlbB", 2); pModel.i("uNorB", 3)
        pModel.i("uAlbC", 5); pModel.i("uNorC", 6); pModel.i("uShadow", 7)

        makeShadowMap()
        // map geometry is already world-space meters, Y up, road +Z 0..500
        map = GlbRender.load(ctx, "fpv/map.glb") { identity() }
        vehicles.clear()
        for (i in SPOTS.indices) {
            val (params, x, z) = SPOTS[i]
            val isBmd = params === VehicleExplosionParams.BMD_3
            val isT72 = params === VehicleExplosionParams.T_72B3M
            // T-72 GLB has a real turret subtree (Tourelle_01_61/...): split it
            // out so Cosmo's onTurretEvent can toss the actual turret mesh.
            // placement from the FULL model bounds: hull/turret subsets have
            // different bounds and would shift the vehicle if placed alone
            val fullPlace: FloatArray? = if (isT72) try {
                placeNoseX(Glb.parse(ctx.assets.open(PATHS[i]).use { it.readBytes() }), x, z)
            } catch (e: Exception) { null } else null
            val render = GlbRender.load(ctx, PATHS[i],
                prepare = { m -> if (isT72) GlbConvert.select(m) { !isTurretPrim(it) } else m }) { m ->
                fullPlace ?: if (isBmd) placeBmd(m, x, z) else placeNoseX(m, x, z)
            }
            val turret = if (isT72 && fullPlace != null) GlbRender.load(ctx, PATHS[i],
                prepare = { m -> GlbConvert.select(m) { isTurretPrim(it) } }) { fullPlace } else null
            vehicles.add(Vehicle(params, x, z, render, turret))
            Log.i("FPV", "vehicle ${params.name} at $x/$z loaded=${render != null}")
        }
        explosion.init()
        explosion.loadAtlases(ctx.assets)   // flipbook atlases assets/tex/explosion_*.png (alpha preserved)
        explosion.fireAtlasCols = 8; explosion.fireAtlasRows = 8   // baked fire atlas 8x8
        explosion.smokeAtlasCols = 8; explosion.smokeAtlasRows = 4  // current smoke atlas 2048x1024
        explosion.onTurretEvent = { x, y, z, vx, vy, vz, spin ->
            // nearest vehicle with a turret mesh gets tossed (T-72)
            val v = vehicles.filter { it.turret != null }
                .minByOrNull { abs(it.x - x) + abs(it.z - z) }
            if (v != null && !v.turretFlying) {
                v.turretFlying = true
                v.tx = 0f; v.ty = 0f; v.tz = 0f   // offset from baked rest pose
                v.tvx = vx; v.tvy = vy; v.tvz = vz
                v.tSpin = spin; v.tAngle = 0f
                v.tRestY = y
                Log.i("FPV", "turret toss v=($vx,$vy,$vz) spin=$spin")
            }
        }
        lastNs = 0L
    }

    private fun identity() = floatArrayOf(1f,0f,0f,0f, 0f,1f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)

    private fun isTurretPrim(p: GlbPrimitive) = p.nodePath.contains("Tourelle")

    /** Column-major model matrix for a tossed turret: rotate about its rest
     *  centre (vehicle x/z, ~1.9 m up) then translate by ballistic offset. */
    private fun turretMatrix(v: Vehicle): FloatArray {
        val c = cos(v.tAngle); val sn = sin(v.tAngle)
        val py = 1.9f; val pz = v.z
        // R = RotX(angle); M = T(offset+pivot) * R * T(-pivot)
        return floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, c, sn, 0f,
            0f, -sn, c, 0f,
            v.tx,
            v.ty + py - (c * py - sn * pz),
            v.tz + pz - (sn * py + c * pz),
            1f,
        )
    }

    private fun updateTurret(v: Vehicle, dt: Float) {
        if (!v.turretFlying) return
        v.tvy -= 9.81f * dt
        v.tx += v.tvx * dt; v.ty += v.tvy * dt; v.tz += v.tvz * dt
        v.tAngle += v.tSpin * dt
        // land on the ground (turret centre ~1.9 m at rest, offset floor -1.2)
        if (v.ty < -1.2f && v.tvy < 0f) {
            v.ty = -1.2f; v.tvx = 0f; v.tvy = 0f; v.tvz = 0f; v.tSpin = 0f
        }
    }

    /**
     * Models whose nose is +X in glTF (T-72/BMP-2/BMP-3M/MT-LBM, verified by
     * top-view renders): rotate so nose -> +Z, footprint centre at (x,z),
     * lowest point at y=0.05, scale 1 (already meters).
     * Columns: eX->(0,0,1), eY->(0,1,0), eZ->(-1,0,0).
     */
    private fun placeNoseX(model: GlbModel, x: Float, z: Float): FloatArray {
        val b = GlbConvert.bounds(model)
        val cx = (b[0] + b[3]) / 2f; val cz = (b[2] + b[5]) / 2f
        return floatArrayOf(
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 0f,
            -1f, 0f, 0f, 0f,
            x + cz, 0.05f - b[1], z - cx, 1f,
        )
    }

    /**
     * BMD-3: nose +Z already, but raw dims 7.02 x 6.49 x 13.91 m are ~2.3x
     * too big. Non-uniform normalize to 3.13 wide x 2.45 high x 6.10 long.
     */
    private fun placeBmd(model: GlbModel, x: Float, z: Float): FloatArray {
        val b = GlbConvert.bounds(model)
        val sx = 3.13f / (b[3] - b[0]); val sy = 2.45f / (b[4] - b[1]); val sz = 6.10f / (b[5] - b[2])
        val cx = (b[0] + b[3]) / 2f; val cz = (b[2] + b[5]) / 2f
        return floatArrayOf(
            sx, 0f, 0f, 0f,
            0f, sy, 0f, 0f,
            0f, 0f, sz, 0f,
            x - sx * cx, 0.05f - sy * b[1], z - sz * cz, 1f,
        )
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenW = width; screenH = height
        sceneScale = DynRes.MAX; emaMs = 0f
        videoFrame = CameraOptics.frame(width, height)
        rebuildSceneFbo()
        // half the video frame, drawn 2x with NEAREST: hard OSD pixels
        overlay = Overlay(videoFrame[2] / 2, videoFrame[3] / 2).also { it.init() }
    }

    private fun rebuildSceneFbo() {
        sceneFbo?.let { deleteFbo(it) }
        // the picture ends up at 480 lines, so the scene never needs full resolution
        sw = ((videoFrame[2] * sceneScale * 0.8f).toInt() and 1.inv()).coerceAtLeast(2)
        sh = ((videoFrame[3] * sceneScale * 0.8f).toInt() and 1.inv()).coerceAtLeast(2)
        sceneFbo = makeFbo(sw, sh, true, true)
        if (sceneFbo == null) { hdr = false; sceneFbo = makeFbo(sw, sh, false, true) } else hdr = true
        hdrScale = if (hdr) 1f else 0.25f
        camera.resize(sw, sh, hdr, videoFrame)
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
        GLES20.glGenTextures(1, t, 0); val color = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, color)
        if (hdrFmt) GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES20.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        else GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        var depth = 0
        if (withDepth) {
            GLES20.glGenTextures(1, t, 0); depth = t[0]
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

    private fun makeShadowMap() {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0); shadowDepth = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, shadowDepth)
        GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, shadowRes, shadowRes, 0,
            GLES30.GL_DEPTH_COMPONENT, GLES20.GL_UNSIGNED_INT, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES20.GL_LEQUAL)
        GLES20.glGenFramebuffers(1, t, 0); shadowFbo = t[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, shadowFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_TEXTURE_2D, shadowDepth, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** Sun ortho box following the drone, centred on the ground ahead. */
    private fun computeLightMatrix() {
        val half = 55f
        val texel = 2f * half / shadowRes
        val fx0 = game.ex + game.fx * 30f
        val fz0 = game.ez + game.fz * 30f
        Matrix.setLookAtM(lightView, 0, fx0 + sunDirX * 110f, sunDirY * 110f, fz0 + sunDirZ * 110f, fx0, 0f, fz0, 0f, 1f, 0f)
        val cx = lightView[0] * fx0 + lightView[8] * fz0 + lightView[12]
        val cy = lightView[1] * fx0 + lightView[9] * fz0 + lightView[13]
        lightView[12] += round(cx / texel) * texel - cx
        lightView[13] += round(cy / texel) * texel - cy
        Matrix.orthoM(lightProj, 0, -half, half, -half, half, 1f, 280f)
        Matrix.multiplyMM(lightVp, 0, lightProj, 0, lightView, 0)
    }

    private fun computeMatrices() {
        val bs = CameraMath.basis(game.fx, game.fy, game.fz, game.roll)
        Matrix.setLookAtM(view, 0, game.ex, game.ey, game.ez,
            game.ex + game.fx, game.ey + game.fy, game.ez + game.fz, bs[3], bs[4], bs[5])
        Matrix.perspectiveM(proj, 0, FOV_DEG, camera.aspect, NEAR_M, FAR_M)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        Matrix.invertM(invVp, 0, vp, 0)
    }

    private fun lightUniforms(p: Prog) {
        p.f3("uCam", game.ex, game.ey, game.ez)
        p.f3("uSunDir", sunDirX, sunDirY, sunDirZ)
        // clear-day sun ~2.35 warm white; hemisphere fill below is ~4x weaker,
        // that ratio is what makes shadows and modelling read as sunlight
        p.f3("uSunCol", 2.35f, 2.24f, 2.02f)
        p.mat("uLightVP", lightVp)
        p.f("uShadowTexel", 1f / shadowRes)
        p.f("uAmbient", 0.42f); p.f("uSky", 0.35f); p.f("uWet", 0f)   // hemisphere fill / env sheen
        p.f("uHdr", hdrScale); p.f("uTime", game.time)
        p.f3("uExplLightPos", explosion.lightPos[0], explosion.lightPos[1], explosion.lightPos[2])
        p.f3("uExplLightColor", explosion.lightColor[0], explosion.lightColor[1], explosion.lightColor[2])
        p.f("uExplLightIntensity", explosion.lightIntensity)
        p.f("uExplLightRadius", explosion.lightRadius)
    }

    /** Nearest vehicle ahead of the drone (or T-72 fallback): Cosmo test trigger. */
    private fun triggerNearest() {
        var best: Vehicle? = null; var bestD = Float.MAX_VALUE
        for (v in vehicles) {
            val dz = v.z - game.pz
            if (dz < -10f) continue
            val d = abs(dz) + abs(v.x - game.px)
            if (d < bestD) { bestD = d; best = v }
        }
        val v = best ?: vehicles.firstOrNull() ?: return
        // nose +Z world, anchors nose -Z at yaw 0 -> yaw PI
        explosion.trigger(v.params, ExplosionProfile.FUEL_THEN_AMMO,
            v.x, 0.05f, v.z, PI.toFloat(), SurfaceType.DRY_PACKED_DIRT)
        Log.i("FPV", "explosion trigger ${v.params.name} at ${v.x}/${v.z}")
    }

    override fun onDrawFrame(gl: GL10?) {
        val scene = sceneFbo ?: return
        val now = System.nanoTime()
        val dtRaw = if (lastNs == 0L) 0.016f else ((now - lastNs) * 1e-9f)
        lastNs = now
        val dtMs = dtRaw * 1000f
        emaMs = if (emaMs == 0f) dtMs else emaMs * 0.9f + dtMs * 0.1f
        val dt = dtRaw.coerceIn(0.001f, 0.05f)
        val sun = light.sun.direction
        game.glare = CameraOptics.glare(game.fx * sun[0] + game.fy * sun[1] + game.fz * sun[2])
        game.blast = explosion.shakeAmount.coerceIn(0f, 1f)
        game.update(dt)
        if (game.triggerRequested) { game.triggerRequested = false; triggerNearest() }
        explosion.update(dt)
        for (v in vehicles) updateTurret(v, dt)
        frame++
        computeMatrices()
        computeLightMatrix()
        GLES20.glDisable(GLES20.GL_BLEND)

        // shadow pass (Sonnet fpvlight): vehicles only, map receives
        val tShadow0 = System.nanoTime()
        explosion.lightPos.copyInto(light.explosion.position)
        explosion.lightColor.copyInto(light.explosion.color)
        light.explosion.intensity = explosion.lightIntensity
        light.explosion.radius = explosion.lightRadius
        light.explosion.exposureBoost = explosion.exposureBoost
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        light.beginShadowPass(game.ex + game.fx * 30f, game.ez + game.fz * 30f, 55f)
        light.shadow.f("uAlphaCutoff", 0f)
        light.shadow.m4("uModel", identity())
        for (v in vehicles) {
            v.render?.drawGeometry()
            if (v.turret != null) {
                light.shadow.m4("uModel", turretMatrix(v)); v.turret.drawGeometry()
                light.shadow.m4("uModel", identity())
            }
        }
        light.endShadowPass()
        sumShadowNs += System.nanoTime() - tShadow0

        // scene pass
        val tScene0 = System.nanoTime()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, scene.fbo)
        GLES20.glViewport(0, 0, scene.w, scene.h)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST); GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(true)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_CULL_FACE); GLES20.glCullFace(GLES20.GL_BACK)
        // Sonnet fpvlight ground/armor/sky in the existing HDR FBO; our post
        // (OSD/props/glitch) stays the ONLY post pass, Sonnet post.frag not run.
        val camPos = floatArrayOf(game.ex, game.ey, game.ez)
        val groundTex = map?.firstTex() ?: 0
        light.clearVehicles()
        for (v in vehicles) light.addVehicle(v.x, v.z, 0f, v.params.widthM, v.params.lengthM)
        light.useGround(vp, camPos, groundTex)
        map?.drawGround(light)
        light.useArmor(vp, camPos, groundTex)
        light.setModel(identity(), 0f)
        for (v in vehicles) {
            v.render?.drawArmor(light)
            if (v.turret != null) {
                light.setModel(turretMatrix(v), 0f); v.turret.drawArmor(light)
                light.setModel(identity(), 0f)
            }
        }
        camera.drawSky(invVp, camPos, light.sun.direction, hdrScale)

        // explosion at end of scene pass, like snow was: blend on, depth write off
        val bs = CameraMath.basis(game.fx, game.fy, game.fz, game.roll)
        explosion.draw(vp,
            floatArrayOf(bs[0], bs[1], bs[2]),
            floatArrayOf(bs[3], bs[4], bs[5]),
            floatArrayOf(game.ex, game.ey, game.ez))
        sumSceneNs += System.nanoTime() - tScene0

        // FPV camera: optics, exposure, analog link, OSD
        val tPost0 = System.nanoTime()
        val osd = overlay ?: return
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        osd.update(game)
        val cp = camParams
        cp.invVp = invVp; cp.cam = camPos
        cp.time = game.time; cp.dt = dt
        cp.fog = fogDensity * 0.6f * game.fogK   // ground/armor shaders already haze once
        cp.invHdr = 1f / hdrScale
        CameraOptics.sun(bs, game.fx, game.fy, game.fz, light.sun.direction, camera.aspect, cp.sun)
        cp.glare = CameraOptics.glare(game.fx * sun[0] + game.fy * sun[1] + game.fz * sun[2])
        // half of one 1/60 s shutter worth of rotation, in uv
        cp.motionX = (game.camYawRate * 0.0022f).coerceIn(-0.012f, 0.012f)
        cp.motionY = (game.camPitchRate * 0.0035f).coerceIn(-0.012f, 0.012f)
        cp.jello = (game.shakeAmount + explosion.shakeAmount).coerceIn(0f, 1.6f)
        cp.throttle = game.throttle()
        cp.blast = explosion.exposureBoost
        cp.noise = game.link.noise; cp.sync = game.link.sync; cp.seed = game.link.seed01
        camera.process(scene.color, scene.depth, cp, screenW, screenH, osd.tex)
        sumPostNs += System.nanoTime() - tPost0

        if (frame % 60 == 0) {
            Log.i("AFH_PERF", "fps=%.1f shadow=%.1fms scene=%.1fms post=%.1fms scale=%.2f".format(
                1000f / emaMs.coerceAtLeast(0.1f),
                sumShadowNs / 60f / 1e6f, sumSceneNs / 60f / 1e6f, sumPostNs / 60f / 1e6f, sceneScale))
            sumShadowNs = 0L; sumSceneNs = 0L; sumPostNs = 0L
            val next = dynRes.step(emaMs, sceneScale)
            if (next != sceneScale) { sceneScale = next; rebuildSceneFbo() }
        }
    }
}
