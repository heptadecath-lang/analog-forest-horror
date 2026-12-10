package dev.analogforest

import android.opengl.GLES20
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * First-person arms and pistol, bodycam view.
 *
 * The soldier skeleton is solved in its own frame (forward +X, right +Z, origin on the floor
 * between the feet). This file places that frame in the world with a model matrix, so the arms
 * follow the body yaw and the chest-mounted camera. Own shader, so Shaders.kt is untouched.
 * Only the arms (no torso, no head) are drawn: the chest would fill the lens.
 */
class ViewModel {

    private val prog = Prog(VS, FS)
    private val arms = DynMesh()
    private val pistol = GpuMesh(Pistol.mesh())
    private val model = FloatArray(16)

    /** Draws the arms and the pistol. [vp] is the camera view-projection, [hdr] the scene HDR scale. */
    fun draw(
        soldier: SoldierRig, bodyYaw: Float, ox: Float, oy: Float, oz: Float,
        vp: FloatArray, hdr: Float, sunDir: FloatArray, sunCol: FloatArray, ambient: Float
    ) {
        modelMatrix(model, bodyYaw, ox, oy, oz)
        val md = MeshData()
        buildArms(soldier, md)
        arms.update(md)

        prog.use()
        prog.mat("uVP", vp)
        prog.mat("uModel", model)
        prog.f3("uSunDir", sunDir[0], sunDir[1], sunDir[2])
        prog.f3("uSunCol", sunCol[0], sunCol[1], sunCol[2])
        prog.f("uAmbient", ambient)
        prog.f("uHdr", hdr)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        // sleeves and gloves: dark, matte
        prog.mat("uSocket", IDENT)
        prog.f3("uBase", 0.16f, 0.17f, 0.15f)
        arms.draw()

        // pistol: placed by the right-hand socket (origin at the grip, +X along the barrel)
        prog.mat("uSocket", soldier.socket)
        prog.f3("uBase", 0.09f, 0.09f, 0.10f)
        pistol.draw()
    }

    /** Arms and hands as tubes, same radii as SoldierRig.buildMesh. */
    private fun buildArms(s: SoldierRig, md: MeshData) {
        arm(md, s, SoldierRig.P_SHOULDER_L, SoldierRig.P_ELBOW_L, SoldierRig.P_WRIST_L)
        arm(md, s, SoldierRig.P_SHOULDER_R, SoldierRig.P_ELBOW_R, SoldierRig.P_WRIST_R)
        md.tube(listOf(pt(s, SoldierRig.P_WRIST_L), pt(s, SoldierRig.P_HAND_TIP_L)), floatArrayOf(0.03f, 0.025f), 6, 1f, 1f)
        md.tube(listOf(pt(s, SoldierRig.P_WRIST_R), pt(s, SoldierRig.P_HAND_TIP_R)), floatArrayOf(0.03f, 0.025f), 6, 1f, 1f)
    }

    private fun arm(md: MeshData, s: SoldierRig, a: Int, b: Int, c: Int) {
        md.tube(listOf(pt(s, a), pt(s, b), pt(s, c)), floatArrayOf(0.05f, 0.04f, 0.035f), 6, 1f, 1f)
    }

    private fun pt(s: SoldierRig, p: Int) = V3(s.pointX(p), s.pointY(p), s.pointZ(p))

    companion object {
        private val IDENT = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )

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

        private const val VS = """
#version 300 es
precision highp float;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNor;
layout(location=2) in vec2 aUv;
uniform mat4 uVP;
uniform mat4 uModel;   // soldier frame -> world
uniform mat4 uSocket;  // part frame -> soldier frame (identity for the arms)
out vec3 vWorld;
out vec3 vNor;
void main(){
  vec4 lp = uSocket * vec4(aPos, 1.0);
  vec4 wp = uModel * lp;
  vWorld = wp.xyz;
  vNor = mat3(uModel) * (mat3(uSocket) * aNor);
  gl_Position = uVP * wp;
}
"""

        // flat, shadowless: the viewmodel only takes the sun and the sky fill
        private const val FS = """
#version 300 es
precision highp float;
in vec3 vWorld;
in vec3 vNor;
uniform vec3 uBase;
uniform vec3 uSunDir;
uniform vec3 uSunCol;
uniform float uAmbient;
uniform float uHdr;
out vec4 o;
void main(){
  vec3 N = normalize(vNor);
  float ndl = max(dot(N, uSunDir), 0.0);
  vec3 sky = mix(vec3(0.74, 0.82, 0.92), vec3(0.30, 0.50, 0.86), clamp(N.y * 0.5 + 0.5, 0.0, 1.0));
  vec3 col = uBase * (uAmbient * sky + uSunCol * ndl);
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
