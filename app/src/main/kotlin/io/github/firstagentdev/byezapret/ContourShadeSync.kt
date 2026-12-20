package io.github.firstagentdev.byezapret

/**
 * Same-app broadcast protocol that syncs the shared shade across the main, `:engine`
 * and TG contours (see ContourShade.kt for the renderer/state side). Lives in its own
 * Android-free file so the JVM diagnostic harness can compile the R4-01 channel
 * contract closure without platform types.
 */
internal object ContourShadeSync {
    const val ACTION = "io.github.firstagentdev.byezapret.action.SHADE_SYNC"
    const val EXTRA_CONTOUR = "shade.contour"
    const val EXTRA_LINE = "shade.line"
    const val EXTRA_GONE = "shade.gone"
    const val EXTRA_RENDERER = "shade.renderer"
    const val EXTRA_NOTIFICATION = "shade.notification"
    const val EXTRA_REQUEST = "shade.request"
    const val ENGINE_NAME = "ENGINE"
    const val VPN_NAME = "VPN"
    const val TG_NAME = "TG"

    /** Suffix of the signature-level permission gating the SHADE_SYNC channel (R4-01). */
    const val PERMISSION_SUFFIX = ".permission.SHADE_SYNC"

    /**
     * Signature-level permission required on BOTH ends of the SHADE_SYNC channel: every
     * `sendBroadcast(intent, permission)` sender and every `registerReceiver(..., permission,
     * ...)` registration uses this exact value (R4-01). Pre-33 context receivers are exported
     * by default, so a signature permission is the only sender authentication available;
     * 33+ keeps `RECEIVER_NOT_EXPORTED` on top. Manifest declares the same name via
     * `${applicationId}` + [PERMISSION_SUFFIX].
     */
    fun permissionFor(packageName: String): String = packageName + PERMISSION_SUFFIX
}
