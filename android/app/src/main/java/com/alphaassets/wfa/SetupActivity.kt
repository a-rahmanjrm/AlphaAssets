package com.alphaassets.wfa

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Asks for the server address, checks that it answers, then opens the app. */
class SetupActivity : AppCompatActivity() {
    private lateinit var urlField: EditText
    private lateinit var status: TextView
    private lateinit var connect: Button
    private lateinit var saveAnyway: Button
    private var unreachableUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        padForSystemBars(findViewById(R.id.root))

        urlField = findViewById(R.id.url)
        status = findViewById(R.id.status)
        connect = findViewById(R.id.connect)
        saveAnyway = findViewById(R.id.save_anyway)

        ServerPrefs.get(this)?.let { urlField.setText(it) }
        connect.setOnClickListener { check() }
        urlField.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) { check(); true } else false
        }
        saveAnyway.setOnClickListener { unreachableUrl?.let(::save) }
    }

    private fun check() {
        val url = ServerPrefs.normalize(urlField.text.toString())
        if (url == null) {
            showStatus(getString(R.string.setup_invalid))
            return
        }
        showStatus(getString(R.string.setup_checking))
        saveAnyway.visibility = View.GONE
        connect.isEnabled = false

        thread {
            val reachable = runCatching {
                val conn = URL("$url/login").openConnection() as HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 6000
                conn.instanceFollowRedirects = false
                try { conn.responseCode in 200..399 } finally { conn.disconnect() }
            }.getOrDefault(false)

            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                connect.isEnabled = true
                if (reachable) {
                    save(url)
                } else {
                    unreachableUrl = url
                    showStatus(getString(R.string.setup_failed, url))
                    saveAnyway.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun save(url: String) {
        ServerPrefs.set(this, url)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }
}

/** Keeps content clear of the status bar, navigation bar and keyboard in edge-to-edge mode. */
fun padForSystemBars(view: View) {
    ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
        v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        WindowInsetsCompat.CONSUMED
    }
}
