package io.github.firstagentdev.byezapret

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** Main screen and explicit, loopback-only SOCKS proxy controls. */
class MainActivity : Activity() {
    private var proxyServer: Socks5ProxyServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.app_name)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.start_proxy_button).setOnClickListener { startProxy() }
        findViewById<Button>(R.id.stop_proxy_button).setOnClickListener { stopProxy() }
        findViewById<Button>(R.id.import_strategy_button).setOnClickListener { validateStrategy() }
    }

    private fun startProxy() {
        if (proxyServer != null) return
        try {
            // MUTATION TEST: bypass listener startup from the real UI caller.
            proxyServer = null
            findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_running)
        } catch (_: IOException) {
            findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
        }
    }

    private fun stopProxy() {
        proxyServer?.close()
        proxyServer = null
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopped)
    }

    private fun validateStrategy() {
        val input = findViewById<EditText>(R.id.strategy_json_input).text.toString().trim()
        val errorView = findViewById<TextView>(R.id.validation_error)
        try {
            // Strategy configuration is structured JSON. Keep the last-good selection untouched
            // unless the complete input parses as a JSON object.
            JSONObject(input)
            errorView.setText(R.string.validation_error_empty)
        } catch (_: JSONException) {
            errorView.setText(R.string.invalid_strategy_format)
        }
    }

    override fun onDestroy() {
        stopProxy()
        super.onDestroy()
    }
}
