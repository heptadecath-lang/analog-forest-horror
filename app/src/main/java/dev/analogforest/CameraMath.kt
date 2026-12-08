package dev.analogforest

import kotlin.math.*

/**
 * Camera basis shared by Game (movement, light offset) and ForestRenderer (view matrix).
 * Convention (right-handed, y up): yaw = 0 looks along +X, increasing yaw turns RIGHT (toward +Z).
 * right = forward x worldUp, up = right x forward. Covered by CameraMathTest (issue #7).
 */
object CameraMath {
    fun forward(yaw: Float, pitch: Float) = floatArrayOf(cos(pitch) * cos(yaw), sin(pitch), cos(pitch) * sin(yaw))

    /** Horizontal right vector for a yaw. */
    fun right(yaw: Float) = floatArrayOf(-sin(yaw), 0f, cos(yaw))

    /** Returns (rx, ry, rz, ux, uy, uz) for a forward vector, with roll in radians. */
    fun basis(fx: Float, fy: Float, fz: Float, roll: Float): FloatArray {
        var rx = -fz; val ry = 0f; var rz = fx           // f x (0,1,0)
        val rl = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-5f)
        rx /= rl; rz /= rl
        val ux = ry * fz - rz * fy                        // r x f
        val uy = rz * fx - rx * fz
        val uz = rx * fy - ry * fx
        val c = cos(roll); val s = sin(roll)
        return floatArrayOf(rx, ry, rz, ux * c + rx * s, uy * c + ry * s, uz * c + rz * s)
    }
}
