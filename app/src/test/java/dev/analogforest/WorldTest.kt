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
    fun trenchIsSane() {
        val w = World()
        val t = w.trench
        for (m in 0 until Trench.MATS) {
            assertTrue("trench material $m is empty", !t.meshes[m].isEmpty())
            check16("trench$m", t.meshes[m])
        }
        assertTrue(t.segs.isNotEmpty())
        for (tree in w.trees) {
            assertTrue("tree inside trench", t.trenchDist(tree.x, tree.z) >= 2f)
            assertTrue("tree inside bunker", t.bunkerDist(tree.x, tree.z) >= 2f)
        }
        // the trench floor is carved down to floorY at the trench centre
        assertTrue(kotlin.math.abs(w.groundAt(Trench.TX, t.tz) - t.floorY) < 0.01f)
        // spawn is on the trail, clear of the trench
        assertTrue(t.trenchDist(-92f, World.pathZ(-92f)) > 2f)
    }
}
