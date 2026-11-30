package com.alair.magicdoodle

import android.app.Activity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaPlayer
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import java.util.Locale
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
        // 10 minutes are up -> freeze on "Time's Up!" and keep reading the
        // reminder aloud on a loop (10 s pause between plays); never exit.
        gameView.onTimeUp = { startNoticeLoop() }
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
        // back from HOME while the time-up screen is showing: keep the loop going
        if (gameView.isTimeUp && noticePlayer?.isPlaying != true) {
            playNotice()
        }
    }

    override fun onPause() {
        gameView.onPauseGame()
        sensorManager?.unregisterListener(this)
        // silence in the background, resume later
        gameView.removeCallbacks(noticeRunnable)
        noticePlayer?.let {
            if (it.isPlaying) it.pause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        gameView.removeCallbacks(noticeRunnable)
        noticePlayer?.release()
        noticePlayer = null
        super.onDestroy()
    }

    // ------------------------------------------------------- time-up notice

    private var noticePlayer: MediaPlayer? = null
    /** Resource currently loaded into noticePlayer (0 = none yet). */
    private var noticeRes: Int = 0

    private val noticeRunnable = Runnable { playNotice() }

    /**
     * Pick the voice reminder matching the current system language:
     * English systems get the English recording, everything else Chinese.
     */
    private fun noticeResId(): Int =
        if (Locale.getDefault().language.equals("en", ignoreCase = true))
            R.raw.timer_notice_en
        else
            R.raw.timer_notice

    private fun startNoticeLoop() {
        playNotice()
    }

    private fun playNotice() {
        // (Re)pick the voice whenever it actually plays: honors the system
        // language even if it changed while the loop was already running.
        val resId = noticeResId()
        if (noticePlayer == null || noticeRes != resId) {
            noticePlayer?.release()
            noticeRes = resId
            Log.i(TAG, "notice voice: " + if (resId == R.raw.timer_notice_en) "en" else "zh")
            noticePlayer = try {
                MediaPlayer.create(this, resId)
            } catch (e: Exception) {
                null
            }
        }
        val player = noticePlayer ?: return
        if (isFinishing || isDestroyed) return
        try {
            player.seekTo(0)
            player.setOnCompletionListener { scheduleNextNotice() }
            player.start()
        } catch (e: Exception) {
            scheduleNextNotice()
        }
    }

    private fun scheduleNextNotice() {
        val view = gameView
        view.removeCallbacks(noticeRunnable)
        view.postDelayed(noticeRunnable, NOTICE_INTERVAL_MS)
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

        /** Pause between two plays of the time-up reminder. */
        const val NOTICE_INTERVAL_MS = 10_000L
    }
}
