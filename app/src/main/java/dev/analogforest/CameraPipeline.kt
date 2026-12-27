package dev.analogforest

import android.content.res.AssetManager
import android.opengl.GLES20
import android.opengl.GLES30

/**
 * The FPV camera after the 3D scene:
 *   composite (fog) -> bright 160x90 -> halo blur, smear columns, auto exposure
 *   -> sensor/lens pass at analog resolution -> video link pass
 *   -> scaled blit to the screen -> OSD at native resolution.
 * Exposure lives in a 1x1 ping-pong texture, so nothing is read back to the CPU.
 */
class CameraPipeline(private val assets: AssetManager) {
    private class Target(val fbo: Int, val tex: Int, val w: Int, val h: Int)

    class Params {
        lateinit var invVp: FloatArray
        lateinit var cam: FloatArray
        var time = 0f; var dt = 0.016f
        var fog = 0f
        var invHdr = 1f
        var glare = 0f
        val sun = FloatArray(5)
        var motionX = 0f; var motionY = 0f
        var jello = 0f; var throttle = 0f; var blast = 0f
        var noise = 0f; var sync = 0f; var seed = 0f
    }

    private lateinit var sky: Prog
    private lateinit var composite: Prog
    private lateinit var bright: Prog
    private lateinit var blur: Prog
    private lateinit var column: Prog
    private lateinit var meter: Prog
    private lateinit var sensor: Prog
    private lateinit var signal: Prog
    private lateinit var osd: Prog
    private var vao = 0

    private var comp: Target? = null
    private var sens: Target? = null
    private var sig: Target? = null
    private var brightT: Target? = null
    private var haloA: Target? = null
    private var haloB: Target? = null
    private var columnT: Target? = null
    private var ae: Array<Target>? = null
    private var aeIndex = 0
    private var reset = true
    private var frame = intArrayOf(0, 0, 2, 2)
    private var propFrame = 0
    var aspect = CameraOptics.MAX_ASPECT
        private set

    private fun read(name: String) = assets.open("shaders/fpv/$name").bufferedReader().use { it.readText() }

    /** GL objects belong to the context: call from onSurfaceCreated. */
    fun init() {
        val vs = read("fsq.vert")
        val lens = read("lens.glsl")
        fun prog(name: String) = Prog(vs, read("$name.frag").replace("//#lens", lens))
        sky = prog("sky"); composite = prog("composite"); bright = prog("bright"); blur = prog("blur")
        column = prog("column"); meter = prog("meter"); sensor = prog("sensor"); signal = prog("signal")
        osd = prog("osd")
        val a = IntArray(1)
        GLES30.glGenVertexArrays(1, a, 0); vao = a[0]
        comp = null; sens = null; sig = null; brightT = null; haloA = null; haloB = null; columnT = null; ae = null
    }

    /** Sky into the bound scene framebuffer, after opaque geometry and before particles. */
    fun drawSky(invVp: FloatArray, cam: FloatArray, sunDir: FloatArray, hdrScale: Float) {
        sky.use()
        sky.f("uZ", 1f)
        sky.mat("uInvVP", invVp)
        sky.f3("uCam", cam[0], cam[1], cam[2])
        sky.f3("uSunDir", sunDir[0], sunDir[1], sunDir[2])
        sky.f("uHdr", hdrScale)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(false)
        triangle()
        GLES20.glDepthMask(true)
        GLES20.glDepthFunc(GLES20.GL_LESS)
    }

    fun resize(sceneW: Int, sceneH: Int, hdr: Boolean, videoFrame: IntArray) {
        frame = videoFrame
        aspect = frame[2].toFloat() / frame[3]
        val ah = CameraOptics.ANALOG_LINES
        val aw = (ah * aspect).toInt() and 1.inv()
        comp = sized(comp, sceneW, sceneH, hdr)
        sens = sized(sens, aw, ah, false)
        sig = sized(sig, aw, ah, false)
        brightT = sized(brightT, 160, 90, false)
        haloA = sized(haloA, 80, 45, false)
        haloB = sized(haloB, 80, 45, false)
        columnT = sized(columnT, 160, 1, false)
        if (ae == null) { ae = arrayOf(target(1, 1, false), target(1, 1, false)); reset = true }
    }

    private fun sized(old: Target?, w: Int, h: Int, hdr: Boolean): Target {
        if (old != null && old.w == w && old.h == h) return old
        old?.let {
            GLES20.glDeleteFramebuffers(1, intArrayOf(it.fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(it.tex), 0)
        }
        return target(w, h, hdr)
    }

    private fun target(w: Int, h: Int, hdr: Boolean): Target {
        val a = IntArray(1)
        GLES20.glGenTextures(1, a, 0); val tex = a[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, if (hdr) GLES30.GL_RGBA16F else GLES30.GL_RGBA8, w, h, 0,
            GLES20.GL_RGBA, if (hdr) GLES30.GL_HALF_FLOAT else GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glGenFramebuffers(1, a, 0); val fbo = a[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0)
        check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
            "FPV camera target ${w}x$h hdr=$hdr incomplete"
        }
        return Target(fbo, tex, w, h)
    }

    private fun triangle() {
        GLES30.glBindVertexArray(vao)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
    }

    private fun into(t: Target, p: Prog) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, t.fbo)
        // tell the tiler the old contents are not needed
        GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, intArrayOf(GLES20.GL_COLOR_ATTACHMENT0), 0)
        GLES20.glViewport(0, 0, t.w, t.h)
        p.use()
        p.f("uZ", 0f)
    }

    private fun bind(p: Prog, name: String, unit: Int, tex: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        p.i(name, unit)
    }

    private fun lens(p: Prog) {
        p.f("uAspect", aspect)
        p.f("uLensK", CameraOptics.LENS_K)
    }

    /** Runs the camera and presents the video frame on the default framebuffer. */
    fun process(sceneColor: Int, sceneDepth: Int, p: Params, screenW: Int, screenH: Int, osdTex: Int) {
        val c = comp!!; val s = sens!!; val g = sig!!; val b = brightT!!; val ha = haloA!!; val hb = haloB!!
        val col = columnT!!; val e = ae!!
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        into(c, composite)
        bind(composite, "uScene", 0, sceneColor); bind(composite, "uDepth", 1, sceneDepth)
        composite.mat("uInvVP", p.invVp)
        composite.f3("uCam", p.cam[0], p.cam[1], p.cam[2])
        composite.f("uFog", p.fog)
        composite.f("uHdr", 1f / p.invHdr)
        triangle()

        into(b, bright)
        bind(bright, "uTex", 0, c.tex)
        bright.f("uInvHdr", p.invHdr)
        bright.f2("uTexel", 0.25f / b.w, 0.25f / b.h)
        triangle()

        into(ha, blur)
        bind(blur, "uTex", 0, b.tex)
        blur.f2("uDir", 1f / ha.w, 0f)
        triangle()
        into(hb, blur)
        bind(blur, "uTex", 0, ha.tex)
        blur.f2("uDir", 0f, 1f / hb.h)
        triangle()

        into(col, column)
        bind(column, "uTex", 0, b.tex)
        lens(column)
        triangle()

        val prev = e[aeIndex]
        aeIndex = 1 - aeIndex
        val next = e[aeIndex]
        into(next, meter)
        bind(meter, "uBright", 0, b.tex); bind(meter, "uPrev", 1, prev.tex); bind(meter, "uComposite", 2, c.tex)
        meter.f2("uSunSrc", p.sun[0], p.sun[1])
        meter.f("uDt", p.dt)
        meter.f("uReset", if (reset) 1f else 0f)
        reset = false
        triangle()

        into(s, sensor)
        bind(sensor, "uTex", 0, c.tex); bind(sensor, "uHalo", 1, hb.tex)
        bind(sensor, "uColumn", 2, col.tex); bind(sensor, "uAe", 3, next.tex)
        lens(sensor)
        sensor.f("uInvHdr", p.invHdr)
        sensor.f2("uTexel", 1f / s.w, 1f / s.h)
        sensor.f("uTime", p.time % 600f)
        sensor.f("uGlare", p.glare)
        sensor.f2("uSunUv", p.sun[2], p.sun[3])
        sensor.f("uSunOn", p.sun[4])
        sensor.f2("uMotion", p.motionX, p.motionY)
        sensor.f("uJello", p.jello)
        sensor.f("uThrottle", p.throttle)
        sensor.f("uBlast", p.blast)
        propFrame = (propFrame + 1) % 977
        sensor.f("uPropSeed", propFrame.toFloat())
        triangle()

        into(g, signal)
        bind(signal, "uTex", 0, s.tex)
        signal.f2("uRes", g.w.toFloat(), g.h.toFloat())
        signal.f("uTime", p.time % 600f)
        signal.f("uNoise", p.noise)
        signal.f("uSync", p.sync)
        signal.f("uSeed", p.seed)
        triangle()

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, screenW, screenH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val x = frame[0]; val y = frame[1]; val w = frame[2]; val h = frame[3]
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, g.fbo)
        GLES30.glBlitFramebuffer(0, 0, g.w, g.h, x, y, x + w, y + h, GLES20.GL_COLOR_BUFFER_BIT, GLES20.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)

        GLES20.glViewport(x, y, w, h)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)   // Android bitmaps are premultiplied
        osd.use()
        osd.f("uZ", 0f)
        bind(osd, "uTex", 0, osdTex)
        triangle()
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }
}
