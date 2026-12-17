package dev.miniskye

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Claude keeps a picture this size as it is, so the model's pixels are the picture's pixels. */
private const val LONG_EDGE = 1248

private const val QUIET_MS = 400L
private const val MAX_SETTLE_MS = 2_000L
private const val MAX_ELEMENTS = 80
/** How Agent says that it ended without the model's "done". */
private val gaveUp = Regex("^Stopped(\\.$|, because the model| after \\d+ steps)")

private const val NOT_APPROVED = "the user did not approve that"

// shortcut: English labels only, add other languages before relying on this outside English
private val risky = Regex(
    """\b(send|pay|buy|purchase|place order|checkout|transfer|delete|remove|erase|uninstall|post|publish|call|subscribe)\b""",
    RegexOption.IGNORE_CASE,
)

/** What the user set in MiniSkye. */
fun Context.settings() = getSharedPreferences("settings", Context.MODE_PRIVATE)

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
    private var floating: Floating? = null

    /** The agent waits for an answer to this. */
    var question: String? = null
        private set
    private var onAnswer: ((String) -> Unit)? = null
    val voice by lazy { Voice(this) }

    /** The task was spoken, so speak back. */
    private var spoken = false

    @Volatile private var lastEvent = 0L
    @Volatile private var gestureStart = 0L
    @Volatile private var lastGesture = 0L
    @Volatile private var lastInputStart = 0L
    private var lastCommand = 0L

    /** Where the agent's finger went down, and whether that hit our own button. */
    @Volatile private var finger = 0f to 0f
    @Volatile private var hitOurselves = false

    private var lastTap = 0L
    private var scale = 1f
    private var elements = emptyList<Element>()
    private var lastThumbnail: IntArray? = null
    private var lastHoles = emptyList<Box>()

    /** The user said yes to a risky question, which covers the next risky tap only. */
    private var approved = false

    override fun onServiceConnected() {
        instance = this
        floating = Floating(this)
        onChange?.invoke()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            floating?.keyboardTop = getWindows().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                ?.let { Rect().also(it::getBoundsInScreen).top } ?: Int.MAX_VALUE
        }
        // Our own animations must not look like an app that is still busy.
        if (event.packageName?.toString() == packageName || event.windowId == floating?.windowId) return
        lastEvent = SystemClock.uptimeMillis()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        floating = Floating(this, floating ?: return)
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
        floating?.close()
        floating = null
        instance = null
        onChange?.invoke()
        super.onDestroy()
    }

    // --- Task lifecycle, on the main thread

    /** The saved model, or null if it still has to be set up. */
    private fun server(): Server? {
        val (address, key, model) = listOf("server", "key", "model").map { settings().getString(it, "")!! }
        return if (isSafeServer(address) && model.isNotEmpty()) Server(address, key, model) else null
    }

    /** Opens MiniSkye if there is no usable model yet. */
    fun ready() = (server() != null).also { if (!it) openApp(MainActivity.SET_UP) }

    fun openApp(action: String? = null) =
        startActivity(Intent(action, null, this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun refresh() { floating?.update() }

    fun start(task: String, spoken: Boolean) {
        if (running) return
        val server = server() ?: return openApp(MainActivity.SET_UP)
        this.spoken = spoken
        approved = false
        lastThumbnail = null
        val prompt = assets.open("prompt.txt").bufferedReader().use { it.readText() }
        val newAgent = Agent(this, server, prompt, task)
        agent = newAgent
        setStatus(task)
        val inMiniSkye = onChange != null
        worker = Thread {
            var done = false
            val result = try {
                if (inMiniSkye) run(Command("home", emptyList(), "")) // so the first picture is not MiniSkye itself
                newAgent.run().also { done = !gaveUp.containsMatchIn(it) }
            } catch (error: InterruptedException) {
                "Stopped."
            } catch (error: IOException) {
                "Could not go on: ${error.message}"
            }
            mainExecutor.execute { finish(result, done) }
        }.apply { start() }
    }

    /** Talking starts a task, steers the one that runs, or answers the open question. */
    fun talk(onWords: (String) -> Unit = {}) {
        if (!running && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return openApp(MainActivity.TALK)
        }
        setStatus(getString(R.string.wait))
        voice.listen(onReady = { setStatus(getString(R.string.listening)) }, onFail = { setStatus(it) }) { words, final ->
            setStatus(words)
            onWords(words)
            if (!final) return@listen
            when {
                question != null -> { spoken = true; answer(words) }
                !running -> start(words, spoken = true)
                words.trim().lowercase() in setOf("stop", "cancel", "stop it") -> stop()
                else -> { spoken = true; agent?.hear(words) }
            }
        }
    }

    fun stop() {
        voice.quiet()
        agent?.stop()
        worker?.interrupt()
    }

    /** A touch on an app that is not the agent's means the user wants the phone back. */
    fun touchedElsewhere() {
        val ours = SystemClock.uptimeMillis() < lastGesture.let { if (it == Long.MAX_VALUE) it else it + 150 }
        if (running && question == null && !ours) stop()
    }

    private fun finish(result: String, done: Boolean) {
        val userStopped = agent?.stopped == true
        agent = null
        worker = null
        question = null
        voice.quiet() // words for this task come too late now
        setStatus(result, done && !userStopped)
        if (spoken && !userStopped) voice.speak(result)
    }

    private fun setStatus(text: String, finished: Boolean = false) {
        status = text
        floating?.update(text, finished)
        onChange?.invoke()
    }

    // --- Eyes

    override fun look(): Phone.Screen {
        settle(QUIET_MS, MAX_SETTLE_MS)
        val full = takePicture()
        scale = LONG_EDGE.toFloat() / max(full.width, full.height)
        val width = (full.width * scale).roundToInt()
        val height = (full.height * scale).roundToInt()
        elements = elementsOnScreen(Rect(0, 0, full.width, full.height))
        val small = Bitmap.createScaledBitmap(full, width, height, true)
        val jpeg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }

        // The clock and our own button would always differ.
        val thumbnail = IntArray(64 * 128)
        Bitmap.createScaledBitmap(small, 64, 128, true).getPixels(thumbnail, 0, 64, 0, 0, 64, 128)
        val holes = onMain { floating?.boxes() }.orEmpty().map {
            Box(it.left * 64 / full.width, it.top * 128 / full.height, it.right * 64 / full.width, it.bottom * 128 / full.height).grow(2)
        } + Box(0, 0, 64, 8)
        val same = lastThumbnail?.let { sameOutside(holes + lastHoles, it, thumbnail, 64) } == true
        lastThumbnail = thumbnail
        lastHoles = holes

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
            command.numbers.take(4).map { (it / scale).roundToInt().toFloat() } // a fifth number is a time
        }
        val size = windows.currentWindowMetrics.bounds
        if (command.name != "wait" && n.chunked(2).any { (x, y) -> x >= size.width() || y >= size.height() }) {
            return "that point is outside the picture"
        }
        return when (command.name) {
            "tap" -> tap(n[0].toInt(), n[1].toInt())
            "hold" -> gesture(n[0], n[1], n[0], n[1], 700)
            "swipe" -> gesture(n[0], n[1], n[2], n[3], (command.numbers.getOrNull(4)?.coerceAtLeast(40) ?: 250).toLong())
            "type" -> withField { it.commitText(command.text, 1, null); null }
            "clear" -> withField { it.deleteSurroundingText(100_000, 100_000); null }
            "enter" -> withField { pressEnter(it) }
            "back" -> global(GLOBAL_ACTION_BACK)
            "home" -> global(GLOBAL_ACTION_HOME)
            "open" -> openInstalled(command.text)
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
        val now = elementsOnScreen(windows.currentWindowMetrics.bounds)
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
        // Android cancels the user's touch when we send one, so keep still while they use our button.
        val patience = SystemClock.uptimeMillis() + 5_000
        while (onMain { floating?.inUse } == true && SystemClock.uptimeMillis() < patience) Thread.sleep(30)
        val moved = onMain {
            val moved = floating?.makeWay(x1.roundToInt(), y1.roundToInt())
            floating?.mark(x1, y1, x2, y2, ms)
            moved
        }
        // The system needs a few frames to learn that the button no longer takes touches there.
        if (moved == true) Thread.sleep(60)
        finger = x1 to y1
        repeat(10) {
            hitOurselves = false
            val worked = touch(x1, y1, x2, y2, ms)
            if (!hitOurselves) return if (worked) null else "Android cancelled that touch"
            Thread.sleep(40)
        }
        return "MiniSkye's own button was in the way"
    }

    private fun touch(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms)
        val done = CompletableFuture<Boolean>()
        gestureStart = SystemClock.uptimeMillis()
        lastGesture = Long.MAX_VALUE
        val sent = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
            override fun onCompleted(gesture: GestureDescription?) { done.complete(true) }
            override fun onCancelled(gesture: GestureDescription?) { done.complete(false) }
        }, null)
        val worked = sent && done.get(ms + 3_000, TimeUnit.MILLISECONDS)
        lastGesture = SystemClock.uptimeMillis()
        return worked
    }

    /** The agent must never press our own buttons. A touch that started at [time] and is its own is tried again. */
    fun isOwnTouch(x: Float, y: Float, time: Long): Boolean {
        val own = time in gestureStart..lastGesture && abs(x - finger.first) < 2 && abs(y - finger.second) < 2
        if (own) hitOurselves = true
        return own
    }

    private fun <T> onMain(block: () -> T): T = CompletableFuture.supplyAsync(block, mainExecutor).get()

    private fun global(action: Int) = if (performGlobalAction(action)) null else "Android refused that"

    /** Right after a tap the old field still has the input, so wait for the new one to take over. */
    private fun withField(use: (InputMethod.AccessibilityInputConnection) -> String?): String? {
        repeat(30) {
            val method = inputMethod
            val connection = method?.currentInputConnection
            val switched = lastInputStart >= lastTap || SystemClock.uptimeMillis() - lastTap > 400
            val inApp = method?.currentInputEditorInfo?.packageName != packageName // and not in our own card
            if (method != null && method.currentInputStarted && connection != null && switched && inApp) {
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

    // --- Asking the user

    override fun ask(question: String): String {
        val answer = CompletableFuture<String>()
        mainExecutor.execute { showQuestion(question, answer::complete) }
        val reply = try {
            answer.get()
        } finally {
            mainExecutor.execute { showQuestion(null) {} }
        }
        approved = reply == getString(R.string.yes) && risky.containsMatchIn(question)
        return reply
    }

    override fun show(status: String) = mainExecutor.execute { setStatus(status) }

    private fun showQuestion(text: String?, onAnswer: (String) -> Unit) {
        question = text
        this.onAnswer = onAnswer
        refresh()
        if (spoken && text != null) voice.speak(text) { if (question == text) talk() }
    }

    fun answer(words: String) { onAnswer?.invoke(plainAnswer(words)) }
}
