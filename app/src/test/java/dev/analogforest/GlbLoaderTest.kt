package dev.analogforest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** GLB loader: header, JSON reader, real soldier model, chunking and placement. Pure JVM, no Android. */
class GlbLoaderTest {
    // unit tests run in the app/ directory
    private val modelFile = File("../assets/effects/models/body/rocketbox.glb")

    /** Builds a GLB from a glTF JSON string and a BIN payload. */
    private fun glb(json: String, bin: ByteArray): ByteArray {
        val j = json.toByteArray(Charsets.UTF_8).let { it + ByteArray((4 - it.size % 4) % 4) { 0x20 } }
        val b = bin + ByteArray((4 - bin.size % 4) % 4)
        val total = 12 + 8 + j.size + 8 + b.size
        val bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0x46546C67).putInt(2).putInt(total)
        bb.putInt(j.size).putInt(0x4E4F534A).put(j)
        bb.putInt(b.size).putInt(0x004E4942).put(b)
        return bb.array()
    }

    private val triangleJson = """
        {"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
         "meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}],
         "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},
                      {"bufferView":1,"componentType":5123,"count":3,"type":"SCALAR"}],
         "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":6}],
         "buffers":[{"byteLength":42}]}
    """

    private fun triangleBin(): ByteArray {
        val bb = ByteBuffer.allocate(42).order(ByteOrder.LITTLE_ENDIAN)
        // (0,0,0) (1,0,0) (0,1,0)
        bb.putFloat(0f).putFloat(0f).putFloat(0f)
        bb.putFloat(1f).putFloat(0f).putFloat(0f)
        bb.putFloat(0f).putFloat(1f).putFloat(0f)
        bb.putShort(0).putShort(1).putShort(2)
        return bb.array()
    }

    @Test
    fun realSoldierModelLoadsWithContent() {
        assertTrue("model file missing: ${modelFile.absolutePath}", modelFile.exists())
        val m = Glb.parse(modelFile.readBytes())
        assertTrue("no primitives", m.prims.isNotEmpty())
        assertTrue("no vertices", m.vertexCount > 0)
        assertTrue("no indices", m.indexCount > 0)
        assertEquals(0, m.indexCount % 3)
        assertEquals("one image slot per glTF image", 6, m.images.size)
        assertTrue("embedded image bytes missing", m.images.any { it.isNotEmpty() })
    }

    @Test
    fun everyIndexIsInsideItsVertexRange() {
        val m = Glb.parse(modelFile.readBytes())
        for ((pi, p) in m.prims.withIndex()) {
            val n = p.vertexCount
            assertEquals("prim $pi: pos/nor/uv sizes disagree", n * 3, p.nor.size)
            for (i in p.idx) assertTrue("prim $pi: index $i outside 0 until $n", i in 0 until n)
        }
    }

    @Test
    fun minimalTriangleParses() {
        val m = Glb.parse(glb(triangleJson, triangleBin()))
        assertEquals(1, m.prims.size)
        assertEquals(3, m.vertexCount)
        assertEquals(3, m.indexCount)
        assertEquals(1f, m.prims[0].pos[3], 1e-6f)  // second vertex x
        assertEquals(1f, m.prims[0].pos[7], 1e-6f)  // third vertex y
        // generated normals for a flat triangle in the XY plane point along +Z
        assertEquals(1f, abs(m.prims[0].nor[2]), 1e-5f)
    }

    @Test
    fun badHeaderIsRejected() {
        val good = glb(triangleJson, triangleBin())
        val magic = good.copyOf().also { it[0] = 0 }
        expectFailure { Glb.parse(magic) }
        val version = good.copyOf().also { it[4] = 1 }
        expectFailure { Glb.parse(version) }
        expectFailure { Glb.parse(good.copyOf(16)) }
    }

    @Test
    fun jsonReaderHandlesNestingAndEscapes() {
        val v = Json.parse("""{"a":[1,2.5,-3e2,true,false,null],"s":"x\"y\\z\u0041","o":{"k":{}}}""") as Map<*, *>
        val a = v["a"] as List<*>
        assertEquals(1.0, a[0])
        assertEquals(2.5, a[1])
        assertEquals(-300.0, a[2])
        assertEquals(true, a[3])
        assertEquals(null, a[5])
        assertEquals("x\"y\\zA", v["s"])
        assertTrue((v["o"] as Map<*, *>)["k"] is Map<*, *>)
    }

    @Test
    fun chunksStayUnderTheSixteenBitLimit() {
        // a strip of 70000 vertices: needs two chunks, each with 16-bit indices
        val n = 70000
        val pos = FloatArray(n * 3) { if (it % 3 == 0) (it / 3).toFloat() else 0f }
        val nor = FloatArray(n * 3) { if (it % 3 == 2) 1f else 0f }
        val uv = FloatArray(n * 2)
        val idx = IntArray((n - 2) * 3)
        for (k in 0 until n - 2) { idx[k * 3] = k; idx[k * 3 + 1] = k + 1; idx[k * 3 + 2] = k + 2 }
        val model = GlbModel(listOf(GlbPrimitive(pos, nor, uv, idx, floatArrayOf(1f, 1f, 1f, 1f), -1)), emptyList())
        val chunks = GlbConvert.toChunks(model, floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
        assertTrue("expected a split, got ${chunks.size}", chunks.size >= 2)
        var tris = 0
        for (c in chunks) {
            assertTrue("chunk has ${c.md.vertexCount} vertices", c.md.vertexCount <= GlbConvert.MAX_VERTS)
            for (i in 0 until c.md.idx.n) assertTrue(c.md.idx.a[i] in 0 until c.md.vertexCount)
            tris += c.md.idx.n / 3
        }
        assertEquals(n - 2, tris)
    }

    @Test
    fun placementStandsTheModelOnTheGroundAtHeight() {
        val m = Glb.parse(modelFile.readBytes())
        val groundY = 0.5f
        val xf = GlbConvert.placeOnGround(m, -36f, -16f, groundY, 1.80f, -Math.PI.toFloat() / 2f)
        var mnY = Float.MAX_VALUE
        var mxY = -Float.MAX_VALUE
        for (ch in GlbConvert.toChunks(m, xf)) for (i in 0 until ch.md.vertexCount) {
            val y = ch.md.v.a[i * 8 + 1]
            if (y < mnY) mnY = y
            if (y > mxY) mxY = y
        }
        assertEquals(groundY, mnY, 1e-3f)
        assertEquals(1.80f, mxY - mnY, 1e-3f)
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("expected the loader to reject the input")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }
}
