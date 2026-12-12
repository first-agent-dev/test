package io.github.firstagentdev.byezapret

import android.app.Application

/**
 * Thin Application shell — the single creation point for [AppContainer]
 * (design doc §10 S3). STEP-I05-2.1 ships the container and pure modules only;
 * STEP-I05-2.2 installs the production orchestrator graph here (real ports).
 */
class ByeZapretApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Production graph install (AppContainer.install + real ports) lands in STEP-I05-2.2.
    }
}
