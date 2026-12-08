package dev.analogforest

import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class Prog(vs: String, fs: String, defines: String = "") {
    val id: Int
    private val locs = HashMap<String, Int>()

    init {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs, defines)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs, defines)
        id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, v)
        GLES20.glAttachShader(id, f)
        GLES20.glLinkProgram(id)
        val st = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, st, 0)
        if (st[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(id)
            Log.e("Prog", "link failed: $log")
            throw RuntimeException("Program link failed: $log")
        }
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
    }

    private fun compile(type: Int, src: String, defines: String): Int {
        val full = src.trimStart().replaceFirst("#version 300 es\n", "#version 300 es\n$defines\n")
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, full)
        GLES20.glCompileShader(s)
        val st = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, st, 0)
        if (st[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(s)
            Log.e("Prog", "compile failed: $log\n$full")
            throw RuntimeException("Shader compile failed: $log")
        }
        return s
    }

    fun use() = GLES20.glUseProgram(id)
    private fun loc(n: String) = locs.getOrPut(n) { GLES20.glGetUniformLocation(id, n) }
    fun i(n: String, v: Int) = GLES20.glUniform1i(loc(n), v)
    fun f(n: String, v: Float) = GLES20.glUniform1f(loc(n), v)
    fun f2(n: String, a: Float, b: Float) = GLES20.glUniform2f(loc(n), a, b)
    fun f3(n: String, a: Float, b: Float, c: Float) = GLES20.glUniform3f(loc(n), a, b, c)
    fun mat(n: String, m: FloatArray) = GLES20.glUniformMatrix4fv(loc(n), 1, false, m, 0)
}

fun floatBuf(a: FloatArray): FloatBuffer {
    val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    b.put(a).position(0)
    return b
}

class InstBuf(val max: Int) {
    val fb: FloatBuffer = ByteBuffer.allocateDirect(max.coerceAtLeast(1) * 6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    val vbo: Int
    var count = 0

    init {
        val a = IntArray(1)
        GLES20.glGenBuffers(1, a, 0)
        vbo = a[0]
    }

    fun begin() { fb.clear(); count = 0 }

    fun add(x: Float, y: Float, z: Float, rot: Float, sc: Float, seed: Float) {
        if (count >= max) return
        fb.put(x); fb.put(y); fb.put(z); fb.put(rot); fb.put(sc); fb.put(seed)
        count++
    }

    fun upload() {
        fb.position(0)
        fb.limit(count * 6)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, count * 24, fb, GLES20.GL_STREAM_DRAW)
    }
}

class GpuMesh(data: MeshData) {
    private val vao: Int
    private val count = data.idx.n

    init {
        val a = IntArray(1)
        GLES30.glGenVertexArrays(1, a, 0)
        vao = a[0]
        GLES30.glBindVertexArray(vao)
        val b = IntArray(2)
        GLES20.glGenBuffers(2, b, 0)
        val verts = data.v.toArray()
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, b[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.size * 4, floatBuf(verts), GLES20.GL_STATIC_DRAW)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 32, 0)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, 32, 12)
        GLES20.glEnableVertexAttribArray(2)
        GLES20.glVertexAttribPointer(2, 2, GLES20.GL_FLOAT, false, 32, 24)
        val idx = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in 0 until count) idx.put(data.idx.a[i].toShort())
        idx.position(0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, b[1])
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, count * 2, idx, GLES20.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)
    }

    fun draw() {
        GLES30.glBindVertexArray(vao)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, count, GLES20.GL_UNSIGNED_SHORT, 0)
    }

    fun drawInstanced(buf: InstBuf) {
        if (buf.count == 0) return
        GLES30.glBindVertexArray(vao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buf.vbo)
        GLES20.glEnableVertexAttribArray(3)
        GLES20.glVertexAttribPointer(3, 4, GLES20.GL_FLOAT, false, 24, 0)
        GLES30.glVertexAttribDivisor(3, 1)
        GLES20.glEnableVertexAttribArray(4)
        GLES20.glVertexAttribPointer(4, 2, GLES20.GL_FLOAT, false, 24, 16)
        GLES30.glVertexAttribDivisor(4, 1)
        GLES30.glDrawElementsInstanced(GLES20.GL_TRIANGLES, count, GLES20.GL_UNSIGNED_SHORT, 0, buf.count)
    }
}
