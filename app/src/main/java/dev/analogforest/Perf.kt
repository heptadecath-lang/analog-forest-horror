package dev.analogforest

/**
 * Adaptive scene resolution (issue perf-25fps): pure logic, no Android, unit-tested.
 *
 * The scene FBO scale floats between [MIN] and [MAX] so the frame rate holds
 * 20-25 FPS on Adreno 618. At [MAX] the picture is exactly what it was before;
 * below that it only gets uniformly softer — no geometry, light or shadow changes.
 */
class DynRes {
    companion object {
        /** Full quality: the scale the game shipped with. */
        const val MAX = 0.75f
        /** Floor: below this the picture gets visibly soft, so we never go lower. */
        const val MIN = 0.62f
        /** One adjustment step, applied at most once per 60 frames. */
        const val STEP = 0.05f
        /** Step down when the rolling frame time is above this (slower than 25 FPS). */
        const val DOWN_MS = 40f
        /** Step up when the rolling frame time is below this (faster than ~35 FPS). */
        const val UP_MS = 28f
    }

    /** One step in the direction the frame time points at, or [scale] unchanged in the dead zone. */
    fun step(emaMs: Float, scale: Float): Float = when {
        emaMs > DOWN_MS -> (scale - STEP).coerceAtLeast(MIN)
        emaMs < UP_MS -> (scale + STEP).coerceAtMost(MAX)
        else -> scale
    }
}
