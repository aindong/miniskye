package dev.miniskye

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.graphics.Region
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.roundToInt

private val glide = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)

/**
 * The button on top of every app, with its bubble and its card.
 *
 * The window covers the whole screen, so nothing has to resize or move while it animates. It only
 * takes touches inside its touchable region, which is where the button, bubble and card are.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Floating(private val phone: PhoneService, old: Floating? = null) :
    FrameLayout(ContextThemeWrapper(phone, R.style.App)) {

    private enum class Kind { START, TASK, QUESTION }

    private val windows = phone.getSystemService(WindowManager::class.java)
    private val keyboard = phone.getSystemService(InputMethodManager::class.java)
    private val saved = phone.settings()
    private val dp = resources.displayMetrics.density
    private val size = px(56)
    private val gap = px(8)

    private val marks: Marks
    private val face: Face
    private val bubble: TextView
    private val card: View
    private val title: TextView
    private val field: EditText

    private var kind = Kind.START
    private var filled = false // the card shows what belongs to [kind]
    private var done = false
    private val open = mutableSetOf<View>()
    private val expire = Runnable { hideBubble() }

    private var right = saved.getBoolean("floatRight", true)
    /** 0 is the top of the space for the button, 1 the bottom. */
    private var place = saved.getFloat("floatPlace", 0.6f)
    /** Where the button waits during a task, because the agent needed its place. */
    private var aside: Int? = null
    private val orientation = resources.configuration.orientation
    /** The part of the screen without system bars, cutout and keyboard. */
    private var area = Box(0, 0, 0, 0)
    private var floor = 0 // where that would end without the keyboard
    private var target: Pair<Int, Int>? = null
    private var awake = !phone.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** The user has a finger on us, or is choosing between Talk and Stop. */
    val inUse get() = held || kind == Kind.TASK && card in open
    private var held = false

    /** The top of the phone's keyboard. */
    var keyboardTop = Int.MAX_VALUE
        set(value) {
            if (value != field) requestLayout()
            field = value
        }

    val windowId get() = createAccessibilityNodeInfo().windowId

    private val params = fullScreenOverlay()

    /** The phone goes to sleep or is locked: a task could not go on, and nobody else may start one. */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT && kind == Kind.START) show(card, false)
            if (intent.action == Intent.ACTION_CLOSE_SYSTEM_DIALOGS) return
            if (intent.action == Intent.ACTION_SCREEN_OFF) phone.stop()
            awake = when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> false
                Intent.ACTION_USER_PRESENT -> true // the phone still calls itself locked at this moment
                else -> !phone.getSystemService(KeyguardManager::class.java).isKeyguardLocked
            }
            update()
        }
    }

    init {
        LayoutInflater.from(context).inflate(R.layout.floating, this)
        marks = findViewById(R.id.marks)
        face = findViewById(R.id.face)
        bubble = findViewById(R.id.bubble)
        card = findViewById(R.id.card)
        title = findViewById(R.id.title)
        field = findViewById(R.id.field)
        face.setOnTouchListener(Drag())
        face.setOnClickListener { tap() }
        bubble.setOnClickListener { if (kind == Kind.START) { hideBubble(); phone.openApp() } else tap() }
        on(R.id.yes) { phone.answer(phone.getString(R.string.yes)) }
        on(R.id.no) { phone.answer(phone.getString(R.string.no)) }
        on(R.id.reply) { submit() }
        on(R.id.start) { submit() }
        on(R.id.stop) { phone.stop() }
        on(R.id.talk) {
            if (kind != Kind.QUESTION) show(card, false)
            phone.talk()
        }
        field.setHorizontallyScrolling(false)
        field.maxLines = 4 // wraps, and still has an action key instead of a new line
        field.setOnEditorActionListener { _, _, _ -> submit(); true }
        // The app keeps its focus and keyboard until someone really wants to type here.
        field.setOnFocusChangeListener { _, focused -> takeFocus(focused) }
        phone.voice.onLevel = face::hear

        windows.addView(this, params)
        phone.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            @Suppress("DEPRECATION") addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS) // Home was pressed
        }, Context.RECEIVER_EXPORTED) // some come from the system's UI process, and no app can send them
        if (old != null) takeOver(old)
        update()
        face.skip()
    }

    /** Colors, text size or orientation changed, so this is a new window that continues the old one. */
    private fun takeOver(old: Floating) {
        kind = old.kind
        done = old.done
        if (resources.configuration.orientation == old.orientation) aside = old.aside
        bubble.maxLines = old.bubble.maxLines
        bubble.text = old.bubble.text
        if (old.bubble in old.open) { show(bubble, true); postDelayed(expire, 4_000) }
        if (old.card in old.open) {
            show(card, true)
            field.setText(old.field.text)
            if (old.field.isFocused) field.requestFocus()
        }
        // A moment later, so there is no gap between the two.
        old.postDelayed({ old.close() }, 150)
    }

    fun close() {
        removeCallbacks(expire)
        phone.unregisterReceiver(screen)
        windows.removeViewImmediate(this)
    }

    private fun px(dips: Int) = (dips * dp).roundToInt()

    private fun on(id: Int, action: () -> Unit) = findViewById<Button>(id).setOnClickListener { action() }

    // --- What to show

    /** Something about the task changed, and maybe there is a [text] about it. */
    fun update(text: String? = null, finished: Boolean = false) {
        if (text != null) done = finished
        val next = if (phone.question != null) Kind.QUESTION else if (phone.running) Kind.TASK else Kind.START
        if (next != kind) {
            kind = next
            show(card, false)
            filled = false
            if (kind == Kind.QUESTION) show(card, true)
            requestLayout()
        }
        if (text != null) say(text)
        face.mood = when {
            phone.voice.hearing -> Mood.LISTENING
            kind == Kind.QUESTION -> Mood.ASKING
            kind == Kind.TASK -> Mood.WORKING
            done -> Mood.DONE
            else -> Mood.IDLE
        }
        keepScreenOn = phone.running
        val wanted = phone.running || open.isNotEmpty() || saved.getBoolean("floating", true)
        visibility = if (wanted && awake) VISIBLE else GONE
    }

    private fun say(text: String) {
        if (kind == Kind.QUESTION && card in open) { field.hint = text; return }
        if (kind == Kind.TASK) title.text = text
        if (card in open) return
        bubble.maxLines = if (done) 6 else 2
        // While someone talks the newest words matter.
        bubble.text = if (phone.voice.hearing && text.length > 60) "…" + text.takeLast(60).substringAfter(' ') else text
        show(bubble, true)
        removeCallbacks(expire)
        if (phone.voice.hearing) return
        val time = phone.getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(if (done) 7_000 else 4_000, AccessibilityManager.FLAG_CONTENT_TEXT)
        postDelayed(expire, time.toLong())
    }

    private fun hideBubble() {
        show(bubble, false)
        done = false
        if (kind == Kind.START) aside = null
        update()
    }

    /** Puts the right things in the card. */
    private fun fill() {
        filled = true
        fun visible(id: Int, yes: Boolean) { findViewById<View>(id).visibility = if (yes) VISIBLE else GONE }
        val question = kind == Kind.QUESTION
        visible(R.id.title, kind != Kind.START)
        visible(R.id.verdict, question)
        visible(R.id.entry, kind != Kind.TASK)
        visible(R.id.reply, question)
        visible(R.id.start, kind == Kind.START)
        visible(R.id.stop, kind != Kind.START)
        title.text = phone.question ?: phone.status
        field.text.clear()
        field.setHint(if (question) R.string.reply_hint else R.string.task_hint)
        // In landscape a keyboard would otherwise cover the whole screen, and us with it.
        field.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or if (question) EditorInfo.IME_ACTION_SEND else EditorInfo.IME_ACTION_GO
    }

    private fun submit() {
        val text = field.text.toString().trim()
        if (text.isEmpty()) return
        if (kind == Kind.QUESTION) phone.answer(text) else phone.start(text, spoken = false)
    }

    private fun tap() {
        when {
            card in open -> show(card, false)
            kind != Kind.START -> { show(bubble, false); show(card, true) }
            phone.voice.hearing -> { phone.voice.quiet(); hideBubble() }
            !phone.ready() -> Unit // MiniSkye is open now, to be set up
            else -> { hideBubble(); show(card, true); field.requestFocus() }
        }
    }

    private fun show(view: View, visible: Boolean) {
        if (visible == view in open) return
        view.animate().cancel()
        if (visible) {
            if (view === card && !filled) fill()
            open += view
            if (view.visibility != VISIBLE) { view.alpha = 0f; view.scaleX = 0.6f; view.scaleY = 0.6f }
            view.visibility = VISIBLE
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(glide).withEndAction(null)
        } else {
            open -= view
            if (view === card) field.clearFocus()
            view.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(160).setInterpolator(glide)
                .withEndAction { view.visibility = INVISIBLE }
        }
        requestLayout()
    }

    // --- Typing

    private fun takeFocus(focused: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        params.flags = if (focused) params.flags and flag.inv() else params.flags or flag
        windows.updateViewLayout(this, params)
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && field.isFocused) post { keyboard.showSoftInput(field, 0) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(0) { show(card, false) }
    }

    // --- Where things are

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val height = MeasureSpec.getSize(heightSpec)
        val insets = windows.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        floor = height - insets.bottom - gap / 2
        area = Box(insets.left + gap / 2, insets.top + gap / 2, width - insets.right - gap / 2,
            minOf(floor, keyboardTop - gap / 2).coerceAtLeast(insets.top + 2 * size)) // a keyboard can fill the screen
        val room = area.right - area.left - size - 2 * gap
        for ((view, most) in listOf(bubble to px(240), card to px(300))) {
            (view.layoutParams as LayoutParams).setMargins(0, area.top, width - minOf(most, room), height - area.bottom)
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        place()
    }

    /** Sends the button where it belongs. The bubble and the card follow it. */
    private fun place() {
        val x = if (right) area.right - size else area.left
        val center = aside ?: (area.top + size / 2 + (place * (floor - area.top - size)).roundToInt())
        val y = fit(center, size, area.top, area.bottom)
        val first = target == null
        if (target != x to y) {
            target = x to y
            if (first) { face.x = x.toFloat(); face.y = y.toFloat() } else {
                face.animate().x(x.toFloat()).y(y.toFloat()).setDuration(320).setInterpolator(glide)
                    .setUpdateListener { follow() }
            }
        }
        follow()
        touchable()
    }

    private fun boxOf(view: View, x: Int, y: Int): Box {
        val left = if (right) x - gap - view.measuredWidth else x + size + gap
        val top = fit(y + size / 2, view.measuredHeight, area.top, area.bottom)
        return Box(left, top, left + view.measuredWidth, top + view.measuredHeight)
    }

    private fun follow() {
        for (view in listOf(bubble, card)) {
            val box = boxOf(view, face.x.roundToInt(), face.y.roundToInt())
            view.x = box.left.toFloat()
            view.y = box.top.toFloat()
            view.pivotX = if (right) view.width.toFloat() else 0f
            view.pivotY = face.y + size / 2 - box.top
        }
    }

    /** The places on the screen that are ours, once every animation has ended. */
    fun boxes(): List<Box> {
        val (x, y) = target ?: return emptyList()
        if (visibility != VISIBLE) return emptyList()
        return open.map { boxOf(it, x, y) } + Box(x, y, x + size, y + size)
    }

    private fun touchable() {
        val region = Region()
        if (card in open && kind != Kind.TASK) {
            // Like a menu: a touch next to the card does not reach the app. The keyboard stays free.
            region.set(0, 0, width, minOf(height, keyboardTop))
        } else {
            boxes().forEach { region.union(Rect(it.left, it.top, it.right, it.bottom)) }
        }
        rootSurfaceControl?.setTouchableRegion(region)
    }

    /** Frees the point that the agent is about to touch. Returns true if it was ours until now. */
    fun makeWay(x: Int, y: Int): Boolean {
        for (view in open) { // a new text may not have its size yet
            measureChildWithMargins(view, MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), 0,
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY), 0)
        }
        val ours = boxes()
        if (ours.none { it.grow(gap).contains(x, y) }) return false
        val center = target!!.second + size / 2
        aside = stepAside(center, ours.maxOf { it.bottom - it.top }, y, 2 * gap, area.top, area.bottom) ?: run {
            show(bubble, false)
            show(card, false)
            stepAside(center, size, y, 2 * gap, area.top, area.bottom)
        }
        place()
        return true
    }

    fun mark(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) = marks.show(x1, y1, x2, y2, ms)

    // --- Touches

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // In case the system did not know our new place in time.
        if (event.action == MotionEvent.ACTION_DOWN && phone.isOwnTouch(event.rawX, event.rawY, event.downTime)) return false
        held = event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE
        return super.dispatchTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_OUTSIDE) phone.touchedElsewhere()
        if (event.action == MotionEvent.ACTION_DOWN && kind == Kind.START) show(card, false)
        return true
    }

    private inner class Drag : OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var speed = VelocityTracker.obtain()
        private var startX = 0f
        private var startY = 0f
        private var offsetX = 0f
        private var offsetY = 0f
        private var dragging = false
        private var hidden = emptyList<View>()

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            // The button moves with the finger, so only screen coordinates say how fast that is.
            val moved = MotionEvent.obtain(event).apply { setLocation(event.rawX, event.rawY) }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    speed.clear()
                    face.animate().cancel()
                    face.isPressed = true
                    dragging = false
                    startX = event.rawX
                    startY = event.rawY
                    offsetX = face.x - startX
                    offsetY = face.y - startY
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(event.rawX - startX, event.rawY - startY) > slop) {
                        dragging = true
                        hidden = open.toList()
                        hidden.forEach { show(it, false) }
                    }
                    if (dragging) {
                        face.x = (event.rawX + offsetX).coerceIn(area.left.toFloat(), (area.right - size).toFloat())
                        face.y = (event.rawY + offsetY).coerceIn(area.top.toFloat(), (area.bottom - size).toFloat())
                        follow()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    face.isPressed = false
                    if (dragging) drop() else if (event.actionMasked == MotionEvent.ACTION_UP) face.performClick()
                    target = -1 to -1 // wherever the button was caught, it has to go home
                    place()
                }
            }
            speed.addMovement(moved)
            moved.recycle()
            return true
        }

        private fun drop() {
            speed.computeCurrentVelocity(1_000)
            right = snapsRight(face.x + size / 2, speed.xVelocity, area.left + area.right, 600 * dp)
            place = ((face.y - area.top) / (floor - area.top - size)).coerceIn(0f, 1f)
            aside = null
            saved.edit().putBoolean("floatRight", right).putFloat("floatPlace", place).apply()
            hidden.forEach { show(it, true) }
        }
    }
}
