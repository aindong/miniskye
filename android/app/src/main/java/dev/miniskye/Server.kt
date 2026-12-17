package dev.miniskye

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

private const val OCTET = "(25[0-5]|2[0-4]\\d|1?\\d?\\d)"
private val privateHost = Regex(
    "[a-zA-Z][\\w-]*(\\.local)?|127(\\.$OCTET){3}|10(\\.$OCTET){3}|192\\.168(\\.$OCTET){2}" +
        "|172\\.(1[6-9]|2\\d|3[01])(\\.$OCTET){2}|100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])(\\.$OCTET){2}",
)

/** The key and the screen travel to this address, so plain http is only allowed on a private network. */
fun isSafeServer(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    val host = uri.host ?: return false
    return uri.scheme == "https" || (uri.scheme == "http" && privateHost.matches(host))
}

/** A model behind either Anthropic's Messages API or any server with /chat/completions. */
class Server(private val address: String, private val key: String, private val model: String) {
    @Volatile private var connection: HttpURLConnection? = null

    fun cancel() = connection?.disconnect()

    /** Streams the reply to [onText] as it is written. */
    fun ask(system: String, text: String, jpegBase64: String, onText: (String) -> Unit) {
        val claude = URI(address).host == "api.anthropic.com"
        val http = URL(address.trimEnd('/') + if (claude) "/messages" else "/chat/completions")
            .openConnection() as HttpURLConnection
        connection = http
        try {
            http.requestMethod = "POST"
            http.instanceFollowRedirects = false // a redirect could carry the key to another host
            http.connectTimeout = 10_000
            http.readTimeout = 60_000
            http.doOutput = true
            http.setRequestProperty("Content-Type", "application/json")
            if (claude) {
                http.setRequestProperty("x-api-key", key)
                http.setRequestProperty("anthropic-version", "2026-10-21")
            } else if (key.isNotEmpty()) {
                http.setRequestProperty("Authorization", "Bearer $key")
            }
            val body = if (claude) claudeBody(system, text, jpegBase64) else chatBody(system, text, jpegBase64)
            http.outputStream.use { it.write(body.toString().toByteArray()) }
            if (http.responseCode != 200) {
                val error = http.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw ServerError(http.responseCode, errorMessage(error) ?: "The server answered ${http.responseCode}.")
            }
            http.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    errorMessage(data)?.let { throw ServerError(502, it) }
                    val event = JSONObject(data)
                    val delta = if (claude) event.optJSONObject("delta") else
                        event.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                    if (delta?.optString("stop_reason") == "refusal") throw ServerError(400, "The model declined this task.")
                    val piece = delta?.opt(if (claude) "text" else "content") as? String
                    if (!piece.isNullOrEmpty()) onText(piece)
                }
            }
        } finally {
            http.disconnect() // the connection pool still keeps sockets that were read to the end
        }
    }

    private fun claudeBody(system: String, text: String, jpeg: String) = JSONObject()
        .put("model", model).put("max_tokens", 8192).put("stream", true).put("system", system)
        .put("output_config", JSONObject().put("effort", "low"))
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
            .put(JSONObject().put("type", "image").put("source", JSONObject()
                .put("type", "base64").put("media_type", "image/jpeg").put("data", jpeg)))
            .put(JSONObject().put("type", "text").put("text", text)))))

    private fun chatBody(system: String, text: String, jpeg: String) = JSONObject()
        .put("model", model).put("stream", true)
        .apply { if (model.startsWith("gpt-")) put("reasoning_effort", "low") }
        .put("messages", JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", JSONArray()
                .put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$jpeg")))
                .put(JSONObject().put("type", "text").put("text", text)))))
}

class ServerError(val status: Int, message: String) : IOException(message)

private fun errorMessage(json: String): String? {
    val error = runCatching { JSONObject(json).opt("error") }.getOrNull()
    return if (error is JSONObject) error.optString("message") else error as? String
}
