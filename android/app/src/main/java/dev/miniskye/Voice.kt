package dev.miniskye

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

private val yes = Regex("(yes|yeah|yep|sure|ok|okay|do it|send it|go ahead)( please)?", RegexOption.IGNORE_CASE)
private val no = Regex("(no|nope|don['’]t|do not|cancel)( thanks| thank you)?", RegexOption.IGNORE_CASE)

/** "Yes, but change the name" is an answer and not an approval, so only a bare yes counts. */
fun plainAnswer(words: String): String {
    val bare = words.trim().trimEnd('.', '!', ',')
    return if (yes.matches(bare)) "Yes" else if (no.matches(bare)) "No" else words.trim()
}

/** Ears and mouth, using the phone's own speech services. Call it on the main thread. */
class Voice(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null
    private var speaker: TextToSpeech? = null
    private var afterSpeaking: (() -> Unit)? = null

    /** True from the moment the phone really hears until it stops. */
    var hearing = false
        private set

    /** Gets how loud it is, in dB, while the phone hears. */
    var onLevel: ((Float) -> Unit)? = null

    /** [onReady] comes once the phone really hears. [onWords] gets every guess, with true for the final one. */
    fun listen(onReady: () -> Unit, onFail: (String) -> Unit, onWords: (String, Boolean) -> Unit) {
        quiet()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return onFail("This phone has no speech recognition.")
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onPartialResults(results: Bundle) = words(results)?.let { onWords(it, false) } ?: Unit
                override fun onResults(results: Bundle) {
                    quiet()
                    words(results)?.let { onWords(it, true) } ?: onFail("I did not hear anything.")
                }

                override fun onError(error: Int) {
                    quiet()
                    onFail(when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone for MiniSkye first."
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I did not hear anything."
                        else -> "Speech recognition failed (error $error)."
                    })
                }

                override fun onReadyForSpeech(params: Bundle?) {
                    hearing = true
                    onReady()
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(level: Float) { onLevel?.invoke(level) }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(type: Int, params: Bundle?) = Unit
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
        }
    }

    private fun words(results: Bundle) =
        results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun speak(text: String, then: (() -> Unit)? = null) {
        quiet()
        afterSpeaking = then
        val ready = speaker
        if (ready != null) ready.speak(text, TextToSpeech.QUEUE_FLUSH, null, "miniskye") else {
            speaker = TextToSpeech(context) { status ->
                if (status != TextToSpeech.SUCCESS) finishedSpeaking() else
                    speaker?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "miniskye")
            }.apply {
                setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) = finishedSpeaking()
                    @Deprecated("Deprecated in Java") override fun onError(id: String?) = finishedSpeaking()
                })
            }
        }
    }

    private fun finishedSpeaking() = context.mainExecutor.execute {
        afterSpeaking?.invoke()
        afterSpeaking = null
    }

    /** Stops listening and speaking. */
    fun quiet() {
        hearing = false
        afterSpeaking = null
        speaker?.stop()
        recognizer?.destroy()
        recognizer = null
    }

    fun close() {
        quiet()
        speaker?.shutdown()
        speaker = null
    }
}
