package dev.analogforest

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager

@Suppress("DEPRECATION")
class MainActivity : Activity(), SensorEventListener {
    private lateinit var game: Game
    private lateinit var view: GameView
    private var started = false
    private lateinit var sm: SensorManager
    private var gyro: Sensor? = null
    private var lastTs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        CrashLog.install(this)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        if (!CrashLog.showIfAny(this) { startGame(); resumeGame() }) startGame()
    }

    private fun startGame() {
        game = Game()
        view = GameView(this, game)
        setContentView(view)
        started = true
        hideUi()
    }

    override fun onResume() {
        super.onResume()
        if (started) resumeGame()
    }

    private fun resumeGame() {
        view.onResume()
        game.audio.start()
        lastTs = 0L
        gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        hideUi()
    }

    override fun onPause() {
        super.onPause()
        if (!started) return
        sm.unregisterListener(this)
        game.audio.stop()
        view.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideUi()
    }

    private fun hideUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (started && event?.repeatCount == 0) game.requestToggle()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (!started) return
        if (lastTs == 0L) { lastTs = e.timestamp; return }
        val dt = (e.timestamp - lastTs) * 1e-9f
        lastTs = e.timestamp
        if (dt <= 0f || dt > 0.1f) return
        var wx = e.values[0]
        var wy = e.values[1]
        if (kotlin.math.abs(wx) < 0.004f) wx = 0f
        if (kotlin.math.abs(wy) < 0.004f) wy = 0f
        // Landscape: screen-up axis = device X (ROTATION_90) or -X (ROTATION_270).
        val sign = if (windowManager.defaultDisplay.rotation == Surface.ROTATION_270) -1f else 1f
        val yawLeft = wx * sign
        val pitchUp = -wy * sign
        game.addLook(-yawLeft * dt, pitchUp * dt)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
