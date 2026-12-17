package dev.miniskye

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

private class Preset(val name: String, val server: String, val model: String) {
    override fun toString() = name
}

private val presets = listOf(
    Preset("Claude or Codex login on my computer", "http://192.168.1.2:8765/v1", "claude-opus-5-5"),
    Preset("Claude API key", "https://api.anthropic.com/v1", "claude-opus-5-5"),
    Preset("OpenAI API key", "https://api.openai.com/v1", "gpt-6.1-terra"),
    Preset("Open model (Ollama, vLLM, LM Studio)", "http://192.168.1.2:11434/v1", "qwen3-vl"),
    Preset("Gemma on this phone", "http://localhost:8088/v1", "gemma"),
)

class MainActivity : Activity() {
    /** Reasons for the floating button to open this screen. */
    companion object {
        const val SET_UP = "dev.miniskye.SET_UP"
        const val TALK = "dev.miniskye.TALK"
    }

    // shortcut: the key sits in app-private storage with backup off, move it to the Keystore before shipping widely
    private val saved by lazy { settings() }
    private val task by lazy { findViewById<EditText>(R.id.task) }
    private val log by lazy { findViewById<TextView>(R.id.log) }
    private val fields by lazy {
        mapOf("server" to R.id.server, "key" to R.id.key, "model" to R.id.model).mapValues { findViewById<EditText>(it.value) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.main)
        fields.forEach { (name, field) -> field.setText(saved.getString(name, "")) }

        val spinner = findViewById<Spinner>(R.id.preset)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, presets)
        val current = saved.getInt("preset", -1)
        spinner.setSelection(current.coerceAtLeast(0), false)
        if (current < 0) apply(0)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position != saved.getInt("preset", -1)) apply(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        findViewById<Button>(R.id.enable).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.start).setOnClickListener { startOrStop() }
        findViewById<Button>(R.id.talk).setOnClickListener { talk() }
        val floating = findViewById<Switch>(R.id.floating)
        floating.isChecked = saved.getBoolean("floating", true)
        floating.setOnCheckedChangeListener { _, on ->
            saved.edit().putBoolean("floating", on).apply()
            PhoneService.instance?.refresh()
        }
        if (state == null) onNewIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.action) {
            SET_UP -> ready()
            // Any app can send this, so it may only ask for the permission. Never start to listen here.
            TALK -> if (!mayListen()) askToListen()
        }
    }

    private fun apply(position: Int) {
        // The key is cleared too, so one service's key is never sent to another.
        fields.getValue("server").setText(presets[position].server)
        fields.getValue("model").setText(presets[position].model)
        fields.getValue("key").setText("")
        saved.edit().putInt("preset", position).apply()
        save()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        PhoneService.onChange = ::refresh
    }

    override fun onPause() {
        save()
        PhoneService.onChange = null
        super.onPause()
    }

    private fun save() = saved.edit().apply {
        fields.forEach { (name, field) -> putString(name, field.text.toString().trim()) }
    }.apply()

    private fun refresh() {
        val phone = PhoneService.instance
        findViewById<View>(R.id.enable).visibility = if (phone == null) View.VISIBLE else View.GONE
        findViewById<Button>(R.id.start).setText(if (phone?.running == true) R.string.stop else R.string.start)
        if (phone != null) log.text = phone.status
    }

    private fun talk() {
        val phone = PhoneService.instance ?: return startOrStop()
        if (!mayListen()) return askToListen()
        if (ready()) phone.talk(task::setText)
    }

    private fun mayListen() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askToListen() = requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 0)

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) talk()
    }

    /** Saves the model, and points out what is wrong with it. */
    private fun ready(): Boolean {
        save()
        val server = fields.getValue("server")
        val model = fields.getValue("model")
        if (!isSafeServer(saved.getString("server", "")!!)) server.error = "Use https, or http on your own network"
        else if (model.text.isBlank()) model.error = "Type a model name"
        else return true
        return false
    }

    private fun startOrStop() {
        val phone = PhoneService.instance
        when {
            phone == null -> log.text = "First turn on MiniSkye in Accessibility."
            phone.running -> phone.stop()
            task.text.isBlank() -> task.error = "Type a task"
            ready() -> phone.start(task.text.toString().trim(), spoken = false)
        }
    }
}
