package dev.analogforest

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Engine-ready piece of a model: one MeshData (16-bit indices) plus its material. */
class GlbChunk(
    val md: MeshData, val color: FloatArray, val image: Int,
    val normalImage: Int = -1, val mrImage: Int = -1,
    val roughness: Float = 1f, val metallic: Float = 0f
)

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
                    out.add(GlbChunk(md, prim.color, prim.image, prim.normalImage, prim.mrImage, prim.roughness, prim.metallic))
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
            if (!md.isEmpty()) out.add(GlbChunk(md, prim.color, prim.image, prim.normalImage, prim.mrImage, prim.roughness, prim.metallic))
        }
        return out
    }

    /**
     * Merges chunks sharing image+base colour into as few MeshData as the
     * 16-bit index limit allows. Static FPV assets (map: 305 prims, vehicles:
     * 260 prims) would otherwise cost ~565 draw calls per frame.
     */
    fun mergeChunks(chunks: List<GlbChunk>): List<GlbChunk> {
        val out = ArrayList<GlbChunk>()
        val open = HashMap<String, GlbChunk>()
        for (c in chunks) {
            val key = "${c.image}|${c.normalImage}|${c.mrImage}|${c.roughness}|${c.metallic}|${c.color[0]}|${c.color[1]}|${c.color[2]}"
            val cur = open[key]
            if (cur != null && cur.md.vertexCount + c.md.vertexCount <= MAX_VERTS) {
                cur.md.append(c.md)
            } else {
                val md = MeshData(); md.append(c.md)
                val merged = GlbChunk(md, c.color, c.image, c.normalImage, c.mrImage, c.roughness, c.metallic)
                out.add(merged); open[key] = merged
            }
        }
        return out
    }

    /**
     * Bakes skinned primitives into model space with the file's node pose:
     * vertex' = sum_k weight_k * (jointWorld_k * inverseBind_k) * vertex.
     * This is what turns an FPS arms rig from its unposed bind mesh (fingers spread) into the
     * authored grip pose. Unskinned primitives pass through unchanged. Pure logic, no GL.
     */
    fun bakeSkin(model: GlbModel): GlbModel {
        if (model.skins.isEmpty() || model.prims.none { it.skin >= 0 }) return model
        // joint matrices per skin, computed once: global joint transform * inverse bind
        val jointMats = model.skins.map { skin ->
            Array(skin.joints.size) { j ->
                val world = model.nodeWorlds.getOrNull(skin.joints[j])
                    ?: floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
                mul4(world, skin.inverseBind, j * 16)
            }
        }
        val prims = model.prims.map { prim ->
            val joints = prim.joints
            val weights = prim.weights
            if (prim.skin < 0 || joints == null || weights == null || prim.skin >= jointMats.size) {
                prim
            } else {
                val mats = jointMats[prim.skin]
                val n = prim.vertexCount
                val pos = FloatArray(n * 3)
                val nor = FloatArray(n * 3)
                for (i in 0 until n) {
                    var wSum = 0f
                    for (k in 0 until 4) wSum += weights[i * 4 + k]
                    if (wSum <= 1e-6f) wSum = 1f
                    val x = prim.pos[i * 3]; val y = prim.pos[i * 3 + 1]; val z = prim.pos[i * 3 + 2]
                    val nx = prim.nor[i * 3]; val ny = prim.nor[i * 3 + 1]; val nz = prim.nor[i * 3 + 2]
                    var ox = 0f; var oy = 0f; var oz = 0f
                    var onx = 0f; var ony = 0f; var onz = 0f
                    for (k in 0 until 4) {
                        val w = weights[i * 4 + k] / wSum
                        if (w == 0f) continue
                        val m = mats[joints[i * 4 + k].coerceIn(0, mats.size - 1)]
                        ox += w * (m[0] * x + m[4] * y + m[8] * z + m[12])
                        oy += w * (m[1] * x + m[5] * y + m[9] * z + m[13])
                        oz += w * (m[2] * x + m[6] * y + m[10] * z + m[14])
                        onx += w * (m[0] * nx + m[4] * ny + m[8] * nz)
                        ony += w * (m[1] * nx + m[5] * ny + m[9] * nz)
                        onz += w * (m[2] * nx + m[6] * ny + m[10] * nz)
                    }
                    pos[i * 3] = ox; pos[i * 3 + 1] = oy; pos[i * 3 + 2] = oz
                    val l = sqrt(onx * onx + ony * ony + onz * onz)
                    if (l > 1e-12f) { onx /= l; ony /= l; onz /= l } else { onx = 0f; ony = 1f; onz = 0f }
                    nor[i * 3] = onx; nor[i * 3 + 1] = ony; nor[i * 3 + 2] = onz
                }
                GlbPrimitive(
                    pos, nor, prim.uv, prim.idx, prim.color, prim.image,
                    normalImage = prim.normalImage, mrImage = prim.mrImage,
                    roughness = prim.roughness, metallic = prim.metallic,
                    meshName = prim.meshName, materialName = prim.materialName, nodeName = prim.nodeName, nodePath = prim.nodePath
                )
            }
        }
        return GlbModel(prims, model.images, model.skins, model.nodeWorlds, model.nodeNames)
    }

    /**
     * Keeps only the primitives [keep] accepts, bakes skinning, and prunes/remaps the image list
     * to the textures the kept primitives actually use (so filtered-out parts upload nothing).
     * This is how the FN pistol inside the FPS arms model is cut out in code at load time:
     * keep the arms primitive, drop the gun primitive, no GLB editing needed.
     */
    fun select(model: GlbModel, keep: (GlbPrimitive) -> Boolean): GlbModel {
        val baked = bakeSkin(model)
        val kept = baked.prims.filter(keep)
        val remap = HashMap<Int, Int>()
        val images = ArrayList<ByteArray>()
        fun remapImg(i: Int) = if (i >= 0 && i < baked.images.size) {
            remap.getOrPut(i) { images.add(baked.images[i]); images.size - 1 }
        } else -1
        val prims = kept.map { prim ->
            val img = remapImg(prim.image)
            val nImg = remapImg(prim.normalImage)
            val mrImg = remapImg(prim.mrImage)
            if (img == prim.image && nImg == prim.normalImage && mrImg == prim.mrImage) prim else GlbPrimitive(
                prim.pos, prim.nor, prim.uv, prim.idx, prim.color, img,
                normalImage = nImg, mrImage = mrImg,
                roughness = prim.roughness, metallic = prim.metallic,
                meshName = prim.meshName, materialName = prim.materialName, nodeName = prim.nodeName, nodePath = prim.nodePath
            )
        }
        return GlbModel(prims, images)
    }

    /** Column-major 4x4 product a * b, where b starts at [bOff] in its array. */
    private fun mul4(a: FloatArray, b: FloatArray, bOff: Int): FloatArray {
        val o = FloatArray(16)
        for (c in 0 until 4) for (r in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += a[k * 4 + r] * b[bOff + c * 4 + k]
            o[c * 4 + r] = sum
        }
        return o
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
