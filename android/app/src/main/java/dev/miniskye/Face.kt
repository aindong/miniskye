package dev.miniskye

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private const val WHITE = 0xFFFFFFFF.toInt()
private const val BLUE = 0xFF0B5FFF.toInt()
private const val MINT = 0xFF87F5D4.toInt()
private const val INK = 0xFF101931.toInt()
private const val TEAL = 0xFF007568.toInt()

enum class Mood(val color: Int, val label: Int?) {
    IDLE(BLUE, null),
    LISTENING(BLUE, R.string.listening),
    WORKING(BLUE, R.string.working),
    DONE(TEAL, R.string.done),
    ASKING(INK, R.string.asking),
}

private val sun = Path().apply {
    moveTo(19f, 54f)
    cubicTo(16f, 16f, 67f, 4f, 79f, 39f)
    quadTo(80f, 42f, 77f, 43f)
    quadTo(52f, 56f, 22f, 57f)
    quadTo(19f, 57f, 19f, 54f)
    close()
}
private val swipe = Path().apply {
    moveTo(15f, 65f)
    quadTo(50f, 66f, 85f, 48f)
    cubicTo(89f, 46f, 91f, 49f, 88f, 53f)
    cubicTo(71f, 77f, 36f, 90f, 13f, 71f)
    quadTo(8f, 65f, 15f, 65f)
    close()
}
private val check = PathMeasure(Path().apply { moveTo(36f, 39f); lineTo(45f, 46f); lineTo(59f, 29f) }, false)
private val chevron = Path().apply { rLineTo(9f, 7f); rLineTo(-7f, 8f) }
private val questionMark = Path().apply {
    moveTo(18f, 33f)
    cubicTo(18f, 20f, 37f, 19f, 36f, 30f)
    cubicTo(36f, 36f, 25f, 35f, 25f, 41f)
}
private val bars = listOf(68f to 72f, 66f to 79f, 64f to 85f, 61f to 76f, 57f to 64f)

/** The Daybreak mark as a button, drawn on the 100 x 100 grid of the artwork. */
class Face(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    /** How much of each mood shows. They add up to 1, so a change can turn around halfway. */
    private val shares = FloatArray(Mood.entries.size).also { it[0] = 1f }
    private var change: ValueAnimator? = null
    private var blink = 0f
    private var heard = 0f
    private var level = 0f
    private val beat = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 900
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            level += (heard - level) * 0.3f
            invalidate()
        }
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val drawnCheck = Path()

    var mood = Mood.IDLE
        set(value) {
            if (value == field) return
            field = value
            stateDescription = value.label?.let(context::getString)
            heard = 0f
            val from = shares.clone()
            change?.cancel()
            change = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 340
                addUpdateListener {
                    val part = it.animatedFraction
                    for (i in shares.indices) shares[i] = from[i] + ((if (i == value.ordinal) 1f else 0f) - from[i]) * part
                    blink = (1 - abs(part - 0.4f) / 0.3f).coerceAtLeast(0f)
                    invalidate()
                }
                start()
            }
            if (value == Mood.WORKING || value == Mood.LISTENING) { if (!beat.isStarted) beat.start() } else beat.cancel()
        }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
    }

    /** Skips the rest of a change of mood. */
    fun skip() = change?.end()

    /** The microphone's level in dB, about -2 for silence to 10 for a loud voice. */
    fun hear(db: Float) {
        heard = ((db + 2) / 12).coerceIn(0f, 1f)
        if (!beat.isRunning) level = heard
        invalidate()
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onDetachedFromWindow() {
        change?.cancel()
        beat.cancel()
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // At the edge of the screen a drag would otherwise be the system's back gesture.
        systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    override fun onDraw(canvas: Canvas) {
        val (idle, listening, working, done, asking) = shares
        val time = if (beat.isRunning) beat.animatedFraction else 0f
        val background = background()
        canvas.scale(width / 100f, height / 100f)
        fill.color = background
        canvas.drawCircle(50f, 50f, 50f, fill)
        stroke(WHITE, 0.2f, 1.5f)
        canvas.drawCircle(50f, 50f, 49.2f, line)

        canvas.save()
        canvas.translate(17 * asking, 23 * asking)
        canvas.scale(1 - 0.25f * asking, 1 - 0.25f * asking)
        fill.color = fade(WHITE, idle + done + asking)
        canvas.drawPath(swipe, fill)
        canvas.translate(0f, working * 1.5f * sin(2 * PI * time).toFloat())
        fill.color = WHITE
        canvas.drawPath(sun, fill)
        fill.color = background
        val eye = 5.5f * (1 - done) * (1 - 0.9f * blink)
        canvas.drawOval(34.5f, 41 - eye, 45.5f, 41 + eye, fill)
        canvas.drawOval(54.5f, 36 - eye, 65.5f, 36 + eye, fill)
        if (done > 0) {
            stroke(background, done, 7f)
            drawnCheck.rewind()
            check.getSegment(0f, check.length * done, drawnCheck, true)
            canvas.drawPath(drawnCheck, line)
        }
        canvas.restore()

        if (listening > 0) {
            stroke(MINT, listening, 7f)
            bars.forEachIndexed { i, (top, bottom) ->
                val wave = 0.75f + 0.25f * sin(4 * PI * time + i * 1.7).toFloat()
                canvas.drawLine(28f + 12 * i, top, 28f + 12 * i, top + (bottom - top) * (0.15f + 1.15f * level * wave), line)
            }
        }
        if (working > 0) for (i in -1..2) {
            // They enter on the left and leave on the right, along the line of the swipe.
            val way = 20 * (i + time)
            stroke(MINT, working * minOf(1f, 1 + way / 20, 3 - way / 20), 7f)
            canvas.save()
            canvas.translate(26 + way, 68 - 0.1f * way - 0.0025f * way * way)
            canvas.drawPath(chevron, line)
            canvas.restore()
        }
        if (asking > 0) {
            canvas.scale(asking, asking, 27f, 38f)
            stroke(MINT, asking, 6f)
            canvas.drawPath(questionMark, line)
            fill.color = fade(MINT, asking)
            canvas.drawCircle(25f, 51f, 3.5f, fill)
        }
    }

    private fun background(): Int {
        fun channel(shift: Int) = Mood.entries.sumOf { (it.color shr shift and 255) * shares[it.ordinal].toDouble() }.toInt() shl shift
        return (255 shl 24) or channel(16) or channel(8) or channel(0)
    }

    private fun stroke(color: Int, alpha: Float, width: Float) {
        line.color = fade(color, alpha)
        line.strokeWidth = width
    }
}

private fun fade(color: Int, alpha: Float) = (color and 0xFFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

/** Shows where the agent touches the screen. */
class Marks(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var animator: ValueAnimator? = null
    private var points = FloatArray(4)
    private var moved = 0f
    private var strength = 0f

    /** Gone [FADE] ms after the touch, so it is never in the next picture for the model. */
    fun show(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) {
        points = floatArrayOf(x1, y1, x2, y2)
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, (ms + FADE).toFloat()).apply {
            duration = ms + FADE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = it.animatedValue as Float
                moved = (now / ms).coerceAtMost(1f)
                strength = 1 - ((now - ms) / FADE).coerceIn(0f, 1f)
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (strength == 0f) return
        val (x1, y1, x2, y2) = points
        val x = x1 + (x2 - x1) * moved
        val y = y1 + (y2 - y1) * moved
        val start = (moved - 0.6f).coerceAtLeast(0f)
        val tailX = x1 + (x2 - x1) * start
        val tailY = y1 + (y2 - y1) * start
        if (tailX != x || tailY != y) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 18 * dp
            paint.shader = LinearGradient(tailX, tailY, x, y, fade(MINT, 0f), fade(MINT, 0.75f * strength), Shader.TileMode.CLAMP)
            canvas.drawLine(tailX, tailY, x, y, paint)
            paint.shader = null
        }
        val radius = (12 + 16 * DecelerateInterpolator().getInterpolation(1 - strength)) * dp
        paint.style = Paint.Style.FILL
        paint.color = fade(MINT, 0.4f * strength)
        canvas.drawCircle(x, y, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5 * dp
        paint.color = fade(TEAL, 0.3f * strength) // mint alone is lost on white
        canvas.drawCircle(x, y, radius, paint)
        paint.strokeWidth = 3 * dp
        paint.color = fade(MINT, strength)
        canvas.drawCircle(x, y, radius, paint)
    }

    private companion object { const val FADE = 380L }
}
