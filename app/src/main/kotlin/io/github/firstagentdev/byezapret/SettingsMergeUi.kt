package io.github.firstagentdev.byezapret

/**
 * STEP-I05-5.4 (UX-P1/L3/Q60): чистая логика слияния страниц настроек.
 * Навигация: home → settings → редакторы (Q60 — единственный вход через Settings).
 * Без Android-зависимостей — докрывается JVM-тестами.
 */
internal object SettingsMergeUi {

    enum class Screen { Home, Settings, StrategyEditor, DomainEditor }

    enum class Action { OpenSettings, OpenStrategyEditor, OpenDomainEditor, Back }

    /** Reduce-навигатор: прямые входы в разделы с home отклоняются (Q60), back из редакторов → settings. */
    fun reduce(current: Screen, action: Action): Screen = when (action) {
        Action.OpenSettings -> if (current == Screen.Home) Screen.Settings else current
        Action.OpenStrategyEditor -> if (current == Screen.Settings) Screen.StrategyEditor else current
        Action.OpenDomainEditor -> if (current == Screen.Settings) Screen.DomainEditor else current
        Action.Back -> when (current) {
            Screen.Home -> Screen.Home
            Screen.Settings -> Screen.Home
            Screen.StrategyEditor, Screen.DomainEditor -> Screen.Settings
        }
    }

    /** What one paste did to the list; [entries] is the new list, unchanged when [added] is 0. */
    data class ClipboardImport(
        val entries: List<StrategyPoolEntry>,
        val added: Int,
        val known: Int,
        val rejected: List<RejectedLine>,
    )

    /** [number] is the 1-based line of the pasted text. */
    data class RejectedLine(val number: Int, val message: String)

    /**
     * CT-I07-2.7: one strategy per line of the pasted text. Good lines go to the END of the list
     * in the pasted order (INV12.7, owner 2026-12-24: a pasted line must not move the numbers of
     * the standard ones), bad ones are reported and do not stop the rest. The number and the
     * backticks around a line are dropped: lists are copied from the app and from chats.
     */
    fun addFromClipboard(entries: List<StrategyPoolEntry>, clipboardText: String): ClipboardImport {
        val known = entries.mapTo(HashSet()) { it.sourceLine }
        val added = ArrayList<StrategyPoolEntry>()
        val rejected = ArrayList<RejectedLine>()
        var repeated = 0
        clipboardText.replace(LINE_CONTINUATION, "").lineSequence().forEachIndexed { index, raw ->
            val line = raw.replace(PASTE_DECORATION, "")
            if (line.isEmpty()) return@forEachIndexed
            when (val result = ByedpiCliImporter.parse(line)) {
                is ImportResult.Rejected -> rejected += RejectedLine(index + 1, result.message)
                is ImportResult.Accepted -> {
                    val strategy = strategyOf(result.preset)
                    if (known.add(strategy.sourceLine)) added += strategy else repeated++
                }
            }
        }
        return ClipboardImport(entries + added, added.size, repeated, rejected)
    }

    /** A standard line keeps its standard id, so its votes and journal rows stay together (INV12.2). */
    private fun strategyOf(preset: ByeDpiPreset): StrategyPoolEntry =
        StrategyPool.entries.firstOrNull { it.sourceLine == preset.sourceLine }
            ?: StrategyPoolEntry(userStrategyId(preset.sourceLine), preset.name, preset.sourceLine, "clipboard")

    /** The importer accepts a line split by a trailing backslash (CT-I05-5.1). */
    private val LINE_CONTINUATION = Regex("""\\\r?\n""")

    /** Spaces and backticks around a line, and "#3 " or "3. " in front of it. */
    private val PASTE_DECORATION = Regex("""^[\s`]*(#?\d+[.)]?\s+)?|[\s`]+$""")

    /** «Сбросить до стандартных»: стандартный список зашит в приложение (пинned StrategyPool.entries). */
    fun resetToDefaults(): List<StrategyPoolEntry> = StrategyPool.entries

    /** UX-P1: popup-стейт редактора списка. */
    sealed interface PopupState {
        object Closed : PopupState
        data class Open(val index: Int) : PopupState
    }

    data class EditorState(
        val entries: List<StrategyPoolEntry>,
        val popup: PopupState = PopupState.Closed,
    )

    fun tapRow(state: EditorState, index: Int): EditorState =
        if (index in state.entries.indices) state.copy(popup = PopupState.Open(index)) else state

    fun tapOutside(state: EditorState): EditorState = state.copy(popup = PopupState.Closed)

    fun deleteSelected(state: EditorState): EditorState = when (val popup = state.popup) {
        PopupState.Closed -> state
        is PopupState.Open -> EditorState(
            state.entries.filterIndexed { i, _ -> i != popup.index },
            PopupState.Closed,
        )
    }

    /**
     * «Изменить»: валидная строка заменяет выбранную и закрывает popup;
     * невалидная → state без изменений (popup остаётся Open = сигнал отказа для caller).
     */
    fun replaceSelected(state: EditorState, newLine: String): EditorState {
        val popup = state.popup
        if (popup !is PopupState.Open) return state
        val parsed = ByedpiCliImporter.parse(newLine) as? ImportResult.Accepted ?: return state
        return EditorState(
            state.entries.mapIndexed { i, entry ->
                if (i != popup.index || entry.sourceLine == newLine) {
                    entry
                } else {
                    // A new line is a new strategy: it must not inherit votes and history (INV12).
                    StrategyPoolEntry(userStrategyId(newLine), parsed.preset.name, newLine, "edited")
                }
            },
            PopupState.Closed,
        )
    }

    /**
     * UX-P1 (2б): решение автосейва (ревью F1 — сравнение со СВЕЖИМ store + отмена устаревшего apply).
     * Persist — изменение и нет ошибок валидации; CancelPending — откат к текущему store, пока
     * apply в полёте (иначе устаревший колбэк перепишет store и UI разойдётся); Skip — прочее.
     */
    enum class AutosaveAction { Persist, CancelPending, Skip }

    fun autosaveAction(
        draft: DomainSetSelection,
        stored: DomainSetSelection,
        hasErrors: Boolean,
        validationInFlight: Boolean,
    ): AutosaveAction = when {
        // Q62: черновик без строк групп = неинициализированное состояние
        // (восстановление view-state до первой отрисовки) — никогда не сохраняем.
        draft.groups.isEmpty() -> AutosaveAction.Skip
        hasErrors -> AutosaveAction.Skip
        draft != stored -> AutosaveAction.Persist
        validationInFlight -> AutosaveAction.CancelPending
        else -> AutosaveAction.Skip
    }
}
