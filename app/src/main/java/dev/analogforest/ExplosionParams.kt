package dev.analogforest

/**
 * Explosion profiles and per-vehicle parameters for the FPV drone simulator.
 * Branch fpv-drone in analog-forest-horror. Kotlin + OpenGL ES 3.0.
 *
 * Two switchable/combinable profiles (Harry's decision):
 *  - FUEL: rolling fireball, sustained fuel fire, dense black smoke.
 *  - AMMO: delayed staccato secondary bursts, spark fountain, hatch flames.
 * Chain mode: FUEL first, AMMO cook-off starts after a delay.
 *
 * All dims are length x height x width in meters, nose -Z, Y up,
 * origin on the ground at hull center (engine contract).
 */

enum class ExplosionProfile { FUEL, AMMO, FUEL_THEN_AMMO }

enum class SurfaceType(val dustAmount: Float, val dustR: Float, val dustG: Float, val dustB: Float) {
    DRY_PACKED_DIRT(1.00f, 0.62f, 0.50f, 0.36f),
    GRASS_FIELD(0.45f, 0.45f, 0.42f, 0.30f),
}

data class VehicleExplosionParams(
    val name: String,
    val lengthM: Float,
    val heightM: Float,
    val widthM: Float,
    /** 0..1 profile weights. */
    val fuelWeight: Float,
    val ammoWeight: Float,
    /** Hull-local anchors, nose -Z. */
    val fuelAnchor: FloatArray,
    val ammoAnchor: FloatArray,
) {
    val fireballRadiusM: Float get() = widthM * (1.02f + 1.08f * fuelWeight)
    val fireballCenterHeightM: Float get() = heightM * 0.75f
    val smokeRadiusM: Float get() = lengthM * 0.55f
    val scorchRadiusM: Float get() = minOf(lengthM * 0.75f, 6.4f)
    val cookOffBursts: Int get() = (ammoWeight * 8f).toInt().coerceIn(0, 8)
    val turretEvent: Boolean get() = ammoWeight >= 0.9f

    companion object {
        private fun anchors(l: Float, h: Float): Pair<FloatArray, FloatArray> =
            floatArrayOf(0f, h * 0.55f, l * 0.30f) to
                floatArrayOf(0f, h * 0.70f, -l * 0.05f)

        private fun vehicle(
            name: String, l: Float, h: Float, w: Float, fuel: Float, ammo: Float,
        ): VehicleExplosionParams {
            val (fa, aa) = anchors(l, h)
            return VehicleExplosionParams(name, l, h, w, fuel, ammo, fa, aa)
        }

        val T_72B3M = vehicle("T-72B3M", 9.82f, 2.75f, 3.62f, 0.85f, 1.00f)
        // BMP-2 height 3.69 is antenna-inflated; replace with hull height
        // from normalization when APEX Core passes it.
        val BMP_2 = vehicle("BMP-2", 6.75f, 2.45f, 3.37f, 0.55f, 0.50f)
        val BMP_3M = vehicle("BMP-3M", 7.42f, 3.37f, 3.13f, 0.60f, 0.65f)
        val BMD_3 = vehicle("BMD-3", 6.10f, 2.45f, 3.13f, 0.50f, 0.55f)
        val MT_LBM = vehicle("MT-LBM", 6.61f, 1.97f, 3.10f, 0.70f, 0.20f)

        val ALL = listOf(T_72B3M, BMP_2, BMP_3M, BMD_3, MT_LBM)
    }
}

/** Phase timing in seconds. See PARAMETERS.md for the reference basis. */
object ExplosionTiming {
    const val FLASH_LIFE = 0.16f
    const val FIRE_CORE_LIFE = 0.45f
    const val FIREBALL_LIFE = 1.60f
    const val SPARK_LIFE = 1.20f
    const val DEBRIS_LIFE = 2.50f
    const val DUST_LIFE = 2.20f
    const val SMOKE_LIFE = 8.00f
    const val FUEL_FIRE_LIFE = 20.00f
    const val COOK_OFF_FIRST_DELAY_MIN = 0.8f
    const val COOK_OFF_FIRST_DELAY_MAX = 2.5f
    const val COOK_OFF_INTERVAL_MIN = 0.4f
    const val COOK_OFF_INTERVAL_MAX = 1.8f
    const val LIGHT_DECAY = 1.20f
    const val SHAKE_LIFE = 0.35f
}

/** Particle budget for Adreno 618, one explosion in frame. */
object ExplosionBudget {
    const val POOL_CAP = 2048
    const val FLASH = 2
    const val FIRE = 80
    const val SMOKE = 28
    const val SPARKS = 260
    const val DUST = 36
    const val DEBRIS = 90
    const val SUSTAINED_FIRE = 120
}
