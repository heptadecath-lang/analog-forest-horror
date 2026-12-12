package dev.analogforest

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * First-person arms and pistol, bodycam view.
 *
 * The soldier skeleton is solved in its own frame (forward +X, right +Z, origin on the floor
 * between the feet). This file places that frame in the world with a model matrix, so the arms
 * follow the body yaw and the chest-mounted camera. Own shader, so Shaders.kt is untouched.
 * Only the arms are drawn (no torso, no head): the chest would fill the lens.
 *
 * Arms: the rigged FPS arms model (fps_animations_fn_502_tactical.glb), skin-baked at load into
 * its authored two-hand grip pose and drawn with its own diffuse texture. The FN pistol that is
 * part of that model is cut out in code at load (only the arms primitive is kept); the one pistol
 * in frame is the imported 9 mm model (GLB), textured. Procedural tube arms and Pistol.mesh()
 * remain as fallbacks if a model cannot be loaded.
 *
 * Both models are placed in the part frame (origin at the grip, +X along the barrel, +Y up,
 * +Z to the right) and drawn through one group matrix anchored near the SoldierRig socket, so
 * hands and pistol move as one group under sway.
 *
 * Sway (merged from the glock-first-person branch): [WeaponSway] gives the pistol its weight —
 * lag on turns, footfall sag, breathing, the run pose and the cover pull-in. The branch applied
 * it in camera space to a camera-space gun; here the same outputs are applied in the soldier
 * frame to the whole arms+pistol group, rotated about the grip, so the hands stay on the gun.
 * Axis mapping camera -> soldier: camera right = soldier +Z, up = +Y, forward = +X, so the
 * branch rotX (muzzle pitch) is a rotation about soldier Z and rotY (yaw) about soldier Y.
 */
class ViewModel(ctx: Context) {

    /** FPS arms, skin-baked into the grip pose, FN pistol filtered out, diffuse texture on. */
    private val fpsArms: GlbRender? =
        GlbRender.load(ctx, RIG_PATH, textures = true, prepare = { m -> prepareArms(m) }) { armsPlacement() }

    /** Off: the SWAT model's arms are stretched (no joints). Set to true only with a rigged arm model. */
    private val useSwatArms = false

    private val prog = Prog(VS, FS)
    private val arms = DynMesh()
    private val skinned: SkinnedMesh? = if (useSwatArms) loadSkin(ctx) else null
    private val skinProg: Prog? = if (skinned != null) Prog(VS_SKIN, FS) else null
    private val skinPose = SkinPose()
    private val boneBuf = Array(SkinRig.BONES) { FloatArray(16) }
    private val pistolGlb: GlbRender? =
        GlbRender.load(ctx, PISTOL_PATH, textures = true, prepare = { m -> GlbConvert.select(m) { true } }) { m -> pistolPlacement(m) }
    private val pistolFallback: GpuMesh? = if (pistolGlb == null) GpuMesh(Pistol.mesh()) else null
    private val model = FloatArray(16)
    private val swayMat = FloatArray(16)
    private val groupMat = FloatArray(16)

    /**
     * Draws the arms and the pistol. [vp] is the camera view-projection, [hdr] the scene HDR scale.
     * [swayRotX]/[swayRotY] and [swayOffX]/[swayOffY] are the [WeaponSway] outputs (radians and
     * metres, camera-space meaning: rotX pitches the muzzle, rotY yaws it, offX is to the right,
     * offY is up); they are applied in the soldier frame about the grip, see [swayMatrix].
     */
    fun draw(
        soldier: SoldierRig, bodyYaw: Float, ox: Float, oy: Float, oz: Float,
        vp: FloatArray, hdr: Float, sunDir: FloatArray, sunCol: FloatArray, ambient: Float,
        swayRotX: Float, swayRotY: Float, swayOffX: Float, swayOffY: Float
    ) {
        modelMatrix(model, bodyYaw, ox, oy, oz)
        val sk0 = soldier.socket
        // group anchor: the grip, pushed forward/up/right from the socket so the forearms enter
        // the frame from the bottom corners and the pistol sits low-centre (bodycam view)
        val gripX = sk0[12] + GROUP_FWD
        val gripY = sk0[13] + GROUP_LIFT
        val gripZ = sk0[14] + GROUP_RIGHT
        groupMatrix(groupMat, gripX, gripY, gripZ)
        swayMatrix(swayMat, gripX, gripY, gripZ, swayRotX, swayRotY, swayOffX, swayOffY)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        val rig = fpsArms
        val sk = skinned
        val sp = skinProg
        if (rig != null) {
            // FPS arms in the authored grip pose, textured, in the part frame via uSocket
            prog.use()
            prog.mat("uVP", vp)
            prog.mat("uModel", model)
            prog.mat("uSway", swayMat)
            lights(prog, sunDir, sunCol, ambient, hdr)
            prog.mat("uSocket", groupMat)
            prog.i("uTex", 0)
            rig.draw(prog)
        } else if (sk != null && sp != null) {
            skinPose.update(soldier)
            for (i in 0 until SkinRig.BONES) System.arraycopy(skinPose.mats, i * 16, boneBuf[i], 0, 16)
            sp.use()
            sp.mat("uVP", vp)
            sp.mat("uModel", model)
            sp.mat("uSway", swayMat)
            for (i in 0 until SkinRig.BONES) sp.mat("uBone[$i]", boneBuf[i])
            lights(sp, sunDir, sunCol, ambient, hdr)
            sp.f3("uBaseColor", 0.16f, 0.17f, 0.15f)
            sp.f("uHasTex", 0f)
            sk.draw()
        } else {
            val md = MeshData()
            buildArms(soldier, md)
            arms.update(md)
            prog.use()
            prog.mat("uVP", vp)
            prog.mat("uModel", model)
            prog.mat("uSway", swayMat)
            lights(prog, sunDir, sunCol, ambient, hdr)
            prog.mat("uSocket", IDENT)
            prog.f3("uBaseColor", 0.16f, 0.17f, 0.15f)
            prog.f("uHasTex", 0f)
            arms.draw()
        }

        // the one pistol: same group matrix as the arms, so the grip stays in the hands under sway
        prog.use()
        prog.mat("uVP", vp)
        prog.mat("uModel", model)
        prog.mat("uSway", swayMat)
        lights(prog, sunDir, sunCol, ambient, hdr)
        prog.mat("uSocket", groupMat)
        prog.i("uTex", 0)
        val glb = pistolGlb
        if (glb != null) glb.draw(prog) else {
            prog.f3("uBaseColor", 0.09f, 0.09f, 0.10f)
            prog.f("uHasTex", 0f)
            pistolFallback?.draw()
        }
    }

    private fun lights(p: Prog, sunDir: FloatArray, sunCol: FloatArray, ambient: Float, hdr: Float) {
        p.f3("uSunDir", sunDir[0], sunDir[1], sunDir[2])
        p.f3("uSunCol", sunCol[0], sunCol[1], sunCol[2])
        p.f("uAmbient", ambient)
        p.f("uHdr", hdr)
    }

    /**
     * Procedural arms: each arm is one tapered tube from the shoulder through the elbow to the wrist,
     * so the elbow bends with the rig and nothing stretches. Radii are a soldier's sleeve:
     * thick at the shoulder, thinner at the wrist. The fists are closed on the grip and the foregrip.
     */
    private fun buildArms(s: SoldierRig, md: MeshData) {
        md.tube(listOf(pt(s, SoldierRig.P_SHOULDER_L), pt(s, SoldierRig.P_ELBOW_L), pt(s, SoldierRig.P_WRIST_L)),
            floatArrayOf(0.054f, 0.043f, 0.036f), 8, 1f, 1f)
        md.tube(listOf(pt(s, SoldierRig.P_SHOULDER_R), pt(s, SoldierRig.P_ELBOW_R), pt(s, SoldierRig.P_WRIST_R)),
            floatArrayOf(0.054f, 0.043f, 0.036f), 8, 1f, 1f)
        fist(md, s, SoldierRig.P_WRIST_L, SoldierRig.P_HAND_TIP_L)
        fist(md, s, SoldierRig.P_WRIST_R, SoldierRig.P_HAND_TIP_R)
    }

    /** A fist closed on the grip or foregrip: a short, thick tube from the wrist along the hand. */
    private fun fist(md: MeshData, s: SoldierRig, wrist: Int, tip: Int) {
        md.tube(listOf(pt(s, wrist), pt(s, tip)), floatArrayOf(0.042f, 0.046f), 8, 1f, 1f)
    }

    private fun pt(s: SoldierRig, p: Int) = V3(s.pointX(p), s.pointY(p), s.pointZ(p))

    /** The SWAT model's arms, skinned. Null when the model cannot be read: the procedural arms take over. */
    private fun loadSkin(ctx: Context): SkinnedMesh? = try {
        val bytes = ctx.assets.open(SKIN_PATH).use { it.readBytes() }
        val model = Glb.parse(bytes)
        SkinBuild.build(GlbConvert.toChunks(model, SKIN_SCALE))
    } catch (e: Exception) {
        Log.e("ViewModel", "arm skin not loaded: ${e.message}")
        null
    }

    companion object {
        /** Packed into the APK from the repository's assets/ folder. */
        const val PISTOL_PATH = "effects/models/weapons/9_mm_black_pistol.glb"
        /** The SWAT model: its geometry is in centimetres, so it is scaled to metres. */
        const val SKIN_PATH = "effects/models/body/rocketbox.glb"
        /** Rigged FPS arms (63 joints, walk/run/shot/reload animations, FN 502 in the same file). */
        const val RIG_PATH = "effects/models/body/fps_animations_fn_502_tactical.glb"
        /** Group anchor offsets from the SoldierRig socket origin, soldier frame metres. */
        const val GROUP_FWD = 0.10f
        const val GROUP_LIFT = 0.06f
        const val GROUP_RIGHT = 0.04f
        private val SKIN_SCALE = floatArrayOf(
            0.01f, 0f, 0f, 0f,
            0f, 0.01f, 0f, 0f,
            0f, 0f, 0.01f, 0f,
            0f, 0f, 0f, 1f
        )
        /** Muzzle-to-grip length of the pistol, metres (a full-size 9 mm is about 0.20 m). */
        const val PISTOL_LENGTH = 0.20f

        private val IDENT = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )

        /**
         * Pistol model -> part frame (origin at the grip, +X along the barrel, +Y up, +Z to the right).
         * Checked on the model itself: the barrel runs along model +Z (muzzle at high Z), the grip sits
         * at the low-Z end and at the bottom, and model +X is the thickness of the gun.
         * Mapping: part X = model Z, part Y = model Y, part Z = -model X, scaled to PISTOL_LENGTH.
         * Column-major: column 0 = image of model X, column 1 = model Y, column 2 = model Z, column 3 = offset.
         */
        private fun pistolPlacement(m: GlbModel): FloatArray {
            val b = GlbConvert.bounds(m)
            val len = b[5] - b[2]
            require(len > 1e-6f) { "pistol has no length" }
            val s = PISTOL_LENGTH / len
            // grip origin: centre across the thickness, a little above the bottom, near the rear end
            val ox = (b[0] + b[3]) / 2f
            val oy = b[1] + 0.6f * (b[4] - b[1])
            val oz = b[2] + 0.12f * len
            return floatArrayOf(
                0f, 0f, -s, 0f,
                0f, s, 0f, 0f,
                s, 0f, 0f, 0f,
                -s * oz, -s * oy, s * ox, 1f
            )
        }

        /** True for the arms primitive of the FPS model (mesh arms_arms_0, material "arms"). */
        fun isArmPrimitive(p: GlbPrimitive): Boolean =
            p.materialName == "arms" || p.meshName.startsWith("arms")

        /** True for the FN pistol primitive inside the FPS arms model (mesh 502_1_low.001_gun_0). */
        fun isFpsGunPrimitive(p: GlbPrimitive): Boolean =
            p.meshName.contains("gun") || p.meshName.contains("502")

        /**
         * Load-time preparation of the FPS arms model: keep only the arms primitive (the FN pistol
         * inside the file is cut out here, in code), bake the skin into the authored grip pose and
         * prune the image list to the arms diffuse texture.
         */
        fun prepareArms(m: GlbModel): GlbModel {
            val arms = GlbConvert.select(m) { isArmPrimitive(it) }
            return if (arms.prims.isNotEmpty()) arms else GlbConvert.select(m) { !isFpsGunPrimitive(it) }
        }

        /**
         * FPS arms model (skin-baked, metres: X lateral, Y up, Z toward the muzzle) -> part frame
         * (origin at the grip, +X along the barrel, +Y up, +Z to the right).
         * Measured on the model: the FN gun inside it spans x[-0.103,-0.042] y[-0.074,0.140]
         * z[0.184,0.453]; at scale 0.75 that is a 0.20 m pistol, matching the Glock's part-frame
         * bounds x[-0.024,0.176] y[-0.093,0.062]. So the reference point (-0.0725, 0.0573, 0.216)
         * (gun centre line, grip) maps to the part origin and the hands land on the Glock grip.
         * Mapping: part X = 0.75*(model Z - 0.216), part Y = 0.75*(model Y - 0.0573),
         * part Z = -0.75*(model X + 0.0725). Column-major.
         */
        fun armsPlacement(): FloatArray {
            val s = 0.75f
            return floatArrayOf(
                0f, 0f, -s, 0f,
                0f, s, 0f, 0f,
                s, 0f, 0f, 0f,
                -s * 0.216f, -s * 0.0573f, -s * 0.0725f, 1f
            )
        }

        /** Part frame -> soldier frame: identity rotation, origin at the grip point. */
        fun groupMatrix(out: FloatArray, gripX: Float, gripY: Float, gripZ: Float) {
            out.fill(0f)
            out[0] = 1f; out[5] = 1f; out[10] = 1f; out[15] = 1f
            out[12] = gripX; out[13] = gripY; out[14] = gripZ
        }

        /**
         * Soldier frame -> world. Rotation about Y by the body yaw, origin on the ground at the feet.
         * Same convention as Game.kt: forward (cos, sin) in x and z, right = (-sin, cos).
         */
        fun modelMatrix(out: FloatArray, bodyYaw: Float, ox: Float, oy: Float, oz: Float) {
            val c = cos(bodyYaw)
            val s = sin(bodyYaw)
            // column-major: column 0 = local +X (forward), column 1 = +Y, column 2 = local +Z (right)
            out[0] = c;  out[1] = 0f; out[2] = s;  out[3] = 0f
            out[4] = 0f; out[5] = 1f; out[6] = 0f; out[7] = 0f
            out[8] = -s; out[9] = 0f; out[10] = c; out[11] = 0f
            out[12] = ox; out[13] = oy; out[14] = oz; out[15] = 1f
        }

        /**
         * Weapon sway in the soldier frame, column-major: rotation about the grip point
         * ([gripX], [gripY], [gripZ] — the socket origin) plus a small offset, so the hands
         * stay on the gun while the muzzle moves. [rotX]/[rotY] and [offX]/[offY] keep the
         * camera-space meaning of [WeaponSway] (rotX pitches the muzzle down when negative,
         * rotY yaws it, offX is to the right, offY is up); mapped to the soldier frame
         * (forward +X, up +Y, right +Z) that is R = Rz(rotX) * Ry(rotY) and offset
         * (0, offY, offX). Identity when all four inputs are zero.
         */
        fun swayMatrix(
            out: FloatArray, gripX: Float, gripY: Float, gripZ: Float,
            rotX: Float, rotY: Float, offX: Float, offY: Float
        ) {
            val ca = cos(rotX); val sa = sin(rotX); val cb = cos(rotY); val sb = sin(rotY)
            // R rows: (ca*cb, -sa, ca*sb) / (sa*cb, ca, sa*sb) / (-sb, 0, cb)
            out[0] = ca * cb; out[1] = sa * cb; out[2] = -sb; out[3] = 0f
            out[4] = -sa; out[5] = ca; out[6] = 0f; out[7] = 0f
            out[8] = ca * sb; out[9] = sa * sb; out[10] = cb; out[11] = 0f
            // t = grip + offset - R * grip
            out[12] = gripX - (out[0] * gripX + out[4] * gripY + out[8] * gripZ)
            out[13] = gripY + offY - (out[1] * gripX + out[5] * gripY + out[9] * gripZ)
            out[14] = gripZ + offX - (out[2] * gripX + out[6] * gripY + out[10] * gripZ)
            out[15] = 1f
        }

        private const val VS = """
#version 300 es
precision highp float;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNor;
layout(location=2) in vec2 aUv;
uniform mat4 uVP;
uniform mat4 uModel;   // soldier frame -> world
uniform mat4 uSway;    // weapon sway in the soldier frame, about the grip
uniform mat4 uSocket;  // part frame -> soldier frame (identity for the arms)
out vec3 vWorld;
out vec3 vNor;
out vec2 vUv;
void main(){
  vec4 lp = uSway * uSocket * vec4(aPos, 1.0);
  vec4 wp = uModel * lp;
  vWorld = wp.xyz;
  vNor = mat3(uModel) * (mat3(uSway) * (mat3(uSocket) * aNor));
  vUv = aUv;
  gl_Position = uVP * wp;
}
"""

        // skinned arms (currently off, see useSwatArms): each vertex follows up to four bones of the SoldierRig pose
        private const val VS_SKIN = """
#version 300 es
precision highp float;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNor;
layout(location=2) in vec4 aJoint;
layout(location=3) in vec4 aWeight;
uniform mat4 uVP;
uniform mat4 uModel;   // soldier frame -> world
uniform mat4 uSway;    // weapon sway in the soldier frame, about the grip
uniform mat4 uBone[10];
out vec3 vWorld;
out vec3 vNor;
out vec2 vUv;
void main(){
  mat4 sk = aWeight.x * uBone[int(aJoint.x)]
          + aWeight.y * uBone[int(aJoint.y)]
          + aWeight.z * uBone[int(aJoint.z)]
          + aWeight.w * uBone[int(aJoint.w)];
  vec4 lp = uSway * sk * vec4(aPos, 1.0);
  vec4 wp = uModel * lp;
  vWorld = wp.xyz;
  vNor = mat3(uModel) * (mat3(uSway) * (mat3(sk) * aNor));
  vUv = vec2(0.0);
  gl_Position = uVP * wp;
}
"""

        // shadowless: the viewmodel only takes the sun and the sky fill.
        // Textured chunks sample their diffuse map (arms sleeves/gloves, pistol); flat fallbacks
        // set uHasTex = 0 and use uBaseColor alone.
        private const val FS = """
#version 300 es
precision highp float;
in vec3 vWorld;
in vec3 vNor;
in vec2 vUv;
uniform sampler2D uTex;
uniform float uHasTex;
uniform vec3 uBaseColor;
uniform vec3 uSunDir;
uniform vec3 uSunCol;
uniform float uAmbient;
uniform float uHdr;
out vec4 o;
void main(){
  vec3 N = normalize(vNor);
  float ndl = max(dot(N, uSunDir), 0.0);
  vec3 sky = mix(vec3(0.74, 0.82, 0.92), vec3(0.30, 0.50, 0.86), clamp(N.y * 0.5 + 0.5, 0.0, 1.0));
  vec3 albedo = uBaseColor * (uHasTex > 0.5 ? texture(uTex, vUv).rgb : vec3(1.0));
  vec3 col = albedo * (uAmbient * sky + uSunCol * ndl);
  o = vec4(col * uHdr, 1.0);
}
"""
    }
}

/** Vertex buffer that is re-uploaded every frame, for geometry whose pose changes. */
class DynMesh {
    private val vao: Int
    private val vbo: Int
    private val ibo: Int
    private var count = 0

    init {
        val a = IntArray(1)
        GLES30.glGenVertexArrays(1, a, 0)
        vao = a[0]
        val b = IntArray(2)
        GLES20.glGenBuffers(2, b, 0)
        vbo = b[0]
        ibo = b[1]
        GLES30.glBindVertexArray(vao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 32, 0)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, 32, 12)
        GLES20.glEnableVertexAttribArray(2)
        GLES20.glVertexAttribPointer(2, 2, GLES20.GL_FLOAT, false, 32, 24)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBindVertexArray(0)
    }

    /** Uploads [md] (interleaved pos, normal, uv; 16-bit indices). */
    fun update(md: MeshData) {
        count = md.idx.n
        if (count == 0) return
        val verts = md.v.toArray()
        GLES30.glBindVertexArray(vao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.size * 4, floatBuf(verts), GLES20.GL_STREAM_DRAW)
        val idx = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in 0 until count) idx.put(md.idx.a[i].toShort())
        idx.position(0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, count * 2, idx, GLES20.GL_STREAM_DRAW)
        GLES30.glBindVertexArray(0)
    }

    fun draw() {
        if (count == 0) return
        GLES30.glBindVertexArray(vao)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, count, GLES20.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindVertexArray(0)
    }
}

/**
 * Weight of the pistol (step 3) and the run and cover poses (steps 4-5). Every part is a spring:
 * the gun trails a turn of the head, dips on each footfall and comes back, breathes at rest and
 * droops slightly when still; at a run it drops and swings out to the right; near a wall it is
 * pulled in and down. Each output is smoothed by its spring, so nothing jumps.
 */
class WeaponSway {
    private val yawS = Spring(5.5f, 0.75f)     // heavy gun lags the head
    private val pitchS = Spring(5.5f, 0.75f)
    private val sagS = Spring(6f, 0.45f)       // footfall dip, springs back
    private val runS = Spring(2.6f, 1f)        // run blend, slow return when the run stops
    private val coverS = Spring(6f, 0.9f)      // pulled in at walls

    private var prevYaw = 0f
    private var prevPitch = 0f
    private var inited = false

    /** Gun rotation about the hold point, radians, and offset in metres, camera space. */
    var rotX = 0f; private set
    var rotY = 0f; private set
    var offX = 0f; private set
    var offY = 0f; private set

    /**
     * @param yaw, pitch the look angles (rad), @param speed walking speed, @param maxSpeed for normalising,
     * @param phase footstep phase, @param time seconds, @param cover 0 in the open, 1 pressed to a wall.
     */
    fun update(dt: Float, yaw: Float, pitch: Float, speed: Float, maxSpeed: Float, phase: Float, time: Float, cover: Float) {
        if (dt <= 0f) return
        if (!inited) { prevYaw = yaw; prevPitch = pitch; inited = true }
        val yawRate = ((yaw - prevYaw) / dt).coerceIn(-8f, 8f)
        val pitchRate = ((pitch - prevPitch) / dt).coerceIn(-8f, 8f)
        prevYaw = yaw; prevPitch = pitch

        val move = (speed / maxSpeed).coerceIn(0f, 1f)
        val run = runS.step(((move - 0.7f) / 0.3f).coerceIn(0f, 1f), dt)
        val boost = 1f + run                    // the weight shows more at a run

        // lag behind the look: trails the turn, settles with a small overshoot
        val lagY = yawS.step((-yawRate * 0.03f).coerceIn(-0.12f, 0.12f) * boost, dt)
        val lagP = pitchS.step((-pitchRate * 0.03f).coerceIn(-0.10f, 0.10f) * boost, dt)
        // footfall: each strike dips the gun, the spring brings it back
        val s = sin(PI.toFloat() * phase)
        val impact = (1f - abs(s)).pow(6)
        val sag = sagS.step(-impact * 0.015f * move * boost, dt)
        // breathing at rest, a slow droop when still
        val rest = 1f - move
        val breath = sin(time * 1.6f)
        // cover: pulled in (left, towards the body) and down
        val c = coverS.step(cover, dt)

        rotY = lagY - 0.25f * run + 0.10f * c
        rotX = lagP - 0.55f * run - 0.20f * c
        offX = s * 0.012f * move * boost + 0.03f * run - 0.06f * c
        offY = sag - 0.02f * run - 0.05f * c - 0.008f * rest + breath * 0.003f * (0.4f + 0.6f * rest)
    }
}
