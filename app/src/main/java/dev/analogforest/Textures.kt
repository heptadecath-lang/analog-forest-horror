package dev.analogforest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.opengl.GLES20
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.*

/** RGBA8 pixel block. */
class Img(val w: Int, val h: Int, val px: ByteArray)

object Textures {
    private var maxAniso = 1f

    fun init() {
        val f = FloatArray(1)
        try { GLES20.glGetFloatv(0x84FF, f, 0) } catch (_: Throwable) {}
        maxAniso = if (f[0] >= 1f) min(f[0], 8f) else 1f
    }

    fun upload(img: Img, srgb: Boolean, mips: Boolean = true): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        val bb = ByteBuffer.allocateDirect(img.px.size)
        bb.put(img.px).position(0)
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, if (srgb) GLES30.GL_SRGB8_ALPHA8 else GLES30.GL_RGBA8,
            img.w, img.h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bb
        )
        if (mips) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, if (mips) GLES20.GL_LINEAR_MIPMAP_LINEAR else GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
        if (maxAniso > 1f) GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, 0x84FE, maxAniso)
        return t[0]
    }

    private fun readImage(ctx: Context, path: String): Img? = try {
        ctx.assets.open(path).use { st ->
            val bmp = BitmapFactory.decodeStream(st) ?: return null
            val w = bmp.width
            val h = bmp.height
            val p = IntArray(w * h)
            bmp.getPixels(p, 0, w, 0, 0, w, h)
            bmp.recycle()
            val out = ByteArray(w * h * 4)
            for (i in p.indices) {
                out[i * 4] = ((p[i] shr 16) and 255).toByte()
                out[i * 4 + 1] = ((p[i] shr 8) and 255).toByte()
                out[i * 4 + 2] = (p[i] and 255).toByte()
                out[i * 4 + 3] = 255.toByte()
            }
            Img(w, h, out)
        }
    } catch (_: Exception) { null }

    /** True when the Poly Haven files for `name` were downloaded into assets/tex. */
    fun exists(ctx: Context, name: String): Boolean = try {
        ctx.assets.list("tex")?.contains("${name}_diff.jpg") == true
    } catch (_: Exception) { false }

    /** Returns (albedo+roughness-in-alpha, normal) GL texture ids. Uses Poly Haven CC0 files if present in assets/tex. */
    fun pbr(ctx: Context, name: String, kind: Int): Pair<Int, Int> {
        val diff = readImage(ctx, "tex/${name}_diff.jpg")
        val nor = readImage(ctx, "tex/${name}_nor.jpg")
        val rough = readImage(ctx, "tex/${name}_rough.jpg")
        if (diff != null && nor != null) {
            val a = diff.px
            val ok = rough != null && rough.w == diff.w && rough.h == diff.h
            for (i in 0 until diff.w * diff.h) a[i * 4 + 3] = if (ok) rough!!.px[i * 4 + 1] else 200.toByte()
            android.util.Log.i("Textures", "$name: using Poly Haven files")
            return Pair(upload(diff, true), upload(nor, false))
        }
        android.util.Log.i("Textures", "$name: procedural fallback")
        val (a, n) = ProcTex.generate(kind)
        return Pair(upload(a, true), upload(n, false))
    }

    fun leaf(): Int = upload(ProcTex.leafCluster(), true)
}

object ProcTex {
    const val S = 512

    private fun sm(t: Float) = t * t * (3f - 2f * t)

    private fun tnoise(u: Float, v: Float, fx: Int, fy: Int, seed: Int): Float {
        val x = u * fx
        val y = v * fy
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val tx = sm(x - x0)
        val ty = sm(y - y0)
        fun h(a: Int, b: Int) = Noise.hash(Math.floorMod(a, fx), Math.floorMod(b, fy), seed)
        val a = lerp(h(x0, y0), h(x0 + 1, y0), tx)
        val b = lerp(h(x0, y0 + 1), h(x0 + 1, y0 + 1), tx)
        return lerp(a, b, ty)
    }

    private fun tfbm(u: Float, v: Float, fx: Int, fy: Int, oct: Int, seed: Int): Float {
        var a = 0.5f
        var s = 0f
        var tot = 0f
        var x = fx
        var y = fy
        for (o in 0 until oct) {
            s += a * tnoise(u, v, x, y, seed + o * 31)
            tot += a
            a *= 0.5f
            x *= 2
            y *= 2
        }
        return s / tot
    }

    /** kind: 0 forest floor, 1 dirt trail, 2 bark (legacy), 3 concrete, 4 plaster, 5 wood, 6 rusty metal, 7 mold */
    fun generate(kind: Int): Pair<Img, Img> {
        val s = S
        val alb = ByteArray(s * s * 4)
        val hgt = FloatArray(s * s)
        for (y in 0 until s) for (x in 0 until s) {
            val u = x.toFloat() / s
            val v = y.toFloat() / s
            var r: Float
            var g: Float
            var b: Float
            var rough: Float
            var h: Float
            when (kind) {
                0 -> {
                    val big = tfbm(u, v, 6, 6, 5, 1)
                    val fine = tfbm(u, v, 48, 48, 3, 2)
                    val blot = tfbm(u, v, 14, 14, 2, 3)
                    val m = smoothstep(0.35f, 0.7f, blot)
                    val k = (0.55f + 0.9f * fine)
                    r = lerp(0.045f, 0.20f, m) * k
                    g = lerp(0.030f, 0.12f, m) * k
                    b = lerp(0.020f, 0.05f, m) * k
                    g += 0.02f * smoothstep(0.6f, 0.4f, big)
                    rough = 0.75f + 0.2f * fine
                    h = 0.6f * fine + 0.4f * big
                }
                1 -> {
                    val m = tfbm(u, v, 10, 10, 3, 4)
                    val fine = tfbm(u, v, 48, 48, 3, 5)
                    val k = 0.7f + 0.6f * fine
                    r = lerp(0.12f, 0.22f, m) * k
                    g = lerp(0.09f, 0.18f, m) * k
                    b = lerp(0.065f, 0.14f, m) * k
                    val peb = smoothstep(0.62f, 0.7f, tfbm(u, v, 40, 40, 2, 6))
                    r += 0.06f * peb; g += 0.06f * peb; b += 0.06f * peb
                    rough = 0.9f
                    h = 0.5f * fine + 0.5f * peb
                }
                3 -> {
                    val big = tfbm(u, v, 5, 5, 4, 11)
                    val fine = tfbm(u, v, 64, 64, 3, 12)
                    val crack = abs(tfbm(u, v, 7, 7, 3, 13) - 0.5f) * 2f
                    val k = 0.45f + 0.7f * big + 0.25f * fine
                    val cd = 1f - 0.75f * smoothstep(0.1f, 0.0f, crack)
                    r = 0.24f * k * cd; g = 0.235f * k * cd; b = 0.225f * k * cd
                    rough = 0.82f + 0.15f * fine
                    h = 0.6f * fine + 0.4f * big - 0.5f * (1f - cd)
                }
                4 -> {
                    val big = tfbm(u, v, 4, 4, 4, 21)
                    val fine = tfbm(u, v, 56, 56, 3, 22)
                    val peel = smoothstep(0.56f, 0.62f, tfbm(u, v, 8, 8, 4, 23))
                    val k = (0.7f + 0.5f * fine) * (0.8f + 0.4f * big)
                    r = lerp(0.40f, 0.17f, peel) * k
                    g = lerp(0.38f, 0.165f, peel) * k
                    b = lerp(0.31f, 0.15f, peel) * k
                    rough = 0.85f
                    h = peel * 0.6f + fine * 0.3f
                }
                5 -> {
                    val fv = v * 4f - floor(v * 4f)
                    val ed = min(fv, 1f - fv)
                    val gap = 1f - 0.85f * smoothstep(0.04f, 0.0f, ed)
                    val plank = floor(v * 4f)
                    val streak = tfbm(u, v, 3, 40, 4, 31)
                    val grain = tfbm(u + plank * 0.37f, v, 2, 60, 3, 32)
                    val k = (0.45f + 0.9f * grain + 0.5f * streak) * gap
                    r = 0.16f * k; g = 0.10f * k; b = 0.06f * k
                    rough = 0.78f
                    h = grain * 0.5f + gap * 0.5f
                }
                6 -> {
                    val rustN = tfbm(u, v, 6, 6, 5, 41)
                    val fine = tfbm(u, v, 60, 60, 3, 42)
                    val m = smoothstep(0.4f, 0.65f, rustN)
                    val k = 0.6f + 0.8f * fine
                    r = lerp(0.12f, 0.34f, m) * k
                    g = lerp(0.12f, 0.14f, m) * k
                    b = lerp(0.13f, 0.06f, m) * k
                    rough = lerp(0.45f, 0.8f, m)
                    h = m * 0.5f + fine * 0.5f
                }
                7 -> {
                    val a2 = tfbm(u, v, 9, 9, 4, 51)
                    val fine = tfbm(u, v, 80, 80, 3, 52)
                    val m = smoothstep(0.35f, 0.7f, a2)
                    val k = 0.5f + fine
                    r = lerp(0.02f, 0.06f, m) * k
                    g = lerp(0.03f, 0.10f, m) * k
                    b = lerp(0.02f, 0.04f, m) * k
                    rough = 0.9f
                    h = fine
                }
                else -> {
                    val streak = tfbm(u, v, 10, 2, 5, 7)
                    val crack = abs(tfbm(u, v, 6, 1, 3, 8) - 0.5f) * 2f
                    val k = 0.5f + 1.0f * streak
                    r = 0.07f * k
                    g = 0.055f * k
                    b = 0.045f * k
                    val cd = 1f - 0.7f * smoothstep(0.25f, 0.0f, crack)
                    r *= cd; g *= cd; b *= cd
                    rough = 0.85f
                    h = streak * 0.7f + crack * 0.3f
                }
            }
            val i = (y * s + x) * 4
            // stored as sRGB: encode linear->sRGB
            alb[i] = enc(r)
            alb[i + 1] = enc(g)
            alb[i + 2] = enc(b)
            alb[i + 3] = (rough.coerceIn(0f, 1f) * 255f).toInt().toByte()
            hgt[y * s + x] = h
        }
        val nor = ByteArray(s * s * 4)
        val str = 3.5f
        for (y in 0 until s) for (x in 0 until s) {
            val xl = hgt[y * s + (x + s - 1) % s]
            val xr = hgt[y * s + (x + 1) % s]
            val yu = hgt[((y + s - 1) % s) * s + x]
            val yd = hgt[((y + 1) % s) * s + x]
            var nx = (xl - xr) * str
            var ny = (yd - yu) * str
            var nz = 1f
            val l = sqrt(nx * nx + ny * ny + nz * nz)
            nx /= l; ny /= l; nz /= l
            val i = (y * s + x) * 4
            nor[i] = ((nx * 0.5f + 0.5f) * 255f).toInt().toByte()
            nor[i + 1] = ((ny * 0.5f + 0.5f) * 255f).toInt().toByte()
            nor[i + 2] = ((nz * 0.5f + 0.5f) * 255f).toInt().toByte()
            nor[i + 3] = 255.toByte()
        }
        return Pair(Img(s, s, alb), Img(s, s, nor))
    }

    private fun enc(c: Float): Byte {
        val x = c.coerceIn(0f, 1f)
        val s = if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1f / 2.4f) - 0.055f
        return (s * 255f + 0.5f).toInt().toByte()
    }

    /** Dark leaf cluster with alpha cutout. */
    fun leafCluster(): Img {
        val s = 256
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint()
        p.isAntiAlias = false
        val rnd = Random(77)
        for (i in 0 until 140) {
            val a = rnd.nextFloat() * 6.283f
            val rr = sqrt(rnd.nextFloat()) * s * 0.42f
            val cx = s / 2f + cos(a) * rr
            val cy = s / 2f + sin(a) * rr
            val tint = rnd.nextFloat()
            val r = (18 + 40 * tint + rnd.nextInt(14)).toInt()
            val g = (28 + 44 * (1f - tint * 0.4f) + rnd.nextInt(14)).toInt()
            val b = (10 + 14 * tint).toInt()
            p.color = (255 shl 24) or (r shl 16) or (g shl 8) or b
            cv.save()
            cv.rotate(rnd.nextFloat() * 360f, cx, cy)
            cv.drawOval(cx - 15f, cy - 7f, cx + 15f, cy + 7f, p)
            cv.restore()
        }
        val px = IntArray(s * s)
        bmp.getPixels(px, 0, s, 0, 0, s, s)
        val out = ByteArray(s * s * 4)
        for (i in px.indices) {
            out[i * 4] = ((px[i] shr 16) and 255).toByte()
            out[i * 4 + 1] = ((px[i] shr 8) and 255).toByte()
            out[i * 4 + 2] = (px[i] and 255).toByte()
            out[i * 4 + 3] = ((px[i] ushr 24) and 255).toByte()
        }
        bmp.recycle()
        return Img(s, s, out)
    }
}
