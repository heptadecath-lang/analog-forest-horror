package dev.analogforest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Loader for the CC0 effect library (repo root `assets/effects`, packed into the APK as `effects/...`). */
object FxAssets {
    private const val ROOT = "effects/"

    /** Decodes a PNG/JPG with straight (non-premultiplied) alpha. Returns null if the file is missing. */
    fun rgba(ctx: Context, name: String): Img? = try {
        ctx.assets.open(ROOT + name).use { st ->
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPremultiplied = false
            }
            val bmp = BitmapFactory.decodeStream(st, null, opts) ?: return null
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
                out[i * 4 + 3] = ((p[i] shr 24) and 255).toByte()
            }
            Img(w, h, out)
        }
    } catch (e: Exception) {
        android.util.Log.w("FxAssets", "missing $name: ${e.message}")
        null
    }

    /**
     * Fully transparent pixels in these sprites carry arbitrary (often black) colour, which bleeds into the edges
     * through bilinear filtering and mipmaps. Paints them with the mean colour of the opaque pixels.
     */
    fun bleed(img: Img): Img {
        var r = 0L; var g = 0L; var b = 0L; var n = 0L
        for (i in 0 until img.w * img.h) {
            if ((img.px[i * 4 + 3].toInt() and 255) >= 128) {
                r += img.px[i * 4].toInt() and 255; g += img.px[i * 4 + 1].toInt() and 255; b += img.px[i * 4 + 2].toInt() and 255; n++
            }
        }
        if (n == 0L) return img
        val mr = (r / n).toInt().toByte(); val mg = (g / n).toInt().toByte(); val mb = (b / n).toInt().toByte()
        for (i in 0 until img.w * img.h) {
            if ((img.px[i * 4 + 3].toInt() and 255) < 8) { img.px[i * 4] = mr; img.px[i * 4 + 1] = mg; img.px[i * 4 + 2] = mb }
        }
        return img
    }

    /** RGB + roughness-in-alpha and normal map (same convention as Textures.pbr) from three files of the library. */
    fun pbr(ctx: Context, diff: String, nor: String, rough: String): Pair<Int, Int>? {
        val d = rgba(ctx, diff) ?: return null
        val n = rgba(ctx, nor) ?: return null
        val r = rgba(ctx, rough)
        val ok = r != null && r.w == d.w && r.h == d.h
        for (i in 0 until d.w * d.h) d.px[i * 4 + 3] = if (ok) r!!.px[i * 4 + 1] else 200.toByte()
        return Pair(Textures.upload(d, true), Textures.upload(n, false))
    }
}
