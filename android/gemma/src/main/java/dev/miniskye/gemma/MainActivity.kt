package dev.miniskye.gemma

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val text = TextView(this).apply { setPadding(48, 160, 48, 48); textSize = 18f }
        setContentView(text)
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        ModelService.onStatus = { status -> runOnUiThread { text.text = status } }
        startForegroundService(Intent(this, ModelService::class.java))
    }

    override fun onDestroy() {
        ModelService.onStatus = null
        super.onDestroy()
    }
}
