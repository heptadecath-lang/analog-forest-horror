package dev.analogforest

import java.util.Random
import kotlin.math.*

class V3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = V3(x * s, y * s, z * s)
    fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun len() = sqrt(x * x + y * y + z * z)
    fun norm(): V3 { val l = len().coerceAtLeast(1e-6f); return V3(x / l, y / l, z / l) }
}

class FloatList {
    var a = FloatArray(4096)
    var n = 0
    fun add(f: Float) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = f }
    fun toArray() = a.copyOf(n)
}

class IntList {
    var a = IntArray(4096)
    var n = 0
    fun add(i: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = i }
}

/** Interleaved: pos(3) normal(3) uv(2). Indices are 16 bit. */
class MeshData {
    val v = FloatList()
    val idx = IntList()
    var vertexCount = 0

    fun vert(p: V3, n: V3, u: Float, w: Float): Int {
        v.add(p.x); v.add(p.y); v.add(p.z)
        v.add(n.x); v.add(n.y); v.add(n.z)
        v.add(u); v.add(w)
        return vertexCount++
    }

    fun tri(a: Int, b: Int, c: Int) { idx.add(a); idx.add(b); idx.add(c) }
    fun isEmpty() = idx.n == 0

    /** Appends another mesh, re-basing its indices. Used to merge static pieces into one draw. */
    fun append(o: MeshData) {
        val base = vertexCount
        for (i in 0 until o.v.n) v.add(o.v.a[i])
        for (i in 0 until o.idx.n) idx.add(o.idx.a[i] + base)
        vertexCount += o.vertexCount
    }

    /** Tapered tube along a polyline. */
    fun tube(pts: List<V3>, radii: FloatArray, sides: Int, uRep: Float, vScale: Float) {
        var up = V3(0f, 1f, 0f)
        var prevU = V3(1f, 0f, 0f)
        var dist = 0f
        val ringStart = ArrayList<Int>()
        for (k in pts.indices) {
            val t = when (k) {
                0 -> pts[1] - pts[0]
                pts.size - 1 -> pts[k] - pts[k - 1]
                else -> pts[k + 1] - pts[k - 1]
            }.norm()
            if (k > 0) dist += (pts[k] - pts[k - 1]).len()
            var u = prevU - t * prevU.dot(t)
            if (u.len() < 1e-3f) u = up.cross(t)
            u = u.norm()
            prevU = u
            val w = t.cross(u)
            ringStart.add(vertexCount)
            for (s in 0..sides) {
                val ang = s.toFloat() / sides * 6.2831853f
                val n = (u * cos(ang) + w * sin(ang)).norm()
                vert(pts[k] + n * radii[k], n, s.toFloat() / sides * uRep, dist * vScale)
            }
        }
        for (k in 0 until pts.size - 1) {
            val a = ringStart[k]
            val b = ringStart[k + 1]
            for (s in 0 until sides) {
                tri(a + s, b + s, a + s + 1)
                tri(a + s + 1, b + s, b + s + 1)
            }
        }
    }

    /** Alpha-cut leaf cluster: crossed quads with spherical normals. */
    fun cluster(c: V3, size: Float, rnd: Random, quads: Int = 3) {
        for (q in 0 until quads) {
            val th = rnd.nextFloat() * 3.14159f
            val tilt = (rnd.nextFloat() - 0.5f) * 1.2f
            val a = V3(cos(th), 0f, sin(th))
            val b = (V3(0f, cos(tilt), 0f) + V3(-sin(th), 0f, cos(th)) * sin(tilt)).norm()
            val h = size * 0.5f
            val cs = arrayOf(a * -h + b * -h, a * h + b * -h, a * h + b * h, a * -h + b * h)
            val uv = arrayOf(floatArrayOf(0f, 1f), floatArrayOf(1f, 1f), floatArrayOf(1f, 0f), floatArrayOf(0f, 0f))
            val base = vertexCount
            for (i in 0..3) {
                val n = (cs[i] + V3(0f, size * 0.25f, 0f)).norm()
                vert(c + cs[i], n, uv[i][0], uv[i][1])
            }
            tri(base, base + 1, base + 2)
            tri(base, base + 2, base + 3)
        }
    }
}

object Meshes {
    fun terrain(w: World): MeshData {
        val m = MeshData()
        val n = World.N
        for (iz in 0 until n) for (ix in 0 until n) {
            val h = w.heights[iz * n + ix]
            val hl = w.heights[iz * n + max(ix - 1, 0)]
            val hr = w.heights[iz * n + min(ix + 1, n - 1)]
            val hd = w.heights[max(iz - 1, 0) * n + ix]
            val hu = w.heights[min(iz + 1, n - 1) * n + ix]
            val nn = V3(hl - hr, 2f, hd - hu).norm()
            m.vert(V3(ix - World.HALF, h, iz - World.HALF), nn, ix.toFloat(), iz.toFloat())
        }
        for (iz in 0 until n - 1) for (ix in 0 until n - 1) {
            val a = iz * n + ix
            val b = a + 1
            val c = a + n
            val d = c + 1
            m.tri(a, c, b)
            m.tri(b, c, d)
        }
        return m
    }

    fun bush(): MeshData {
        val m = MeshData()
        val r = Random(5)
        for (i in 0 until 9) {
            val a = r.nextFloat() * 6.283f
            val rad = 0.1f + r.nextFloat() * 0.4f
            m.cluster(V3(cos(a) * rad, 0.3f + r.nextFloat() * 0.55f, sin(a) * rad), 0.9f + r.nextFloat() * 0.7f, r, 3)
        }
        // two low wide clusters so the bush reads as a snow-dusted mound, not a ball
        m.cluster(V3(0f, 0.22f, 0f), 1.5f, r, 4)
        m.cluster(V3(0.25f, 0.45f, -0.2f), 1.1f, r, 3)
        return m
    }

    /** A wind-fallen tree lying on the ground, built in world coordinates.
     *  Trunk along a gently bent horizontal line, stub branches where the
     *  crown broke off, upturned root plate at the butt end. */
    fun fallenTree(x: Float, z: Float, rot: Float, len: Float, groundAt: (Float, Float) -> Float): MeshData {
        val m = MeshData()
        val c = cos(rot)
        val s = sin(rot)
        val rad = FloatArray(6)
        for (k in 0..5) rad[k] = 0.34f * (1f - 0.75f * k / 5f)
        val pts = ArrayList<V3>()
        for (k in 0..5) {
            val f = k / 5f
            // gentle sideways bow, up to 0.5 m mid-length
            val bend = sin(f * 3.14159f) * 0.5f
            val wx = x + c * (f * len) - s * bend
            val wz = z + s * (f * len) + c * bend
            // rest on the snow: centre sits at 80% of the local radius above ground
            pts.add(V3(wx, groundAt(wx, wz) + rad[k] * 0.8f, wz))
        }
        m.tube(pts, rad, 7, 1.6f, 0.8f)
        // stub branches: short upward stubs where the crown broke off
        val rnd = Random((x * 31f + z * 17f).toLong())
        for (i in 0 until 3) {
            val f = 0.35f + 0.45f * rnd.nextFloat()
            val base = pts[(f * 5f).toInt()]
            val dir = V3(-s * (rnd.nextFloat() - 0.5f), 1f, c * (rnd.nextFloat() - 0.5f)).norm()
            val tip = base + dir * (0.7f + rnd.nextFloat() * 0.6f)
            m.tube(listOf(base, base + dir * 0.4f, tip), floatArrayOf(0.09f, 0.05f, 0.012f), 5, 1f, 1f)
        }
        // upturned root plate at the butt end, leaning away from the trunk
        val root = pts[0]
        m.tube(
            listOf(
                root + V3(0f, -0.15f, 0f),
                root + V3(-c * 0.3f, 0.45f, -s * 0.3f),
                root + V3(-c * 0.5f, 0.9f, -s * 0.5f)
            ),
            floatArrayOf(0.8f, 0.55f, 0.12f), 7, 1f, 1f
        )
        return m
    }

    /** Returns (bark+branches, foliage). Unit size ~12 m tall.
     *  @param lean extra metres of trunk-top offset (wind-leaning tree)
     *  @param tall taller, thinner, no low branches
     *  @param bushy more branches and a fuller, lower crown */
    fun tree(seed: Int, dead: Boolean, lean: Float = 0f, tall: Boolean = false, bushy: Boolean = false): Pair<MeshData, MeshData> {
        val rnd = Random(seed.toLong())
        val bark = MeshData()
        val leaf = MeshData()
        val h = if (tall) 12f + rnd.nextFloat() * 3f else 10f + rnd.nextFloat() * 3f
        val r0 = if (tall) 0.24f + rnd.nextFloat() * 0.08f else 0.30f + rnd.nextFloat() * 0.12f
        val bx = (rnd.nextFloat() - 0.5f) * (1.4f + lean)
        val bz = (rnd.nextFloat() - 0.5f) * (1.4f + lean)
        val segs = 8
        val pts = ArrayList<V3>()
        val rad = FloatArray(segs + 1)
        for (k in 0..segs) {
            val t = k.toFloat() / segs
            pts.add(V3(bx * t * t, h * t, bz * t * t))
            rad[k] = r0 * (1f - 0.86f * t) * (1f + 0.9f * exp(-t * 14f))
        }
        bark.tube(pts, rad, 9, 1.6f, 0.8f)
        fun trunkAt(t: Float): V3 {
            val f = (t * segs).coerceIn(0f, segs - 0.001f)
            val i = f.toInt()
            val fr = f - i
            return pts[i] * (1f - fr) + pts[i + 1] * fr
        }
        fun radAt(t: Float): Float {
            val f = (t * segs).coerceIn(0f, segs - 0.001f)
            val i = f.toInt()
            return lerp(rad[i], rad[i + 1], f - i)
        }
        val nb = if (dead) 20 else if (bushy) 18 else if (tall) 12 else 14
        val snowTips = ArrayList<V3>()
        for (i in 0 until nb) {
            val ty = if (tall) 0.30f + 0.65f * rnd.nextFloat() else 0.12f + 0.81f * rnd.nextFloat()
            val base = trunkAt(ty)
            val az = rnd.nextFloat() * 6.2832f
            val el = 0.2f + 0.5f * rnd.nextFloat()
            val len = (1.2f + 2.8f * rnd.nextFloat()) * (1.15f - 0.7f * ty)
            val dir = V3(cos(az) * cos(el), sin(el), sin(az) * cos(el))
            val droop = 0.15f + 0.3f * rnd.nextFloat()
            val bp = ArrayList<V3>()
            val br = FloatArray(4)
            val rb = radAt(ty) * 0.5f
            for (j in 0..3) {
                val f = j / 3f
                bp.add(base + dir * (len * f) + V3(0f, -droop * f * f * len, 0f))
                br[j] = max(0.012f, rb * (1f - 0.9f * f))
            }
            bark.tube(bp, br, 5, 1f, 1f)
            if (dead) {
                // twig
                val mid = bp[2]
                val d2 = V3(cos(az + 1.2f), 0.5f, sin(az + 1.2f)).norm()
                val tp = listOf(mid, mid + d2 * (len * 0.25f), mid + d2 * (len * 0.5f) + V3(0f, -0.1f, 0f))
                bark.tube(tp, floatArrayOf(br[2] * 0.7f, br[2] * 0.4f, 0.01f), 4, 1f, 1f)
            } else {
                // fuller crown: a cluster at the branch tip, one mid-branch,
                // and one low drooping cluster so the tree reads as a volume
                leaf.cluster(bp[3], 1.9f + rnd.nextFloat() * 1.1f, rnd, 4)
                leaf.cluster(bp[2], 1.5f + rnd.nextFloat() * 0.9f, rnd, 4)
                leaf.cluster(bp[1], 1.1f + rnd.nextFloat() * 0.6f, rnd, 4)
                // snow load: a small cluster on the tip of the highest branches,
                // its up-facing quads catch the shader snow tint
                if (ty > 0.6f && snowTips.size < 4) snowTips.add(bp[3])
            }
        }
        if (!dead) {
            for (tip in snowTips) leaf.cluster(tip + V3(0f, 0.15f, 0f), 1.0f + rnd.nextFloat() * 0.3f, rnd, 3)
            // layered crown: two mid-crown clusters plus a bigger top one
            if (bushy) leaf.cluster(trunkAt(0.35f) + V3(0f, 0.3f, 0f), 2.0f, rnd, 4)
            leaf.cluster(trunkAt(0.55f) + V3(0f, 0.4f, 0f), if (bushy) 2.8f else 2.4f, rnd, 5)
            leaf.cluster(trunkAt(0.75f) + V3(0f, 0.4f, 0f), if (bushy) 2.6f else 2.2f, rnd, 5)
            leaf.cluster(pts[segs] + V3(0f, 0.5f, 0f), if (bushy) 3.5f else 3.1f, rnd, 5)
        }
        return Pair(bark, leaf)
    }
}
