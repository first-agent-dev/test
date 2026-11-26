package io.github.firstagentdev.byezapret

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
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
        findViewById<Button>(R.id.import_strategy_button).setOnClickListener { previewStrategy() }
    }

    private fun startProxy() {
        if (proxyServer != null) return
        try {
            proxyServer = Socks5ProxyServer().also { it.start() }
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

    /** Parse and preview only. A profile cannot replace last-good before Q25 native validation. */
    private fun previewStrategy() {
        val input = findViewById<EditText>(R.id.strategy_json_input).text.toString()
        val errorView = findViewById<TextView>(R.id.validation_error)
        when (val result = ByedpiCliImporter.parse(input)) {
            is ImportResult.Rejected -> {
                errorView.text = getString(R.string.strategy_rejected, result.message)
            }
            is ImportResult.Accepted -> {
                findViewById<TextView>(R.id.strategy_preview_label).text = result.preset.summary()
                val notices = result.preset.warnings.toMutableList()
                if (result.preset.requiredCapabilities.isNotEmpty()) {
                    notices += getString(R.string.capability_check_pending)
                }
                notices += getString(R.string.native_validation_pending)
                errorView.text = notices.joinToString("\n")
            }
        }
    }

    override fun onDestroy() {
        stopProxy()
        super.onDestroy()
    }
}
