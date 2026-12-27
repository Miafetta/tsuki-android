package cafe.miafetta.tsuki

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import cafe.miafetta.tsuki.StorageContract as Storage
import cafe.miafetta.tsuki.core.WidgetInstanceConfig
import cafe.miafetta.tsuki.core.WidgetTheme
import cafe.miafetta.tsuki.providers.SklandGame
import cafe.miafetta.tsuki.ui.AppUiVerification
import cafe.miafetta.tsuki.ui.semanticsNodes
import cafe.miafetta.tsuki.ui.shell
import cafe.miafetta.tsuki.ui.state.AppState
import cafe.miafetta.tsuki.ui.state.UiRole
import cafe.miafetta.tsuki.ui.state.gameOf
import cafe.miafetta.tsuki.ui.state.menuLabel
import cafe.miafetta.tsuki.ui.tag
import cafe.miafetta.tsuki.ui.texts
import cafe.miafetta.tsuki.widget.StatusWidgetProvider
import cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation

// Opt-in. Each applicable branch must persist its change, then revert it through the editor.
internal fun widgetEditorChangeVerification(runner: WidgetRenderInstrumentation, host: MainActivity): String =
    withConfiguredWidget(runner) { original ->
        val id = original.widgetId
        val results = mutableListOf<String>()
        val choice = roleChoice(runner, host, original)
        val themes = StatusWidgetProvider.themes(original.featureId)
        if (themes.size > 1) {
            val other = themes.single { it != original.theme }
            fun label(theme: WidgetTheme) = if (theme == WidgetTheme.DARK) "深色" else "浅色"
            saveChange(runner, host, id, "配色", label(other))
            check(readConfig(runner, id) == original.copy(theme = other)) { "Palette save changed the wrong fields" }
            saveChange(runner, host, id, "配色", label(original.theme))
            check(readConfig(runner, id) == original) { "Palette was not restored" }
            results += "PASS palette changed and restored"
        } else results += "SKIP palette (Endfield has one palette)"

        if (choice == null) results += "SKIP role (only one role in this game)"
        else {
            val other = choice.other
            saveChange(runner, host, id, "角色", choice.otherLabel)
            val changed = original.copy(accountId = other.accountId, characterId = other.id)
            check(changed != original && readConfig(runner, id) == changed) { "Role save did not store the selected binding" }
            saveChange(runner, host, id, "角色", choice.originalLabel)
            check(readConfig(runner, id) == original) { "Role was not restored" }
            results += "PASS role changed and restored"
        }
        val status = if (results.any { it.startsWith("PASS") }) "PASS" else "SKIP"
        "$status: ${results.joinToString("; ")}"
    }

private fun saveChange(runner: WidgetRenderInstrumentation, host: MainActivity, id: Int, row: String, value: String) {
    val result = editorResult(runner, host, id) {
        clickLabel(runner, row)
        clickMenuChoice(runner, value)
        clickLabel(runner, ApplyLabel)
    }
    check(result.resultCode == Activity.RESULT_OK) { "Saving $row returned ${result.resultCode}" }
    check(result.data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1) == id) { "Save did not return the widget id" }
}

// The original binding must still be on offer. Never save a default role in place of an unavailable binding.
internal fun editorRoles(runner: WidgetRenderInstrumentation, original: WidgetInstanceConfig): Pair<UiRole, List<UiRole>> {
    var result: Result<Pair<UiRole, List<UiRole>>>? = null
    runner.runOnMainSync {
        result = runCatching {
            val host = checkNotNull(runner.widgetEditorActivity)
            val state = ViewModelProvider(host)[AppState::class.java]
            val roles = state.roles.filter { it.game == gameOf(original.providerId) }
            val selected = checkNotNull(roles.singleOrNull {
                it.provider == original.providerId && it.accountId == original.accountId && it.id == original.characterId
            }) { "Original role is unavailable" }
            val nodes = host.semanticsNodes()
            val row = checkNotNull(nodes.singleOrNull { it.tag == "dropdown:角色" }) { "Missing role row" }
            check(selected.menuLabel(roles) in row.texts()) { "Role row did not show the original binding" }
            val palette = nodes.any { it.tag == "dropdown:配色" }
            check(palette == (StatusWidgetProvider.themes(original.featureId).size > 1)) { "Unexpected palette availability" }
            selected to roles
        }
    }
    return checkNotNull(result).getOrThrow()
}

private class RoleChoice(val other: UiRole, val originalLabel: String, val otherLabel: String)

// A missing or unreadable popup is a failure. Only the editor's own list can establish that a role is the sole option.
private fun roleChoice(runner: WidgetRenderInstrumentation, host: MainActivity, original: WidgetInstanceConfig): RoleChoice? {
    var choice: RoleChoice? = null
    val result = editorResult(runner, host, original.widgetId) {
        val (selected, roles) = editorRoles(runner, original)
        clickLabel(runner, "角色")
        Thread.sleep(700)
        runner.uiAutomation.clearCache()
        val menu = checkNotNull(AppUiVerification(runner).menuNode()) { "Role menu did not open" }
        val names = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null || !node.isVisibleToUser) return
            node.text?.toString()?.let(names::add)
            for (index in 0 until node.childCount) visit(node.getChild(index))
        }
        visit(menu)
        val selectedLabel = selected.menuLabel(roles)
        check(selectedLabel in names) { "Selected role missing from menu" }
        if (roles.size > 1) {
            val unique = roles.groupingBy { it.menuLabel(roles) }.eachCount().filterValues { it == 1 }.keys
            check(selectedLabel in unique) { "Selected role label is ambiguous" }
            val other = checkNotNull(roles.firstOrNull {
                it != selected && it.menuLabel(roles) in unique && it.menuLabel(roles) in names
            }) { "No unambiguous alternative visible in the role menu" }
            choice = RoleChoice(other, selectedLabel, other.menuLabel(roles))
        }
        runner.uiAutomation.shell("input keyevent BACK")
        Thread.sleep(600)
        clickLabel(runner, "关闭")
    }
    check(result.resultCode == Activity.RESULT_CANCELED) { "Reading the role menu returned ${result.resultCode}" }
    check(readConfig(runner, original.widgetId) == original) { "Inspecting the role menu changed the binding" }
    return choice
}

// Both write scenarios use this guard. Wait for any save already inside the provider, then verify even after an exception.
internal fun withConfiguredWidget(runner: WidgetRenderInstrumentation, test: (WidgetInstanceConfig) -> String): String {
    val ids = StatusWidgetProvider.owned(runner.targetContext)
    if (ids.isEmpty()) return "SKIP: Requires an existing configured widget (none placed)"
    var configured = false
    val original = ids.asSequence().mapNotNull { readConfig(runner, it) }.firstOrNull {
        configured = true
        it.providerId in SklandGame.providerIds
    } ?: return if (configured) "SKIP: Only diagnostic bindings are present; the regular editor cannot select them"
        else "SKIP: Requires an existing configured widget (all unconfigured)"
    check(StatusWidgetProvider.feature(runner.targetContext, original.widgetId) == original.featureId) {
        "Stored binding is incompatible with the placed widget"
    }
    val result = runCatching { test(original) }
    val recovery = runCatching {
        synchronized(runner.fixtures) {
            val current = runCatching { readConfig(runner, original.widgetId) }
            if (current.getOrNull() != original) {
                restore(runner, original)
                current.getOrThrow()
                check(result.isFailure) { "The editor left a changed binding; fallback restoration was necessary" }
            }
        }
    }
    recovery.exceptionOrNull()?.let { failure ->
        result.exceptionOrNull()?.let(failure::addSuppressed)
        throw failure
    }
    return result.getOrThrow()
}

private fun restore(runner: WidgetRenderInstrumentation, config: WidgetInstanceConfig) {
    val result = runner.targetContext.storageCall(Storage.CONFIGURE, Bundle().apply {
        putInt(Storage.WIDGET_ID, config.widgetId)
        putString(Storage.ACCOUNT_ID, config.accountId)
        putString(Storage.CHARACTER_ID, config.characterId)
        putString(Storage.PROVIDER_ID, config.providerId)
        putString(Storage.FEATURE_ID, config.featureId)
        putString(Storage.THEME, config.theme.name)
        putBoolean(Storage.SIMULATE_FAILURE, config.simulateFailure)
    })
    val restored = readConfig(runner, config.widgetId) == config
    check(!result.getBoolean(Storage.ERROR) && restored) { "Widget restoration failed; verify the binding on the test launcher" }
}
