package io.github.firstagentdev.byezapret

import android.app.Activity
import android.os.Bundle

/** Minimal launch shell for the acceptance-first Android project bootstrap. */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.app_name)
        setContentView(R.layout.activity_main)
    }
}
