package preview

import dev.analogforest.*
import kotlin.math.*

/** Prints camera poses produced by the real Game for tools/camera_preview/render.py. */
fun main() {
    val sun = floatArrayOf(0.78f, 0.52f, 0.34f).also { v -> val l = sqrt(v.fold(0f) { a, b -> a + b * b }); for (i in 0..2) v[i] /= l }
    fun dump(name: String, g: Game) {
        val b = CameraMath.basis(g.fx, g.fy, g.fz, g.roll)
        val o = FloatArray(5)
        CameraOptics.sun(b, g.fx, g.fy, g.fz, sun, CameraOptics.MAX_ASPECT, o)
        val glare = CameraOptics.glare(g.fx * sun[0] + g.fy * sun[1] + g.fz * sun[2])
        println(listOf(name, g.ex, g.ey, g.ez, g.fx, g.fy, g.fz, b[3], b[4], b[5], o[0], o[1], o[2], o[3], o[4], glare,
            g.link.noise, g.throttle(), g.voltage(), g.currentA(), g.mahUsed(), g.signal(), g.speedKmh(),
            g.headingDeg(), g.rangeM(), g.timecode()).joinToString(" "))
    }
    val g = Game()
    while (g.pz < 70f) g.update(1f / 30f)
    dump("t72_50m", g)

    val s = Game()
    while (s.pz < 20f) s.update(1f / 30f)
    // turn towards the sun and raise the nose, like a pilot would
    val sunYaw = atan2(sun[2], sun[0])
    repeat(75) {
        s.glare = 1f
        s.addLook((sunYaw + 0.12f - s.flight.yawTarget) * 0.15f, if (s.fy < 0.22f) 0.02f else 0f)
        s.moveY = 0.001f
        s.update(1f / 30f)
    }
    dump("against_sun", s)
}
