package dev.analogforest

import kotlin.math.*

/**
 * Trench and bunker (blindage) in the snowy taiga — the only structures on the map.
 * The trench runs along Z across the trail at x = TX; the bunker stands at its north end,
 * entrance facing the trench. Geometry is axis-aligned boxes in world coordinates,
 * Geometry is axis-aligned MeshData boxes in world coordinates, UVs in metres.
 * The terrain heightfield is carved down to floorY inside the trench (see World).
 */
class Trench {
    companion object {
        const val TX = -30f
        const val MAT_EARTH = 0
        const val MAT_WOOD = 1
        const val MATS = 2
        const val HALF_LEN = 14f     // trench half length along Z
        const val DEPTH = 1.7f       // trench floor below the surrounding ground
        const val PARAPET_H = 2.6f   // parapet top above the trench floor
    }

    /** 2D wall segment in world XZ for collision. */
    class Seg(val ax: Float, val az: Float, val bx: Float, val bz: Float, val r: Float)

    val tz = World.pathZ(TX)
    val floorY = World.rawHeight(TX, tz) - DEPTH
    val meshes = Array(MATS) { MeshData() }
    val segs = ArrayList<Seg>()

    // bunker footprint (world XZ): 4.5 m wide (x), 3.5 m deep (z), just past the trench end
    val bunkCx = TX
    val bunkCz = tz + HALF_LEN + 2.6f
    private val bunkHx = 2.25f
    private val bunkHz = 1.75f

    init {
        build()
    }

    /** Distance outside the trench corridor rectangle (0 inside). */
    fun trenchDist(x: Float, z: Float): Float {
        val dx = max(abs(x - TX) - 0.9f, 0f)
        val dz = max(abs(z - tz) - HALF_LEN, 0f)
        return sqrt(dx * dx + dz * dz)
    }

    /** Distance outside the bunker footprint rectangle (0 inside). */
    fun bunkerDist(x: Float, z: Float): Float {
        val dx = max(abs(x - bunkCx) - bunkHx, 0f)
        val dz = max(abs(z - bunkCz) - bunkHz, 0f)
        return sqrt(dx * dx + dz * dz)
    }

    fun insideBunker(x: Float, z: Float) = abs(x - bunkCx) < bunkHx && abs(z - bunkCz) < bunkHz

    /** Pushes a circle of radius r at (x, z) out of the bunker walls and the parapet inner faces. */
    fun collide(x: Float, z: Float, r: Float): Pair<Float, Float> {
        var px = x; var pz = z
        if (trenchDist(px, pz) > 3f && bunkerDist(px, pz) > 3f) return Pair(px, pz)
        for (s in segs) {
            val dx = s.bx - s.ax; val dz = s.bz - s.az
            val ll = dx * dx + dz * dz
            val tt = if (ll < 1e-6f) 0f else (((px - s.ax) * dx + (pz - s.az) * dz) / ll).coerceIn(0f, 1f)
            val cx = s.ax + dx * tt; val cz = s.az + dz * tt
            val ex = px - cx; val ez = pz - cz
            val d = sqrt(ex * ex + ez * ez)
            val rr = r + s.r
            if (d < rr) {
                if (d < 1e-4f) { px += (-dz) / sqrt(ll) * rr; pz += dx / sqrt(ll) * rr }
                else { px = cx + ex / d * rr; pz = cz + ez / d * rr }
            }
        }
        return Pair(px, pz)
    }

    private fun seg(ax: Float, az: Float, bx: Float, bz: Float, r: Float = 0.25f) {
        segs.add(Seg(ax, az, bx, bz, r))
    }

    /** Axis-aligned box in world coordinates, centre (cx, cy, cz), half sizes. UVs in metres. */
    private fun box(mat: Int, cx: Float, cy: Float, cz: Float, hx: Float, hy: Float, hz: Float) {
        val m = meshes[mat]
        val c = V3(cx, cy, cz)
        // faces: (normal, tangentU, tangentV, halfU, halfV)
        val faces = arrayOf(
            Triple(V3(1f, 0f, 0f), V3(0f, 0f, 1f), V3(0f, 1f, 0f)),
            Triple(V3(-1f, 0f, 0f), V3(0f, 0f, 1f), V3(0f, 1f, 0f)),
            Triple(V3(0f, 1f, 0f), V3(1f, 0f, 0f), V3(0f, 0f, 1f)),
            Triple(V3(0f, -1f, 0f), V3(1f, 0f, 0f), V3(0f, 0f, 1f)),
            Triple(V3(0f, 0f, 1f), V3(1f, 0f, 0f), V3(0f, 1f, 0f)),
            Triple(V3(0f, 0f, -1f), V3(1f, 0f, 0f), V3(0f, 1f, 0f))
        )
        val hs = arrayOf(
            Triple(hz, hy, hx), Triple(hz, hy, hx),
            Triple(hx, hz, hy), Triple(hx, hz, hy),
            Triple(hx, hy, hz), Triple(hx, hy, hz)
        )
        for (f in faces.indices) {
            val (nrm, ta, tb) = faces[f]
            val (hu, hv, hn) = hs[f]
            val fc = c + nrm * hn
            val corners = arrayOf(
                ta * -hu + tb * -hv, ta * hu + tb * -hv, ta * hu + tb * hv, ta * -hu + tb * hv
            )
            val base = m.vertexCount
            for (k in 0..3) {
                val p = fc + corners[k]
                m.vert(p, nrm, p.dot(ta), p.dot(tb))
            }
            val e1 = corners[1] - corners[0]; val e2 = corners[2] - corners[0]
            if (e1.cross(e2).dot(nrm) > 0f) { m.tri(base, base + 1, base + 2); m.tri(base, base + 2, base + 3) }
            else { m.tri(base, base + 2, base + 1); m.tri(base, base + 3, base + 2) }
        }
    }

    private fun build() {
        val fy = floorY
        val z0 = tz - HALF_LEN
        val z1 = tz + HALF_LEN
        // --- parapets (earth) on both sides, with a 2 m gap where the trail crosses ---
        for (side in intArrayOf(-1, 1)) {
            val px = TX + side * 1.3f
            box(MAT_EARTH, px, fy + PARAPET_H / 2, (z0 + tz - 1f) / 2, 0.8f, PARAPET_H / 2, (tz - 1f - z0) / 2)
            box(MAT_EARTH, px, fy + PARAPET_H / 2, (tz + 1f + z1) / 2, 0.8f, PARAPET_H / 2, (z1 - tz - 1f) / 2)
            // parapet inner faces keep the player inside the trench except at the trail gap
            seg(TX + side * 0.55f, z0, TX + side * 0.55f, tz - 1f)
            seg(TX + side * 0.55f, tz + 1f, TX + side * 0.55f, z1)
            // sandbags along the parapet tops
            var sz = z0 + 0.6f
            while (sz < z1) {
                if (abs(sz - tz) > 1.6f) box(MAT_EARTH, px, fy + PARAPET_H + 0.13f, sz, 0.55f, 0.13f, 0.3f)
                sz += 1.7f
            }
            // wooden revetment planks on the inner faces
            box(MAT_WOOD, TX + side * 0.62f, fy + 0.9f, (z0 + tz - 1f) / 2, 0.04f, 0.9f, (tz - 1f - z0) / 2)
            box(MAT_WOOD, TX + side * 0.62f, fy + 0.9f, (tz + 1f + z1) / 2, 0.04f, 0.9f, (z1 - tz - 1f) / 2)
        }
        // duckboards on the trench floor
        var dz = z0 + 1f
        while (dz < z1) {
            box(MAT_WOOD, TX, fy + 0.05f, dz, 0.55f, 0.05f, 0.7f)
            dz += 1.6f
        }

        // --- bunker (blindage): log walls, earth roof, doorway facing the trench (south) ---
        val bx = bunkCx; val bz = bunkCz
        val wallH = 2.2f
        val wallT = 0.25f
        // north + east + west walls
        box(MAT_WOOD, bx, fy + wallH / 2, bz + bunkHz, bunkHx + wallT, wallH / 2, wallT)
        box(MAT_WOOD, bx + bunkHx, fy + wallH / 2, bz, wallT, wallH / 2, bunkHz)
        box(MAT_WOOD, bx - bunkHx, fy + wallH / 2, bz, wallT, wallH / 2, bunkHz)
        // south wall in two parts, 1.1 m doorway in the middle
        box(MAT_WOOD, bx - (0.55f + bunkHx) / 2, fy + wallH / 2, bz - bunkHz, (bunkHx - 0.55f) / 2, wallH / 2, wallT)
        box(MAT_WOOD, bx + (0.55f + bunkHx) / 2, fy + wallH / 2, bz - bunkHz, (bunkHx - 0.55f) / 2, wallH / 2, wallT)
        // lintel above the doorway
        box(MAT_WOOD, bx, fy + wallH - 0.25f, bz - bunkHz, 0.55f, 0.25f, wallT)
        // earth roof slab + snow-covered mound on top
        box(MAT_EARTH, bx, fy + wallH + 0.3f, bz, bunkHx + 0.6f, 0.3f, bunkHz + 0.6f)
        box(MAT_EARTH, bx, fy + wallH + 0.75f, bz, bunkHx * 0.7f, 0.25f, bunkHz * 0.7f)
        // collision: bunker walls (south wall has the doorway gap)
        seg(bx - bunkHx, bz + bunkHz, bx + bunkHx, bz + bunkHz)
        seg(bx + bunkHx, bz - bunkHz, bx + bunkHx, bz + bunkHz)
        seg(bx - bunkHx, bz - bunkHz, bx - bunkHx, bz + bunkHz)
        seg(bx - bunkHx, bz - bunkHz, bx - 0.55f, bz - bunkHz)
        seg(bx + 0.55f, bz - bunkHz, bx + bunkHx, bz - bunkHz)
    }
}
