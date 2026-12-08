package dev.analogforest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils

/** Camera OSD: REC dot, timecode, date/time. Drawn once a second into a texture. */
class Overlay(private val w: Int, private val h: Int) {
    private val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val cv = Canvas(bmp)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = h * 0.045f
        color = Color.argb(225, 255, 255, 255)
        setShadowLayer(h * 0.004f, 0f, 0f, Color.BLACK)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 0, 0) }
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
        val s = game.clockSeconds()
        if (s == last) return
        last = s
        draw(game)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
    }

    private fun draw(game: Game?) {
        bmp.eraseColor(Color.TRANSPARENT)
        val m = h * 0.06f
        val r = h * 0.018f
        cv.drawCircle(m + r, m + r, r, dot)
        cv.drawText("REC", m + r * 3f, m + r * 1.9f, txt)
        txt.textAlign = Paint.Align.RIGHT
        cv.drawText(game?.timecode() ?: "00:14:22", w - m, m + r * 1.9f, txt)
        txt.textAlign = Paint.Align.LEFT
        cv.drawText(game?.dateTime() ?: "", m, h - m, txt)
    }
}
