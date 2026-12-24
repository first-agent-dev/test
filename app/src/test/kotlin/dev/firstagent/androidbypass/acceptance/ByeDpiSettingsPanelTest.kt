package dev.firstagent.androidbypass.acceptance

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I09-2 / INV12.7 (I09-2): экран «Настройки byedpi» показывает применённую стратегию ОДИН раз.
 *
 * Владелец 2026-12-24: «сейчас пишется 3 раза» и дал целевой рендер дословно:
 *   заголовок Byezapret → «#10 -d1… - применённая стратегия» → кнопка «назад» → заголовок
 *   «Настройки byedpi» → подзаголовок «Стратегии обхода:» → список #1…#26 → кнопка «Настроить» →
 *   блок выбора доменов, как он есть. «все, только эти пункты остаются в рендере.»
 *
 * Заголовок Byezapret и строка применённой стратегии живут ВНЕ этой панели (app_title,
 * next_action_status) и здесь не проверяются — они и были теми двумя, что владелец оставляет.
 */
class ByeDpiSettingsPanelTest {
    private fun appFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromAppModule = File("..", relativePath)
        if (fromAppModule.exists()) return fromAppModule
        error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    private fun panel(): String {
        val layout = appFile("app/src/main/res/layout/activity_main.xml").readText()
        val marker = layout.indexOf("android:id=\"@+id/byedpi_settings_panel\"")
        assertTrue("the settings panel is gone from the layout", marker >= 0)
        val open = layout.lastIndexOf("<LinearLayout", marker)
        // Самозакрывающийся <LinearLayout … /> глубину не меняет — иначе счётчик расходится.
        val tags = Regex("</?LinearLayout\\b[^>]*?(/?)>").findAll(layout, open)
        var depth = 0
        for (tag in tags) {
            val text = tag.value
            depth += when {
                text.startsWith("</") -> -1
                tag.groupValues[1] == "/" -> 0
                else -> 1
            }
            if (depth == 0 && text.startsWith("</")) return layout.substring(open, tag.range.last + 1)
        }
        error("unbalanced byedpi_settings_panel in activity_main.xml")
    }

    /** Exactly the items the owner listed, in his order. Nothing else may be rendered. */
    @Test
    fun thePanelShowsExactlyTheItemsTheOwnerListed() {
        val strings = appFile("app/src/main/res/values/strings.xml").readText()
        val text = panel()
        val rendered = Regex("android:text=\"@string/(\\w+)\"").findAll(text).map { it.groupValues[1] }.toList()
        val expected = listOf(
            "back_to_home",              // кнопка «назад»
            "bye_dpi_settings_title",    // заголовок «Настройки byedpi»
            "settings_strategy_section", // подзаголовок «Стратегии обхода:»
            "settings_configure",        // кнопка «Настроить»
            "settings_domain_section",   // блок выбора доменов, как он есть
            "hostlist_hint",
            "settings_configure",
        )
        assertEquals("the panel renders exactly the owner's list", expected, rendered)
        for (name in expected) {
            assertTrue("@string/$name is missing from strings.xml", "<string name=\"$name\">" in strings)
        }
    }

    /** The three duplicates the owner counted. Their ids must be gone from the layout entirely. */
    @Test
    fun theSelectedStrategyIsNotRepeatedInsideThePanel() {
        val layout = appFile("app/src/main/res/layout/activity_main.xml").readText()
        for (ghost in listOf("selected_strategy_label", "strategy_json_input", "strategy_preview_label", "validation_error")) {
            assertFalse("$ghost is still in the layout", ghost in layout)
        }
        assertTrue("the label string itself must be gone too", "selected_strategy_label" !in appFile("app/src/main/res/values/strings.xml").readText())
    }

    /** And nothing in the app may write into a view that no longer exists. */
    @Test
    fun nothingWritesIntoTheRemovedViews() {
        val source = appFile("app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt").readText()
        for (ghost in listOf("selected_strategy_label", "strategy_json_input", "strategy_preview_label", "validation_error", "committedStrategyLine", "previewInvalidatingWatcher")) {
            assertFalse("$ghost is still used by MainActivity", ghost in source)
        }
    }

    /**
     * The one status line that stays carries errors and refusals only. «Активна: #N …» was the second
     * of the three duplicates and is exactly what must not come back.
     */
    @Test
    fun theStatusLineNeverSaysWhichStrategyIsActive() {
        val source = appFile("app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt").readText()
        val status = Regex("R\\.id\\.strategy_pool_status").findAll(source).count()
        assertTrue("the status line is still the error surface", status > 0)
        assertFalse("«Активна:» must not come back", "Активна:" in source)
        assertFalse("and the anchor it was built from is gone too", "statusAnchorFor" in source)
    }

    /** The applied strategy is still visible once — the owner keeps the top line. */
    @Test
    fun theAppliedStrategyIsStillShownOnceAtTheTop() {
        val layout = appFile("app/src/main/res/layout/activity_main.xml").readText()
        val source = appFile("app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt").readText()
        assertTrue("app_title stays", "@+id/app_title" in layout)
        assertTrue("next_action_status stays", "@+id/next_action_status" in layout)
        assertTrue("and MainActivity still renders it", "R.id.next_action_status" in source)
    }
}
