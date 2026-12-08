package dev.analogforest

import java.util.Random
import kotlin.math.*

/**
 * Abandoned one-storey house next to the trail (issue #3).
 * Local frame: x along the trail tangent, z away from the trail, y up, origin at floor centre.
 * The front wall (z = -D/2) faces the trail.
 */
class Building(x0: Float, side: Float, offset: Float) {
    companion object {
        const val MAT_CONCRETE = 0
        const val MAT_PLASTER = 1
        const val MAT_WOOD = 2
        const val MAT_METAL = 3
        const val MATS = 4
        const val HL = 5f      // half length
        const val HD = 3.5f    // half depth
        const val WALL_H = 2.8f
        const val THICK = 0.25f
        const val SPAWN_DIST = 10f
    }

    /** 2D wall segment in world XZ for collision. */
    class Seg(val ax: Float, val az: Float, val bx: Float, val bz: Float, val r: Float)

    val ox: Float
    val oz: Float
    val floorY: Float
    private val exX: Float; private val exZ: Float   // local x axis in world
    private val ezX: Float; private val ezZ: Float   // local z axis in world
    // Must be declared before init {}: build() uses them (init order = declaration order).
    private val X = V3(1f, 0f, 0f); private val Y = V3(0f, 1f, 0f); private val Z = V3(0f, 0f, 1f)
    val segs = ArrayList<Seg>()
    val meshes = Array(MATS) { MeshData() }

    init {
        val s = 18f * 0.03f * cos(x0 * 0.03f) + 8f * 0.07f * cos(x0 * 0.07f + 1.3f)
        val l = sqrt(1f + s * s)
        exX = 1f / l; exZ = s / l
        ezX = -s / l * side; ezZ = 1f / l * side
        ox = x0 + ezX * offset
        oz = World.pathZ(x0) + ezZ * offset
        var hmax = -1e9f
        var lx = -HL - 0.5f
        while (lx <= HL + 0.5f) {
            var lz = -HD - 0.8f
            while (lz <= HD + 0.5f) {
                val (wx, wz) = toWorldXZ(lx, lz)
                hmax = max(hmax, World.rawHeight(wx, wz))
                lz += 0.5f
            }
            lx += 0.5f
        }
        floorY = hmax + 0.15f
        build()
    }

    fun toWorldXZ(lx: Float, lz: Float) = Pair(ox + exX * lx + ezX * lz, oz + exZ * lx + ezZ * lz)

    fun toLocal(wx: Float, wz: Float): Pair<Float, Float> {
        val dx = wx - ox; val dz = wz - oz
        return Pair(dx * exX + dz * exZ, dx * ezX + dz * ezZ)
    }

    /** Signed-ish distance outside the footprint rectangle (0 inside). */
    fun footprintDist(wx: Float, wz: Float): Float {
        val (lx, lz) = toLocal(wx, wz)
        val dx = max(abs(lx) - (HL + 0.2f), 0f)
        val dz = max(abs(lz) - (HD + 0.2f), 0f)
        return sqrt(dx * dx + dz * dz)
    }

    /** Player spawn: SPAWN_DIST m in front of the front door, facing it. Returns (x, z, yaw). Issue #8. */
    fun spawn(): Triple<Float, Float, Float> {
        val (x, z) = toWorldXZ(0f, -HD - SPAWN_DIST)
        return Triple(x, z, atan2(ezZ, ezX))   // forward = local +z, toward the door
    }

    /** True where trees/bushes must not grow: the line of sight from the spawn to the door. */
    fun inApproach(wx: Float, wz: Float, margin: Float): Boolean {
        val (lx, lz) = toLocal(wx, wz)
        val inCorridor = abs(lx) < 2.6f + margin && lz < -HD && lz > -HD - SPAWN_DIST - 2.5f - margin
        val (sx, sz) = toWorldXZ(0f, -HD - SPAWN_DIST)
        return inCorridor || hypot(wx - sx, wz - sz) < 3.5f + margin
    }

    fun inside(wx: Float, wz: Float): Boolean {
        val (lx, lz) = toLocal(wx, wz)
        return abs(lx) < HL + 0.2f && abs(lz) < HD + 0.2f
    }

    /** World position of a point in the building frame (ly is the height above the floor). */
    fun worldPos(lx: Float, ly: Float, lz: Float) = w(lx, ly, lz)

    /** World direction of a building-frame direction (unit length for unit input on x/z axes). */
    fun worldDir(lx: Float, ly: Float, lz: Float) = dir(lx, ly, lz)

    private fun w(lx: Float, ly: Float, lz: Float) = V3(ox + exX * lx + ezX * lz, floorY + ly, oz + exZ * lx + ezZ * lz)
    private fun dir(lx: Float, ly: Float, lz: Float) = V3(exX * lx + ezX * lz, ly, exZ * lx + ezZ * lz).norm()

    /** Oriented box: centre c (local), orthonormal local axes u, v, n, half sizes. UVs are in metres. */
    private fun box(mat: Int, c: V3, u: V3, v: V3, n: V3, hu: Float, hv: Float, hn: Float) {
        val m = meshes[mat]
        val C = w(c.x, c.y, c.z)
        val U = dir(u.x, u.y, u.z); val Vv = dir(v.x, v.y, v.z); val N = dir(n.x, n.y, n.z)
        val ax = arrayOf(U, Vv, N)
        val hs = floatArrayOf(hu, hv, hn)
        for (f in 0 until 3) for (sg in intArrayOf(-1, 1)) {
            val nrm = ax[f] * sg.toFloat()
            val a = ax[(f + 1) % 3]; val b = ax[(f + 2) % 3]
            val ha = hs[(f + 1) % 3]; val hb = hs[(f + 2) % 3]
            val fc = C + nrm * hs[f]
            // tangent axes for UV: prefer world up as V where the face is vertical
            val (ta, tb) = if (abs(a.y) > abs(b.y)) Pair(b, a) else Pair(a, b)
            val corners = arrayOf(a * -ha + b * -hb, a * ha + b * -hb, a * ha + b * hb, a * -ha + b * hb)
            val base = m.vertexCount
            for (k in 0..3) {
                val p = fc + corners[k]
                m.vert(p, nrm, p.dot(ta), p.dot(tb))
            }
            // winding so the front face is the one facing +nrm
            val e1 = corners[1] - corners[0]; val e2 = corners[2] - corners[0]
            if (e1.cross(e2).dot(nrm) > 0f) { m.tri(base, base + 1, base + 2); m.tri(base, base + 2, base + 3) }
            else { m.tri(base, base + 2, base + 1); m.tri(base, base + 3, base + 2) }
        }
    }

    /** Axis-aligned (local) box from min to max corner. */
    private fun abox(mat: Int, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
        box(mat, V3((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2), X, Y, Z, (x1 - x0) / 2, (y1 - y0) / 2, (z1 - z0) / 2)
    }

    private class Hole(val s0: Float, val s1: Float, val yb: Float, val yt: Float)

    /** Wall along local x (alongX) or z, at fixed coordinate `at`, spanning [s0, s1], with openings. */
    private fun wall(alongX: Boolean, at: Float, s0: Float, s1: Float, holes: List<Hole>, top: Float = WALL_H) {
        val sorted = holes.sortedBy { it.s0 }
        fun piece(a: Float, b: Float, y0: Float, y1: Float, collide: Boolean) {
            if (b - a < 0.01f || y1 - y0 < 0.01f) return
            if (alongX) abox(MAT_PLASTER, a, y0, at - THICK / 2, b, y1, at + THICK / 2)
            else abox(MAT_PLASTER, at - THICK / 2, y0, a, at + THICK / 2, y1, b)
            if (collide) {
                val (p0x, p0z) = if (alongX) toWorldXZ(a, at) else toWorldXZ(at, a)
                val (p1x, p1z) = if (alongX) toWorldXZ(b, at) else toWorldXZ(at, b)
                segs.add(Seg(p0x, p0z, p1x, p1z, THICK / 2))
            }
        }
        var cur = s0
        for (h in sorted) {
            piece(cur, h.s0, 0f, top, true)
            piece(h.s0, h.s1, 0f, h.yb, h.yb > 0.45f)   // sill blocks, low rubble/threshold does not
            piece(h.s0, h.s1, h.yt, top, false)
            cur = h.s1
        }
        piece(cur, s1, 0f, top, true)
    }

    private fun build() {
        val rnd = Random(4242)
        val t = THICK
        // ---- concrete: slab, front step, debris ----
        abox(MAT_CONCRETE, -HL - 0.25f, -1.4f, -HD - 0.25f, HL + 0.25f, 0f, HD + 0.25f)
        abox(MAT_CONCRETE, -0.8f, -0.75f, -HD - 0.9f, 0.8f, -0.16f, -HD - 0.25f)
        for (i in 0 until 7) {
            val sz = 0.12f + rnd.nextFloat() * 0.25f
            val cx = -3.8f + rnd.nextFloat() * 2.2f
            val cz = HD - 0.3f - rnd.nextFloat() * 1.6f + (if (i > 4) 1.4f else 0f)
            val a = rnd.nextFloat() * 3f
            box(MAT_CONCRETE, V3(cx, sz * 0.6f, cz), V3(cos(a), 0f, sin(a)), Y, V3(-sin(a), 0f, cos(a)), sz, sz * 0.6f, sz * 0.8f)
        }

        // ---- plaster walls ----
        val front = listOf(Hole(-0.5f, 0.5f, 0f, 2.1f), Hole(-3.6f, -2.3f, 0.9f, 2.05f), Hole(2.3f, 3.6f, 0.9f, 2.05f))
        wall(true, -HD, -HL - t / 2, HL + t / 2, front)
        val back = listOf(Hole(-4.1f, -2.4f, 0.35f, WALL_H + 1f), Hole(1.0f, 2.2f, 0.9f, 2.05f))  // collapsed section + window
        wall(true, HD, -HL - t / 2, HL + t / 2, back)
        wall(false, -HL, -HD + t / 2, HD - t / 2, listOf(Hole(-0.6f, 0.6f, 0.9f, 2.05f)))
        wall(false, HL, -HD + t / 2, HD - t / 2, listOf(Hole(1.4f, 2.3f, 0f, 2.1f)))
        wall(false, 1.0f, -HD + t / 2, HD - t / 2, listOf(Hole(0.9f, 1.8f, 0f, 2.1f)))
        // gable ends (stacked strips approximating the triangle)
        val ridgeY = WALL_H + 1.4f
        val strips = 7
        for (gx in floatArrayOf(-HL, HL)) for (k in 0 until strips) {
            val y0 = WALL_H + 1.4f * k / strips
            val y1 = WALL_H + 1.4f * (k + 1) / strips
            val hz = (HD + 0.1f) * (1f - (k + 0.5f) / strips)
            abox(MAT_PLASTER, gx - t / 2, y0, -hz, gx + t / 2, y1, hz)
        }

        // ---- wood: rafters, ridge, floor planks, boards, fallen door, frames ----
        abox(MAT_WOOD, -HL - 0.3f, ridgeY - 0.18f, -0.08f, HL + 0.3f, ridgeY, 0.08f)
        val slopeLen = sqrt((HD + 0.4f) * (HD + 0.4f) + 1.5f * 1.5f)
        val sa = atan2(1.5f, HD + 0.4f)
        for (sgn in intArrayOf(-1, 1)) {
            val u = V3(0f, sin(sa), -sgn * cos(sa))   // up the slope, toward ridge
            val nn = V3(0f, cos(sa), sgn * sin(sa))
            var rx = -HL + 0.1f
            while (rx <= HL) {
                if (!(sgn == 1 && rx > -3.6f && rx < -2.2f)) {   // one rafter gone over the collapse
                    val c = V3(rx, WALL_H + 0.65f, sgn * (HD + 0.4f) / 2f)
                    box(MAT_WOOD, c, X, u, nn, 0.05f, slopeLen / 2, 0.08f)
                }
                rx += 1.25f
            }
        }
        // planks in the left room, some missing
        var px = -HL + 0.2f
        while (px < 0.85f) {
            if (rnd.nextFloat() > 0.18f) abox(MAT_WOOD, px, 0f, -HD + 0.15f, px + 0.19f, 0.035f, HD - 0.15f)
            px += 0.21f
        }
        // boarded right front window
        for (k in 0 until 3) {
            val a = (k - 1) * 0.22f + (rnd.nextFloat() - 0.5f) * 0.1f
            box(MAT_WOOD, V3(2.95f, 1.1f + k * 0.38f, -HD - t / 2 - 0.03f), V3(cos(a), sin(a), 0f), V3(-sin(a), cos(a), 0f), Z, 0.85f, 0.08f, 0.015f)
        }
        // door frames
        abox(MAT_WOOD, -0.56f, 0f, -HD - 0.14f, -0.48f, 2.15f, -HD + 0.14f)
        abox(MAT_WOOD, 0.48f, 0f, -HD - 0.14f, 0.56f, 2.15f, -HD + 0.14f)
        abox(MAT_WOOD, -0.56f, 2.08f, -HD - 0.14f, 0.56f, 2.16f, -HD + 0.14f)
        // fallen door, leaning on the floor inside
        val da = 0.08f
        box(MAT_WOOD, V3(-0.2f, 0.06f, -HD + 1.4f), X, V3(0f, sin(da), cos(da)), V3(0f, cos(da), -sin(da)), 0.44f, 1.0f, 0.025f)
        // overturned table in the right room
        abox(MAT_WOOD, 2.4f, 0f, 0.4f, 3.6f, 0.04f, 1.2f)
        box(MAT_WOOD, V3(3.0f, 0.4f, 1.25f), X, Y, Z, 0.6f, 0.4f, 0.03f)

        // ---- metal: roof sheets, one fallen inside, cabinet ----
        val sheetW = 0.95f
        for (sgn in intArrayOf(-1, 1)) {
            val u = V3(0f, sin(sa), -sgn * cos(sa))
            val nn = V3(0f, cos(sa), sgn * sin(sa))
            var sx = -HL - 0.3f + sheetW / 2
            var idx = 0
            while (sx < HL + 0.3f) {
                val missing = sgn == 1 && (idx == 1 || idx == 2)
                if (!missing) {
                    val sag = (rnd.nextFloat() - 0.5f) * 0.05f
                    val c = V3(sx, WALL_H + 0.65f, sgn * (HD + 0.4f) / 2f) + nn * (0.095f + sag)
                    box(MAT_METAL, c, X, u, nn, sheetW / 2 + 0.03f, slopeLen / 2 + 0.05f, 0.012f)
                }
                sx += sheetW; idx++
            }
        }
        val fa = 0.35f
        box(MAT_METAL, V3(-3.0f, 0.75f, HD - 1.3f), X, V3(0f, sin(fa), cos(fa)), V3(0f, cos(fa), -sin(fa)), 0.48f, 1.9f, 0.012f)
        abox(MAT_METAL, 4.1f, 0f, -HD + 0.25f, 4.75f, 1.8f, -HD + 0.8f)
        // collision for the cabinet
        val (c0x, c0z) = toWorldXZ(4.1f, -HD + 0.52f)
        val (c1x, c1z) = toWorldXZ(4.75f, -HD + 0.52f)
        segs.add(Seg(c0x, c0z, c1x, c1z, 0.3f))
    }

    /** Pushes a circle of radius r at (x, z) out of all wall segments. Returns corrected position. */
    fun collide(x: Float, z: Float, r: Float): Pair<Float, Float> {
        var px = x; var pz = z
        if (footprintDist(px, pz) > 1.5f) return Pair(px, pz)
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
}
