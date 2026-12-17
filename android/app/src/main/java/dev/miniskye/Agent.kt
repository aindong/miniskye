package dev.miniskye

import java.io.IOException

/** What the loop needs from the phone. Coordinates are pixels in the last picture. */
interface Phone {
    class Screen(val jpegBase64: String, val width: Int, val height: Int, val elements: String, val sameAsBefore: Boolean)

    /** Names that `open` understands. */
    val apps: List<String>

    /** Waits for the screen to stop moving, then takes a picture. */
    fun look(): Screen

    /** Runs one command. Returns null if it worked, or a note for the model. */
    fun run(command: Command): String?

    /** Blocks until the user answers. */
    fun ask(question: String): String

    fun show(status: String)
}

private const val MAX_TURNS = 60
private const val MAX_REPEATS = 5

// shortcut: the log keeps the newest 8,000 characters, summarize it if tasks outgrow that
private const val MAX_LOG = 8_000

/** Look, stream commands, run each line as it arrives, repeat. */
class Agent(
    private val phone: Phone,
    private val server: Server,
    private val prompt: String,
    private val task: String,
) {
    @Volatile var stopped = false
        private set
    private val log = StringBuilder()

    /** What the user said since the last turn. While set, the current reply is out of date. */
    @Volatile private var words: String? = null

    /** The user talks while the agent works. Their words replace whatever the model is writing now. */
    @Synchronized fun hear(text: String) {
        words = listOfNotNull(words, text).joinToString(" ")
        server.cancel()
    }

    /** Returns true if there was something new. */
    @Synchronized private fun takeWords(): Boolean {
        val text = words ?: return false
        log.append("user: ").append(text).append('\n')
        words = null
        return true
    }

    fun stop() {
        stopped = true
        server.cancel()
    }

    /** Returns the outcome in words for the user. */
    fun run(): String {
        var previous = ""
        var repeats = 0
        repeat(MAX_TURNS) {
            val screen = phone.look()
            if (screen.sameAsBefore && log.isNotEmpty()) note("the screen looks the same as before these commands")
            takeWords() // said while the picture was taken
            val turn = Turn()
            askWithRetry(screen, turn)
            if (stopped) return "Stopped."
            if (takeWords()) {
                repeats = 0
                return@repeat
            }
            turn.result?.let { return it }
            if (turn.commands == 0) note("your reply had no valid command")
            repeats = if (turn.done == previous) repeats + 1 else 0
            previous = turn.done
            if (repeats == MAX_REPEATS) return "Stopped, because the model kept repeating the same step."
            if (repeats > 0) note("you sent exactly the same commands again. If the screen shows that the task is complete, reply with done. Otherwise do something different")
            log.append("-- new picture --\n")
        }
        return "Stopped after $MAX_TURNS steps without finishing."
    }

    private fun askWithRetry(screen: Phone.Screen, turn: Turn) {
        val text = "Task: $task\n\nLog:\n${log.takeLast(MAX_LOG).ifEmpty { "(nothing yet, so open the right app first)\n\nInstalled apps: ${phone.apps.joinToString(", ")}" }}\n\n" +
            "The picture is ${screen.width}x${screen.height}." +
            if (screen.elements.isEmpty()) "" else "\nElements on screen, by center:\n${screen.elements}"
        var attempt = 0
        while (!stopped) {
            try {
                server.ask(prompt, text, screen.jpegBase64, turn::onText)
                return turn.end()
            } catch (error: IOException) {
                if (stopped || words != null) return
                // Once a command has run, the screen moved on, so take a new picture instead of asking again.
                if (turn.commands > 0) return note("the connection dropped in the middle of your reply")
                val temporary = error !is ServerError || error.status == 429 || error.status >= 500
                if (!temporary || ++attempt == 3) throw error
                Thread.sleep(attempt * 1000L)
            }
        }
    }

    private fun note(text: String) {
        log.append("! ").append(text).append('\n')
    }

    private inner class Turn {
        var commands = 0
        var done = ""
        var result: String? = null
        private var touched = false
        private var skipRest = false
        private var pending = ""

        fun onText(text: String) {
            pending += text
            while ('\n' in pending) {
                val line = pending.substringBefore('\n')
                pending = pending.substringAfter('\n')
                execute(line)
            }
        }

        fun end() = execute(pending)

        private fun execute(line: String) {
            if (words != null) throw IOException("The user said something new, so the rest of this reply is out of date.")
            if (stopped || skipRest) return
            val command = parseCommand(line) ?: return
            commands++
            done += line.trim() + '\n'
            log.append(line.trim()).append('\n')
            when (command.name) {
                "say" -> phone.show(command.text)
                "ask" -> {
                    log.append("user: ").append(phone.ask(command.text)).append('\n')
                    skipRest = true
                }
                "done" -> {
                    // The model wrote this before it could see what its commands did.
                    if (touched) note("not finished yet: check the new picture before done") else result = command.text
                    skipRest = true
                }
                else -> {
                    touched = true
                    phone.run(command)?.let {
                        note(it)
                        skipRest = true // later lines assumed this one worked
                    }
                }
            }
        }
    }
}
