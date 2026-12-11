package dev.analogforest

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The rigged first-person arms: skinned on the CPU and posed every frame by two-bone IK.
 *
 * Bones come from the node tree. The file's inverse bind matrices are not used, because they do not
 * match its node chain (the root scale is 0.01 and the armature 100), so the skin is built from the
 * nodes themselves. That is also the pose the loader draws, so the bind pose is unchanged.
 *
 * Matrices are row-major 4x4 (m[r * 4 + c]); [socket] is column-major for the shader.
 * Space: the rig's model frame, as baked by the loader. [socket] maps it into the soldier frame.
 */
class FpsRig private constructor(
    private val locals: Array<FloatArray>,
    private val children: Array<IntArray>,
    private val roots: IntArray,
    private val meshWorld: FloatArray,          // world of the skinned mesh node: the loader's bake
    private val jointNodes: IntArray,           // skin joint slot -> node
    private val skinToBind: Array<FloatArray>,  // slot -> inverse(bind global) * inverse(meshWorld)
    private val arms: Array<Arm>,               // [0] right, [1] left
    private val shoulderMidModel: FloatArray,
    private val prims: List<Prim>,
    private val tex: IntArray,
) {
    private val pose = Array(locals.size) { FloatArray(16) }
    private val over = Array(locals.size) { FloatArray(16) }
    private val overSet = BooleanArray(locals.size)
    private val skinMat = Array(jointNodes.size) { FloatArray(16) }

    /** Column-major: model frame -> soldier frame. Set by [update]. */
    val socket = FloatArray(16)

    /** One arm: bind joints (model frame), the bind rotations, and the bone lengths. */
    private class Arm(
        val up: Int, val fore: Int, val hand: Int,
        val shoulder: FloatArray, val elbow: FloatArray, val wrist: FloatArray,
        val l1: Float, val l2: Float,
        val rUp: FloatArray, val rFore: FloatArray,
        val grip: FloatArray,       // hand frame when holding the pistol (see gripFrame)
    )

    /** One skinned primitive: bind geometry, skin weights, and its GPU buffers. */
    private class Prim(
        val pos: FloatArray, val nor: FloatArray, val uv: FloatArray,
        val idx: ShortArray, val jnt: IntArray, val wgt: FloatArray,
        val color: FloatArray, val image: Int,
    ) {
        val vertexCount = pos.size / 3
        val scratch = FloatArray(vertexCount * 8)     // pos, normal, uv per vertex: stride 32 bytes
        private val vao: Int
        private val vbo: Int
        private val ibo: Int
        private val vb: FloatBuffer

        init {
            val a = IntArray(1)
            GLES30.glGenVertexArrays(1, a, 0)
            vao = a[0]
            val b = IntArray(2)
            GLES20.glGenBuffers(2, b, 0)
            vbo = b[0]
            ibo = b[1]
            vb = ByteBuffer.allocateDirect(scratch.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            GLES30.glBindVertexArray(vao)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, scratch.size * 4, null, GLES20.GL_DYNAMIC_DRAW)
            GLES20.glEnableVertexAttribArray(0)
            GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 32, 0)
            GLES20.glEnableVertexAttribArray(1)
            GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, 32, 12)
            GLES20.glEnableVertexAttribArray(2)
            GLES20.glVertexAttribPointer(2, 2, GLES20.GL_FLOAT, false, 32, 24)
            val sb = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
            sb.put(idx)
            sb.position(0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
            GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, idx.size * 2, sb, GLES20.GL_STATIC_DRAW)
            GLES30.glBindVertexArray(0)
        }

        /** Uploads [scratch] as this frame's vertices. */
        fun upload() {
            vb.clear()
            vb.put(scratch)
            vb.position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, scratch.size * 4, vb)
        }

        fun bind() = GLES30.glBindVertexArray(vao)
        val count: Int get() = idx.size
    }

    /**
     * Poses both arms for the soldier's hands and elbows, then skins them.
     * All points are in the soldier frame (forward +X, right +Z, up +Y). [shoulderMid] is the
     * soldier's shoulder midpoint: the rig's shoulders are placed on it, so the arms start there.
     */
    fun update(rightHand: FloatArray, rightElbow: FloatArray, leftHand: FloatArray, leftElbow: FloatArray,
               shoulderMid: FloatArray) {
        val m = shoulderMidModel
        // part = (model z, model y, -model x) + t, with t putting the rig's shoulder midpoint on shoulderMid
        val t0 = shoulderMid[0] - m[2]
        val t1 = shoulderMid[1] - m[1]
        val t2 = shoulderMid[2] + m[0]
        socket[0] = 0f;  socket[1] = 0f;  socket[2] = -1f; socket[3] = 0f
        socket[4] = 0f;  socket[5] = 1f;  socket[6] = 0f;  socket[7] = 0f
        socket[8] = 1f;  socket[9] = 0f;  socket[10] = 0f; socket[11] = 0f
        socket[12] = t0; socket[13] = t1; socket[14] = t2; socket[15] = 1f

        solve(arms[0], toModel(rightHand, t0, t1, t2), toModel(rightElbow, t0, t1, t2))
        solve(arms[1], toModel(leftHand, t0, t1, t2), toModel(leftElbow, t0, t1, t2))
        for (r in roots) walk(r, meshWorld)
        overSet.fill(false)

        for (s in jointNodes.indices) mul4(pose[jointNodes[s]], skinToBind[s], skinMat[s])
        for (p in prims) {
            skinPrim(p)
            p.upload()
        }
    }

    /** Draws the skinned arms. The caller sets uSocket to [socket] and the light uniforms. */
    fun draw(p: Prog) {
        for (prim in prims) {
            val id = if (prim.image >= 0 && prim.image < tex.size) tex[prim.image] else 0
            p.f3("uBaseColor", prim.color[0], prim.color[1], prim.color[2])
            p.f("uHasTex", if (id != 0) 1f else 0f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            prim.bind()
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, prim.count, GLES20.GL_UNSIGNED_SHORT, 0)
        }
        GLES30.glBindVertexArray(0)
    }

    private fun toModel(p: FloatArray, t0: Float, t1: Float, t2: Float): FloatArray =
        floatArrayOf(-(p[2] - t2), p[1] - t1, p[0] - t0)

    /** Two-bone IK for one arm: the upper arm and forearm reach [target], the elbow bends toward [pole]. */
    private fun solve(arm: Arm, target: FloatArray, pole: FloatArray) {
        val s = arm.shoulder
        val dv = sub(target, s)
        val d = len(dv)
        val dc = min(max(d, 1e-4f), arm.l1 + arm.l2 - 1e-4f)
        val u = if (d > 1e-6f) scale(dv, 1f / d) else floatArrayOf(1f, 0f, 0f)
        val a = (arm.l1 * arm.l1 - arm.l2 * arm.l2 + dc * dc) / (2f * dc)
        val h = sqrt(max(0f, arm.l1 * arm.l1 - a * a))
        val pv = sub(pole, s)
        val pp = sub(pv, scale(u, dot(pv, u)))
        val pdir = if (dot(pp, pp) > 1e-12f) norm(pp) else norm(cross(u, floatArrayOf(0f, 0f, 1f)))
        val elbow = add(s, add(scale(u, a), scale(pdir, h)))
        val wrist = add(s, scale(u, dc))
        // upper arm: turn the bind elbow direction onto the new elbow direction
        val d1 = rotBetween(norm(sub(arm.elbow, s)), norm(sub(elbow, s)))
        setOver(arm.up, mul3(d1, arm.rUp), s)
        // forearm: turn it so the wrist lands on the target
        val d2 = rotBetween(norm(mulv(d1, sub(arm.wrist, arm.elbow))), norm(sub(wrist, elbow)))
        setOver(arm.fore, mul3(d2, mul3(d1, arm.rFore)), elbow)
        // hand: wraps the pistol in its grip frame (the bind frame is the rifle's, and turns the fingers upward)
        setOver(arm.hand, arm.grip, wrist)
    }

    private fun setOver(node: Int, rot: FloatArray, o: FloatArray) {
        val m = over[node]
        for (r in 0 until 3) {
            for (c in 0 until 3) m[r * 4 + c] = rot[r * 3 + c]
            m[r * 4 + 3] = o[r]
        }
        m[12] = 0f; m[13] = 0f; m[14] = 0f; m[15] = 1f
        overSet[node] = true
    }

    /** Pose walk: a node is either overridden by IK or follows its parent through its local transform. */
    private fun walk(node: Int, parent: FloatArray) {
        val o = pose[node]
        if (overSet[node]) System.arraycopy(over[node], 0, o, 0, 16) else mul4(parent, locals[node], o)
        for (c in children[node]) walk(c, o)
    }

    private fun skinPrim(p: Prim) {
        val pos = p.pos
        val nor = p.nor
        val out = p.scratch
        var o = 0
        for (v in 0 until p.vertexCount) {
            val px = pos[v * 3]; val py = pos[v * 3 + 1]; val pz = pos[v * 3 + 2]
            val nx = nor[v * 3]; val ny = nor[v * 3 + 1]; val nz = nor[v * 3 + 2]
            var x = 0f; var y = 0f; var z = 0f
            var ax = 0f; var ay = 0f; var az = 0f
            for (k in 0 until 4) {
                val w = p.wgt[v * 4 + k]
                if (w <= 0f) continue
                val m = skinMat[p.jnt[v * 4 + k]]
                x += w * (m[0] * px + m[1] * py + m[2] * pz + m[3])
                y += w * (m[4] * px + m[5] * py + m[6] * pz + m[7])
                z += w * (m[8] * px + m[9] * py + m[10] * pz + m[11])
                ax += w * (m[0] * nx + m[1] * ny + m[2] * nz)
                ay += w * (m[4] * nx + m[5] * ny + m[6] * nz)
                az += w * (m[8] * nx + m[9] * ny + m[10] * nz)
            }
            val l = max(sqrt(ax * ax + ay * ay + az * az), 1e-6f)
            out[o++] = x; out[o++] = y; out[o++] = z
            out[o++] = ax / l; out[o++] = ay / l; out[o++] = az / l
            out[o++] = p.uv[v * 2]; out[o++] = p.uv[v * 2 + 1]
        }
    }

    companion object {
        private const val CHUNK_JSON = 0x4E4F534A
        private const val CHUNK_BIN = 0x004E4942

        /**
         * Grip directions in the soldier frame, right hand then left. Fingers run along the hand's local +Y
         * (its finger chains point that way in the file); the thumb sits on local +X for the right hand and
         * on -X for the left, which is why the left frame is mirrored.
         * Right hand: fingers curl forward-left around the grip, thumb forward and up on the frame.
         * Left hand: fingers curl forward-right under the right hand, thumb forward and up.
         */
        private val GRIP_FINGERS_R = floatArrayOf(0.35f, -0.10f, -0.93f)
        private val GRIP_THUMB_R = floatArrayOf(0.85f, 0.50f, 0.20f)
        private val GRIP_FINGERS_L = floatArrayOf(0.35f, -0.10f, 0.93f)
        private val GRIP_THUMB_L = floatArrayOf(0.85f, 0.50f, -0.20f)

        /**
         * Hand frame in the rig's model frame, row-major 3x3 with columns (local X, Y, Z) = (thumb side, fingers,
         * their cross product). Soldier -> model is model = (-part z, part y, part x) for each direction.
         */
        private fun gripFrame(fingers: FloatArray, thumb: FloatArray, mirror: Boolean): FloatArray {
            val y = norm(fingers)
            var x = norm(sub(thumb, scale(y, dot(thumb, y))))
            if (mirror) x = scale(x, -1f)
            val z = cross(x, y)
            val xm = floatArrayOf(-x[2], x[1], x[0])
            val ym = floatArrayOf(-y[2], y[1], y[0])
            val zm = floatArrayOf(-z[2], z[1], z[0])
            return floatArrayOf(xm[0], ym[0], zm[0], xm[1], ym[1], zm[1], xm[2], ym[2], zm[2])
        }

        /** Right arm, then left: upper arm, forearm and hand node names in the rig file. */
        private val ARM_NAMES = arrayOf(
            arrayOf("UpArm_R_09", "Forearm_R_010", "Hand_R_037"),
            arrayOf("UpArm_L_03", "Forearm_L_04", "Hand_L_015"),
        )

        /**
         * Loads the rig and its skinned arms. Meshes named [excludeMesh] are left out (the FN 502 in the file).
         * Returns null and logs when the file cannot be read, so the procedural arms stand in.
         */
        fun load(ctx: Context, path: String, excludeMesh: String): FpsRig? = try {
            val bytes = ctx.assets.open(path).use { it.readBytes() }
            val model = Glb.parse(bytes) { it != excludeMesh }
            build(bytes, model, excludeMesh)
        } catch (e: Exception) {
            Log.e("FpsRig", "rig $path not loaded: ${e.message}")
            null
        }

        private fun build(data: ByteArray, model: GlbModel, excludeMesh: String): FpsRig {
            val (text, bin) = chunks(data)
            @Suppress("UNCHECKED_CAST")
            val doc = Json.parse(text) as Map<String, Any?>
            val nodes = (doc["nodes"] as List<*>).map { it as Map<String, Any?> }
            val meshes = (doc["meshes"] as List<*>).map { it as Map<String, Any?> }
            val n = nodes.size
            val children = Array(n) { ints(nodes[it]["children"]) }
            val hasParent = BooleanArray(n)
            for (c in children) for (k in c) hasParent[k] = true
            val roots = (0 until n).filter { !hasParent[it] }.toIntArray()
            val locals = Array(n) { localOf(nodes[it]) }

            // glTF globals from the file's roots, then the skinned mesh node's world: the loader's bake
            val global = Array(n) { FloatArray(16) }
            for (r in roots) dfs(r, identity(), children, locals, global)

            val skin = (doc["skins"] as List<*>)[0] as Map<String, Any?>
            val jointNodes = ints(skin["joints"])
            val meshNode = (0 until n).first { i ->
                val mesh = (nodes[i]["mesh"] as? Number)?.toInt()
                mesh != null && nodes[i]["skin"] != null && meshes[mesh]["name"] != excludeMesh
            }
            val meshIdx = (nodes[meshNode]["mesh"] as Number).toInt()
            val meshWorld = global[meshNode].copyOf()
            val worldInv = affineInverse(meshWorld)
            val skinToBind = Array(jointNodes.size) { s ->
                val out = FloatArray(16)
                mul4(affineInverse(global[jointNodes[s]]), worldInv, out)
                out
            }

            // output-space bind pose: every node under the mesh world (what the loader draws)
            val bind = Array(n) { FloatArray(16) }
            for (r in roots) dfs(r, meshWorld, children, locals, bind)

            val arms = Array(2) { side ->
                val (up, fore, hand) = ARM_NAMES[side].map { name -> nodeNamed(nodes, name) }
                val s = origin(bind[up]); val e = origin(bind[fore]); val w = origin(bind[hand])
                val grip = if (side == 0) gripFrame(GRIP_FINGERS_R, GRIP_THUMB_R, false)
                           else gripFrame(GRIP_FINGERS_L, GRIP_THUMB_L, true)
                Arm(up, fore, hand, s, e, w, dist(s, e), dist(w, e),
                    rot3(bind[up]), rot3(bind[fore]), grip)
            }
            val mid = scale(add(arms[0].shoulder, arms[1].shoulder), 0.5f)

            // skinned primitives: geometry from the loader (baked), weights from the accessors
            val primDocs = (meshes[meshIdx]["primitives"] as List<*>).map { it as Map<String, Any?> }
                .filter { ((it["mode"] as? Number)?.toInt() ?: 4) == 4 }
            require(primDocs.size == model.prims.size) { "rig primitives ${primDocs.size} != ${model.prims.size}" }
            val prims = model.prims.mapIndexed { k, gp ->
                val attrs = primDocs[k]["attributes"] as Map<String, Any?>
                val jv = readVec4(doc, bin, (attrs["JOINTS_0"] as Number).toInt())
                val wv = readVec4(doc, bin, (attrs["WEIGHTS_0"] as Number).toInt())
                require(jv.size / 4 == gp.vertexCount) { "joint count does not match the mesh" }
                require(gp.vertexCount <= 65535) { "too many vertices for 16-bit indices" }
                Prim(
                    gp.pos, gp.nor, gp.uv,
                    ShortArray(gp.idx.size) { gp.idx[it].toShort() },
                    IntArray(jv.size) { jv[it].toInt() }, wv, gp.color, gp.image,
                )
            }
            val used = prims.map { it.image }.toSet()
            val tex = IntArray(model.images.size) { i ->
                if (i !in used || model.images[i].isEmpty()) 0 else GlbRender.uploadImage(model.images[i])
            }
            return FpsRig(locals, children, roots, meshWorld, jointNodes, skinToBind, arms, mid, prims, tex)
        }

        private fun nodeNamed(nodes: List<Map<String, Any?>>, name: String): Int =
            nodes.indexOfFirst { it["name"] == name }.also { require(it >= 0) { "rig has no node $name" } }

        /** Splits a GLB into its JSON text and BIN chunk. */
        private fun chunks(data: ByteArray): Pair<String, ByteArray> {
            val hdr = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val total = hdr.getInt(8)
            var json: String? = null
            var bin = ByteArray(0)
            var off = 12
            while (off + 8 <= total) {
                val len = hdr.getInt(off)
                val type = hdr.getInt(off + 4)
                val start = off + 8
                if (type == CHUNK_JSON) json = String(data, start, len, Charsets.UTF_8)
                if (type == CHUNK_BIN) bin = data.copyOfRange(start, start + len)
                off = start + len
            }
            return Pair(json ?: throw IllegalArgumentException("GLB has no JSON chunk"), bin)
        }

        /** Reads a VEC4 accessor (unsigned byte, unsigned short or float; normalised when flagged) as floats. */
        private fun readVec4(doc: Map<String, Any?>, bin: ByteArray, index: Int): FloatArray {
            val a = (doc["accessors"] as List<*>)[index] as Map<String, Any?>
            val v = (doc["bufferViews"] as List<*>)[(a["bufferView"] as Number).toInt()] as Map<String, Any?>
            val count = (a["count"] as Number).toInt()
            val ct = (a["componentType"] as Number).toInt()
            val size = when (ct) { 5121 -> 1; 5123 -> 2; 5126 -> 4; else -> throw IllegalArgumentException("component $ct") }
            val stride = (v["byteStride"] as? Number)?.toInt() ?: (4 * size)
            val base = ((v["byteOffset"] as? Number)?.toInt() ?: 0) + ((a["byteOffset"] as? Number)?.toInt() ?: 0)
            val normalised = a["normalized"] == true && ct != 5126
            val div = if (ct == 5121) 255f else 65535f
            val bb = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
            val out = FloatArray(count * 4)
            for (i in 0 until count) for (c in 0 until 4) {
                val o = base + i * stride + c * size
                val x = when (ct) {
                    5121 -> (bb.get(o).toInt() and 0xFF).toFloat()
                    5123 -> (bb.getShort(o).toInt() and 0xFFFF).toFloat()
                    else -> bb.getFloat(o)
                }
                out[i * 4 + c] = if (normalised) x / div else x
            }
            return out
        }

        private fun ints(list: Any?): IntArray =
            (list as? List<*>)?.map { (it as Number).toInt() }?.toIntArray() ?: IntArray(0)

        /** Node local matrix, row-major: a matrix, or translation * rotation * scale. */
        private fun localOf(node: Map<String, Any?>): FloatArray {
            val out = FloatArray(16)
            val mat = node["matrix"] as? List<*>
            if (mat != null) {
                for (c in 0 until 4) for (r in 0 until 4) out[r * 4 + c] = (mat[c * 4 + r] as Number).toFloat()
                return out
            }
            val t = vec(node["translation"], 3, 0f, 0f, 0f)
            val q = vec(node["rotation"], 4, 0f, 0f, 0f, 1f)
            val s = vec(node["scale"], 3, 1f, 1f, 1f)
            val r = quatToRot(q[0], q[1], q[2], q[3])
            for (row in 0 until 3) {
                for (c in 0 until 3) out[row * 4 + c] = r[row * 3 + c] * s[c]
                out[row * 4 + 3] = t[row]
            }
            out[15] = 1f
            return out
        }

        private fun vec(list: Any?, n: Int, vararg def: Float): FloatArray {
            val l = list as? List<*> ?: return def.copyOf()
            return FloatArray(n) { (l[it] as Number).toFloat() }
        }

        /** glTF global of every node below [node], given the parent's global. */
        private fun dfs(node: Int, parent: FloatArray, children: Array<IntArray>, locals: Array<FloatArray>,
                        out: Array<FloatArray>) {
            mul4(parent, locals[node], out[node])
            for (c in children[node]) dfs(c, out[node], children, locals, out)
        }

        private fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

        /** out = a * b, row-major 4x4. [out] must not alias a or b. */
        private fun mul4(a: FloatArray, b: FloatArray, out: FloatArray) {
            for (r in 0 until 4) for (c in 0 until 4) {
                var s = 0f
                for (k in 0 until 4) s += a[r * 4 + k] * b[k * 4 + c]
                out[r * 4 + c] = s
            }
        }

        private fun mul3(a: FloatArray, b: FloatArray): FloatArray {
            val out = FloatArray(9)
            for (r in 0 until 3) for (c in 0 until 3) {
                var s = 0f
                for (k in 0 until 3) s += a[r * 3 + k] * b[k * 3 + c]
                out[r * 3 + c] = s
            }
            return out
        }

        private fun mulv(m: FloatArray, v: FloatArray) = floatArrayOf(
            m[0] * v[0] + m[1] * v[1] + m[2] * v[2],
            m[3] * v[0] + m[4] * v[1] + m[5] * v[2],
            m[6] * v[0] + m[7] * v[1] + m[8] * v[2],
        )

        /** Inverse of an affine row-major 4x4 (rotation, scale, translation). */
        private fun affineInverse(m: FloatArray): FloatArray {
            val a = m[0]; val b = m[1]; val c = m[2]
            val d = m[4]; val e = m[5]; val f = m[6]
            val g = m[8]; val h = m[9]; val i = m[10]
            val iv = 1f / (a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g))
            val r00 = (e * i - f * h) * iv; val r01 = (c * h - b * i) * iv; val r02 = (b * f - c * e) * iv
            val r10 = (f * g - d * i) * iv; val r11 = (a * i - c * g) * iv; val r12 = (c * d - a * f) * iv
            val r20 = (d * h - e * g) * iv; val r21 = (b * g - a * h) * iv; val r22 = (a * e - b * d) * iv
            val tx = m[3]; val ty = m[7]; val tz = m[11]
            return floatArrayOf(
                r00, r01, r02, -(r00 * tx + r01 * ty + r02 * tz),
                r10, r11, r12, -(r10 * tx + r11 * ty + r12 * tz),
                r20, r21, r22, -(r20 * tx + r21 * ty + r22 * tz),
                0f, 0f, 0f, 1f,
            )
        }

        private fun origin(m: FloatArray) = floatArrayOf(m[3], m[7], m[11])
        private fun rot3(m: FloatArray) = FloatArray(9) { m[(it / 3) * 4 + it % 3] }
        private fun dist(a: FloatArray, b: FloatArray) = len(sub(a, b))

        private fun sub(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
        private fun add(a: FloatArray, b: FloatArray) = floatArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])
        private fun scale(a: FloatArray, s: Float) = floatArrayOf(a[0] * s, a[1] * s, a[2] * s)
        private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
        private fun len(a: FloatArray) = sqrt(dot(a, a))
        private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
            a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0],
        )
        private fun norm(a: FloatArray): FloatArray {
            val l = len(a)
            return if (l > 1e-9f) scale(a, 1f / l) else floatArrayOf(0f, 0f, 0f)
        }

        /** Row-major 3x3 rotation taking unit vector [a] to unit vector [b]. */
        private fun rotBetween(a: FloatArray, b: FloatArray): FloatArray {
            val d = dot(a, b)
            val x: Float; val y: Float; val z: Float; val w: Float
            if (d < -0.999999f) {
                var ax = cross(floatArrayOf(1f, 0f, 0f), a)
                if (dot(ax, ax) < 1e-8f) ax = cross(floatArrayOf(0f, 1f, 0f), a)
                ax = norm(ax)
                x = ax[0]; y = ax[1]; z = ax[2]; w = 0f
            } else {
                val c = cross(a, b)
                val ww = 1f + d
                val l = sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2] + ww * ww)
                x = c[0] / l; y = c[1] / l; z = c[2] / l; w = ww / l
            }
            return quatToRot(x, y, z, w)
        }

        private fun quatToRot(x: Float, y: Float, z: Float, w: Float) = floatArrayOf(
            1f - 2f * (y * y + z * z), 2f * (x * y - z * w), 2f * (x * z + y * w),
            2f * (x * y + z * w), 1f - 2f * (x * x + z * z), 2f * (y * z - x * w),
            2f * (x * z - y * w), 2f * (y * z + x * w), 1f - 2f * (x * x + y * y),
        )
    }
}
