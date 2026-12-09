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
        const val MAT_DARK = 2
        const val MAT_CANVAS = 3
        const val MATS = 4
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

    /** Deterministic 0..1 hash for uneven parapets, sandbags and duckboards. */
    private fun hash1(v: Float): Float {
        val s = sin(v * 12.9898f) * 43758.5453f
        return s - floor(s)
    }

    /** Cloth grid (tent flap / awning) with a fixed normal, both windings. */
    private fun cloth(mat: Int, cols: Int, rows: Int, nrm: V3, pos: (Float, Float) -> V3) {
        val m = meshes[mat]
        val base = Array(cols + 1) { IntArray(rows + 1) }
        for (j in 0..rows) for (i in 0..cols) {
            val u = i.toFloat() / cols
            val v = j.toFloat() / rows
            base[i][j] = m.vert(pos(u, v), nrm, u * 1.6f, v * 1.6f)
        }
        for (j in 0 until rows) for (i in 0 until cols) {
            val a = base[i][j]; val b = base[i + 1][j]
            val c = base[i + 1][j + 1]; val d = base[i][j + 1]
            m.tri(a, b, c); m.tri(a, c, d)
            m.tri(a, c, b); m.tri(a, d, c)
        }
    }

    private fun build() {
        val fy = floorY
        val z0 = tz - HALF_LEN
        val z1 = tz + HALF_LEN
        // --- parapets (earth) on both sides, with a 2 m gap where the trail crosses ---
        // Uneven top: a low mound every ~4 m, height varies 0.3..0.55 m above the
        // parapet, so the silhouette is not a flat ruler edge.
        for (side in intArrayOf(-1, 1)) {
            val px = TX + side * 1.3f
            // firing notch: a 3 m stretch of the east parapet, north of the trail,
            // is 0.5 m lower so a rifleman can fire over it; the west parapet
            // has a shallower 0.4 m notch south of the trail
            val notchA = tz + 6.5f
            val notchB = tz + 9.5f
            val notchWA = tz - 9.5f
            val notchWB = tz - 6.5f
            // local parapet height: the notches are lower, and the mounds,
            // sandbags and snow caps on top must follow them, not float
            fun parapetHAt(z: Float) = when {
                side == 1 && z >= notchA && z <= notchB -> PARAPET_H - 0.5f
                side == -1 && z >= notchWA && z <= notchWB -> PARAPET_H - 0.4f
                else -> PARAPET_H
            }
            fun parapetRun(zA: Float, zB: Float, h: Float) {
                box(MAT_EARTH, px, fy + h / 2, (zA + zB) / 2, 0.8f, h / 2, (zB - zA) / 2)
            }
            if (side == 1) {
                parapetRun(z0, tz - 1f, PARAPET_H)
                parapetRun(tz + 1f, notchA, PARAPET_H)
                parapetRun(notchA, notchB, PARAPET_H - 0.5f)
                parapetRun(notchB, z1, PARAPET_H)
            } else {
                parapetRun(z0, notchWA, PARAPET_H)
                parapetRun(notchWA, notchWB, PARAPET_H - 0.4f)
                parapetRun(notchWB, tz - 1f, PARAPET_H)
                parapetRun(tz + 1f, z1, PARAPET_H)
            }
            var cz = z0 + 2f
            while (cz < z1) {
                if (abs(cz - tz) > 2.5f) {
                    val ph = parapetHAt(cz)
                    val mh = 0.30f + 0.25f * hash1(cz * 1.31f + side.toFloat())
                    box(MAT_EARTH, px, fy + ph + mh / 2, cz, 0.7f, mh / 2, 1.6f)
                    // snow cap on the mound: a flat slab whose up-facing top
                    // catches the shader snow tint, so the parapet reads snow-loaded
                    box(MAT_EARTH, px, fy + ph + mh + 0.04f, cz, 0.6f, 0.04f, 1.3f)
                }
                cz += 4f
            }
            // parapet inner faces keep the player inside the trench except at the trail gap
            seg(TX + side * 0.55f, z0, TX + side * 0.55f, tz - 1f)
            seg(TX + side * 0.55f, tz + 1f, TX + side * 0.55f, z1)
            // sandbags along the parapet tops, varied in size
            var sz = z0 + 0.6f
            while (sz < z1) {
                if (abs(sz - tz) > 1.6f) {
                    val ph = parapetHAt(sz)
                    val hs = 0.45f + 0.2f * hash1(sz * 2.17f)
                    box(MAT_EARTH, px, fy + ph + 0.13f, sz, hs, 0.13f, 0.26f + 0.08f * hash1(sz * 3.7f))
                }
                sz += 1.7f
            }
            // a second sandbag on top of the row at the firing notch:
            // the firing position is the most built-up stretch of the parapet
            val stackZ = if (side == 1) tz + 8f else tz - 8f
            val stackPh = parapetHAt(stackZ)
            box(MAT_EARTH, px, fy + stackPh + 0.39f, stackZ + 0.15f, 0.4f, 0.13f, 0.24f)
            // firing step: a low packed-earth platform under the notch so a
            // rifleman can stand high enough to fire over the lowered parapet
            val stepZ = if (side == 1) tz + 8f else tz - 8f
            box(MAT_EARTH, TX + side * 0.35f, fy + 0.22f, stepZ, 0.35f, 0.22f, 1.4f)
            // sandbags on the trench floor against both walls, out of the
            // walking line (the parapet segments keep the player near x = TX)
            var fz = z0 + 1.2f
            while (fz < z1) {
                if (abs(fz - tz) > 1.8f) {
                    box(MAT_EARTH, TX + side * 0.38f, fy + 0.11f, fz, 0.17f, 0.11f, 0.24f + 0.08f * hash1(fz * 1.9f + side.toFloat()))
                }
                fz += 1.4f
            }
            // wooden revetment: three stacked planks per stretch, small gaps
            // and offsets instead of one flat board, on the inner faces
            for ((zA, zB) in arrayOf(Pair(z0, tz - 1f), Pair(tz + 1f, z1))) {
                for (pi in 0..2) {
                    val py = fy + 0.35f + pi * 0.35f + 0.02f * (hash1(zA * 1.3f + pi * 7.7f) - 0.5f)
                    val off = 0.03f * hash1(zA * 0.7f + pi * 3.1f + side.toFloat())
                    box(MAT_WOOD, TX + side * 0.60f + off, py, (zA + zB) / 2, 0.03f, 0.14f, (zB - zA) / 2)
                }
                // vertical posts behind the planks, every ~3.2 m, holding the
                // revetment up (they sit against the earth wall, behind the boards)
                var pz = zA + 1.6f
                while (pz < zB) {
                    box(MAT_WOOD, TX + side * 0.63f, fy + 0.65f, pz, 0.04f, 0.55f, 0.04f)
                    pz += 3.2f
                }
            }
        }
        // duckboards on the trench floor, slightly uneven; every other board
        // gets a cross-slat on top, and two boards are broken (split halves
        // at different heights with a gap in the middle)
        var dz = z0 + 1f
        var di = 0
        while (dz < z1) {
            val baseY = fy + 0.05f + 0.02f * hash1(dz * 1.3f)
            if (abs(dz - (tz - 5f)) < 0.8f || abs(dz - (tz + 11f)) < 0.8f) {
                box(MAT_WOOD, TX, baseY + 0.03f, dz - 0.36f, 0.55f, 0.05f, 0.33f)
                box(MAT_WOOD, TX, baseY - 0.03f, dz + 0.36f, 0.55f, 0.05f, 0.33f)
            } else {
                box(MAT_WOOD, TX, baseY, dz, 0.55f, 0.05f, 0.7f)
                if (di % 2 == 0) box(MAT_WOOD, TX, fy + 0.12f, dz, 0.5f, 0.02f, 0.12f)
            }
            dz += 1.6f
            di++
        }
        // two ammunition crates on the trench floor against the walls,
        // out of the walking line, each with a slightly larger lid
        box(MAT_WOOD, TX - 0.38f, fy + 0.22f, tz + 8f, 0.22f, 0.22f, 0.22f)
        box(MAT_WOOD, TX - 0.38f, fy + 0.47f, tz + 8f, 0.24f, 0.03f, 0.24f)
        box(MAT_WOOD, TX + 0.38f, fy + 0.22f, tz - 8f, 0.22f, 0.22f, 0.22f)
        box(MAT_WOOD, TX + 0.38f, fy + 0.47f, tz - 8f, 0.24f, 0.03f, 0.24f)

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
        // --- dark interior: thin dark lining just inside the walls, dark floor
        // and ceiling, so inside is dark and only the doorway lets light in ---
        box(MAT_DARK, bx, fy + 0.03f, bz, bunkHx, 0.03f, bunkHz)
        box(MAT_DARK, bx, fy + wallH - 0.06f, bz, bunkHx, 0.06f, bunkHz)
        box(MAT_DARK, bx, fy + wallH / 2, bz + bunkHz - 0.28f, bunkHx - 0.02f, wallH / 2, 0.03f)
        box(MAT_DARK, bx + bunkHx - 0.28f, fy + wallH / 2, bz, 0.03f, wallH / 2, bunkHz - 0.02f)
        box(MAT_DARK, bx - bunkHx + 0.28f, fy + wallH / 2, bz, 0.03f, wallH / 2, bunkHz - 0.02f)
        box(MAT_DARK, bx - (0.55f + bunkHx) / 2, fy + wallH / 2, bz - bunkHz + 0.28f, (bunkHx - 0.55f) / 2, wallH / 2, 0.03f)
        box(MAT_DARK, bx + (0.55f + bunkHx) / 2, fy + wallH / 2, bz - bunkHz + 0.28f, (bunkHx - 0.55f) / 2, wallH / 2, 0.03f)
        // --- bunker props, all MAT_DARK so they stay dark and only pick up
        // the shader doorway spill (0.16 + 0.45 * door, positional) ---
        // table against the north wall: top + 4 legs
        box(MAT_DARK, bx - 1.15f, fy + 0.78f, bz + 1.05f, 0.55f, 0.03f, 0.325f)
        for ((lx, lz) in arrayOf(
            Pair(bx - 1.6f, bz + 0.8f), Pair(bx - 0.7f, bz + 0.8f),
            Pair(bx - 1.6f, bz + 1.3f), Pair(bx - 0.7f, bz + 1.3f)
        )) box(MAT_DARK, lx, fy + 0.375f, lz, 0.035f, 0.375f, 0.035f)
        // crates stacked in the north-east corner, one more by the east wall
        box(MAT_DARK, bx + 1.55f, fy + 0.25f, bz + 1.15f, 0.25f, 0.25f, 0.25f)
        box(MAT_DARK, bx + 1.55f, fy + 0.7f, bz + 1.15f, 0.2f, 0.2f, 0.2f)
        box(MAT_DARK, bx + 1.7f, fy + 0.225f, bz - 0.3f, 0.225f, 0.225f, 0.225f)
        // stove in the south-west corner, pipe up through the ceiling and
        // the earth roof (dark inside, wood outside, collar on the roof)
        box(MAT_DARK, bx - 1.7f, fy + 0.275f, bz - 1.15f, 0.25f, 0.275f, 0.25f)
        box(MAT_DARK, bx - 1.7f, fy + 1.345f, bz - 1.15f, 0.06f, 0.795f, 0.06f)
        box(MAT_WOOD, bx - 1.7f, fy + 2.595f, bz - 1.15f, 0.06f, 0.455f, 0.06f)
        box(MAT_WOOD, bx - 1.7f, fy + 2.82f, bz - 1.15f, 0.15f, 0.04f, 0.15f)
        box(MAT_WOOD, bx - 1.7f, fy + 3.08f, bz - 1.15f, 0.11f, 0.025f, 0.11f)
        // doorway light spill, geometry-only: two thin earth patches on the
        // dark floor just inside the door. Earth is lit at full ambient and
        // its up-facing top catches the snow tint, so the patches read as
        // daylight falling through the doorway (the shader spill factor
        // itself is fixed at 0.16 + 0.45 * door and cannot be raised here).
        val doorZ = bz - bunkHz
        box(MAT_EARTH, bx, fy + 0.05f, doorZ + 0.55f, 0.55f, 0.025f, 0.5f)
        box(MAT_EARTH, bx, fy + 0.05f, doorZ + 1.35f, 0.4f, 0.025f, 0.35f)
        // --- tent in front of the entrance: a pole, a slanted snow-covered
        // awning, and two canvas flaps with a 0.35 m gap in the middle so the
        // player can step through the doorway --- (doorZ is declared above)
        val poleZ = doorZ - 0.32f
        box(MAT_WOOD, bx, fy + wallH + 0.05f, poleZ, 0.95f, 0.03f, 0.03f)
        // awning: from the wall above the lintel, sloping down toward the trench
        cloth(MAT_CANVAS, 6, 3, V3(0f, 0.7f, -0.7f).norm()) { u, v ->
            val ax = bx - 0.95f + u * 1.9f
            val ay = fy + wallH + 0.10f - v * 0.35f
            val az = doorZ - 0.05f - v * 0.60f
            V3(ax, ay + 0.05f * sin(u * 3.14159f), az)
        }
        // flaps: hang from the pole, sag toward the trench, uneven hem
        for (flap in intArrayOf(-1, 1)) {
            val fc = bx + flap * 0.3625f
            val x0 = fc - 0.1875f
            val x1 = fc + 0.1875f
            cloth(MAT_CANVAS, 4, 7, V3(0f, 0f, -1f)) { u, v ->
                val fx = x0 + u * (x1 - x0)
                val fy2 = fy + wallH - 0.05f - v * 1.70f
                val fz = poleZ - 0.18f * sin(v * 3.14159f) - 0.06f * sin(u * 6.28318f) * v
                val hem = if (v > 0.95f) 0.08f * sin(u * 9.0f) else 0f
                V3(fx, fy2 + hem, fz)
            }
        }
        // collision: bunker walls (south wall has the doorway gap)
        seg(bx - bunkHx, bz + bunkHz, bx + bunkHx, bz + bunkHz)
        seg(bx + bunkHx, bz - bunkHz, bx + bunkHx, bz + bunkHz)
        seg(bx - bunkHx, bz - bunkHz, bx - bunkHx, bz + bunkHz)
        seg(bx - bunkHx, bz - bunkHz, bx - 0.55f, bz - bunkHz)
        seg(bx + 0.55f, bz - bunkHz, bx + bunkHx, bz - bunkHz)
    }
}
