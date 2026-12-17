package dev.miniskye.gemma

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

private const val PORT = 8088
private const val MAX_BODY = 8 * 1024 * 1024

/** The most image detail the phone files of Gemma 4 allow. */
private const val VISUAL_TOKENS = 280

/**
 * Runs a Gemma file on the phone and answers streaming POST /v1/chat/completions on this phone only.
 * shortcut: no key, so other apps on the phone could use the model too. It has no tools and keeps nothing.
 */
class ModelService : Service() {
    companion object {
        private var status = "Starting"
        var onStatus: ((String) -> Unit)? = null
            set(value) {
                field = value
                value?.invoke(status)
            }
    }

    private var server: ServerSocket? = null
    private var engine: Engine? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = NotificationChannel("model", "Model", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        startForeground(1, Notification.Builder(this, "model").setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle("Gemma is ready for MiniSkye").build())
        if (server == null) {
            server = ServerSocket(PORT, 4, InetAddress.getLoopbackAddress())
            thread { run() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        server?.close()
        engine?.close()
        super.onDestroy()
    }

    private fun show(text: String) {
        status = text
        Log.i("Gemma", text)
        onStatus?.invoke(text)
    }

    @OptIn(ExperimentalApi::class)
    private fun run() {
        val folder = getExternalFilesDir(null)!!
        val file = folder.listFiles { f -> f.name.endsWith(".litertlm") }?.firstOrNull()
            ?: return show("Copy a .litertlm model to\n${folder.path}\nand open this app again.")
        show("Loading ${file.name}")
        ExperimentalFlags.visualTokenBudget = VISUAL_TOKENS
        val started = SystemClock.elapsedRealtime()
        engine = load(file) ?: return
        show("${file.name} is ready after ${(SystemClock.elapsedRealtime() - started) / 1000} s.\n\n" +
            "In MiniSkye, choose an open model and use\nServer: http://localhost:$PORT/v1\nModel name: gemma")
        while (true) {
            val socket = runCatching { server!!.accept() }.getOrNull() ?: return
            runCatching { socket.use(::answer) }.onFailure { Log.w("Gemma", "request failed", it) }
        }
    }

    /** The graphics chip is several times faster, but emulators and some phones cannot use it. */
    private fun load(file: File): Engine? {
        for (backend in listOf(Backend.GPU(), Backend.CPU())) {
            try {
                val config = EngineConfig(file.path, backend, visionBackend = backend, maxNumTokens = 8192, cacheDir = cacheDir.path)
                return Engine(config).also { it.initialize(); Log.i("Gemma", "using ${backend.javaClass.simpleName}") }
            } catch (error: Exception) {
                Log.w("Gemma", "cannot use ${backend.javaClass.simpleName}", error)
                show("Could not load the model: ${error.message}")
            }
        }
        return null
    }

    private fun answer(socket: Socket) {
        val out = socket.getOutputStream()
        val body = readBody(socket.getInputStream()) ?: return out.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray())
        var system = ""
        val parts = mutableListOf<Content>()
        val messages = JSONObject(body).getJSONArray("messages")
        for (i in 0 until messages.length()) {
            val message = messages.getJSONObject(i)
            val content = message.get("content")
            val items = content as? JSONArray ?: JSONArray().put(JSONObject().put("type", "text").put("text", content))
            for (j in 0 until items.length()) {
                val item = items.getJSONObject(j)
                when {
                    item.getString("type") == "image_url" -> parts += Content.ImageBytes(
                        Base64.decode(item.getJSONObject("image_url").getString("url").substringAfter("base64,"), Base64.DEFAULT))
                    message.getString("role") == "system" -> system += item.getString("text")
                    else -> parts += Content.Text(item.getString("text"))
                }
            }
        }
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
        fun send(event: JSONObject) {
            out.write("data: $event\n\n".toByteArray())
            out.flush()
        }
        val started = SystemClock.elapsedRealtime()
        var first = 0L
        val config = ConversationConfig(systemInstruction = Contents.of(system), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0))
        engine!!.createConversation(config).use { conversation ->
            val done = CompletableFuture<Throwable?>()
            conversation.sendMessageAsync(Contents.of(parts), object : MessageCallback {
                override fun onMessage(message: Message) {
                    if (first == 0L) first = SystemClock.elapsedRealtime() - started
                    val delta = JSONObject().put("content", message.toString())
                    runCatching { send(JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", delta)))) }
                        .onFailure { conversation.cancelProcess() } // MiniSkye hung up
                }

                override fun onDone() { done.complete(null) }
                override fun onError(throwable: Throwable) { done.complete(throwable) }
            })
            done.get()?.let { send(JSONObject().put("error", JSONObject().put("message", it.message ?: "the model failed"))) }
        }
        out.write("data: [DONE]\n\n".toByteArray())
        Log.i("Gemma", "first text $first ms, total ${SystemClock.elapsedRealtime() - started} ms")
    }

    /** Just enough HTTP for MiniSkye's own client. */
    private fun readBody(input: InputStream): String? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0 || head.length > 16_384) return null
            head.append(byte.toChar())
        }
        val length = Regex("(?i)content-length: *(\\d{1,9})").find(head)?.groupValues?.get(1)?.toInt() ?: return null
        if (length > MAX_BODY || !head.startsWith("POST /v1/chat/completions ")) return null
        return String(input.readNBytes(length))
    }
}
