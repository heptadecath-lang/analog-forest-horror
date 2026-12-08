package dev.analogforest

import kotlin.math.floor

fun smoothstep(a: Float, b: Float, x: Float): Float {
    val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

object Noise {
    fun hash(xi: Int, yi: Int, seed: Int = 0): Float {
        var h = xi * 374761393 + yi * 668265263 + seed * 144665
        h = (h xor (h ushr 13)) * 1274126177.toInt()
        h = h xor (h ushr 16)
        return (h and 0xFFFFFF) / 16777216f
    }

    private fun sm(t: Float) = t * t * (3f - 2f * t)

    fun value(x: Float, y: Float, seed: Int = 0): Float {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = sm(x - x0)
        val fy = sm(y - y0)
        val a = hash(x0, y0, seed)
        val b = hash(x0 + 1, y0, seed)
        val c = hash(x0, y0 + 1, seed)
        val d = hash(x0 + 1, y0 + 1, seed)
        val top = a + (b - a) * fx
        val bot = c + (d - c) * fx
        return top + (bot - top) * fy
    }

    fun fbm(x: Float, y: Float, oct: Int = 4, seed: Int = 0): Float {
        var amp = 0.5f
        var f = 1f
        var sum = 0f
        var tot = 0f
        for (o in 0 until oct) {
            sum += amp * value(x * f, y * f, seed + o * 17)
            tot += amp
            amp *= 0.5f
            f *= 2f
        }
        return sum / tot
    }
}
