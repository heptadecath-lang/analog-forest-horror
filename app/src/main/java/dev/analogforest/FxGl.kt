package dev.analogforest

import android.opengl.GLES30
import android.util.Log

/** Small GL helpers for the FX module: program build and startup texture bake. */
object FxGl {
    const val PUFF_SIZE = 1024
    const val NOISE_SIZE = 256

    fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, src)
            GLES30.glCompileShader(id)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.e("FPV", "FX shader: " + GLES30.glGetShaderInfoLog(id))
            return id
        }
        val v = shader(GLES30.GL_VERTEX_SHADER, vs)
        val f = shader(GLES30.GL_FRAGMENT_SHADER, fs)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        if (ok[0] == 0) {
            Log.e("FPV", "FX link: " + GLES30.glGetProgramInfoLog(p))
            GLES30.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun texture(size: Int, wrap: Int): Int {
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, size, size, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, wrap)
        return id[0]
    }

    /** Renders the 4x4 puff atlas and the noise texture once. Returns (puff, noise). */
    fun bake(): Pair<Int, Int> {
        val prevFbo = IntArray(1)
        val prevVp = IntArray(4)
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, prevFbo, 0)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, prevVp, 0)
        val ids = IntArray(2)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glGenVertexArrays(1, ids, 1)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glBindVertexArray(ids[1])
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        fun target(tex: Int) = GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)

        val puff = texture(PUFF_SIZE, GLES30.GL_CLAMP_TO_EDGE)
        target(puff)
        val pp = program(FxShaders.BAKE_VS, FxShaders.BAKE_PUFF_FS)
        GLES30.glUseProgram(pp)
        val cell = PUFF_SIZE / 4
        GLES30.glUniform1f(GLES30.glGetUniformLocation(pp, "uCell"), cell.toFloat())
        val uOrigin = GLES30.glGetUniformLocation(pp, "uOrigin")
        val uSeed = GLES30.glGetUniformLocation(pp, "uSeed")
        for (i in 0 until 16) {
            val x = (i % 4) * cell
            val y = (i / 4) * cell
            GLES30.glViewport(x, y, cell, cell)
            GLES30.glUniform2f(uOrigin, x.toFloat(), y.toFloat())
            GLES30.glUniform1f(uSeed, i * 0.731f + 0.17f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glFlush() // keep each submit short for the GPU watchdog
        }

        val noise = texture(NOISE_SIZE, GLES30.GL_REPEAT)
        target(noise)
        val np = program(FxShaders.BAKE_VS, FxShaders.BAKE_NOISE_FS)
        GLES30.glUseProgram(np)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(np, "uCell"), NOISE_SIZE.toFloat())
        GLES30.glViewport(0, 0, NOISE_SIZE, NOISE_SIZE)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, prevFbo[0])
        GLES30.glViewport(prevVp[0], prevVp[1], prevVp[2], prevVp[3])
        for (t in intArrayOf(puff, noise)) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glUseProgram(0)
        GLES30.glDeleteFramebuffers(1, ids, 0)
        GLES30.glDeleteVertexArrays(1, ids, 1)
        GLES30.glDeleteProgram(pp)
        GLES30.glDeleteProgram(np)
        return puff to noise
    }
}
