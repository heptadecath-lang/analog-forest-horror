package dev.analogforest

import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs on the JVM in CI: catches crashes in world/mesh generation without a phone (issue #5). */
class WorldTest {
    private fun check16(name: String, m: MeshData) {
        assertTrue("$name exceeds 16-bit indices: ${m.vertexCount}", m.vertexCount < 65536)
        for (i in 0 until m.idx.n) assertTrue("$name index out of range", m.idx.a[i] in 0 until m.vertexCount)
    }

    @Test
    fun worldAndMeshesBuild() {
        val w = World()
        assertTrue("too few trees: ${w.trees.size}", w.trees.size > 500)
        assertTrue(w.bushes.isNotEmpty())
        check16("terrain", Meshes.terrain(w))
        check16("bush", Meshes.bush())
        for (v in 0 until 3) {
            val (b, l) = Meshes.tree(100 + v * 7, v == 2)
            check16("bark$v", b); check16("leaf$v", l)
        }
    }

    @Test
    fun buildingIsSane() {
        val w = World()
        val b = w.building
        for (m in 0 until Building.MATS) {
            assertTrue("building material $m is empty", !b.meshes[m].isEmpty())
            check16("building$m", b.meshes[m])
        }
        assertTrue(b.segs.isNotEmpty())
        for (t in w.trees) assertTrue("tree inside building", b.footprintDist(t.x, t.z) >= 2f)
        // standing on the floor inside, walking height is the floor
        val (cx, cz) = b.toWorldXZ(-2f, 0f)
        assertTrue(kotlin.math.abs(w.groundAt(cx, cz) - b.floorY) < 0.01f)
        // the spawn point must not be blocked by walls
        val sx = -92f; val sz = World.pathZ(sx)
        val (px, pz) = b.collide(sx, sz, 0.3f)
        assertTrue(px == sx && pz == sz)
    }
}
