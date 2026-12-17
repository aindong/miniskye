package dev.miniskye

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/** Claude keeps a picture this size as it is, so the model's pixels are the picture's pixels. */
private const val LONG_EDGE = 1248

private const val QUIET_MS = 400L
private const val MAX_SETTLE_MS = 2_000L
private const val MAX_ELEMENTS = 80
private const val NOT_APPROVED = "the user did not approve that"

// shortcut: English labels only, add other languages before relying on this outside English
private val risky = Regex(
    """\b(send|pay|buy|purchase|place order|checkout|transfer|delete|remove|erase|uninstall|post|publish|call|subscribe)\b""",
    RegexOption.IGNORE_CASE,
)

private class Element(val label: String, val kind: String, val bounds: Rect, val tappable: Boolean)

private fun List<Element>.at(x: Int, y: Int) =
    filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.width() * it.bounds.height() }

/** Small models are better at copying a name than at copying coordinates. */
private fun List<Element>.named(name: String): Element? {
    val tappable = filter { it.tappable }
    return tappable.firstOrNull { it.label.equals(name, true) || (it.label + it.kind).equals(name, true) }
        ?: tappable.filter { it.label.contains(name, true) }.minByOrNull { it.label.length }
}

/** The hands and eyes. Runs only while a task runs, apart from noting when the screen last changed. */
class PhoneService : AccessibilityService(), Phone {
    companion object {
        var instance: PhoneService? = null
            private set

        /** Called on the main thread whenever there is something new to show in the app. */
        var onChange: (() -> Unit)? = null
    }

    var status = ""
        private set
    val running get() = agent != null

    private var agent: Agent? = null
    private var worker: Thread? = null
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private var strip: View? = null
    private var question: View? = null
    private var onAnswer: ((String) -> Unit)? = null
    val voice by lazy { Voice(this) }

    /** The task was spoken, so speak back. */
    private var spoken = false

    @Volatile private var lastEvent = 0L
    @Volatile private var lastGesture = 0L
    @Volatile private var lastInputStart = 0L
    private var lastCommand = 0L

    private var lastTap = 0L
    private var scale = 1f
    private var elements = emptyList<Element>()
    private var lastThumbnail: IntArray? = null

    /** The user said yes to a risky question, which covers the next risky tap only. */
    private var approved = false

    override fun onServiceConnected() {
        instance = this
        onChange?.invoke()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        lastEvent = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() = Unit

    override fun onCreateInputMethod() = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            lastInputStart = SystemClock.uptimeMillis()
        }
    }

    override fun onDestroy() {
        stop()
        voice.close()
        instance = null
        onChange?.invoke()
        super.onDestroy()
    }

    // --- Task lifecycle, on the main thread

    fun start(task: String, server: Server, spoken: Boolean) {
        if (running) return
        this.spoken = spoken
        approved = false
        lastThumbnail = null
        val prompt = assets.open("prompt.txt").bufferedReader().use { it.readText() }
        val newAgent = Agent(this, server, prompt, task)
        agent = newAgent
        showStrip()
        setStatus(getString(R.string.app_name))
        worker = Thread {
            val result = try {
                run(Command("home", emptyList(), "")) // so the first picture is not MiniSkye itself
                newAgent.run()
            } catch (error: InterruptedException) {
                "Stopped."
            } catch (error: IOException) {
                "Could not go on: ${error.message}"
            }
            mainExecutor.execute { finish(result) }
        }.apply { start() }
    }

    /** Talking during a task answers the open question, or steers the agent. */
    fun talk() {
        val before = status
        voice.listen(onReady = { setStatus(getString(R.string.listening)) }, onFail = { setStatus(it) }) { words, final ->
            setStatus(words)
            if (!final) return@listen
            spoken = true
            val answer = onAnswer
            when {
                answer != null -> answer(words)
                words.trim().lowercase() in setOf("stop", "cancel", "stop it") -> stop()
                else -> agent?.hear(words) ?: setStatus(before)
            }
        }
    }

    fun stop() {
        voice.quiet()
        agent?.stop()
        worker?.interrupt()
    }

    private fun finish(result: String) {
        val userStopped = agent?.stopped == true
        agent = null
        worker = null
        strip?.let(windows::removeView)
        question?.let(windows::removeView)
        strip = null
        question = null
        setStatus(result)
        if (spoken && !userStopped) voice.speak(result)
        // After a stop the user is already doing something else, so stay out of the way.
        if (!userStopped) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun setStatus(text: String) {
        status = text
        strip?.findViewById<TextView>(R.id.status)?.text = text
        onChange?.invoke()
    }

    // --- Eyes

    override fun look(): Phone.Screen {
        settle(QUIET_MS, MAX_SETTLE_MS)
        val full = takePicture()
        scale = LONG_EDGE.toFloat() / max(full.width, full.height)
        val width = (full.width * scale).roundToInt()
        val height = (full.height * scale).roundToInt()
        elements = findElements(Rect(0, 0, full.width, full.height))
        val small = Bitmap.createScaledBitmap(full, width, height, true)
        val jpeg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }

        // Below the status bar, where the clock and our own strip would always differ.
        val thumbnail = IntArray(64 * 120)
        Bitmap.createScaledBitmap(small, 64, 128, true).getPixels(thumbnail, 0, 64, 0, 8, 64, 120)
        val same = lastThumbnail.contentEquals(thumbnail)
        lastThumbnail = thumbnail

        val list = elements.filter { it.tappable }.take(MAX_ELEMENTS).joinToString("\n") {
            "${(it.bounds.centerX() * scale).roundToInt()},${(it.bounds.centerY() * scale).roundToInt()} ${it.label}${it.kind}"
        }
        return Phone.Screen(Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP), width, height, list, same)
    }

    /** Waits until nothing has changed on screen for [quiet] ms, counted from the last command at the earliest. */
    private fun settle(quiet: Long, limit: Long) {
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now - max(lastEvent, lastCommand) >= quiet || now - lastCommand >= limit) return
            Thread.sleep(20)
        }
    }

    private fun takePicture(): Bitmap {
        var error = 0
        repeat(5) {
            val result = CompletableFuture<Any>()
            takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : TakeScreenshotCallback {
                override fun onSuccess(shot: ScreenshotResult) {
                    shot.hardwareBuffer.use { buffer ->
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, shot.colorSpace)
                        result.complete(hardware?.copy(Bitmap.Config.ARGB_8888, false) ?: 0)
                    }
                }

                override fun onFailure(code: Int) {
                    result.complete(code)
                }
            })
            when (val value = result.get(5, TimeUnit.SECONDS)) {
                is Bitmap -> return value
                is Int -> error = value
            }
            Thread.sleep(120) // Android allows about three pictures a second
        }
        throw IOException("Android did not allow a picture of the screen (error $error).")
    }

    private fun findElements(screen: Rect): List<Element> {
        val found = mutableListOf<Element>()
        fun visit(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser) return
            val bounds = Rect().also(node::getBoundsInScreen)
            val tappable = node.isClickable || node.isEditable || node.isCheckable
            if (bounds.intersect(screen) && (tappable || !node.text.isNullOrEmpty())) {
                val label = label(node).replace('\n', ' ').take(80)
                val kind = when {
                    node.isEditable && node.isFocused -> " [text field, focused]"
                    node.isEditable -> " [text field]"
                    node.isCheckable -> if (node.isChecked) " [on]" else " [off]"
                    else -> ""
                }
                if (label.isNotEmpty() || kind.isNotEmpty()) found += Element(label, kind, bounds, tappable)
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        for (window in getWindows()) {
            val root = window.root ?: continue
            if (root.packageName != packageName || window.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) visit(root)
        }
        return found
    }

    /** A row often has no label of its own, so use the words inside it. */
    private fun label(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return "password"
        val own = node.contentDescription?.takeIf { it.isNotBlank() } ?: node.text?.takeIf { it.isNotBlank() }
        if (own != null) return own.toString()
        return (0 until node.childCount).mapNotNull { node.getChild(it) }
            .map(::label).filter { it.isNotEmpty() }.joinToString(", ")
    }

    // --- Hands

    override fun run(command: Command): String? = try {
        perform(command)
    } finally {
        lastCommand = SystemClock.uptimeMillis()
    }

    private fun perform(command: Command): String? {
        val n = if (command.name in setOf("tap", "hold") && command.numbers.isEmpty()) {
            val named = elements.named(command.text) ?: return "nothing in the list is called ${command.text}"
            listOf(named.bounds.exactCenterX(), named.bounds.exactCenterY())
        } else {
            command.numbers.map { (it / scale).roundToInt().toFloat() }
        }
        val size = windows.currentWindowMetrics.bounds
        if (command.name != "wait" && n.chunked(2).any { (x, y) -> x >= size.width() || y >= size.height() }) {
            return "that point is outside the picture"
        }
        return when (command.name) {
            "tap" -> tap(n[0].toInt(), n[1].toInt())
            "hold" -> gesture(n[0], n[1], n[0], n[1], 700)
            "swipe" -> gesture(n[0], n[1], n[2], n[3], 250)
            "type" -> withField { it.commitText(command.text, 1, null); null }
            "clear" -> withField { it.deleteSurroundingText(100_000, 100_000); null }
            "enter" -> withField { pressEnter(it) }
            "back" -> global(GLOBAL_ACTION_BACK)
            "home" -> global(GLOBAL_ACTION_HOME)
            "open" -> open(command.text)
            "wait" -> { Thread.sleep(command.numbers[0].coerceAtMost(10_000).toLong()); null }
            else -> "unknown command"
        }
    }

    /**
     * Earlier lines of the same reply may have moved things, usually by opening the keyboard.
     * So find what the model saw at this point, and tap it where it is now.
     */
    private fun tap(x: Int, y: Int): String? {
        settle(100, 600)
        val now = findElements(windows.currentWindowMetrics.bounds)
        val seen = elements.at(x, y)
        val moved = seen?.let { old -> now.singleOrNull { it.label == old.label && it.label.isNotEmpty() } }
        val dx = if (moved == null) 0 else moved.bounds.centerX() - seen.bounds.centerX()
        val dy = if (moved == null) 0 else moved.bounds.centerY() - seen.bounds.centerY()
        val target = now.at(x + dx, y + dy)
        // A check in code, so a model that forgets to ask still cannot send, pay or delete on its own.
        if (target != null && target.label.length <= 40 && risky.containsMatchIn(target.label)) {
            if (!approved) {
                ask("Tap “${target.label}”?")
                lastCommand = SystemClock.uptimeMillis()
                // Answering closed the keyboard, so find the button again.
                return if (approved) tap(x, y) else NOT_APPROVED
            }
            approved = false
        }
        lastTap = SystemClock.uptimeMillis()
        val px = (x + dx).toFloat()
        val py = (y + dy).toFloat()
        return gesture(px, py, px, py, 50)
    }

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): String? {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms)
        val done = CompletableFuture<Boolean>()
        lastGesture = Long.MAX_VALUE
        val sent = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
            override fun onCompleted(gesture: GestureDescription?) { done.complete(true) }
            override fun onCancelled(gesture: GestureDescription?) { done.complete(false) }
        }, null)
        val worked = sent && done.get(ms + 3_000, TimeUnit.MILLISECONDS)
        lastGesture = SystemClock.uptimeMillis()
        return if (worked) null else "Android cancelled that touch"
    }

    private fun global(action: Int) = if (performGlobalAction(action)) null else "Android refused that"

    /** Right after a tap the old field still has the input, so wait for the new one to take over. */
    private fun withField(use: (InputMethod.AccessibilityInputConnection) -> String?): String? {
        repeat(30) {
            val method = inputMethod
            val connection = method?.currentInputConnection
            val switched = lastInputStart >= lastTap || SystemClock.uptimeMillis() - lastTap > 400
            if (method != null && method.currentInputStarted && connection != null && switched) {
                return use(connection)
            }
            Thread.sleep(50)
        }
        return "no text field is focused, tap one first"
    }

    private fun pressEnter(connection: InputMethod.AccessibilityInputConnection): String? {
        val options = inputMethod?.currentInputEditorInfo?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        if (action == EditorInfo.IME_ACTION_SEND) {
            if (!approved) ask("Send this message?")
            if (!approved) return NOT_APPROVED
            approved = false
        }
        if (action > EditorInfo.IME_ACTION_NONE && options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) {
            connection.performEditorAction(action)
        } else {
            val now = SystemClock.uptimeMillis()
            connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
            connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
        }
        return null
    }

    override val apps get() = installedApps().keys.sorted()

    private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun installedApps() =
        packageManager.queryIntentActivities(launcher(), 0).associateBy { it.loadLabel(packageManager).toString() }

    private fun open(name: String): String? {
        val apps = installedApps()
        val match = apps.entries.firstOrNull { it.key.equals(name, true) }
            ?: apps.entries.firstOrNull { it.key.contains(name, true) || name.contains(it.key, true) }
            ?: return "no app called $name. Installed: ${apps.keys.sorted().joinToString(", ")}"
        val info = match.value.activityInfo
        startActivity(launcher().setClassName(info.packageName, info.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        return null
    }

    // --- Asking the user

    override fun ask(question: String): String {
        val answer = SynchronousQueue<String>()
        mainExecutor.execute { showQuestion(question) { answer.offer(it, 1, TimeUnit.SECONDS) } }
        val reply = try {
            answer.take()
        } finally {
            mainExecutor.execute { this.question?.let(windows::removeView); this.question = null; onAnswer = null }
        }
        approved = reply == getString(R.string.yes) && risky.containsMatchIn(question)
        return reply
    }

    override fun show(status: String) = mainExecutor.execute { setStatus(status) }

    @SuppressLint("InflateParams")
    private fun showQuestion(text: String, onAnswer: (String) -> Unit) {
        this.onAnswer = { onAnswer(plainAnswer(it)) }
        val view = LayoutInflater.from(themed()).inflate(R.layout.question, null)
        view.findViewById<TextView>(R.id.question).text = text
        val input = view.findViewById<EditText>(R.id.answer)
        view.findViewById<Button>(R.id.yes).setOnClickListener { onAnswer(getString(R.string.yes)) }
        view.findViewById<Button>(R.id.no).setOnClickListener { onAnswer(getString(R.string.no)) }
        view.findViewById<Button>(R.id.reply).setOnClickListener {
            if (input.text.isNotBlank()) onAnswer(plainAnswer(input.text.toString()))
        }
        windows.addView(view, overlay(WindowManager.LayoutParams.WRAP_CONTENT, 0).apply { gravity = Gravity.CENTER })
        question = view
        if (spoken) voice.speak(text) { if (this.onAnswer != null) talk() }
    }

    /** Sits on the status bar, so it covers no part of any app. */
    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun showStrip() {
        val view = LayoutInflater.from(themed()).inflate(R.layout.strip, null)
        view.findViewById<Button>(R.id.stop).setOnClickListener { stop() }
        view.findViewById<Button>(R.id.talk).setOnClickListener { talk() }
        view.setOnTouchListener { _, event ->
            // A touch anywhere else that is not ours means the user wants the phone back.
            val ours = SystemClock.uptimeMillis() < lastGesture.let { if (it == Long.MAX_VALUE) it else it + 150 }
            if (event.action == MotionEvent.ACTION_OUTSIDE && question == null && !ours) stop()
            false
        }
        val bar = windows.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val height = max(bar, (40 * resources.displayMetrics.density).roundToInt())
        windows.addView(view, overlay(height,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
        ).apply {
            gravity = Gravity.TOP
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        })
        strip = view
    }

    private fun themed() = ContextThemeWrapper(this, R.style.App)

    private fun overlay(height: Int, flags: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT,
    ).apply { fitInsetsTypes = 0 }
}
