package com.alair.magicdoodle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Magic Doodle: an open-ended finger-painting toy for small kids.
 *
 * Design goals:
 *  - nothing can "go wrong": no score, no timer, no game over, no wrong
 *    color — every smear is a success
 *  - three magic brushes, tapped from big buttons at the bottom:
 *      rainbow    — the stroke cycles through the whole rainbow as you move
 *      starlight  — the stroke leaves twinkling stars on a night sky
 *      sparkle    — the stroke throws off glittering sparkles at dusk
 *  - "shake to clear" (accelerometer, handled by MainActivity) blasts the
 *    painting into a shower of particles; a big trash button does the same
 *    for devices without a usable sensor
 *  - multi-touch: several fingers paint at the same time
 *  - one full-screen custom View driven by Choreographer, pure framework
 *    APIs, zero third-party dependencies, no network
 */
class GameView(context: Context) : View(context), Choreographer.FrameCallback {

    private class Star(
        var x: Float, var y: Float, val r: Float, val color: Int,
        val phase: Float, val speed: Float
    )

    private class Glint(
        var x: Float, var y: Float, val r: Float, val color: Int,
        val phase: Float, val speed: Float
    )

    private class Particle(
        var x: Float, var y: Float, var vx: Float, var vy: Float,
        val size: Float, val color: Int, var life: Float, val maxLife: Float
    )

    private class Ring(
        var x: Float, var y: Float, var life: Float, val maxLife: Float,
        val color: Int, val maxR: Float
    )

    private class FloatText(
        var x: Float, var y: Float, var life: Float, val maxLife: Float,
        val text: String, val color: Int
    )

    private val density = resources.displayMetrics.density

    // ---------------------------------------------------------------- state

    private var mode = MODE_RAINBOW
    private var hue = 0f

    private var paintBitmap: Bitmap? = null
    private var bitmapCanvas: Canvas? = null

    private val stars = mutableListOf<Star>()
    private val glints = mutableListOf<Glint>()
    private val particles = mutableListOf<Particle>()
    private val rings = mutableListOf<Ring>()
    private val texts = mutableListOf<FloatText>()

    private val lastPos = HashMap<Int, FloatArray>()
    private val uiPointers = HashSet<Int>()

    // distance accumulators for spawning effects along a stroke
    private var starAccum = 0f
    private var glintAccum = 0f
    private var sparkAccum = 0f

    private var twinkleT = 0f
    private var running = false
    private var paused = false
    private var lastFrame = 0L

    // play-time budget for this launch; only ticks while actually playing
    private var remainingSec = TOTAL_PLAY_SEC
    private var timeUp = false

    /** Invoked exactly once when the 10 minutes run out (main thread). */
    var onTimeUp: (() -> Unit)? = null

    /** True once the play budget is exhausted (screen frozen on the notice). */
    val isTimeUp: Boolean
        get() = timeUp

    private var hintStartAt = 0L
    private var lastShakeAt = 0L
    private var lastDrawSoundAt = 0L

    // background gradient, lerped toward the active mode's palette
    private var bgTop = BG_TOP[MODE_RAINBOW]
    private var bgBottom = BG_BOTTOM[MODE_RAINBOW]

    // ---------------------------------------------------------------- paints

    private val glowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val coreStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillShape = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowShape = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bgPaint = Paint()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val activeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val iconStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        setShadowLayer(6f * density, 0f, 3f * density, 0x66000000)
    }
    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 25f * density
        color = Color.WHITE
        setShadowLayer(5f * density, 0f, 2f * density, 0x99000000)
    }
    private val timerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF01579B.toInt()
        textSize = 64f * density
        textAlign = Paint.Align.RIGHT
        setShadowLayer(6f * density, 0f, 3f * density, 0x44000000)
    }
    private val timeUpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 44f * density
        setShadowLayer(4f * density, 0f, 2f * density, 0x66000000)
    }

    // unit shapes, scaled at draw time
    private val starPath = Path()
    private val glintPath = Path()

    // ---------------------------------------------------------------- sound

    private val soundPool: SoundPool = SoundPool.Builder()
        .setMaxStreams(4)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private var sfxTap = 0
    private var sfxShimmer = 0
    private var sfxTwinkle = 0
    private var sfxSparkle = 0
    private var sfxClear = 0
    private var soundLoaded = false

    init {
        // Long-press must be swallowed: no context menu pops up mid-doodle.
        isLongClickable = true
        setOnLongClickListener { true }
        isClickable = true

        buildStarPath()
        buildGlintPath()

        sfxTap = soundPool.load(context, R.raw.tap, 1)
        sfxShimmer = soundPool.load(context, R.raw.shimmer, 1)
        sfxTwinkle = soundPool.load(context, R.raw.twinkle, 1)
        sfxSparkle = soundPool.load(context, R.raw.sparkle, 1)
        sfxClear = soundPool.load(context, R.raw.clear, 1)
        soundPool.setOnLoadCompleteListener { _, _, status ->
            if (status == 0) soundLoaded = true
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        lastFrame = 0L
        hintStartAt = SystemClock.uptimeMillis()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            paintBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmapCanvas = Canvas(paintBitmap!!)
        }
    }

    fun onPauseGame() {
        paused = true
    }

    fun onResumeGame() {
        if (!isAttachedToWindow) return
        paused = false
        lastFrame = 0L
    }

    // ---------------------------------------------------------------- clear

    /** Erase the canvas with a particle burst. Used by the trash button. */
    fun clearCanvas() {
        poofAndErase()
        playSound(sfxClear, 0.9f, 1f)
        performHaptic(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Debounced entry point for the accelerometer shake. */
    fun onShake() {
        val now = SystemClock.uptimeMillis()
        if (now - lastShakeAt < SHAKE_DEBOUNCE_MS) return
        lastShakeAt = now
        clearCanvas()
    }

    // ---------------------------------------------------------------- loop

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        if (lastFrame == 0L) lastFrame = frameTimeNanos
        var dt = (frameTimeNanos - lastFrame) / 1_000_000_000f
        lastFrame = frameTimeNanos
        if (dt > 0.05f) dt = 0.05f
        if (dt < 0f) dt = 0f
        if (!paused && !timeUp) update(dt)
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun update(dt: Float) {
        // count down first: stops exactly at 0, then flips into the time-up state
        remainingSec -= dt
        if (remainingSec <= 0f) {
            remainingSec = 0f
            if (!timeUp) {
                timeUp = true
                post { onTimeUp?.invoke() }
            }
            return
        }

        twinkleT += dt

        // ease the background toward the active mode's palette
        val t = min(1f, dt * 5f)
        bgTop = lerpColor(bgTop, BG_TOP[mode], t)
        bgBottom = lerpColor(bgBottom, BG_BOTTOM[mode], t)

        var i = 0
        while (i < particles.size) {
            val p = particles[i]
            p.life -= dt
            if (p.life <= 0f) {
                particles.removeAt(i)
                continue
            }
            val drag = (1f - 2.4f * dt).coerceAtLeast(0f)
            p.vx *= drag
            p.vy *= drag
            p.vy += 90f * dt
            p.x += p.vx * dt
            p.y += p.vy * dt
            i++
        }

        i = 0
        while (i < rings.size) {
            val r = rings[i]
            r.life -= dt
            if (r.life <= 0f) {
                rings.removeAt(i)
                continue
            }
            i++
        }

        i = 0
        while (i < texts.size) {
            val tx = texts[i]
            tx.life -= dt
            if (tx.life <= 0f) {
                texts.removeAt(i)
                continue
            }
            tx.y -= 34f * density * dt
            i++
        }
    }

    // ---------------------------------------------------------------- touch

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Time is up: swallow every touch so the screen really does stop —
        // otherwise the notice would sit on top of a canvas kids keep painting.
        if (timeUp) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                val id = event.getPointerId(i)
                val x = event.getX(i)
                val y = event.getY(i)
                val btn = hitButton(x, y)
                if (btn >= 0) {
                    uiPointers.add(id)
                    onButtonPressed(btn)
                } else {
                    lastPos[id] = floatArrayOf(x, y)
                    starAccum = 0f
                    glintAccum = 0f
                    sparkAccum = 0f
                    drawDot(x, y)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (id in uiPointers) continue
                    val nx = event.getX(i)
                    val ny = event.getY(i)
                    val last = lastPos[id]
                    if (last == null) {
                        lastPos[id] = floatArrayOf(nx, ny)
                        continue
                    }
                    if (hypot(nx - last[0], ny - last[1]) > 1.5f * density) {
                        drawStroke(last[0], last[1], nx, ny)
                        maybePlayDrawSound()
                        last[0] = nx
                        last[1] = ny
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                lastPos.remove(id)
                uiPointers.remove(id)
            }
            MotionEvent.ACTION_CANCEL -> {
                lastPos.clear()
                uiPointers.clear()
            }
        }
        return true
    }

    private fun hitButton(x: Float, y: Float): Int {
        if (hypot(x - clearCx, y - clearCy) <= clearR * 1.15f) return BTN_CLEAR
        for (m in 0 until MODE_COUNT) {
            if (hypot(x - modeCx(m), y - buttonY) <= buttonR * 1.15f) return m
        }
        return -1
    }

    private fun onButtonPressed(btn: Int) {
        if (btn == BTN_CLEAR) {
            clearCanvas()
            return
        }
        if (btn != mode) {
            mode = btn
            when (btn) {
                MODE_RAINBOW -> playSound(sfxShimmer, 0.9f, 1f)
                MODE_STARLIGHT -> playSound(sfxTwinkle, 0.9f, 1f)
                MODE_SPARKLE -> playSound(sfxSparkle, 0.9f, 1f)
            }
        } else {
            playSound(sfxTap, 0.8f, 1f)
        }
        performHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // ---------------------------------------------------------------- painting

    private fun drawDot(x: Float, y: Float) {
        val bc = bitmapCanvas ?: return
        if (mode == MODE_RAINBOW) hue = (hue + 26f) % 360f
        val (color, width) = strokeStyle()
        glowShape.color = color
        glowShape.alpha = 70
        bc.drawCircle(x, y, width * 0.95f, glowShape)
        fillShape.color = color
        fillShape.alpha = 235
        bc.drawCircle(x, y, width * 0.5f, fillShape)

        // a lone tap still gives instant feedback from the active brush
        when (mode) {
            MODE_STARLIGHT -> spawnStar(x, y)
            MODE_SPARKLE -> {
                spawnGlint(x, y)
                spawnSpark(x, y)
                spawnSpark(x, y)
            }
        }
    }

    private fun drawStroke(x0: Float, y0: Float, x1: Float, y1: Float) {
        val bc = bitmapCanvas ?: return
        val dist = hypot(x1 - x0, y1 - y0)
        if (mode == MODE_RAINBOW) hue = (hue + dist * HUE_PER_PX) % 360f
        val (color, width) = strokeStyle()

        glowStroke.color = color
        glowStroke.alpha = 70
        glowStroke.strokeWidth = width * 1.9f
        bc.drawLine(x0, y0, x1, y1, glowStroke)

        coreStroke.color = color
        coreStroke.alpha = 235
        coreStroke.strokeWidth = width
        bc.drawLine(x0, y0, x1, y1, coreStroke)

        spawnAlong(x0, y0, x1, y1, dist)
    }

    /** Current stroke color + width for the active brush. */
    private fun strokeStyle(): Pair<Int, Float> {
        val width = BRUSH_DP * density
        return when (mode) {
            MODE_STARLIGHT -> 0xFFB388FF.toInt() to width * 0.8f
            MODE_SPARKLE -> 0xFFFFD54F.toInt() to width * 0.7f
            else -> Color.HSVToColor(floatArrayOf(hue, 0.85f, 1f)) to width
        }
    }

    /**
     * Drop stars / glints / sparks evenly along the segment that was just
     * painted, carrying the leftover distance over to the next segment so a
     * fast swipe does not bunch everything up at one endpoint.
     */
    private fun spawnAlong(x0: Float, y0: Float, x1: Float, y1: Float, dist: Float) {
        if (dist <= 0f) return
        val dx = x1 - x0
        val dy = y1 - y0

        when (mode) {
            MODE_STARLIGHT -> {
                val spacing = STAR_SPACING_DP * density
                var offset = spacing - starAccum
                while (offset <= dist) {
                    val f = offset / dist
                    spawnStar(x0 + dx * f, y0 + dy * f)
                    offset += spacing
                }
                starAccum = (starAccum + dist) % spacing
            }
            MODE_SPARKLE -> {
                val gSpacing = GLINT_SPACING_DP * density
                var gOffset = gSpacing - glintAccum
                while (gOffset <= dist) {
                    val f = gOffset / dist
                    spawnGlint(x0 + dx * f, y0 + dy * f)
                    gOffset += gSpacing
                }
                glintAccum = (glintAccum + dist) % gSpacing

                val sSpacing = SPARK_SPACING_DP * density
                var sOffset = sSpacing - sparkAccum
                while (sOffset <= dist) {
                    val f = sOffset / dist
                    spawnSpark(x0 + dx * f, y0 + dy * f)
                    sOffset += sSpacing
                }
                sparkAccum = (sparkAccum + dist) % sSpacing
            }
        }
    }

    private fun spawnStar(x: Float, y: Float) {
        if (stars.size >= MAX_STARS) stars.removeAt(0)
        val j = 7f * density
        stars.add(
            Star(
                x = x + (Random.nextFloat() - 0.5f) * 2f * j,
                y = y + (Random.nextFloat() - 0.5f) * 2f * j,
                r = (7f + Random.nextFloat() * 7f) * density,
                color = STAR_COLORS[Random.nextInt(STAR_COLORS.size)],
                phase = Random.nextFloat() * 6.283f,
                speed = 2.2f + Random.nextFloat() * 3f
            )
        )
    }

    private fun spawnGlint(x: Float, y: Float) {
        if (glints.size >= MAX_GLINTS) glints.removeAt(0)
        val j = 6f * density
        glints.add(
            Glint(
                x = x + (Random.nextFloat() - 0.5f) * 2f * j,
                y = y + (Random.nextFloat() - 0.5f) * 2f * j,
                r = (5f + Random.nextFloat() * 6f) * density,
                color = GLINT_COLORS[Random.nextInt(GLINT_COLORS.size)],
                phase = Random.nextFloat() * 6.283f,
                speed = 2.5f + Random.nextFloat() * 3.5f
            )
        )
    }

    private fun spawnSpark(x: Float, y: Float) {
        val ang = Random.nextFloat() * 6.283f
        val sp = (26f + Random.nextFloat() * 70f) * density
        addParticle(
            x, y, cos(ang) * sp, kotlin.math.sin(ang) * sp,
            (2f + Random.nextFloat() * 3f) * density,
            GLINT_COLORS[Random.nextInt(GLINT_COLORS.size)],
            0.45f + Random.nextFloat() * 0.5f
        )
    }

    private fun addParticle(
        x: Float, y: Float, vx: Float, vy: Float,
        size: Float, color: Int, life: Float
    ) {
        if (particles.size >= MAX_PARTICLES) particles.removeAt(0)
        particles.add(Particle(x, y, vx, vy, size, color, life, life))
    }

    private fun poofAndErase() {
        val bmp = paintBitmap ?: return
        val bc = bitmapCanvas ?: return
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return
        val rnd = Random
        val cx = w / 2f
        val cy = h / 2f

        // Sample the painted pixels so the drawing itself bursts apart.
        for (i in 0 until POOF_SAMPLES) {
            val x = rnd.nextInt(w)
            val y = rnd.nextInt(h)
            val c = bmp.getPixel(x, y)
            if (Color.alpha(c) < 24) continue
            val dx = x - cx
            val dy = y - cy
            val d = hypot(dx, dy) + 1f
            val sp = (140f + rnd.nextFloat() * 260f) * density
            addParticle(
                x.toFloat(), y.toFloat(), dx / d * sp, dy / d * sp,
                (3f + rnd.nextFloat() * 4f) * density, c,
                0.6f + rnd.nextFloat() * 0.5f
            )
        }

        // Existing stars and glints fly away too.
        for (s in stars) scatter(s.x, s.y, s.color, s.r)
        for (g in glints) scatter(g.x, g.y, g.color, g.r)
        stars.clear()
        glints.clear()

        bc.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        rings.add(Ring(cx, cy, 0.6f, 0.6f, 0xFFFFFFFF.toInt(), maxOf(w, h) * 0.75f))
        texts.add(
            FloatText(
                cx, cy - 40f * density, 1.1f, 1.1f,
                "All clean!", 0xFFFFFFFF.toInt()
            )
        )
    }

    private fun scatter(x: Float, y: Float, color: Int, size: Float) {
        val dx = x - width / 2f
        val dy = y - height / 2f
        val d = hypot(dx, dy) + 1f
        val sp = (120f + Random.nextFloat() * 220f) * density
        addParticle(x, y, dx / d * sp, dy / d * sp, size, color, 0.6f + Random.nextFloat() * 0.5f)
    }

    private fun maybePlayDrawSound() {
        val now = SystemClock.uptimeMillis()
        if (now - lastDrawSoundAt < DRAW_SOUND_INTERVAL_MS) return
        lastDrawSoundAt = now
        val id = when (mode) {
            MODE_RAINBOW -> sfxShimmer
            MODE_STARLIGHT -> sfxTwinkle
            else -> sfxSparkle
        }
        playSound(id, 0.35f, 0.9f + Random.nextFloat() * 0.25f)
    }

    private fun playSound(id: Int, vol: Float, pitch: Float) {
        if (id != 0 && soundLoaded) soundPool.play(id, vol, vol, 1, 0, pitch)
    }

    private fun performHaptic(constants: Int) {
        performHapticFeedback(constants)
    }

    // ---------------------------------------------------------------- rendering

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        drawBackground(canvas, w, h)

        paintBitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }

        for (s in stars) drawStar(canvas, s)
        for (g in glints) drawGlint(canvas, g)
        drawParticles(canvas)
        drawRings(canvas)
        drawTexts(canvas)
        drawHint(canvas, w)
        drawButtons(canvas)
        drawTimer(canvas, w)

        if (paused) canvas.drawColor(0x55000000)
        if (timeUp) {
            canvas.drawColor(0x99000000)
            canvas.drawText("Time's Up!", w / 2f, h / 2f, timeUpPaint)
        }
    }

    /** Countdown in the top-right corner; turns red and blinks near the end. */
    private fun drawTimer(canvas: Canvas, w: Int) {
        val total = remainingSec.coerceAtLeast(0f).toInt()
        val text = String.format(Locale.US, "%d:%02d", total / 60, total % 60)
        timerPaint.color = when {
            remainingSec <= 60f ->
                if ((remainingSec * 2).toInt() % 2 == 0) 0xFFD32F2F.toInt() else 0x33D32F2F
            remainingSec <= 300f -> 0xFFF57F17.toInt()
            else -> 0xFF01579B.toInt()
        }
        val pad = 24f * density
        canvas.drawText(text, w - pad, pad + timerPaint.textSize, timerPaint)
    }

    private fun drawBackground(canvas: Canvas, w: Int, h: Int) {
        val shader = LinearGradient(0f, 0f, 0f, h.toFloat(), bgTop, bgBottom, Shader.TileMode.CLAMP)
        bgPaint.shader = shader
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
        bgPaint.shader = null
    }

    private fun drawStar(canvas: Canvas, s: Star) {
        val tw = 0.5f + 0.5f * kotlin.math.sin(twinkleT * s.speed + s.phase)
        val scale = s.r * (0.82f + 0.24f * tw)

        canvas.save()
        canvas.translate(s.x, s.y)
        canvas.scale(scale * 1.7f, scale * 1.7f)
        glowShape.color = Color.WHITE
        glowShape.alpha = (55 + 95 * tw).toInt()
        canvas.drawPath(starPath, glowShape)
        canvas.restore()

        canvas.save()
        canvas.translate(s.x, s.y)
        canvas.scale(scale, scale)
        fillShape.color = s.color
        fillShape.alpha = (150 + 105 * tw).toInt()
        canvas.drawPath(starPath, fillShape)
        canvas.restore()
    }

    private fun drawGlint(canvas: Canvas, g: Glint) {
        val tw = 0.5f + 0.5f * kotlin.math.sin(twinkleT * g.speed + g.phase)
        val scale = g.r * (0.7f + 0.4f * tw)

        canvas.save()
        canvas.translate(g.x, g.y)
        canvas.scale(scale * 1.8f, scale * 1.8f)
        glowShape.color = Color.WHITE
        glowShape.alpha = (50 + 100 * tw).toInt()
        canvas.drawPath(glintPath, glowShape)
        canvas.restore()

        canvas.save()
        canvas.translate(g.x, g.y)
        canvas.scale(scale, scale)
        fillShape.color = g.color
        fillShape.alpha = (160 + 95 * tw).toInt()
        canvas.drawPath(glintPath, fillShape)
        canvas.restore()
    }

    private fun drawParticles(canvas: Canvas) {
        for (p in particles) {
            val frac = (p.life / p.maxLife).coerceIn(0f, 1f)
            particlePaint.color = p.color
            particlePaint.alpha = (255 * frac).toInt()
            canvas.drawCircle(p.x, p.y, p.size * (0.35f + 0.65f * frac), particlePaint)
        }
    }

    private fun drawRings(canvas: Canvas) {
        for (r in rings) {
            val frac = (r.life / r.maxLife).coerceIn(0f, 1f)
            val radius = r.maxR * (1f - frac)
            ringPaint.color = r.color
            ringPaint.alpha = (190 * frac).toInt()
            ringPaint.strokeWidth = (2f + 8f * frac) * density
            canvas.drawCircle(r.x, r.y, radius, ringPaint)
        }
    }

    private fun drawTexts(canvas: Canvas) {
        for (t in texts) {
            val frac = (t.life / t.maxLife).coerceIn(0f, 1f)
            textPaint.color = t.color
            textPaint.alpha = (255 * frac).toInt()
            textPaint.textSize = 52f * density
            canvas.drawText(t.text, t.x, t.y, textPaint)
        }
    }

    private fun drawHint(canvas: Canvas, w: Int) {
        val elapsed = SystemClock.uptimeMillis() - hintStartAt
        if (elapsed >= HINT_MS) return
        val fade = if (elapsed > HINT_MS - HINT_FADE_MS) {
            (HINT_MS - elapsed).toFloat() / HINT_FADE_MS
        } else {
            1f
        }
        hintTextPaint.alpha = (205 * fade).toInt()
        canvas.drawText(HINT_TEXT, w / 2f, 120f * density, hintTextPaint)
    }

    // ---------------------------------------------------------------- buttons

    private fun drawButtons(canvas: Canvas) {
        for (m in 0 until MODE_COUNT) {
            val cx = modeCx(m)
            val cy = buttonY
            val active = m == mode

            chipPaint.color = if (active) MODE_ACCENT[m] else 0xE0FFFFFF.toInt()
            chipPaint.alpha = if (active) 255 else 224
            canvas.drawCircle(cx, cy, buttonR, chipPaint)

            borderPaint.color = 0x44000000
            borderPaint.strokeWidth = 2f * density
            canvas.drawCircle(cx, cy, buttonR, borderPaint)

            if (active) {
                activeRingPaint.color = Color.WHITE
                activeRingPaint.strokeWidth = 3f * density
                canvas.drawCircle(cx, cy, buttonR + 3f * density, activeRingPaint)
            }

            val s = buttonR * 0.8f
            when (m) {
                MODE_RAINBOW -> drawRainbowIcon(canvas, cx, cy, s)
                MODE_STARLIGHT -> drawStarIcon(canvas, cx, cy, s, active)
                MODE_SPARKLE -> drawSparkIcon(canvas, cx, cy, s, active)
            }
        }

        // clear (trash) button, top-right
        chipPaint.color = 0xE0FFFFFF.toInt()
        chipPaint.alpha = 224
        canvas.drawCircle(clearCx, clearCy, clearR, chipPaint)
        borderPaint.color = 0x44000000
        borderPaint.strokeWidth = 2f * density
        canvas.drawCircle(clearCx, clearCy, clearR, borderPaint)
        drawTrashIcon(canvas, clearCx, clearCy, clearR * 0.78f)
    }

    private fun drawRainbowIcon(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val ccy = cy + s * 0.30f
        iconStroke.strokeWidth = s * 0.15f
        val bands = intArrayOf(
            0xFFF44336.toInt(), 0xFFFFEB3B.toInt(),
            0xFF4CAF50.toInt(), 0xFF2196F3.toInt()
        )
        val radii = floatArrayOf(0.74f, 0.57f, 0.40f, 0.23f)
        for (i in bands.indices) {
            iconStroke.color = bands[i]
            val r = s * radii[i]
            canvas.drawArc(RectF(cx - r, ccy - r, cx + r, ccy + r), 180f, 180f, false, iconStroke)
        }
    }

    private fun drawStarIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, active: Boolean) {
        iconFill.color = if (active) Color.WHITE else MODE_ACCENT[MODE_STARLIGHT]
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(s * 0.86f, s * 0.86f)
        canvas.drawPath(starPath, iconFill)
        canvas.restore()
    }

    private fun drawSparkIcon(canvas: Canvas, cx: Float, cy: Float, s: Float, active: Boolean) {
        iconFill.color = if (active) Color.WHITE else MODE_ACCENT[MODE_SPARKLE]
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(s * 0.9f, s * 0.9f)
        canvas.drawPath(glintPath, iconFill)
        canvas.restore()
    }

    private fun drawTrashIcon(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        iconStroke.color = 0xFF616161.toInt()
        iconStroke.strokeWidth = s * 0.15f

        // lid + handle
        canvas.drawLine(cx - 0.58f * s, cy - 0.34f * s, cx + 0.58f * s, cy - 0.34f * s, iconStroke)
        canvas.drawLine(cx - 0.18f * s, cy - 0.58f * s, cx + 0.18f * s, cy - 0.58f * s, iconStroke)
        canvas.drawLine(cx - 0.18f * s, cy - 0.58f * s, cx - 0.18f * s, cy - 0.34f * s, iconStroke)
        canvas.drawLine(cx + 0.18f * s, cy - 0.58f * s, cx + 0.18f * s, cy - 0.34f * s, iconStroke)

        // body
        val body = Path()
        body.moveTo(cx - 0.46f * s, cy - 0.18f * s)
        body.lineTo(cx - 0.34f * s, cy + 0.62f * s)
        body.lineTo(cx + 0.34f * s, cy + 0.62f * s)
        body.lineTo(cx + 0.46f * s, cy - 0.18f * s)
        body.close()
        canvas.drawPath(body, iconStroke)

        // stripes
        canvas.drawLine(cx - 0.16f * s, cy - 0.02f * s, cx - 0.13f * s, cy + 0.44f * s, iconStroke)
        canvas.drawLine(cx + 0.16f * s, cy - 0.02f * s, cx + 0.13f * s, cy + 0.44f * s, iconStroke)
    }

    // ---------------------------------------------------------------- shapes

    private fun buildStarPath() {
        val inner = 0.5f
        for (i in 0 until 10) {
            val outerAngle = -Math.PI / 2.0 + i * Math.PI / 5.0
            val r = if (i % 2 == 0) 1f else inner
            val px = (cos(outerAngle) * r).toFloat()
            val py = (sin(outerAngle) * r).toFloat()
            if (i == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
    }

    private fun buildGlintPath() {
        val w = 0.14f
        glintPath.moveTo(0f, -1f)
        glintPath.quadTo(w, -w, 1f, 0f)
        glintPath.quadTo(w, w, 0f, 1f)
        glintPath.quadTo(-w, w, -1f, 0f)
        glintPath.quadTo(-w, -w, 0f, -1f)
        glintPath.close()
    }

    // ---------------------------------------------------------------- helpers

    private fun modeCx(m: Int): Float = width / 2f + (m - 1) * 76f * density
    private val buttonY: Float get() = height - 96f * density
    private val buttonR: Float = 30f * density
    // Top-left: the trash button must not collide with the countdown, which
    // owns the top-right corner (same spot as the reference projects).
    private val clearCx: Float get() = 46f * density
    private val clearCy: Float = 46f * density
    private val clearR: Float = 26f * density

    private fun lerpColor(from: Int, to: Int, t: Float): Int = Color.argb(
        (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t).toInt(),
        (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt(),
        (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt(),
        (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt()
    )

    private companion object {
        const val MODE_RAINBOW = 0
        const val MODE_STARLIGHT = 1
        const val MODE_SPARKLE = 2
        const val MODE_COUNT = 3
        const val BTN_CLEAR = 3

        /** Play budget per launch: 10 minutes. */
        const val TOTAL_PLAY_SEC = 10f * 60f

        /** Hue degrees advanced per pixel of finger travel. */
        const val HUE_PER_PX = 0.5f

        const val BRUSH_DP = 26f
        const val STAR_SPACING_DP = 30f
        const val GLINT_SPACING_DP = 26f
        const val SPARK_SPACING_DP = 15f

        const val MAX_STARS = 320
        const val MAX_GLINTS = 320
        const val MAX_PARTICLES = 420

        const val SHAKE_DEBOUNCE_MS = 900L
        const val DRAW_SOUND_INTERVAL_MS = 400L
        const val HINT_MS = 7000L
        const val HINT_FADE_MS = 1500L
        const val POOF_SAMPLES = 340

        const val HINT_TEXT = "摇一摇清空画布 · Shake to clear"

        val MODE_ACCENT = intArrayOf(
            0xFF7C4DFF.toInt(), // rainbow
            0xFF2979FF.toInt(), // starlight
            0xFFFF6F00.toInt()  // sparkle
        )

        val BG_TOP = intArrayOf(
            0xFFE3F2FD.toInt(), // rainbow: pale day sky
            0xFF0D1B3F.toInt(), // starlight: deep night
            0xFF5C106E.toInt()  // sparkle: dusk
        )
        val BG_BOTTOM = intArrayOf(
            0xFFFFF8E1.toInt(),
            0xFF312E81.toInt(),
            0xFFFF8A65.toInt()
        )

        val STAR_COLORS = intArrayOf(
            0xFFFFEB3B.toInt(), 0xFF40C4FF.toInt(), 0xFFFF4081.toInt(),
            0xFF69F0AE.toInt(), 0xFFFF6E40.toInt(), 0xFFB388FF.toInt(),
            0xFF18FFFF.toInt(), 0xFFFFD740.toInt()
        )
        val GLINT_COLORS = intArrayOf(
            0xFFFFD54F.toInt(), 0xFFFFAB40.toInt(), 0xFFFFF176.toInt(),
            0xFFFF80AB.toInt(), 0xFFB388FF.toInt(), 0xFF80D8FF.toInt()
        )
    }
}
