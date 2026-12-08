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

        /** One wind-blown snowdrift mound: gaussian bump, h metres at the centre. */
        fun driftBump(x: Float, z: Float, cx: Float, cz: Float, r: Float, h: Float): Float {
            val dx = (x - cx) / r
            val dz = (z - cz) / r
            val d2 = dx * dx + dz * dz
            return if (d2 > 9f) 0f else h * exp(-d2)
        }

        /** Fixed drift centres (x, z, radius, height): trail edges, trench parapet,
         *  bunker flanks, spawn area. None of them sits on the trail itself or
         *  in the 2 m gap where the trail crosses the trench (x = -30). */
        val DRIFTS = arrayOf(
            floatArrayOf(-78f, pathZ(-78f) + 4.6f, 3.5f, 0.55f),
            floatArrayOf(-62f, pathZ(-62f) - 4.4f, 3.0f, 0.45f),
            floatArrayOf(-48f, pathZ(-48f) + 4.8f, 3.5f, 0.60f),
            floatArrayOf(-38f, pathZ(-38f) - 4.6f, 3.0f, 0.50f),
            floatArrayOf(-18f, pathZ(-18f) + 4.5f, 3.5f, 0.55f),
            floatArrayOf(-6f, pathZ(-6f) - 4.4f, 3.0f, 0.45f),
            floatArrayOf(-92f, pathZ(-92f) + 5.0f, 4.0f, 0.50f),
            floatArrayOf(Trench.TX - 4.5f, pathZ(Trench.TX) + 6.0f, 3.5f, 0.65f),
            floatArrayOf(Trench.TX + 4.5f, pathZ(Trench.TX) - 7.0f, 3.5f, 0.65f),
            floatArrayOf(Trench.TX - 4.0f, pathZ(Trench.TX) + 16.6f, 3.0f, 0.55f),
            floatArrayOf(Trench.TX + 4.5f, pathZ(Trench.TX) + 17.5f, 3.0f, 0.55f)
        )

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
            // snowdrifts: gentle wind-blown mounds
            out += smoothstep(0.55f, 0.85f, Noise.fbm(x * 0.03f + 5f, z * 0.03f, 2)) * 0.5f
            // wind-blown ridge along the trail edges, never on the trail itself
            val trailRidge = smoothstep(2.8f, 4.2f, d) * (1f - smoothstep(5.5f, 7.5f, d))
            out += trailRidge * (0.6f + 0.4f * Noise.fbm(x * 0.05f + 9f, z * 0.05f, 2)) * 0.35f
            // fixed drift mounds: trail edges, trench parapet, bunker flanks
            for (dr in DRIFTS) out += driftBump(x, z, dr[0], dr[1], dr[2], dr[3])
            return out
        }
    }

    val trench = Trench()

    val heights = FloatArray(N * N)
    val trees = ArrayList<Tree>()
    val bushes = ArrayList<Bush>()
    val treeCells = Array(GC * GC) { ArrayList<Int>() }

    init {
        for (iz in 0 until N) for (ix in 0 until N) {
            val x = ix - HALF; val z = iz - HALF
            var h = rawHeight(x, z)
            // carve the trench down to its floor, flatten the bunker footprint
            val td = trench.trenchDist(x, z)
            h = lerp(h, trench.floorY, 1f - smoothstep(0f, 1.2f, td))
            val bd = trench.bunkerDist(x, z)
            h = lerp(h, trench.floorY, 1f - smoothstep(0f, 1.0f, bd))
            heights[iz * N + ix] = h
        }
        populate()
    }

    /** Walking height is the terrain height. */
    fun groundAt(x: Float, z: Float): Float = heightAt(x, z)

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
            if (trench.trenchDist(x, z) < 2.0f || trench.bunkerDist(x, z) < 2.0f) continue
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
                if (trench.trenchDist(x, z) < 2.0f || trench.bunkerDist(x, z) < 2.0f) continue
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
            if (trench.trenchDist(x, z) < 1.0f || trench.bunkerDist(x, z) < 1.0f) continue
            if (rnd.nextFloat() > 0.2f + 0.8f * Noise.fbm(x * 0.05f, z * 0.05f + 40f, 2)) continue
            bushes.add(Bush(x, heightAt(x, z) - 0.05f, z, rnd.nextFloat() * 6.283f, 0.7f + rnd.nextFloat() * 1.0f, rnd.nextFloat()))
        }
    }
}
