package dev.analogforest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.opengl.GLES20
import android.opengl.GLUtils
import kotlin.math.roundToInt

/**
 * Betaflight-style OSD: white bitmap font with a black outline, no anti-aliasing.
 * The texture is exactly half of the on-screen frame and is drawn with NEAREST
 * filtering after all video effects, so every glyph pixel stays a hard square.
 * Redrawn at 8 Hz.
 */
class Overlay(private val w: Int, private val h: Int) {
    private val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val cv = Canvas(bmp)
    private val fill = Paint().apply { color = Color.WHITE }
    private val edge = Paint().apply { color = Color.BLACK }
    /** Bitmap pixels per font pixel. */
    private val s = (h / 180f).roundToInt().coerceAtLeast(1)
    var tex = 0
    private var last = -1

    fun init() {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        bmp.eraseColor(Color.TRANSPARENT)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
    }

    fun update(game: Game) {
        val tick = (game.time * 8f).toInt()
        if (tick == last) return
        last = tick
        draw(game)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
    }

    private fun glyphs(str: String, x0: Int, y0: Int, outline: Boolean) {
        var x = x0
        for (c in str) {
            val rows = OsdFont.rows(c)
            if (rows != null) for (r in 0 until 7) for (b in 0 until 5) {
                if (rows[r] and (16 shr b) == 0) continue
                val px = (x + b * s).toFloat(); val py = (y0 + r * s).toFloat()
                if (outline) {
                    val e = (s * 0.67f).coerceAtLeast(1f).roundToInt()
                    cv.drawRect(px - e, py - e, px + s + e, py + s + e, edge)
                } else cv.drawRect(px, py, px + s, py + s, fill)
            }
            x += 6 * s
        }
    }

    /** [ax] 0 = left edge at x, 0.5 = centred, 1 = right edge at x. */
    private fun text(str: String, x: Int, y: Int, ax: Float = 0f) {
        val x0 = x - ((str.length * 6 - 1) * s * ax).toInt()
        glyphs(str, x0, y, true)
        glyphs(str, x0, y, false)
    }

    private fun draw(game: Game) {
        bmp.eraseColor(Color.TRANSPARENT)
        val mx = (w * 0.045f).toInt()
        val my = (h * 0.055f).toInt()
        val lh = 10 * s
        val cx = w / 2
        val cy = h / 2
        val volts = game.voltage()
        val blinkOn = game.blink() > 0.5f

        // top: range from home, compass tape, RSSI
        text("^%dM".format(game.rangeM().toInt()), mx, my)
        text("*%d".format(game.signal()), w - mx, my, 1f)
        val head = game.headingDeg()
        val span = w * 0.13f
        val first = ((head - 45) / 15) * 15
        var d = first
        while (d <= head + 60) {
            val off = (d - head) / 45f
            if (off in -1f..1f) {
                val n = ((d % 360) + 360) % 360
                val label = when (n) { 0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"; else -> "|" }
                text(label, cx + (off * span).toInt(), my, 0.5f)
            }
            d += 15
        }
        text("%03d".format(head), cx, my + lh, 0.5f)

        // crosshair
        text("-o-", cx, cy - 2 * s, 0.5f)

        // speed left, altitude right
        text("%dKM/H".format(game.speedKmh().toInt()), mx, cy - 4 * s)
        text("%.1fM".format(game.altitudeM()), w - mx, cy - 4 * s, 1f)

        // bottom-left power block
        text("#%.1fV".format(volts), mx, h - my - 7 * s - 3 * lh)
        text("#%.2fV".format(volts / 4f), mx, h - my - 7 * s - 2 * lh)
        text("%.1fA".format(game.currentA()), mx, h - my - 7 * s - lh)
        text("%dMAH".format(game.mahUsed()), mx, h - my - 7 * s)

        // bottom-right timer and flight mode
        text(if (game.autopilot) "AUTO" else "ANGL", w - mx, h - my - 7 * s - lh, 1f)
        text(game.timecode(), w - mx, h - my - 7 * s, 1f)

        // warnings, one at a time like Betaflight, above the airframe nose
        val warn = when {
            game.battery < 12f -> "LAND NOW"
            volts < 14.4f -> "LOW VOLTAGE"
            game.signal() < 35 -> "RSSI LOW"
            else -> null
        }
        if (warn != null && blinkOn) text(warn, cx, (h * 0.68f).toInt(), 0.5f)
    }
}
