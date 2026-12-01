package io.github.firstagentdev.byezapret

import org.json.JSONArray
import org.json.JSONObject

data class StoredPreset(
    val schemaVersion: Int = PresetStore.SCHEMA_VERSION,
    val engineRevision: String,
    val label: String,
    val canonicalArgv: List<String>,
    val sourceProvenance: String = "",
)

sealed interface PresetLoadResult {
    data object Empty : PresetLoadResult
    data class Valid(val preset: StoredPreset) : PresetLoadResult
    data class Invalidated(val reason: String) : PresetLoadResult
}

/**
 * Versioned, engine-revision-checked persistence codec for last-good DPI presets (INV4 / CT-I03-R2.1).
 * Never trusts raw argv without matching schemaVersion and pinned engineRevision.
 */
object PresetStore {
    const val SCHEMA_VERSION: Int = 1

    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_ENGINE_REVISION = "engineRevision"
    private const val KEY_LABEL = "label"
    private const val KEY_CANONICAL_ARGV = "canonicalArgv"
    private const val KEY_SOURCE_PROVENANCE = "sourceProvenance"

    fun encode(preset: StoredPreset): String {
        require(preset.schemaVersion == SCHEMA_VERSION) { "Unsupported schemaVersion=${preset.schemaVersion}" }
        require(preset.engineRevision.isNotBlank()) { "engineRevision must not be blank" }
        require(preset.label.isNotBlank()) { "label must not be blank" }
        require(preset.canonicalArgv.isNotEmpty() && preset.canonicalArgv.all { it.isNotEmpty() }) {
            "canonicalArgv must be non-empty"
        }
        return JSONObject()
            .put(KEY_SCHEMA_VERSION, preset.schemaVersion)
            .put(KEY_ENGINE_REVISION, preset.engineRevision)
            .put(KEY_LABEL, preset.label)
            .put(KEY_CANONICAL_ARGV, JSONArray(preset.canonicalArgv))
            .put(KEY_SOURCE_PROVENANCE, preset.sourceProvenance)
            .toString()
    }

    fun decode(
        rawJson: String?,
        expectedEngineRevision: String,
        hasLegacyUnversionedData: Boolean = false,
    ): PresetLoadResult {
        if (rawJson.isNullOrBlank()) {
            return if (hasLegacyUnversionedData) {
                PresetLoadResult.Invalidated(
                    "Сохранённый пресет устарел (нет schemaVersion/engineRevision); выполнен откат на neutral-default",
                )
            } else {
                PresetLoadResult.Empty
            }
        }

        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return PresetLoadResult.Invalidated(
                "Повреждённый JSON сохранённого пресета; выполнен откат на neutral-default",
            )
        }

        if (!root.has(KEY_SCHEMA_VERSION)) {
            return PresetLoadResult.Invalidated(
                "Отсутствует schemaVersion сохранённого пресета; выполнен откат на neutral-default",
            )
        }
        val rawSchemaVersion = root.opt(KEY_SCHEMA_VERSION)
        if (rawSchemaVersion !is Int) {
            return PresetLoadResult.Invalidated(
                "Некорректный тип schemaVersion сохранённого пресета; выполнен откат на neutral-default",
            )
        }
        val schemaVersion = rawSchemaVersion
        if (schemaVersion != SCHEMA_VERSION) {
            return PresetLoadResult.Invalidated(
                "Неподдерживаемая версия схемы пресета ($schemaVersion != $SCHEMA_VERSION); выполнен откат на neutral-default",
            )
        }

        val engineRevision = root.optString(KEY_ENGINE_REVISION, "")
        if (engineRevision != expectedEngineRevision) {
            return PresetLoadResult.Invalidated(
                "Ревизия движка пресета не совпадает ($engineRevision != $expectedEngineRevision); выполнен откат на neutral-default",
            )
        }

        val label = root.optString(KEY_LABEL, "")
        if (label.isBlank()) {
            return PresetLoadResult.Invalidated(
                "Пустой заголовок сохранённого пресета; выполнен откат на neutral-default",
            )
        }

        val argvArray = root.optJSONArray(KEY_CANONICAL_ARGV)
            ?: return PresetLoadResult.Invalidated(
                "Отсутствуют аргументы сохранённого пресета; выполнен откат на neutral-default",
            )
        if (argvArray.length() == 0) {
            return PresetLoadResult.Invalidated(
                "Пустой список аргументов сохранённого пресета; выполнен откат на neutral-default",
            )
        }

        val argv = buildList(argvArray.length()) {
            for (index in 0 until argvArray.length()) {
                val token = argvArray.optString(index, "")
                if (token.isEmpty()) {
                    return PresetLoadResult.Invalidated(
                        "Некорректный аргумент в сохранённом пресете; выполнен откат на neutral-default",
                    )
                }
                add(token)
            }
        }

        val provenance = root.optString(KEY_SOURCE_PROVENANCE, "")
        return PresetLoadResult.Valid(
            StoredPreset(
                schemaVersion = schemaVersion,
                engineRevision = engineRevision,
                label = label,
                canonicalArgv = argv,
                sourceProvenance = provenance,
            ),
        )
    }
}
