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

    /** UX-P1 (2а): добавление из буфера — новая стратегия становится первой; мусор → Rejected с message. */
    sealed interface ClipboardAdd {
        data class Added(val entries: List<StrategyPoolEntry>) : ClipboardAdd
        data class Rejected(val message: String) : ClipboardAdd
    }

    fun addFromClipboard(entries: List<StrategyPoolEntry>, clipboardText: String): ClipboardAdd =
        when (val result = ByedpiCliImporter.parse(clipboardText)) {
            is ImportResult.Rejected -> ClipboardAdd.Rejected(result.message)
            is ImportResult.Accepted -> ClipboardAdd.Added(
                listOf(
                    StrategyPoolEntry(
                        id = userStrategyId(result.preset.sourceLine),
                        name = result.preset.name,
                        sourceLine = result.preset.sourceLine,
                        provenance = "clipboard",
                    ),
                ) + entries,
            )
        }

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
