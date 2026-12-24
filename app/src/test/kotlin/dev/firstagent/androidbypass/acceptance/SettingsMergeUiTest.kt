package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.SettingsMergeUi
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.userStrategyId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * STEP-I05-5.4 (UX-P1 + UX-L3 + Q60): чистая логика слияния страниц настроек:
 * merge-навигация (единый вход Q60), порядок «первая позиция», popup-стейт, автосейв-решение.
 */
class SettingsMergeUiTest {
    private fun entry(id: String, line: String) =
        StrategyPoolEntry(id = id, name = "name-$id", sourceLine = line, provenance = "test")

    @Test
    fun homeOnlyOpensSettingsAndRejectsDirectSectionEntries() {
        val home = SettingsMergeUi.Screen.Home
        assertEquals(
            SettingsMergeUi.Screen.Settings,
            SettingsMergeUi.reduce(home, SettingsMergeUi.Action.OpenSettings),
        )
        // Q60: с home нет прямых входов в разделы — только через «Настройки ByeDPI»
        assertEquals(home, SettingsMergeUi.reduce(home, SettingsMergeUi.Action.OpenStrategyEditor))
        assertEquals(home, SettingsMergeUi.reduce(home, SettingsMergeUi.Action.OpenDomainEditor))
    }

    @Test
    fun editorBackReturnsToSettingsAndSettingsBackReturnsHome() {
        val settings = SettingsMergeUi.Screen.Settings
        assertEquals(SettingsMergeUi.Screen.Home, SettingsMergeUi.reduce(settings, SettingsMergeUi.Action.Back))
        assertEquals(
            settings,
            SettingsMergeUi.reduce(SettingsMergeUi.Screen.StrategyEditor, SettingsMergeUi.Action.Back),
        )
        assertEquals(
            settings,
            SettingsMergeUi.reduce(SettingsMergeUi.Screen.DomainEditor, SettingsMergeUi.Action.Back),
        )
        // редакторы открываются только из настроек
        assertEquals(
            SettingsMergeUi.Screen.StrategyEditor,
            SettingsMergeUi.reduce(settings, SettingsMergeUi.Action.OpenStrategyEditor),
        )
        assertEquals(
            SettingsMergeUi.Screen.DomainEditor,
            SettingsMergeUi.reduce(settings, SettingsMergeUi.Action.OpenDomainEditor),
        )
    }

    @Test
    fun clipboardStrategyInsertsAfterTheCurrentOnesAndRejectsGarbage() {
        val base = listOf(entry("x", "-d1"), entry("y", "-o1"))
        val clipboardLine = StrategyPool.entries.first().sourceLine
        val added = SettingsMergeUi.addFromClipboard(base, clipboardLine)
        // INV12.7 (владелец, 2026-12-24): новая стратегия встаёт ПОСЛЕ текущих, чтобы номера стандартных не съезжали
        assertEquals(listOf("-d1", "-o1", clipboardLine), added.entries.map { it.sourceLine })
        assertEquals(1, added.added)

        val bad = SettingsMergeUi.addFromClipboard(base, "мусор ; не стратегия")
        assertEquals(base, bad.entries)
        assertEquals(0, bad.added)
        assertTrue(bad.rejected.single().message.isNotEmpty())
    }

    /** CT-I07-2.7: a pasted list adds every good line and names the bad ones. */
    @Test
    fun clipboardAddsAWholeListAndReportsBadLines() {
        val base = listOf(entry("y", "-o1"))
        val standard = StrategyPool.entries.first()
        val pasted = "```\n-r3 -s1\r\n\n#7 -m9 -s2\n  `-o1`\nмусор ; тут\n3. -r3 -s1\n${standard.sourceLine}\n-s4 \\\n-s9\n```\n"
        val result = SettingsMergeUi.addFromClipboard(base, pasted)
        assertEquals(
            listOf("-o1", "-r3 -s1", "-m9 -s2", standard.sourceLine, "-s4 -s9"),
            result.entries.map { it.sourceLine },
        )
        assertEquals("a standard line keeps its id", standard.id, result.entries[3].id)
        assertEquals(userStrategyId("-r3 -s1"), result.entries[1].id)
        assertEquals("-o1 is in the list, -r3 -s1 came twice", listOf(4, 2), listOf(result.added, result.known))
        assertEquals(listOf(6), result.rejected.map { it.number })
    }

    @Test
    fun resetRestoresPinnedStandardList() {
        val added = SettingsMergeUi.addFromClipboard(
            listOf(entry("x", "-d1")),
            StrategyPool.entries.first().sourceLine,
        )
        assertEquals(2, added.entries.size)
        // reset возвращает пинned-стандарт независимо от отредактированного списка
        assertEquals(StrategyPool.entries, SettingsMergeUi.resetToDefaults())
    }

    @Test
    fun rowTapOpensPopupOutsideDismissesAndChangeDeleteApply() {
        val entries = listOf(entry("a", "-f-1"), entry("b", "-d1"), entry("c", "-o1"))
        val closed = SettingsMergeUi.EditorState(entries, SettingsMergeUi.PopupState.Closed)

        val opened = SettingsMergeUi.tapRow(closed, 1)
        assertEquals(SettingsMergeUi.PopupState.Open(1), opened.popup)

        val dismissed = SettingsMergeUi.tapOutside(opened)
        assertEquals(SettingsMergeUi.PopupState.Closed, dismissed.popup)
        assertEquals(entries, dismissed.entries)

        val deleted = SettingsMergeUi.deleteSelected(SettingsMergeUi.tapRow(closed, 2))
        assertEquals(listOf(entry("a", "-f-1"), entry("b", "-d1")), deleted.entries)
        assertEquals(SettingsMergeUi.PopupState.Closed, deleted.popup)

        val changed = SettingsMergeUi.replaceSelected(SettingsMergeUi.tapRow(closed, 0), StrategyPool.entries[2].sourceLine)
        assertEquals(StrategyPool.entries[2].sourceLine, changed.entries[0].sourceLine)
        assertEquals(entries[1], changed.entries[1])
        // INV12: another line is another strategy, so it does not keep the old id
        assertEquals(userStrategyId(StrategyPool.entries[2].sourceLine), changed.entries[0].id)
        assertEquals(entries[0], SettingsMergeUi.replaceSelected(SettingsMergeUi.tapRow(closed, 0), "-f-1").entries[0])
        assertEquals(SettingsMergeUi.PopupState.Closed, changed.popup)

        // действия при закрытом popup ничего не меняют
        assertEquals(closed, SettingsMergeUi.deleteSelected(closed))
        assertEquals(closed, SettingsMergeUi.replaceSelected(closed, "-f-1"))
    }

    @Test
    fun autosaveSkipsDraftWithEmptyGroupList() {
        // Q62: черновик без строк групп = неинициализированное состояние
        // (восстановление view-state подсовывает текст в поле раньше, чем
        // настройки отрисовались) — его нельзя сохранять поверх stored.
        val stored = DomainSetStore.selectionOf(DomainSetDefaults.groups())
        val draft = DomainSetStore.selectionOf(emptyList(), listOf("keep.example"))
        assertEquals(
            SettingsMergeUi.AutosaveAction.Skip,
            SettingsMergeUi.autosaveAction(draft = draft, stored = stored, hasErrors = false, validationInFlight = false),
        )
    }

    @Test
    fun autosaveFiresOnValidCheckboxChangeOnly() {
        val groups = DomainSetDefaults.groups()
        val stored = DomainSetStore.selectionOf(groups)
        val toggled = stored.copy(
            groups = groups.map { group ->
                if (group.id == groups.first().id) group.copy(enabled = !group.enabled) else group
            },
        )
        // изменение + валидность → автосейв
        assertEquals(
            SettingsMergeUi.AutosaveAction.Persist,
            SettingsMergeUi.autosaveAction(draft = toggled, stored = stored, hasErrors = false, validationInFlight = false),
        )
        // без изменений и без apply в полёте → не сохраняем
        assertEquals(
            SettingsMergeUi.AutosaveAction.Skip,
            SettingsMergeUi.autosaveAction(draft = stored, stored = stored, hasErrors = false, validationInFlight = false),
        )
        // изменение с ошибками валидации → не сохраняем (даже если apply в полёте)
        assertEquals(
            SettingsMergeUi.AutosaveAction.Skip,
            SettingsMergeUi.autosaveAction(draft = toggled, stored = stored, hasErrors = true, validationInFlight = true),
        )
        // F1-вектор (б): откат к текущему store, пока apply в полёте → отмена устаревшего apply
        assertEquals(
            SettingsMergeUi.AutosaveAction.CancelPending,
            SettingsMergeUi.autosaveAction(draft = stored, stored = stored, hasErrors = false, validationInFlight = true),
        )
        // новое изменение при apply в полёте → Persist (новый save сам отменит устаревший генерацией)
        assertEquals(
            SettingsMergeUi.AutosaveAction.Persist,
            SettingsMergeUi.autosaveAction(draft = toggled, stored = stored, hasErrors = false, validationInFlight = true),
        )
    }

    @Test
    fun replaceSelectedRejectsInvalidLineAndKeepsPopupOpen() {
        val entries = listOf(entry("a", "-f-1"), entry("b", "-d1"))
        val opened = SettingsMergeUi.tapRow(SettingsMergeUi.EditorState(entries), 0)
        // невалидная строка (запрещённый `;`): список не меняется, popup остаётся Open —
        // сигнал отказа для caller (promptStrategyReplace показывает ошибку)
        val rejected = SettingsMergeUi.replaceSelected(opened, "мусор ; не стратегия")
        assertEquals(entries, rejected.entries)
        assertEquals(SettingsMergeUi.PopupState.Open(0), rejected.popup)
        // закрытый popup → без изменений (действие никуда не применяется)
        val closed = SettingsMergeUi.EditorState(entries, SettingsMergeUi.PopupState.Closed)
        assertEquals(closed, SettingsMergeUi.replaceSelected(closed, "мусор ; не стратегия"))
    }
}
