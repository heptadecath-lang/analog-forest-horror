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
        const val MAT_FLOOR = 4     // worn, dusty interior floor (separate from the foundation concrete)
        const val MAT_GLASS = 5     // broken window glass: shards on the floor and left in the frames
        const val MAT_WEB = 6       // cobwebs: alpha-tested quarter discs in the top corners
        const val MATS = 7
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

    /** Building frame axes in world XZ: (exX, exZ, ezX, ezZ). The shaders use them to place footprints and dust. */
    fun localAxes() = floatArrayOf(exX, exZ, ezX, ezZ)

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
        abox(MAT_CONCRETE, -HL - 0.25f, -1.4f, -HD - 0.25f, HL + 0.25f, -0.02f, HD + 0.25f)
        abox(MAT_FLOOR, -HL - 0.25f, -0.02f, -HD - 0.25f, HL + 0.25f, 0f, HD + 0.25f)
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
        details()
    }

    /** Round pipe from c0 to c1 (building frame): two boxes crossed at 45 degrees give an octagonal section. */
    private fun pipe(c0: V3, c1: V3, r: Float) {
        val d = c1 - c0
        val len = sqrt(d.x * d.x + d.y * d.y + d.z * d.z)
        val dn = d * (1f / len)
        val ref = if (abs(dn.y) > 0.9f) X else Y
        val p1 = dn.cross(ref).norm()
        val p2 = dn.cross(p1).norm()
        val q1 = (p1 + p2).norm()
        val q2 = (p1 - p2).norm()
        val mid = (c0 + c1) * 0.5f
        box(MAT_METAL, mid, dn, p1, p2, len / 2f, r, r)
        box(MAT_METAL, mid, dn, q1, q2, len / 2f, r, r)
    }

    /** Wooden window or door frame in a wall opening. `at` is the wall coordinate, s0..s1 the opening span. */
    private fun frame(alongX: Boolean, at: Float, s0: Float, s1: Float, yb: Float, yt: Float, sill: Boolean) {
        val f = 0.05f; val d = 0.09f
        if (alongX) {
            abox(MAT_WOOD, s0, yb, at - d, s0 + f, yt, at + d)
            abox(MAT_WOOD, s1 - f, yb, at - d, s1, yt, at + d)
            if (sill) abox(MAT_WOOD, s0, yb, at - d - 0.04f, s1, yb + f, at + d + 0.04f)
            abox(MAT_WOOD, s0, yt - f, at - d, s1, yt, at + d)
        } else {
            abox(MAT_WOOD, at - d, yb, s0, at + d, yt, s0 + f)
            abox(MAT_WOOD, at - d, yb, s1 - f, at + d, yt, s1)
            if (sill) abox(MAT_WOOD, at - d - 0.04f, yb, s0, at + d + 0.04f, yb + f, s1)
            abox(MAT_WOOD, at - d, yt - f, s0, at + d, yt, s1)
        }
    }

    /** A glass fragment still stuck in a window frame, standing on the sill and tilted a little. */
    private fun spike(alongX: Boolean, at: Float, s: Float, yb: Float, w: Float, h: Float, tilt: Float) {
        val cy = yb + 0.05f + h / 2f
        if (alongX) box(MAT_GLASS, V3(s, cy, at), V3(cos(tilt), sin(tilt), 0f), V3(-sin(tilt), cos(tilt), 0f), Z, w / 2f, h / 2f, 0.003f)
        else box(MAT_GLASS, V3(at, cy, s), V3(0f, sin(tilt), cos(tilt)), V3(0f, cos(tilt), -sin(tilt)), X, w / 2f, h / 2f, 0.003f)
    }

    /** Cobweb: a quad flush against a wall; the shader cuts the strands out of it. a, b are the in-wall axes, n the wall normal. */
    private fun web(corner: V3, a: V3, b: V3, n: V3, size: Float) {
        val m = meshes[MAT_WEB]
        val base = m.vertexCount
        val o = corner + n * 0.02f
        val ps = arrayOf(o, o + a * size, o + a * size + b * size, o + b * size)
        val us = floatArrayOf(0f, 1f, 1f, 0f)
        val vs = floatArrayOf(0f, 0f, 1f, 1f)
        val nn = dir(n.x, n.y, n.z)
        for (k in 0..3) m.vert(w(ps[k].x, ps[k].y, ps[k].z), nn, us[k], vs[k])
        m.tri(base, base + 1, base + 2); m.tri(base, base + 2, base + 3)
    }

    /** Pipes, frames, door, furniture, glass and litter. Uses its own Random so the base geometry stays identical. */
    private fun details() {
        val rr = Random(9001)
        val t = THICK
        val bz = HD - t / 2f      // inner face of the back wall
        val wx = -HL + t / 2f     // inner face of the west wall

        // ---- rusty pipes: a run under the ceiling on the back wall with a drop, and a riser on the west wall ----
        pipe(V3(-1.2f, 2.3f, bz - 0.07f), V3(4.9f, 2.3f, bz - 0.07f), 0.045f)
        pipe(V3(4.4f, 0f, bz - 0.07f), V3(4.4f, 2.3f, bz - 0.07f), 0.04f)
        pipe(V3(wx + 0.07f, 0f, -1.0f), V3(wx + 0.07f, 2.4f, -1.0f), 0.05f)
        pipe(V3(wx + 0.07f, 2.4f, -1.0f), V3(wx + 0.07f, 2.4f, 2.6f), 0.04f)
        var cx = -0.9f
        while (cx < 4.8f) {
            box(MAT_METAL, V3(cx, 2.3f, bz - 0.07f), X, Y, Z, 0.025f, 0.075f, 0.075f)
            cx += 1.3f
        }
        box(MAT_METAL, V3(4.4f, 2.3f, bz - 0.07f), X, Y, Z, 0.07f, 0.07f, 0.07f)   // elbow
        for (k in 0 until 3) box(MAT_METAL, V3(wx + 0.07f, 0.4f + k * 0.9f, -1.0f), X, Y, Z, 0.075f, 0.025f, 0.075f)

        // ---- frames of the openings with fragments of glass still in them ----
        frame(true, -HD, -3.6f, -2.3f, 0.9f, 2.05f, true)
        frame(true, HD, 1.0f, 2.2f, 0.9f, 2.05f, true)
        frame(false, -HL, -0.6f, 0.6f, 0.9f, 2.05f, true)
        frame(false, HL, 1.4f, 2.3f, 0f, 2.1f, false)
        frame(false, 1.0f, 0.9f, 1.8f, 0f, 2.1f, false)
        spike(true, -HD, -3.45f, 0.9f, 0.16f, 0.42f, 0.05f)
        spike(true, -HD, -2.95f, 0.9f, 0.22f, 0.30f, -0.08f)
        spike(true, -HD, -2.45f, 0.9f, 0.12f, 0.50f, 0.12f)
        spike(true, HD, 1.15f, 0.9f, 0.20f, 0.36f, -0.06f)
        spike(true, HD, 2.05f, 0.9f, 0.14f, 0.26f, 0.10f)
        spike(false, -HL, -0.45f, 0.9f, 0.18f, 0.40f, 0.07f)
        spike(false, -HL, 0.40f, 0.9f, 0.10f, 0.22f, -0.11f)

        // ---- door hanging on one hinge in the partition, swung into the left room ----
        val phi = 0.9f
        val hx = 1.0f; val hz = 0.9f
        box(MAT_WOOD, V3(hx - 0.43f * sin(phi), 1.06f, hz + 0.43f * cos(phi)), V3(-sin(phi), 0f, cos(phi)), Y, V3(cos(phi), 0f, sin(phi)), 0.43f, 1.0f, 0.02f)
        box(MAT_METAL, V3(hx - 0.02f, 0.45f, hz + 0.02f), X, Y, Z, 0.02f, 0.05f, 0.02f)   // hinges
        box(MAT_METAL, V3(hx - 0.02f, 1.65f, hz + 0.02f), X, Y, Z, 0.02f, 0.05f, 0.02f)

        // ---- chair on its side, shelf unit against the back wall of the right room ----
        abox(MAT_WOOD, 3.88f, 0f, -0.5f, 3.92f, 0.4f, -0.1f)                 // seat, standing on edge
        abox(MAT_WOOD, 3.92f, 0.03f, -0.5f, 4.38f, 0.06f, -0.47f)           // legs
        abox(MAT_WOOD, 3.92f, 0.03f, -0.13f, 4.38f, 0.06f, -0.10f)
        abox(MAT_WOOD, 3.92f, 0.34f, -0.5f, 4.38f, 0.37f, -0.47f)
        abox(MAT_WOOD, 3.92f, 0.34f, -0.13f, 4.38f, 0.37f, -0.10f)
        abox(MAT_WOOD, 3.40f, 0.04f, -0.52f, 3.88f, 0.36f, -0.48f)           // backrest
        abox(MAT_WOOD, 3.0f, 0f, 2.85f, 3.04f, 1.3f, 3.2f)                   // shelf: sides, back, boards
        abox(MAT_WOOD, 4.56f, 0f, 2.85f, 4.6f, 1.3f, 3.2f)
        abox(MAT_WOOD, 3.0f, 0f, 3.2f, 4.6f, 1.3f, 3.23f)
        for (k in 0 until 4) {
            if (k == 2) {   // one board has dropped and lies at an angle
                box(MAT_WOOD, V3(3.8f, 0.5f, 3.0f), X, V3(0f, sin(0.5f), cos(0.5f)), V3(0f, cos(0.5f), -sin(0.5f)), 0.76f, 0.17f, 0.015f)
            } else abox(MAT_WOOD, 3.04f, 0.02f + k * 0.42f, 2.85f, 4.56f, 0.05f + k * 0.42f, 3.2f)
        }
        val (s0x, s0z) = toWorldXZ(3.0f, 3.02f)
        val (s1x, s1z) = toWorldXZ(4.6f, 3.02f)
        segs.add(Seg(s0x, s0z, s1x, s1z, 0.18f))

        // ---- broken boards lying across the floor ----
        for (k in 0 until 4) {
            val a = rr.nextFloat() * 3.1f
            val bx = -3.8f + rr.nextFloat() * 4.2f
            val bzz = -2.2f + rr.nextFloat() * 4.0f
            box(MAT_WOOD, V3(bx, 0.03f + k * 0.012f, bzz), V3(cos(a), 0f, sin(a)), Y, V3(-sin(a), 0f, cos(a)), 0.45f + rr.nextFloat() * 0.4f, 0.015f, 0.055f)
        }

        // ---- glass: shards under the windows, inside and out, bottles and cans ----
        fun shardsAt(x0: Float, x1: Float, z0: Float, z1: Float, n: Int) {
            for (i in 0 until n) {
                val a = rr.nextFloat() * 6.2832f
                val gx = x0 + rr.nextFloat() * (x1 - x0)
                val gz = z0 + rr.nextFloat() * (z1 - z0)
                box(MAT_GLASS, V3(gx, 0.004f + rr.nextFloat() * 0.003f, gz), V3(cos(a), 0f, sin(a)), Y, V3(-sin(a), 0f, cos(a)),
                    0.01f + rr.nextFloat() * 0.045f, 0.003f, 0.01f + rr.nextFloat() * 0.035f)
            }
        }
        shardsAt(-3.7f, -2.2f, -HD + 0.08f, -HD + 1.3f, 34)
        shardsAt(-3.6f, -2.3f, -HD - 0.2f, -HD - 0.04f, 8)
        shardsAt(1.0f, 2.2f, HD - 1.3f, HD - 0.1f, 30)
        shardsAt(-HL + 0.1f, -HL + 1.0f, -0.7f, 0.7f, 20)
        for (k in 0 until 3) {
            val a = rr.nextFloat() * 6.2832f
            box(MAT_GLASS, V3(-2.0f + rr.nextFloat() * 4.0f, 0.036f, -1.5f + rr.nextFloat() * 3.0f), V3(cos(a), 0f, sin(a)), Y, V3(-sin(a), 0f, cos(a)), 0.09f, 0.034f, 0.034f)
        }
        for (k in 0 until 4) {
            val a = rr.nextFloat() * 6.2832f
            box(MAT_METAL, V3(-4.5f + rr.nextFloat() * 8.5f, 0.032f, -2.6f + rr.nextFloat() * 5.2f), V3(cos(a), 0f, sin(a)), Y, V3(-sin(a), 0f, cos(a)), 0.06f, 0.03f, 0.03f)
        }

        // ---- cobwebs in the four top corners, on both walls of each corner ----
        val topY = WALL_H - 0.02f
        for (sx in intArrayOf(-1, 1)) for (sz in intArrayOf(-1, 1)) {
            val cx = sx * (HL - t / 2f); val cz = sz * (HD - t / 2f)
            val size = 0.55f + rr.nextFloat() * 0.35f
            web(V3(cx, topY, cz), V3(0f, 0f, -sz.toFloat()), V3(0f, -1f, 0f), V3(-sx.toFloat(), 0f, 0f), size)
            web(V3(cx, topY, cz), V3(-sx.toFloat(), 0f, 0f), V3(0f, -1f, 0f), V3(0f, 0f, -sz.toFloat()), size * 0.85f)
        }

        // ---- flakes of plaster and rubble along the wall bases, more concrete around the collapse ----
        for (i in 0 until 46) {
            val a = rr.nextFloat() * 3.1f
            val onBack = rr.nextBoolean()
            val fx = -HL + 0.4f + rr.nextFloat() * (2f * HL - 0.8f)
            val fz = if (onBack) bz - 0.05f - rr.nextFloat() * 0.5f else -HD + t / 2f + 0.05f + rr.nextFloat() * 0.5f
            val sz = 0.03f + rr.nextFloat() * 0.07f
            box(MAT_PLASTER, V3(fx, sz * 0.25f, fz), V3(cos(a), 0f, sin(a)), Y, V3(-sin(a), 0f, cos(a)), sz, sz * 0.25f, sz * 0.8f)
        }
        for (i in 0 until 9) {
            val sz = 0.06f + rr.nextFloat() * 0.18f
            val a = rr.nextFloat() * 3f
            box(MAT_CONCRETE, V3(-4.2f + rr.nextFloat() * 1.9f, sz * 0.5f, HD - 0.9f + rr.nextFloat() * 1.0f), V3(cos(a), 0f, sin(a)), Y,
                V3(-sin(a), 0f, cos(a)), sz, sz * 0.5f, sz * 0.7f)
        }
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
