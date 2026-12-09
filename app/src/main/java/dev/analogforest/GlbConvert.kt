package dev.analogforest

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Engine-ready piece of a model: one MeshData (16-bit indices) plus its material. */
class GlbChunk(val md: MeshData, val color: FloatArray, val image: Int)

/** Pure Kotlin: turns a parsed GLB into MeshData chunks the engine draws. No GL, no Android. */
object GlbConvert {
    /** Keeps every chunk below this vertex count, so 16-bit indices stay valid. */
    const val MAX_VERTS = 65000

    /**
     * @param xf column-major 4x4 placement (rotation, uniform scale, translation). Normals take its
     * rotation part only, which is correct for uniform scale.
     */
    fun toChunks(model: GlbModel, xf: FloatArray): List<GlbChunk> {
        val out = ArrayList<GlbChunk>()
        for (prim in model.prims) {
            val n = prim.vertexCount
            // place every vertex once up front
            val wp = FloatArray(n * 3)
            val wn = FloatArray(n * 3)
            for (i in 0 until n) {
                val x = prim.pos[i * 3]; val y = prim.pos[i * 3 + 1]; val z = prim.pos[i * 3 + 2]
                wp[i * 3] = xf[0] * x + xf[4] * y + xf[8] * z + xf[12]
                wp[i * 3 + 1] = xf[1] * x + xf[5] * y + xf[9] * z + xf[13]
                wp[i * 3 + 2] = xf[2] * x + xf[6] * y + xf[10] * z + xf[14]
                val nx = prim.nor[i * 3]; val ny = prim.nor[i * 3 + 1]; val nz = prim.nor[i * 3 + 2]
                var rx = xf[0] * nx + xf[4] * ny + xf[8] * nz
                var ry = xf[1] * nx + xf[5] * ny + xf[9] * nz
                var rz = xf[2] * nx + xf[6] * ny + xf[10] * nz
                val l = sqrt(rx * rx + ry * ry + rz * rz)
                if (l > 1e-12f) { rx /= l; ry /= l; rz /= l } else { ry = 1f }
                wn[i * 3] = rx; wn[i * 3 + 1] = ry; wn[i * 3 + 2] = rz
            }
            // split triangles into chunks; each chunk renumbers only the vertices it uses
            var md = MeshData()
            val map = IntArray(n) { -1 }
            val used = ArrayList<Int>()
            var t = 0
            while (t < prim.idx.size) {
                val corners = intArrayOf(prim.idx[t], prim.idx[t + 1], prim.idx[t + 2])
                var fresh = 0
                for (c in corners) if (map[c] == -1) fresh++
                if (md.vertexCount + fresh > MAX_VERTS) {
                    out.add(GlbChunk(md, prim.color, prim.image))
                    md = MeshData()
                    for (u in used) map[u] = -1
                    used.clear()
                }
                for (c in corners) {
                    if (map[c] == -1) {
                        map[c] = md.vert(
                            V3(wp[c * 3], wp[c * 3 + 1], wp[c * 3 + 2]),
                            V3(wn[c * 3], wn[c * 3 + 1], wn[c * 3 + 2]),
                            prim.uv[c * 2], prim.uv[c * 2 + 1]
                        )
                        used.add(c)
                    }
                }
                md.tri(map[corners[0]], map[corners[1]], map[corners[2]])
                t += 3
            }
            if (!md.isEmpty()) out.add(GlbChunk(md, prim.color, prim.image))
        }
        return out
    }

    /** Bounding box of the model in its own (glTF) space, after node transforms. */
    fun bounds(model: GlbModel): FloatArray {
        val b = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (p in model.prims) for (i in 0 until p.vertexCount) for (c in 0..2) {
            val v = p.pos[i * 3 + c]
            if (v < b[c]) b[c] = v
            if (v > b[3 + c]) b[3 + c] = v
        }
        return b
    }

    /**
     * Placement that stands the model on the ground: uniform scale so its height is [heightM],
     * footprint centre at (x, z), lowest point at [groundY], turned by [yaw] about Y.
     * Model forward is taken as +Z: yaw of -PI/2 turns it to face -X.
     */
    fun placeOnGround(model: GlbModel, x: Float, z: Float, groundY: Float, heightM: Float, yaw: Float): FloatArray {
        val b = bounds(model)
        val h = b[4] - b[1]
        require(h > 1e-6f) { "model has no height" }
        val s = heightM / h
        val c = cos(yaw)
        val sn = sin(yaw)
        // rotation about Y times scale, column-major: x' = c*x + sn*z, z' = -sn*x + c*z
        val m0 = c * s; val m2 = -sn * s
        val m5 = s
        val m8 = sn * s; val m10 = c * s
        // footprint centre at the lowest point, in model space
        val cx = (b[0] + b[3]) / 2f
        val cy = b[1]
        val cz = (b[2] + b[5]) / 2f
        val tx = x - (m0 * cx + m8 * cz)
        val ty = groundY - m5 * cy
        val tz = z - (m2 * cx + m10 * cz)
        return floatArrayOf(m0, 0f, m2, 0f, 0f, m5, 0f, 0f, m8, 0f, m10, 0f, tx, ty, tz, 1f)
    }
}
