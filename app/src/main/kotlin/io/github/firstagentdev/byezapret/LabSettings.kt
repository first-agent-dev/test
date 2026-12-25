package io.github.firstagentdev.byezapret

import java.io.File
import java.io.IOException
import org.json.JSONObject

/**
 * Laboratory pacing and patience, editable by the owner from Diagnostics without a rebuild (2026-12-25).
 * Seconds are kept as tenths so "1,5" and "1.5" are the same number and nothing depends on floats.
 * The relay patience of the lab is not a separate knob: it is derived from [answerMs] minus the margin,
 * so the two can never cross (see LabEngine: silence shorter than the patience would be "cancelled"
 * instead of a blamed failure).
 */
internal data class LabSettings(
    val windowLimit: Int = 10,
    val windowMs: Long = 5_000,
    val cooldownMs: Long = 2_000,
    val fastStreak: Int = 5,
    val fastThresholdMs: Long = 200,
    val answerMs: Int = 1_900,
    /** CT-I07-13.2 (INV11.23, B14): asks of one name+strategy pair in the lab, 1..3. */
    val pairAttempts: Int = 2,
    /** CT-I07-13.1 (INV9.12, B14): addresses the relay dials per connection, 1..3. */
    val dialAttempts: Int = 2,
) {
    /** Lab relay patience: always [PATIENCE_MARGIN_MS] below the lab answer timeout. */
    val patienceMs: Long get() = (answerMs - PATIENCE_MARGIN_MS).toLong()

    fun valid(): Boolean =
        windowLimit in 3..30 &&
            windowMs in 1_000..60_000 &&
            cooldownMs in 0..5_000 &&
            fastStreak in 2..10 &&
            fastThresholdMs in 50..1_000 &&
            answerMs in 1_700..3_000 &&
            pairAttempts in 1..3 &&
            dialAttempts in 1..3

    companion object {
        val DEFAULTS = LabSettings()
        const val PATIENCE_MARGIN_MS = 500

        /** "1,5", "1.5" and "2" are tenths; "1,55", signs and junk are not numbers here. */
        fun parseTenths(text: String): Int? {
            val parts = text.trim().replace(',', '.').split('.')
            if (parts.size > 2) return null
            val whole = parts[0]
            if (whole.isEmpty() || !whole.all { it.isDigit() }) return null
            val frac = if (parts.size == 2) parts[1] else ""
            if (parts.size == 2 && frac.length != 1) return null
            if (!frac.all { it.isDigit() }) return null
            val wholeValue = whole.toIntOrNull() ?: return null
            if (wholeValue > 100_000) return null
            return wholeValue * 10 + if (frac.isEmpty()) 0 else frac[0].digitToInt()
        }

        /** Seconds enter as tenths (see [parseTenths]); everything else as plain integers. Null: out of range. */
        fun fromTenths(
            windowLimit: Int,
            windowTenths: Int,
            cooldownTenths: Int,
            fastStreak: Int,
            fastThresholdMs: Int,
            answerTenths: Int,
            pairAttempts: Int = DEFAULTS.pairAttempts,
            dialAttempts: Int = DEFAULTS.dialAttempts,
        ): LabSettings? = LabSettings(
            windowLimit = windowLimit,
            windowMs = windowTenths * 100L,
            cooldownMs = cooldownTenths * 100L,
            fastStreak = fastStreak,
            fastThresholdMs = fastThresholdMs.toLong(),
            answerMs = answerTenths * 100,
            pairAttempts = pairAttempts,
            dialAttempts = dialAttempts,
        ).takeIf { it.valid() }

        fun tenthsText(tenths: Int): String = "${tenths / 10},${kotlin.math.abs(tenths % 10)}"
    }
}

/**
 * The settings as one small file, replaced atomically. The reader lives in `:lab`, so SharedPreferences
 * `apply()` visibility across processes is not relied on; a missing or corrupt file means the defaults.
 */
internal class LabSettingsStore(private val file: File) {
    @Synchronized
    fun load(): LabSettings = try {
        val json = JSONObject(file.readText())
        val settings = LabSettings(
            windowLimit = json.optInt("windowLimit", LabSettings.DEFAULTS.windowLimit),
            windowMs = json.optLong("windowMs", LabSettings.DEFAULTS.windowMs),
            cooldownMs = json.optLong("cooldownMs", LabSettings.DEFAULTS.cooldownMs),
            fastStreak = json.optInt("fastStreak", LabSettings.DEFAULTS.fastStreak),
            fastThresholdMs = json.optLong("fastThresholdMs", LabSettings.DEFAULTS.fastThresholdMs),
            answerMs = json.optInt("answerMs", LabSettings.DEFAULTS.answerMs),
            pairAttempts = json.optInt("pairAttempts", LabSettings.DEFAULTS.pairAttempts),
            dialAttempts = json.optInt("dialAttempts", LabSettings.DEFAULTS.dialAttempts),
        )
        if (settings.valid()) settings else LabSettings.DEFAULTS
    } catch (_: Exception) {
        LabSettings.DEFAULTS
    }

    @Synchronized
    fun save(settings: LabSettings): Boolean {
        if (!settings.valid()) return false
        val next = File(file.path + ".tmp")
        return try {
            next.writeText(
                JSONObject()
                    .put("windowLimit", settings.windowLimit)
                    .put("windowMs", settings.windowMs)
                    .put("cooldownMs", settings.cooldownMs)
                    .put("fastStreak", settings.fastStreak)
                    .put("fastThresholdMs", settings.fastThresholdMs)
                    .put("answerMs", settings.answerMs)
                    .put("pairAttempts", settings.pairAttempts)
                    .put("dialAttempts", settings.dialAttempts)
                    .toString(),
            )
            if (!next.renameTo(file)) throw IOException("cannot replace ${file.name}")
            true
        } catch (_: IOException) {
            next.delete() // the previous settings stay
            false
        }
    }

    companion object {
        const val FILE = "lab-settings.json"
    }
}

/**
 * CT-I07-14.1 (INV13.11, adversarial review F1): the diagnostics screen reloads its settings fields
 * from the file only while the owner has not typed since they were shown. Any unsaved edit blocks the
 * reload - a resume must never silently reset what was just typed. The snapshot is the field values
 * as a list: comparing them concatenated would let different edits collide ("1","23" vs "12","3").
 */
object SettingsReload {
    fun needed(shown: List<String>, current: List<String>): Boolean = shown.isNotEmpty() && shown == current
}

/**
 * CT-I07-16.4 (INV13.11, adversarial CZ-02): the diagnostics screen's draft tracker as a pure
 * state machine. `show` snapshots the field values as shown; `untouched` asks whether the fields
 * still hold exactly those values. The Activity feeds it snapshots from its views — the lifecycle
 * rule itself (show → resume → save) is JVM-witnessed here instead of living only in view code.
 */
internal class SettingsDraft {
    private var shown: List<String> = emptyList()

    fun show(values: List<String>) {
        shown = values
    }

    fun untouched(current: List<String>): Boolean = SettingsReload.needed(shown, current)
}
