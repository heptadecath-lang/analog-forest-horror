package dev.analogforest

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One triangle primitive. Unskinned primitives have node transforms baked in (glTF model space).
 * Skinned primitives keep their raw bind-pose vertices plus JOINTS_0/WEIGHTS_0; call
 * [GlbConvert.bakeSkin] (or [GlbConvert.select]) before drawing them, otherwise they render as
 * the unposed bind mesh. pos/nor are xyz per vertex, uv is uv per vertex, idx indexes into them.
 */
class GlbPrimitive(
    val pos: FloatArray,
    val nor: FloatArray,
    val uv: FloatArray,
    val idx: IntArray,
    val color: FloatArray,   // baseColorFactor / diffuseFactor, rgba
    val image: Int,          // glTF image index of the diffuse texture, -1 if none
    val meshName: String = "",
    val materialName: String = "",
    val nodeName: String = "",
    val nodePath: String = "",   // full ancestor chain, e.g. .../Tourelle_01_61/Object_54
    val normalImage: Int = -1,   // glTF image index of the tangent-space normal map, -1 if none
    val mrImage: Int = -1,       // metallic-roughness texture (G=roughness, B=metallic), -1 if none
    val roughness: Float = 1f,   // pbrMetallicRoughness.roughnessFactor
    val metallic: Float = 0f,    // pbrMetallicRoughness.metallicFactor
    val skin: Int = -1,
    val joints: IntArray? = null,
    val weights: FloatArray? = null
) {
    val vertexCount get() = pos.size / 3
}

/** One glTF skin: joint node indices and their inverse bind matrices (column-major, 16 floats each). */
class GlbSkin(val joints: IntArray, val inverseBind: FloatArray)

/**
 * images[i] holds the encoded bytes (PNG/JPEG) of glTF image i, empty when it is not embedded.
 * nodeWorlds[i] is node i's global transform in the file's node pose (column-major), used for skinning.
 */
class GlbModel(
    val prims: List<GlbPrimitive>,
    val images: List<ByteArray>,
    val skins: List<GlbSkin> = emptyList(),
    val nodeWorlds: List<FloatArray> = emptyList(),
    val nodeNames: List<String> = emptyList()
) {
    val vertexCount: Int get() = prims.fold(0) { acc, p -> acc + p.vertexCount }
    val indexCount: Int get() = prims.fold(0) { acc, p -> acc + p.idx.size }
}

/**
 * glTF 2.0 binary (.glb) loader. Unskinned meshes are baked into model space. Skinned meshes keep
 * raw vertices and skin data so [GlbConvert] can bake the file's node pose (the authored grip pose
 * of an FPS arms rig) instead of drawing the unposed bind mesh. Animations are not played.
 */
object Glb {
    private const val MAGIC = 0x46546C67            // "glTF"
    private const val CHUNK_JSON = 0x4E4F534A       // "JSON"
    private const val CHUNK_BIN = 0x004E4942        // "BIN\0"

    fun parse(data: ByteArray): GlbModel {
        require(data.size >= 20) { "GLB too short: ${data.size} bytes" }
        val hdr = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        require(hdr.getInt(0) == MAGIC) { "not a GLB file: bad magic" }
        val version = hdr.getInt(4)
        require(version == 2) { "unsupported glTF version $version" }
        val total = hdr.getInt(8)
        require(total in 20..data.size) { "bad GLB length $total" }

        var json: String? = null
        var bin = ByteArray(0)
        var off = 12
        while (off + 8 <= total) {
            val len = hdr.getInt(off)
            val type = hdr.getInt(off + 4)
            val start = off + 8
            require(len >= 0 && start + len <= total) { "chunk overruns the file at $off" }
            when (type) {
                CHUNK_JSON -> json = String(data, start, len, Charsets.UTF_8)
                CHUNK_BIN -> bin = data.copyOfRange(start, start + len)
            }
            off = start + len
        }
        val text = json ?: throw IllegalArgumentException("GLB has no JSON chunk")
        @Suppress("UNCHECKED_CAST")
        val root = Json.parse(text) as? Map<String, Any?> ?: throw IllegalArgumentException("GLB JSON is not an object")
        return Builder(root, bin).build()
    }

    private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    private class Builder(private val g: Map<String, Any?>, private val bin: ByteArray) {
        private val bb: ByteBuffer = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
        private val accessors = objs("accessors")
        private val views = objs("bufferViews")
        private val meshes = objs("meshes")
        private val nodes = objs("nodes")
        private val materials = objs("materials")
        private val textures = objs("textures")
        private val images = objs("images")
        private val skins = objs("skins")

        private fun objs(key: String): List<Map<String, Any?>> =
            (g[key] as? List<*>)?.map {
                @Suppress("UNCHECKED_CAST")
                it as Map<String, Any?>
            } ?: emptyList()

        private fun int(o: Map<String, Any?>, k: String, def: Int): Int = (o[k] as? Number)?.toInt() ?: def
        private fun dbl(o: Map<String, Any?>, k: String, def: Double): Double = (o[k] as? Number)?.toDouble() ?: def

        private fun componentSize(ct: Int): Int = when (ct) {
            5120, 5121 -> 1
            5122, 5123 -> 2
            5125, 5126 -> 4
            else -> throw IllegalArgumentException("unsupported componentType $ct")
        }

        private fun componentCount(type: String): Int = when (type) {
            "SCALAR" -> 1
            "VEC2" -> 2
            "VEC3" -> 3
            "VEC4" -> 4
            "MAT4" -> 16
            else -> throw IllegalArgumentException("unsupported accessor type $type")
        }

        private fun readComponent(p: Int, ct: Int, normalized: Boolean): Float = when (ct) {
            5126 -> bb.getFloat(p)
            5120 -> bb.get(p).toFloat().let { if (normalized) maxOf(it / 127f, -1f) else it }
            5121 -> (bb.get(p).toInt() and 0xff).toFloat().let { if (normalized) it / 255f else it }
            5122 -> bb.getShort(p).toFloat().let { if (normalized) maxOf(it / 32767f, -1f) else it }
            5123 -> (bb.getShort(p).toInt() and 0xffff).toFloat().let { if (normalized) it / 65535f else it }
            5125 -> (bb.getInt(p).toLong() and 0xffffffffL).toFloat()
            else -> throw IllegalArgumentException("unsupported componentType $ct")
        }

        /** Reads accessor [ai] as floats (count * components), honouring byteStride and normalized. */
        private fun readFloats(ai: Int): FloatArray {
            require(ai in accessors.indices) { "accessor $ai out of range" }
            val a = accessors[ai]
            val count = int(a, "count", 0)
            val nc = componentCount(a["type"] as? String ?: "")
            val ct = int(a, "componentType", 0)
            val csz = componentSize(ct)
            val out = FloatArray(count * nc)
            val vi = int(a, "bufferView", -1)
            if (vi < 0) return out // sparse/zero accessor: all zeros
            val v = views[vi]
            val elem = csz * nc
            val stride = int(v, "byteStride", 0).let { if (it == 0) elem else it }
            val base = int(v, "byteOffset", 0) + int(a, "byteOffset", 0)
            val normalized = a["normalized"] == true
            if (count > 0) require(base + (count - 1) * stride + elem <= bin.size) { "accessor $ai overruns the BIN chunk" }
            for (i in 0 until count) for (c in 0 until nc) {
                out[i * nc + c] = readComponent(base + i * stride + c * csz, ct, normalized)
            }
            return out
        }

        /** Reads an index accessor as ints. */
        private fun readIndices(ai: Int): IntArray {
            require(ai in accessors.indices) { "accessor $ai out of range" }
            val a = accessors[ai]
            val count = int(a, "count", 0)
            val ct = int(a, "componentType", 0)
            val csz = componentSize(ct)
            val vi = int(a, "bufferView", -1)
            require(vi >= 0) { "index accessor $ai has no bufferView" }
            val v = views[vi]
            val stride = int(v, "byteStride", 0).let { if (it == 0) csz else it }
            val base = int(v, "byteOffset", 0) + int(a, "byteOffset", 0)
            if (count > 0) require(base + (count - 1) * stride + csz <= bin.size) { "indices overrun the BIN chunk" }
            return IntArray(count) { i ->
                val p = base + i * stride
                when (ct) {
                    5121 -> bb.get(p).toInt() and 0xff
                    5123 -> bb.getShort(p).toInt() and 0xffff
                    5125 -> {
                        val u = bb.getInt(p).toLong() and 0xffffffffL
                        require(u <= Int.MAX_VALUE) { "index too large: $u" }
                        u.toInt()
                    }
                    else -> throw IllegalArgumentException("unsupported index componentType $ct")
                }
            }
        }

        private fun localMatrix(n: Map<String, Any?>): FloatArray {
            (n["matrix"] as? List<*>)?.let { m ->
                require(m.size == 16) { "node matrix must have 16 values" }
                return FloatArray(16) { (m[it] as Number).toFloat() }
            }
            val t = (n["translation"] as? List<*>)?.map { (it as Number).toFloat() } ?: listOf(0f, 0f, 0f)
            val r = (n["rotation"] as? List<*>)?.map { (it as Number).toFloat() } ?: listOf(0f, 0f, 0f, 1f)
            val s = (n["scale"] as? List<*>)?.map { (it as Number).toFloat() } ?: listOf(1f, 1f, 1f)
            val x = r[0]; val y = r[1]; val z = r[2]; val w = r[3]
            // rotation from a unit quaternion, column-major, scale folded into the columns
            return floatArrayOf(
                (1 - 2 * (y * y + z * z)) * s[0], 2 * (x * y + z * w) * s[0], 2 * (x * z - y * w) * s[0], 0f,
                2 * (x * y - z * w) * s[1], (1 - 2 * (x * x + z * z)) * s[1], 2 * (y * z + x * w) * s[1], 0f,
                2 * (x * z + y * w) * s[2], 2 * (y * z - x * w) * s[2], (1 - 2 * (x * x + y * y)) * s[2], 0f,
                t[0], t[1], t[2], 1f
            )
        }

        /** Column-major 4x4 product a * b. */
        private fun mul4(a: FloatArray, b: FloatArray): FloatArray {
            val o = FloatArray(16)
            for (c in 0 until 4) for (r in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + r] * b[c * 4 + k]
                o[c * 4 + r] = sum
            }
            return o
        }

        fun build(): GlbModel {
            val scenes = objs("scenes")
            val sceneIdx = int(g, "scene", 0)
            val roots: List<Int> = when {
                scenes.isNotEmpty() -> (scenes.getOrNull(sceneIdx)?.get("nodes") as? List<*>)?.map { (it as Number).toInt() } ?: emptyList()
                else -> nodes.indices.toList()
            }
            // global transform of every node (joints included), for skinning
            val parentOf = IntArray(nodes.size) { -1 }
            for (i in nodes.indices) {
                (nodes[i]["children"] as? List<*>)?.forEach { parentOf[(it as Number).toInt()] = i }
            }
            val worlds = arrayOfNulls<FloatArray>(nodes.size)
            fun worldOf(ni: Int, depth: Int): FloatArray {
                require(depth < 64) { "node hierarchy deeper than 64" }
                worlds[ni]?.let { return it }
                val local = localMatrix(nodes[ni])
                val p = parentOf[ni]
                val w = if (p >= 0) mul4(worldOf(p, depth + 1), local) else local
                worlds[ni] = w
                return w
            }
            for (i in nodes.indices) worldOf(i, 0)

            val out = ArrayList<GlbPrimitive>()
            fun visit(ni: Int, depth: Int, path: String = "") {
                require(depth < 64) { "node hierarchy deeper than 64" }
                require(ni in nodes.indices) { "node $ni out of range" }
                val node = nodes[ni]
                val myPath = if (path.isEmpty()) (node["name"] as? String ?: "") else path + "/" + (node["name"] as? String ?: "")
                val mi = int(node, "mesh", -1)
                if (mi >= 0) {
                    val prims = meshes[mi]["primitives"] as? List<*> ?: emptyList<Any?>()
                    for (p in prims) {
                        @Suppress("UNCHECKED_CAST")
                        addPrimitive(
                            p as Map<String, Any?>, worlds[ni]!!, out,
                            meshName = meshes[mi]["name"] as? String ?: "",
                            nodeName = node["name"] as? String ?: "",
                            nodePath = myPath,
                            skin = int(node, "skin", -1)
                        )
                    }
                }
                (node["children"] as? List<*>)?.forEach { visit((it as Number).toInt(), depth + 1, myPath) }
            }
            for (r in roots) visit(r, 0)
            return GlbModel(out, imageBytes(), parseSkins(), worlds.map { it ?: IDENTITY }, nodes.map { it["name"] as? String ?: "" })
        }

        private fun parseSkins(): List<GlbSkin> = skins.map { sk ->
            val joints = (sk["joints"] as? List<*>)?.map { (it as Number).toInt() } ?: emptyList()
            val ibmAcc = int(sk, "inverseBindMatrices", -1)
            val ibm = if (ibmAcc >= 0) readFloats(ibmAcc) else FloatArray(joints.size * 16) { if (it % 17 == 0) 1f else 0f }
            require(ibm.size >= joints.size * 16) { "skin inverse bind matrices too short" }
            GlbSkin(joints.toIntArray(), ibm)
        }

        private fun imageBytes(): List<ByteArray> = images.map { img ->
            val vi = int(img, "bufferView", -1)
            if (vi < 0) ByteArray(0) else {
                val v = views[vi]
                val base = int(v, "byteOffset", 0)
                val len = int(v, "byteLength", 0)
                require(base + len <= bin.size) { "image overruns the BIN chunk" }
                bin.copyOfRange(base, base + len)
            }
        }

        private fun addPrimitive(
            p: Map<String, Any?>, world: FloatArray, out: MutableList<GlbPrimitive>,
            meshName: String, nodeName: String, nodePath: String, skin: Int
        ) {
            if (int(p, "mode", 4) != 4) return // triangles only
            val attrs = p["attributes"] as? Map<*, *> ?: throw IllegalArgumentException("primitive without attributes")
            val posAcc = (attrs["POSITION"] as? Number)?.toInt() ?: throw IllegalArgumentException("primitive without POSITION")
            val pos = readFloats(posAcc)
            val n = pos.size / 3
            val nor = (attrs["NORMAL"] as? Number)?.let { readFloats(it.toInt()) }
            val uv = (attrs["TEXCOORD_0"] as? Number)?.let { readFloats(it.toInt()) } ?: FloatArray(n * 2)
            val idx = (p["indices"] as? Number)?.let { readIndices(it.toInt()) } ?: IntArray(n) { it }
            require(idx.size % 3 == 0) { "index count ${idx.size} is not a multiple of 3" }
            for (i in idx) require(i in 0 until n) { "index $i outside 0 until $n" }

            val mat = (p["material"] as? Number)?.toInt()?.let { materials.getOrNull(it) }
            val pbr = mat?.get("pbrMetallicRoughness") as? Map<*, *>
            // KHR_materials_pbrSpecularGlossiness (Sketchfab FPS arms): diffuseTexture is the albedo
            val specGloss = (mat?.get("extensions") as? Map<*, *>)
                ?.get("KHR_materials_pbrSpecularGlossiness") as? Map<*, *>
            val factor = ((pbr?.get("baseColorFactor") ?: specGloss?.get("diffuseFactor")) as? List<*>)
                ?.map { (it as Number).toFloat() }
            val color = if (factor != null && factor.size == 4) factor.toFloatArray() else floatArrayOf(1f, 1f, 1f, 1f)
            val tex = ((pbr?.get("baseColorTexture") ?: specGloss?.get("diffuseTexture")) as? Map<*, *>)
                ?.get("index") as? Number
            val image = tex?.let { textures.getOrNull(it.toInt()) }?.let { int(it, "source", -1) } ?: -1
            fun texImage(info: Any?): Int {
                val texIdx = (info as? Map<*, *>)?.get("index") as? Number ?: return -1
                return textures.getOrNull(texIdx.toInt())?.let { int(it, "source", -1) } ?: -1
            }
            val normalImage = texImage(mat?.get("normalTexture"))
            val mrImage = texImage(pbr?.get("metallicRoughnessTexture"))
            val roughness = (pbr?.get("roughnessFactor") as? Number)?.toFloat() ?: 1f
            // glTF default metallicFactor is 1, but only meaningful with an MR texture;
            // untextured Sketchfab armour without the factor is painted metal, not bare metal
            val metallic = (pbr?.get("metallicFactor") as? Number)?.toFloat() ?: if (mrImage >= 0) 1f else 0f

            val joints = (attrs["JOINTS_0"] as? Number)?.let { ja ->
                val jf = readFloats(ja.toInt())
                IntArray(jf.size) { jf[it].toInt() }
            }
            val weights = (attrs["WEIGHTS_0"] as? Number)?.let { readFloats(it.toInt()) }
            val skinned = skin >= 0 && joints != null && weights != null &&
                joints.size == n * 4 && weights.size == n * 4
            val wp: FloatArray
            val wn: FloatArray
            if (skinned) {
                // raw bind-pose vertices: GlbConvert.bakeSkin poses them with the joint matrices
                wp = pos
                wn = if (nor != null && nor.size == n * 3) nor else generateNormals(wp, idx)
            } else {
                wp = FloatArray(n * 3)
                for (i in 0 until n) transformPoint(world, pos[i * 3], pos[i * 3 + 1], pos[i * 3 + 2], wp, i * 3)
                wn = if (nor != null && nor.size == n * 3) transformNormals(world, nor) else generateNormals(wp, idx)
            }
            out.add(
                GlbPrimitive(
                    wp, wn, uv, idx, color, image,
                    normalImage = normalImage, mrImage = mrImage,
                    roughness = roughness, metallic = metallic,
                    meshName = meshName,
                    materialName = mat?.get("name") as? String ?: "",
                    nodeName = nodeName,
                    nodePath = nodePath,
                    skin = if (skinned) skin else -1,
                    joints = if (skinned) joints else null,
                    weights = if (skinned) weights else null
                )
            )
        }

        private fun transformPoint(m: FloatArray, x: Float, y: Float, z: Float, o: FloatArray, at: Int) {
            o[at] = m[0] * x + m[4] * y + m[8] * z + m[12]
            o[at + 1] = m[1] * x + m[5] * y + m[9] * z + m[13]
            o[at + 2] = m[2] * x + m[6] * y + m[10] * z + m[14]
        }

        /** Normals through the inverse transpose (cofactor matrix), so non-uniform scale keeps them perpendicular. */
        private fun transformNormals(m: FloatArray, nor: FloatArray): FloatArray {
            val a00 = m[0]; val a01 = m[4]; val a02 = m[8]
            val a10 = m[1]; val a11 = m[5]; val a12 = m[9]
            val a20 = m[2]; val a21 = m[6]; val a22 = m[10]
            val c00 = a11 * a22 - a12 * a21
            val c01 = -(a10 * a22 - a12 * a20)
            val c02 = a10 * a21 - a11 * a20
            val c10 = -(a01 * a22 - a02 * a21)
            val c11 = a00 * a22 - a02 * a20
            val c12 = -(a00 * a21 - a01 * a20)
            val c20 = a01 * a12 - a02 * a11
            val c21 = -(a00 * a12 - a02 * a10)
            val c22 = a00 * a11 - a01 * a10
            val det = a00 * c00 + a01 * c01 + a02 * c02
            val sgn = if (det < 0f) -1f else 1f
            val o = FloatArray(nor.size)
            for (i in 0 until nor.size / 3) {
                val x = nor[i * 3]; val y = nor[i * 3 + 1]; val z = nor[i * 3 + 2]
                var nx = sgn * (c00 * x + c01 * y + c02 * z)
                var ny = sgn * (c10 * x + c11 * y + c12 * z)
                var nz = sgn * (c20 * x + c21 * y + c22 * z)
                val l = sqrt(nx * nx + ny * ny + nz * nz)
                if (l > 1e-12f) { nx /= l; ny /= l; nz /= l } else { nx = 0f; ny = 1f; nz = 0f }
                o[i * 3] = nx; o[i * 3 + 1] = ny; o[i * 3 + 2] = nz
            }
            return o
        }

        /** Flat-ish normals from the faces when the file has none. */
        private fun generateNormals(p: FloatArray, idx: IntArray): FloatArray {
            val o = FloatArray(p.size)
            var t = 0
            while (t < idx.size) {
                val a = idx[t] * 3; val b = idx[t + 1] * 3; val c = idx[t + 2] * 3
                val ux = p[b] - p[a]; val uy = p[b + 1] - p[a + 1]; val uz = p[b + 2] - p[a + 2]
                val vx = p[c] - p[a]; val vy = p[c + 1] - p[a + 1]; val vz = p[c + 2] - p[a + 2]
                val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
                for (k in intArrayOf(a, b, c)) { o[k] += nx; o[k + 1] += ny; o[k + 2] += nz }
                t += 3
            }
            for (i in 0 until o.size / 3) {
                val x = o[i * 3]; val y = o[i * 3 + 1]; val z = o[i * 3 + 2]
                val l = sqrt(x * x + y * y + z * z)
                if (l > 1e-12f) { o[i * 3] = x / l; o[i * 3 + 1] = y / l; o[i * 3 + 2] = z / l } else { o[i * 3 + 1] = 1f }
            }
            return o
        }
    }
}
