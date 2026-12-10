package dev.analogforest

import android.opengl.GLES20
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import kotlin.math.*

/**
 * Arm skinning for the first-person view, built from the SWAT model (rocketbox.glb, m157-swat).
 *
 * The model has no skeleton, so the weights are computed from distance: each vertex is pulled by up
 * to four bones, and each bone is a segment between two joints in the model's rest pose. The bones
 * follow SoldierRig: a bone turns from its rest direction to the current one and moves with its
 * start joint. Only the arm vertices are kept, the rest of the body is not drawn in the viewmodel.
 * Units: metres, soldier frame (forward +X, right +Z, Y up).
 */
object SkinRig {
    const val BONES = 10
    /** Width of the falloff around each bone, metres. Smaller is sharper, larger is softer. */
    const val SIGMA = 0.08f
    /**
     * Arms start this far out from the body's centre line (metres). Closer vertices belong to the torso:
     * the shoulder bones reach over the chest, so without this cut the torso sides were drawn as arms.
     */
    const val ARM_MIN_Z = 0.12f

    const val B_SPINE = 0
    const val B_NECK = 1
    const val B_HIP_L = 2
    const val B_SHIN_L = 3
    const val B_HIP_R = 4
    const val B_SHIN_R = 5
    const val B_UPPER_L = 6
    const val B_FORE_L = 7
    const val B_UPPER_R = 8
    const val B_FORE_R = 9

    /** Rig joint points at each end of a bone (SoldierRig point indices). */
    val RIG_A = intArrayOf(
        SoldierRig.P_PELVIS, SoldierRig.P_CHEST,
        SoldierRig.P_HIP_L, SoldierRig.P_KNEE_L, SoldierRig.P_HIP_R, SoldierRig.P_KNEE_R,
        SoldierRig.P_SHOULDER_L, SoldierRig.P_ELBOW_L, SoldierRig.P_SHOULDER_R, SoldierRig.P_ELBOW_R
    )
    val RIG_B = intArrayOf(
        SoldierRig.P_CHEST, SoldierRig.P_CROWN,
        SoldierRig.P_KNEE_L, SoldierRig.P_ANKLE_L, SoldierRig.P_KNEE_R, SoldierRig.P_ANKLE_R,
        SoldierRig.P_ELBOW_L, SoldierRig.P_WRIST_L, SoldierRig.P_ELBOW_R, SoldierRig.P_WRIST_R
    )

    /**
     * The same bones in the model's rest pose, metres, measured on the rocketbox geometry:
     * the arms sit closer to the body than SoldierRig's rest pose, and the elbows are higher.
     */
    val MODEL_A: Array<FloatArray> = arrayOf(
        v(0f, 0.95f, 0f), v(0f, 1.42f, 0f),
        v(0f, 0.95f, -0.18f), v(0f, 0.50f, -0.18f), v(0f, 0.95f, 0.18f), v(0f, 0.50f, 0.18f),
        v(0.02f, 1.42f, -0.18f), v(0.02f, 1.22f, -0.16f), v(0.02f, 1.40f, 0.15f), v(0.02f, 1.16f, 0.21f)
    )
    val MODEL_B: Array<FloatArray> = arrayOf(
        v(0f, 1.42f, 0f), v(0f, 1.78f, 0f),
        v(0f, 0.50f, -0.18f), v(0f, 0.12f, -0.18f), v(0f, 0.50f, 0.18f), v(0f, 0.12f, 0.18f),
        v(0.02f, 1.22f, -0.16f), v(0.07f, 0.96f, -0.14f), v(0.02f, 1.16f, 0.21f), v(0f, 0.96f, 0.13f)
    )

    private fun v(x: Float, y: Float, z: Float) = floatArrayOf(x, y, z)

    /** Fills [bi] with the four strongest bones at (x, y, z) and [bw] with their weights, summing to 1. */
    fun weights(x: Float, y: Float, z: Float, bi: IntArray, bw: FloatArray) {
        val w = FloatArray(BONES)
        for (b in 0 until BONES) {
            val d = segDist(x, y, z, MODEL_A[b], MODEL_B[b])
            w[b] = exp(-(d * d) / (2f * SIGMA * SIGMA))
        }
        var total = 0f
        for (k in 0 until 4) {
            var best = 0
            for (b in 1 until BONES) if (w[b] > w[best]) best = b
            bi[k] = best
            bw[k] = w[best]
            total += w[best]
            w[best] = -1f   // taken: the next pass skips it
        }
        if (total < 1e-20f) {
            bw[0] = 1f; bw[1] = 0f; bw[2] = 0f; bw[3] = 0f
        } else {
            for (k in 0 until 4) bw[k] /= total
        }
    }

    private fun segDist(x: Float, y: Float, z: Float, a: FloatArray, b: FloatArray): Float {
        val abx = b[0] - a[0]; val aby = b[1] - a[1]; val abz = b[2] - a[2]
        val apx = x - a[0]; val apy = y - a[1]; val apz = z - a[2]
        val len2 = abx * abx + aby * aby + abz * abz
        val t = ((apx * abx + apy * aby + apz * abz) / len2).coerceIn(0f, 1f)
        val dx = apx - t * abx; val dy = apy - t * aby; val dz = apz - t * abz
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}

/** Builds the GPU mesh of the arms from the model chunks (already in metres, soldier frame). */
object SkinBuild {
    /** Floats per vertex: position 3, normal 3, bone indices 4, bone weights 4. */
    const val FLOATS = 14

    fun build(chunks: List<GlbChunk>): SkinnedMesh? {
        val verts = ArrayList<Float>()
        val idx = ArrayList<Int>()
        val bi = IntArray(4)
        val bw = FloatArray(4)
        var count = 0
        for (c in chunks) {
            val md = c.md
            val n = md.vertexCount
            val src = md.v.toArray()          // interleaved: pos 3, normal 3, uv 2
            val map = IntArray(n) { -1 }
            for (i in 0 until n) {
                val x = src[i * 8]; val y = src[i * 8 + 1]; val z = src[i * 8 + 2]
                // the body box: legs, torso, head and arms; props out to the sides are dropped
                if (abs(x) > 0.4f || y < -0.01f || y > 1.85f || abs(z) > 0.3f) continue
                // the arms hang outside the chest: vertices nearer the centre line are torso
                if (abs(z) < SkinRig.ARM_MIN_Z) continue
                SkinRig.weights(x, y, z, bi, bw)
                if (bi[0] < SkinRig.B_UPPER_L || bi[0] > SkinRig.B_FORE_R) continue   // not an arm
                map[i] = count++
                verts.add(x); verts.add(y); verts.add(z)
                verts.add(src[i * 8 + 3]); verts.add(src[i * 8 + 4]); verts.add(src[i * 8 + 5])
                for (k in 0 until 4) verts.add(bi[k].toFloat())
                for (k in 0 until 4) verts.add(bw[k])
            }
            val ni = md.idx.n
            var t = 0
            while (t + 2 < ni) {
                val a = map[md.idx.a[t].toInt()]
                val b = map[md.idx.a[t + 1].toInt()]
                val cc = map[md.idx.a[t + 2].toInt()]
                if (a >= 0 && b >= 0 && cc >= 0) { idx.add(a); idx.add(b); idx.add(cc) }
                t += 3
            }
        }
        if (count == 0) return null
        val vf = FloatArray(verts.size) { verts[it] }
        val ix = IntArray(idx.size) { idx[it] }
        return SkinnedMesh(vf, ix)
    }
}

/** GPU side of the skinned arms: static vertex data (rest pose), posed each frame by the bone matrices. */
class SkinnedMesh(verts: FloatArray, idx: IntArray) {
    private val vao: Int
    private val vbo: Int
    private val ibo: Int
    private val count = idx.size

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
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.size * 4, floatBuf(verts), GLES20.GL_STATIC_DRAW)
        val stride = SkinBuild.FLOATS * 4
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, stride, 0)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, stride, 12)
        GLES20.glEnableVertexAttribArray(2)
        GLES20.glVertexAttribPointer(2, 4, GLES20.GL_FLOAT, false, stride, 24)
        GLES20.glEnableVertexAttribArray(3)
        GLES20.glVertexAttribPointer(3, 4, GLES20.GL_FLOAT, false, stride, 40)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, idx.size * 4, intBufOf(idx), GLES20.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)
    }

    fun draw() {
        if (count == 0) return
        GLES30.glBindVertexArray(vao)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, count, GLES20.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun intBufOf(a: IntArray): IntBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(a); position(0) }
}

/**
 * Bone matrices for the current SoldierRig pose, column-major 4x4 each, in metres.
 * Each bone: rotate from its rest direction (SoldierRig's own rest pose) to the current direction,
 * then move with its start joint: M = T(m + delta) * R * T(-m), where m is the model joint and
 * delta is how far the rig joint moved. At rest every matrix is the identity.
 */
class SkinPose {
    private val rest = SoldierRig()   // the rig in its rest pose
    val mats = FloatArray(SkinRig.BONES * 16)
    private val r = FloatArray(9)

    fun update(s: SoldierRig) {
        for (b in 0 until SkinRig.BONES) {
            val a = SkinRig.RIG_A[b]
            val e = SkinRig.RIG_B[b]
            val d0x = rest.pointX(e) - rest.pointX(a)
            val d0y = rest.pointY(e) - rest.pointY(a)
            val d0z = rest.pointZ(e) - rest.pointZ(a)
            val d1x = s.pointX(e) - s.pointX(a)
            val d1y = s.pointY(e) - s.pointY(a)
            val d1z = s.pointZ(e) - s.pointZ(a)
            val l0 = sqrt(d0x * d0x + d0y * d0y + d0z * d0z).coerceAtLeast(1e-6f)
            val l1 = sqrt(d1x * d1x + d1y * d1y + d1z * d1z).coerceAtLeast(1e-6f)
            rotate(r, d0x / l0, d0y / l0, d0z / l0, d1x / l1, d1y / l1, d1z / l1)

            val dax = s.pointX(a) - rest.pointX(a)
            val day = s.pointY(a) - rest.pointY(a)
            val daz = s.pointZ(a) - rest.pointZ(a)
            val m = SkinRig.MODEL_A[b]
            // translation: the moved joint minus the rotated joint
            val tx = m[0] + dax - (r[0] * m[0] + r[1] * m[1] + r[2] * m[2])
            val ty = m[1] + day - (r[3] * m[0] + r[4] * m[1] + r[5] * m[2])
            val tz = m[2] + daz - (r[6] * m[0] + r[7] * m[1] + r[8] * m[2])

            val o = b * 16
            // column-major: column j holds column j of R
            for (j in 0 until 3) for (i in 0 until 3) mats[o + j * 4 + i] = r[i * 3 + j]
            mats[o + 3] = 0f; mats[o + 7] = 0f; mats[o + 11] = 0f
            mats[o + 12] = tx; mats[o + 13] = ty; mats[o + 14] = tz; mats[o + 15] = 1f
        }
    }

    /** Rodrigues rotation taking unit vector a to unit vector b, written row-major into [out]. */
    private fun rotate(out: FloatArray, ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float) {
        val c = ax * bx + ay * by + az * bz
        val kx = ay * bz - az * by
        val ky = az * bx - ax * bz
        val kz = ax * by - ay * bx
        val s2 = kx * kx + ky * ky + kz * kz
        if (s2 < 1e-10f) {
            out.fill(0f)
            out[0] = 1f; out[4] = 1f; out[8] = 1f
            return
        }
        val f = (1f - c) / s2
        out[0] = 1f - f * (ky * ky + kz * kz)
        out[1] = -kz + f * kx * ky
        out[2] = ky + f * kx * kz
        out[3] = kz + f * kx * ky
        out[4] = 1f - f * (kx * kx + kz * kz)
        out[5] = -kx + f * ky * kz
        out[6] = -ky + f * kx * kz
        out[7] = kx + f * ky * kz
        out[8] = 1f - f * (kx * kx + ky * ky)
    }
}
