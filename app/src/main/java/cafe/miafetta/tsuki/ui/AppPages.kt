package cafe.miafetta.tsuki.ui

import cafe.miafetta.tsuki.StorageContract as Storage

import android.app.Activity
import android.os.Bundle
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.*
import cafe.miafetta.tsuki.*
import cafe.miafetta.tsuki.core.RefreshFailure
import cafe.miafetta.tsuki.providers.FakeArknightsAdapter
import cafe.miafetta.tsuki.ui.components.WidgetPreviews
import cafe.miafetta.tsuki.ui.pages.homePage
import cafe.miafetta.tsuki.ui.pages.mePage
import cafe.miafetta.tsuki.ui.pages.widgetPage
import cafe.miafetta.tsuki.ui.state.AppController
import cafe.miafetta.tsuki.ui.state.AppPage
import cafe.miafetta.tsuki.ui.state.AppRoute
import cafe.miafetta.tsuki.ui.state.ConfigSheet
import cafe.miafetta.tsuki.ui.state.Confirmation
import cafe.miafetta.tsuki.ui.state.accountNameKey
import cafe.miafetta.tsuki.ui.components.accountTitle
import top.yukonga.miuix.kmp.nav.core.*

// One preview source for every page and the editor sheet.
internal val AppController.previews get() = WidgetPreviews(previewRender, previewCache, previewVersion)

internal fun LazyListScope.appPages(visiblePage: Int, controller: AppController, activity: Activity, blur: Boolean, now: Long) {
    when (visiblePage) {
        AppPage.OVERVIEW -> appOverview(controller, now)
        AppPage.WIDGETS -> appWidgets(controller)
        AppPage.ME -> appMe(controller, activity, blur)
    }
}

private fun LazyListScope.appOverview(controller: AppController, now: Long) = with(controller) {
    val failure = state.data.failure?.takeIf { state.dataKey == selected?.key && it != RefreshFailure.RATE_LIMIT }
        ?.let { shortFailureText(it.name) }.orEmpty()
    homePage(gameRoles, selected, homeSnapshot, ::selectRole, {
        page = AppPage.ME
        addAccount()
    }, failure, previews, portraitLoad, selectedGame, state.accounts.size, onUpdateAccount = {
        page = AppPage.ME
        if (state.accounts.size == 1) addAccount(updating = state.accounts.single())
    }, now = now)
}

private fun LazyListScope.appWidgets(controller: AppController) = with(controller) {
    widgetPage(state.widgets, homeSnapshot, catalog, previews, selected?.key.orEmpty(), page == AppPage.WIDGETS,
        { catalog = it }, selectedGame, catalogSnapshots) { widget, chosenTheme, game ->
        state.error = ""
        configSheet = widget?.let { ConfigSheet.Edit(it.id, chosenTheme, it.provider == FakeArknightsAdapter.ID) }
            ?: ConfigSheet.New(chosenTheme, game = game)
    }
}

private fun LazyListScope.appMe(controller: AppController, activity: Activity, blur: Boolean) = with(controller) {
    mePage(state.accounts, state.widgets, state.busy, theme, blur,
        { changeTheme(it) },
        { changeBlur(it) },
        onAdd = { addAccount() },
        onUpdate = { addAccount(updating = it) },
        onDelete = { account ->
            val count = state.widgets.count { it.accountId == account.id }
            val name = accountTitle(account, state.accounts)
            val target = if (account.name.accountNameKey().isEmpty() && name == accountTitle(account)) "这个$name" else "“$name”"
            val title = "删除$target？"
            val summary = if (count == 0) {
                "将删除${target}的 Cred 及 ${account.roles.size} 个角色的数据，之后可以重新添加。"
            } else {
                "将删除${target}的 Cred 及 ${account.roles.size} 个角色的数据，并解除 $count 个小部件的绑定。可在桌面上重新配置这些小部件。"
            }
            confirmation = Confirmation(title, summary, Storage.LOGOUT, Bundle().apply { putString(Storage.ACCOUNT_ID, account.id) })
        }, onPrivacy = { nav.push(AppRoute.Privacy) }, onLicenses = { nav.push(AppRoute.Licenses) },
        onReminders = { nav.push(AppRoute.Reminders) },
        onSimulation = {
            state.error = ""
            configSheet = ConfigSheet.New(diagnostic = true)
        },
        onProbe = { pin(Bundle().apply { putBoolean("probe", true) }) },
        onReset = {
            confirmation = Confirmation("清空所有账号数据？", "将清除所有账号的 Cred、角色数据和小部件绑定。重新添加账号后，可在桌面上重新配置小部件。",
                Storage.RESET_ACCOUNTS, Bundle())
        },
        showTools = BuildConfig.DEBUG && activity.intent.getBooleanExtra("diagnostics", false),
        authRoleKeys = if (state.data.failure == RefreshFailure.AUTH_EXPIRED) setOf(state.dataKey) else emptySet())
}
