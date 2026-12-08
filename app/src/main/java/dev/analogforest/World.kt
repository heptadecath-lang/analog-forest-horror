package dev.analogforest

import java.util.Random
import kotlin.math.*

class Tree(val x: Float, val y: Float, val z: Float, val rot: Float, val scale: Float, val seed: Float, val variant: Int)
class Bush(val x: Float, val y: Float, val z: Float, val rot: Float, val scale: Float, val seed: Float)

/** 200x200 m forest. Heightfield, a winding trail along +X, trees, bushes. */
class World {
    companion object {
        const val HALF = 100f
        const val N = 201
        const val CELL = 8f
        const val GC = 26

        // Must match pathZ() in the GLSL (Shaders.kt)
        fun pathZ(x: Float) = 18f * sin(x * 0.03f) + 8f * sin(x * 0.07f + 1.3f)

        fun pathDist(x: Float, z: Float): Float {
            val s = 18f * 0.03f * cos(x * 0.03f) + 8f * 0.07f * cos(x * 0.07f + 1.3f)
            return abs(z - pathZ(x)) / sqrt(1f + s * s)
        }

        fun rawHeight(x: Float, z: Float): Float {
            val base = Noise.fbm(x * 0.018f, z * 0.018f, 4) * 5f - 2.5f
            val detail = (Noise.fbm(x * 0.12f, z * 0.12f, 3, 7) - 0.5f) * 0.5f
            val h = base + detail
            val d = pathDist(x, z)
            val w = 1f - smoothstep(1.5f, 7f, d)
            val pathH = Noise.fbm(x * 0.018f, pathZ(x) * 0.018f, 4) * 5f - 2.5f + detail * 0.3f
            var out = lerp(h, pathH, w)
            val edge = max(abs(x), abs(z))
            out += smoothstep(78f, 100f, edge) * 7f
            return out
        }
    }

    val heights = FloatArray(N * N)
    val trees = ArrayList<Tree>()
    val bushes = ArrayList<Bush>()
    val treeCells = Array(GC * GC) { ArrayList<Int>() }

    /** Abandoned house ~30 m ahead of spawn, front wall ~7 m from the trail centre (issue #3). */
    val building = Building(-62f, 1f, 10.6f)

    init {
        for (iz in 0 until N) for (ix in 0 until N) {
            val x = ix - HALF; val z = iz - HALF
            val h = rawHeight(x, z)
            // flatten the ground around the slab so it sits ~18 cm proud of the soil
            val d = building.footprintDist(x, z)
            val k = 1f - smoothstep(0.3f, 3.5f, d)
            heights[iz * N + ix] = lerp(h, building.floorY - 0.18f, k)
        }
        populate()
    }

    /** Walking height: building floor inside the footprint, terrain elsewhere. */
    fun groundAt(x: Float, z: Float): Float =
        if (building.inside(x, z)) max(building.floorY, heightAt(x, z)) else heightAt(x, z)

    fun heightAt(x: Float, z: Float): Float {
        val fx = (x + HALF).coerceIn(0f, N - 1.001f)
        val fz = (z + HALF).coerceIn(0f, N - 1.001f)
        val ix = fx.toInt()
        val iz = fz.toInt()
        val tx = fx - ix
        val tz = fz - iz
        val a = heights[iz * N + ix]
        val b = heights[iz * N + ix + 1]
        val c = heights[(iz + 1) * N + ix]
        val d = heights[(iz + 1) * N + ix + 1]
        return lerp(lerp(a, b, tx), lerp(c, d, tx), tz)
    }

    fun cellOf(v: Float) = ((v + HALF) / CELL).toInt().coerceIn(0, GC - 1)

    private fun populate() {
        val rnd = Random(1337)
        val spawnX = -92f
        val spawnZ = pathZ(spawnX)
        var attempts = 0
        while (trees.size < 2300 && attempts < 90000) {
            attempts++
            val x = (rnd.nextFloat() * 2f - 1f) * (HALF - 1.5f)
            val z = (rnd.nextFloat() * 2f - 1f) * (HALF - 1.5f)
            if (pathDist(x, z) < 2.6f) continue
            if (hypot(x - spawnX, z - spawnZ) < 5f) continue
            if (building.footprintDist(x, z) < 2.0f || building.inApproach(x, z, 0.6f)) continue
            val dens = 0.25f + 0.75f * smoothstep(0.35f, 0.6f, Noise.fbm(x * 0.025f + 11f, z * 0.025f, 3))
            val edge = max(abs(x), abs(z)) > 86f
            if (!edge && rnd.nextFloat() > dens) continue
            // min distance
            val cx = cellOf(x)
            val cz = cellOf(z)
            var ok = true
            loop@ for (a in -1..1) for (b in -1..1) {
                val ax = cx + a
                val bz = cz + b
                if (ax < 0 || bz < 0 || ax >= GC || bz >= GC) continue
                for (i in treeCells[bz * GC + ax]) {
                    val t = trees[i]
                    if (hypot(t.x - x, t.z - z) < 2.4f) { ok = false; break@loop }
                }
            }
            if (!ok) continue
            val r = rnd.nextFloat()
            val variant = if (r < 0.15f) 2 else if (r < 0.58f) 0 else 1
            val t = Tree(x, heightAt(x, z) - 0.1f, z, rnd.nextFloat() * 6.283f, 0.8f + rnd.nextFloat() * 0.7f, rnd.nextFloat(), variant)
            treeCells[cz * GC + cx].add(trees.size)
            trees.add(t)
        }
        // Rows of trees along both sides of the trail, so the beam always has trunks at several distances.
        var gx = -96f
        while (gx < 96f) {
            for (side in intArrayOf(-1, 1)) {
                val x = gx + (rnd.nextFloat() - 0.5f) * 3f
                val z = pathZ(x) + side * (2.9f + rnd.nextFloat() * 3.6f)
                if (abs(z) > HALF - 1.5f || pathDist(x, z) < 2.4f) continue
                if (hypot(x - spawnX, z - spawnZ) < 5f) continue
                if (building.footprintDist(x, z) < 2.0f || building.inApproach(x, z, 0.6f)) continue
                val cx = cellOf(x); val cz = cellOf(z)
                var ok = true
                loop2@ for (a in -1..1) for (b in -1..1) {
                    val ax = cx + a; val bz = cz + b
                    if (ax < 0 || bz < 0 || ax >= GC || bz >= GC) continue
                    for (i in treeCells[bz * GC + ax]) {
                        val t = trees[i]
                        if (hypot(t.x - x, t.z - z) < 2.2f) { ok = false; break@loop2 }
                    }
                }
                if (!ok) continue
                val r = rnd.nextFloat()
                val variant = if (r < 0.15f) 2 else if (r < 0.58f) 0 else 1
                treeCells[cz * GC + cx].add(trees.size)
                trees.add(Tree(x, heightAt(x, z) - 0.1f, z, rnd.nextFloat() * 6.283f, 0.9f + rnd.nextFloat() * 0.6f, rnd.nextFloat(), variant))
            }
            gx += 4.5f
        }
        attempts = 0
        while (bushes.size < 1100 && attempts < 20000) {
            attempts++
            val x = (rnd.nextFloat() * 2f - 1f) * (HALF - 1.5f)
            val z = (rnd.nextFloat() * 2f - 1f) * (HALF - 1.5f)
            if (pathDist(x, z) < 1.7f) continue
            if (hypot(x - spawnX, z - spawnZ) < 3f) continue
            if (building.footprintDist(x, z) < 0.8f || building.inApproach(x, z, 0f)) continue
            if (rnd.nextFloat() > 0.2f + 0.8f * Noise.fbm(x * 0.05f, z * 0.05f + 40f, 2)) continue
            bushes.add(Bush(x, heightAt(x, z) - 0.05f, z, rnd.nextFloat() * 6.283f, 0.7f + rnd.nextFloat() * 1.0f, rnd.nextFloat()))
        }
    }
}
