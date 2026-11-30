package com.alair.magicdoodle

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Full-screen, kid-proof host for the doodle toy.
 *
 * - Immersive sticky fullscreen, re-applied on every focus / system-UI change.
 * - Back key is swallowed: no way to leave the toy by mis-tapping.
 * - Keeps the screen on, locks to portrait, no dialogs, no exit button.
 * - Reads the accelerometer and turns a firm shake into "clear the canvas".
 *   The accelerometer needs no runtime permission; devices without one
 *   simply fall back to the on-screen trash button.
 */
class MainActivity : Activity(), SensorEventListener {

    private lateinit var gameView: GameView
    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Prevent screen from sleeping while kids paint.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Rotation / dark mode / resize must not recreate the Activity.
        gameView = GameView(this)
        setContentView(gameView)
        window.decorView.setOnSystemUiVisibilityChangeListener {
            // Nav bar swiped in by accident -> hide it again right away.
            applyImmersive()
        }
        applyImmersive()

        sensorManager = getSystemService(SENSOR_SERVICE) as? SensorManager
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accelerometer == null) {
            Log.i(TAG, "no accelerometer: shake-to-clear disabled, use the trash button")
        }
    }

    @Suppress("DEPRECATION")
    private val immersiveFlags: Int
        get() = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

    @Suppress("DEPRECATION")
    private fun applyImmersive() {
        window.decorView.systemUiVisibility = immersiveFlags
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersive()
            gameView.onResumeGame()
        } else {
            gameView.onPauseGame()
        }
    }

    /**
     * Swallow the back key entirely: a mis-tap must never leave the toy.
     * (Kids can still press HOME; a regular non-system app cannot block that.)
     */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Intentionally empty - never finish() on back.
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
        gameView.onResumeGame()
        accelerometer?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        gameView.onPauseGame()
        sensorManager?.unregisterListener(this)
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        if (e.sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val x = e.values[0]
        val y = e.values[1]
        val z = e.values[2]
        // Gravity sits at ~9.81 m/s^2 no matter how the phone is held, so a
        // large deviation from it means a deliberate shake.
        val magnitude = sqrt(x * x + y * y + z * z)
        val delta = abs(magnitude - SensorManager.GRAVITY_EARTH)
        if (delta >= SHAKE_THRESHOLD) gameView.onShake()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not used.
    }

    private companion object {
        const val TAG = "MagicDoodle"

        /** Deviation from gravity (m/s^2) that counts as a shake. */
        const val SHAKE_THRESHOLD = 11f
    }
}
