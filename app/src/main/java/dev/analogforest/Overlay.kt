package dev.analogforest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import kotlin.math.sin

/**
 * Betaflight-style FPV OSD (Harry's refs): white monospace with black
 * shadow at the frame edges — pack voltage/current/mAh top-left, timer
 * and RSSI top-right, compass tape + heading top-centre, crosshair
 * centre, speed left / altitude right, warnings centre-bottom.
 * Redrawn at ~8 Hz into a texture; digits jitter like a real FC feed.
 */
class Overlay(private val w: Int, private val h: Int) {
    private val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val cv = Canvas(bmp)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = h * 0.042f
        color = Color.argb(235, 255, 255, 255)
        setShadowLayer(h * 0.005f, h * 0.002f, h * 0.002f, Color.BLACK)
    }
    private val small = Paint(txt).apply { textSize = h * 0.034f }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255)
        strokeWidth = h * 0.0035f
        setShadowLayer(h * 0.004f, 0f, 0f, Color.BLACK)
    }
    var tex = 0
    private var last = -1

    fun init() {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        draw(null)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
    }

    fun update(game: Game) {
        val s = (game.time * 8f).toInt() // ~8 Hz like Betaflight OSD refresh
        if (s == last) return
        last = s
        draw(game)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
    }

    private fun text(s: String, x: Float, y: Float, align: Paint.Align = Paint.Align.LEFT, p: Paint = txt) {
        p.textAlign = align
        cv.drawText(s, x, y, p)
    }

    private fun draw(game: Game?) {
        bmp.eraseColor(Color.TRANSPARENT)
        val m = h * 0.055f
        val lh = h * 0.058f
        if (game == null) return
        // digit jitter: FC telemetry is never perfectly still
        val j = sin(game.time * 13.7f) * 0.15f
        val volts = game.voltage() + j * 0.1f
        val amps = game.currentA() + j

        // top-left: pack voltage / current / mAh (refs)
        text("%.2fV".format(volts), m, m + lh * 0.4f)
        text("%.1fA".format(amps), m, m + lh * 1.4f)
        text("%dMAH".format(game.mahUsed()), m, m + lh * 2.4f, p = small)

        // top-right: flight timer + RSSI
        text(game.timecode(), w - m, m + lh * 0.4f, Paint.Align.RIGHT)
        text("RSSI %d".format(game.signal()), w - m, m + lh * 1.4f, Paint.Align.RIGHT, small)

        // top-centre: compass tape with cardinal ticks + heading readout
        val cx = w / 2f
        val tapeW = w * 0.22f
        val head = game.headingDeg()
        for (d in -60..60 step 15) {
            val deg = ((head + d) % 360 + 360) % 360
            val x = cx + d / 60f * tapeW / 2f
            val tall = deg % 90 == 0
            cv.drawLine(x, m, x, m + if (tall) lh * 0.55f else lh * 0.3f, line)
            if (tall) text("NESW"[deg / 90].toString(), x, m + lh * 1.15f, Paint.Align.CENTER, small)
        }
        text("%03d".format(head), cx, m + lh * 2.1f, Paint.Align.CENTER)

        // centre crosshair (refs: small circle + ticks)
        val cy = h / 2f
        val cr = h * 0.016f
        line.style = Paint.Style.STROKE
        cv.drawCircle(cx, cy, cr, line)
        cv.drawLine(cx - cr * 2.6f, cy, cx - cr * 1.5f, cy, line)
        cv.drawLine(cx + cr * 1.5f, cy, cx + cr * 2.6f, cy, line)
        line.style = Paint.Style.FILL

        // left speed / right altitude ladders (values, refs style)
        text("%03.0f".format(game.speedKmh() + j), m, cy, p = txt)
        text("KM/H", m, cy + lh * 0.85f, p = small)
        text("%03.0f".format(game.altitudeM()), w - m, cy, Paint.Align.RIGHT)
        text("ALT M", w - m, cy + lh * 0.85f, Paint.Align.RIGHT, small)

        // bottom: mode left, warnings centre, throttle right
        text(if (game.autopilot) "AUTO" else "ACRO", m, h - m)
        text("THR %d%%".format((game.throttle() * 100).toInt()), w - m, h - m, Paint.Align.RIGHT, small)
        if (volts < 14.4f && game.blink() > 0.5f)
            text("LOW VOLTAGE", cx, h - m - lh * 0.9f, Paint.Align.CENTER)
        if (game.signal() < 35 && game.blink() > 0.5f)
            text("RSSI LOW", cx, h - m, Paint.Align.CENTER)
    }
}
