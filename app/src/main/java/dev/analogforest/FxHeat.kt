package dev.analogforest

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Screen-space heat haze. Before the particles are drawn, only the screen
 * rectangle under each hot plume is copied from the scene buffer and redrawn
 * with a noise offset inside a plume-shaped heat mask. The depth test keeps
 * objects closer than the plume sharp.
 */
class FxHeat {
    /** Plume bottom centre, size (m) and world-space wobble amplitude (m). */
    class Source {
        var x = 0f; var y = 0f; var z = 0f
        var width = 0f; var height = 0f; var amp = 0f
    }

    val sources = Array(MAX) { Source() }
    var count = 0

    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var copyTex = 0
    private var copyFbo = 0
    private var w = 0
    private var h = 0
    private var float = false
    private var uViewProj = 0; private var uCenter = 0; private var uRight = 0; private var uSize = 0
    private var uViewport = 0; private var uTime = 0; private var uAmp = 0
    private val vp = IntArray(4)
    private val tmp = IntArray(1)
    private val rect = IntArray(4)

    fun init() {
        program = FxGl.program(FxShaders.HEAT_VS, FxShaders.HEAT_FS)
        uViewProj = GLES30.glGetUniformLocation(program, "uViewProj")
        uCenter = GLES30.glGetUniformLocation(program, "uCenter")
        uRight = GLES30.glGetUniformLocation(program, "uRight")
        uSize = GLES30.glGetUniformLocation(program, "uSize")
        uViewport = GLES30.glGetUniformLocation(program, "uViewport")
        uTime = GLES30.glGetUniformLocation(program, "uTime")
        uAmp = GLES30.glGetUniformLocation(program, "uAmp")
        GLES30.glUseProgram(program)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uCopy"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uNoise"), 1)
        val ids = IntArray(2)
        GLES30.glGenVertexArrays(1, ids, 0); vao = ids[0]
        GLES30.glGenBuffers(1, ids, 1); vbo = ids[1]
        val q = floatArrayOf(-0.5f, 0f, 0.5f, 0f, 0.5f, 1f, -0.5f, 0f, 0.5f, 1f, -0.5f, 1f)
        // corner.y is remapped to -0.5..0.5 so the shader mask stays symmetric
        for (i in 1 until q.size step 2) q[i] -= 0.5f
        val buf = ByteBuffer.allocateDirect(q.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(q).position(0)
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, q.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        copyTex = 0; copyFbo = 0; w = 0; h = 0
    }

    private fun ensureCopy(width: Int, height: Int, isFloat: Boolean, sceneFbo: Int) {
        if (width == w && height == h && isFloat == float && copyTex != 0) return
        if (copyTex != 0) {
            tmp[0] = copyTex; GLES30.glDeleteTextures(1, tmp, 0)
            tmp[0] = copyFbo; GLES30.glDeleteFramebuffers(1, tmp, 0)
        }
        w = width; h = height; float = isFloat
        GLES30.glGenTextures(1, tmp, 0); copyTex = tmp[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, copyTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, if (isFloat) GLES30.GL_RGBA16F else GLES30.GL_RGBA8,
            w, h, 0, GLES30.GL_RGBA, if (isFloat) GLES30.GL_HALF_FLOAT else GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenFramebuffers(1, tmp, 0); copyFbo = tmp[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, copyFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, copyTex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneFbo)
    }

    /** Screen rectangle of a source, padded for the sample offset. False if off screen. */
    private fun screenRect(m: FloatArray, s: Source, right: FloatArray): Boolean {
        var x0 = 1f; var y0 = 1f; var x1 = -1f; var y1 = -1f
        for (i in 0 until 4) {
            val side = if (i % 2 == 0) -0.5f else 0.5f
            val x = s.x + right[0] * side * s.width
            val y = s.y + if (i < 2) 0f else s.height
            val z = s.z + right[2] * side * s.width
            val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
            if (cw < 0.5f) return false
            val cx = (m[0] * x + m[4] * y + m[8] * z + m[12]) / cw
            val cy = (m[1] * x + m[5] * y + m[9] * z + m[13]) / cw
            x0 = minOf(x0, cx); y0 = minOf(y0, cy); x1 = maxOf(x1, cx); y1 = maxOf(y1, cy)
        }
        rect[0] = (((x0 * 0.5f + 0.5f) * w).toInt() - 12).coerceIn(0, w)
        rect[1] = (((y0 * 0.5f + 0.5f) * h).toInt() - 12).coerceIn(0, h)
        rect[2] = (((x1 * 0.5f + 0.5f) * w).toInt() + 12).coerceIn(0, w)
        rect[3] = (((y1 * 0.5f + 0.5f) * h).toInt() + 12).coerceIn(0, h)
        return rect[2] > rect[0] && rect[3] > rect[1]
    }

    fun draw(viewProj: FloatArray, camPos: FloatArray, noiseTex: Int, time: Float) {
        if (count == 0 || program == 0) return
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, tmp, 0)
        val scene = tmp[0]
        if (scene == 0) return
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, vp, 0)
        GLES30.glGetFramebufferAttachmentParameteriv(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE, tmp, 0)
        ensureCopy(vp[2], vp[3], tmp[0] == GLES30.GL_FLOAT, scene)

        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uViewProj, 1, false, viewProj, 0)
        GLES30.glUniform2f(uViewport, w.toFloat(), h.toFloat())
        GLES30.glUniform1f(uTime, time)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, noiseTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, copyTex)
        GLES30.glBindVertexArray(vao)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDepthMask(false)
        val right = FloatArray(3)
        // focal length in NDC units, from the Y row of the view-projection
        val focal = sqrt(viewProj[1] * viewProj[1] + viewProj[5] * viewProj[5] + viewProj[9] * viewProj[9])
        for (i in 0 until count) {
            val s = sources[i]
            val dx = camPos[0] - s.x; val dz = camPos[2] - s.z
            val len = sqrt(dx * dx + dz * dz).coerceAtLeast(0.01f)
            right[0] = dz / len; right[2] = -dx / len
            if (!screenRect(viewProj, s, right)) continue
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, copyFbo)
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, scene)
            GLES30.glBlitFramebuffer(rect[0], rect[1], rect[2], rect[3], rect[0], rect[1], rect[2], rect[3],
                GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scene)
            val dist = sqrt(dx * dx + dz * dz + (camPos[1] - s.y) * (camPos[1] - s.y)).coerceAtLeast(3f)
            GLES30.glUniform3f(uCenter, s.x, s.y + s.height * 0.5f, s.z)
            GLES30.glUniform3f(uRight, right[0], 0f, right[2])
            GLES30.glUniform2f(uSize, s.width, s.height)
            GLES30.glUniform1f(uAmp, (s.amp * focal * 0.5f / dist).coerceAtMost(0.018f))
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        }
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glUseProgram(0)
    }

    fun release() {
        if (program != 0) GLES30.glDeleteProgram(program)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (copyTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(copyTex), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(copyFbo), 0)
        }
        program = 0; copyTex = 0
    }

    companion object {
        const val MAX = 4
    }
}
