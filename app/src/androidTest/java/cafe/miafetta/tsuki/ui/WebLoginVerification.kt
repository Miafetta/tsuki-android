package cafe.miafetta.tsuki.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.core.content.edit
import androidx.core.view.children
import cafe.miafetta.tsuki.MainActivity
import cafe.miafetta.tsuki.StorageContract
import cafe.miafetta.tsuki.providers.SklandWebLogin.START_URL
import cafe.miafetta.tsuki.ui.state.UiPreferences
import java.io.File
import java.util.UUID

private const val PASTED = "tsuki-paste-check 0123456789"
private const val OPEN = "在森空岛网页登录"

// The production update editor over an in-memory named account. Only inline documents are loaded, never a real login.
internal fun AppUiVerification.verifyWebLogin(host: MainActivity, folder: File): String {
    val preferences = targetContext.getSharedPreferences(UiPreferences.FILE, 0)
    fun theme(value: String, activity: Activity): Activity {
        preferences.edit(commit = true) { putString(StorageContract.THEME, value) }
        return recreate(activity)
    }
    val light = theme("LIGHT", host)
    openUpdateEditor(light)
    verifyPaste(light)
    val initial = openWebLogin(light)
    checkSession(initial, null)
    capture(folder, "web-login-offline-light")
    val token = plantSession(initial)
    verifyInPageBack(light, initial)
    val recreated = recreate(light)
    val restored = awaitLogin(recreated)
    checkSession(restored, token)
    verifyLoadFailure(recreated, restored, folder)
    checkSession(restored, token)

    // Reopen as soon as the editor accepts input, without waiting for the departing session's cleanup.
    click("返回")
    awaitPane(recreated, "更新账号", settle = false)
    val reopened = openWebLogin(recreated)
    checkSession(reopened, null)
    val fresh = plantSession(reopened)
    Thread.sleep(1200)
    checkSession(reopened, fresh)
    verifyInPageBack(recreated, reopened)
    shell("input keyevent BACK")
    awaitPane(recreated, "更新账号")
    awaitWiped()
    check(credText(recreated).isEmpty()) { "Cancelling login filled the editor" }

    val dark = theme("DARK", recreated)
    awaitPane(dark, "更新账号")
    val darkView = openWebLogin(dark)
    checkSession(darkView, null)
    capture(folder, "web-login-offline-dark")
    verifyCredHandoff(dark, darkView)
    check(hostRunner.fixtures.accountRequests.get() == 0) { "Unexpected nickname lookup or account write" }
    return "PASS: offline light/dark; paste and update; in-page Back; rotation retained session; failure and retry; " +
        "immediate re-entry; synthetic Cred filled once without account calls; cookie and login-origin keys cleared"
}

internal fun AppUiVerification.killDuringWebLogin(host: MainActivity): Nothing {
    openUpdateEditor(host)
    killWithSession(openWebLogin(host))
}

internal fun AppUiVerification.verifyWipedAfterKill(): String {
    awaitWiped()
    return "PASS: killed session was present before launch; marker, cookie and tested login-origin keys absent after launch"
}

private fun AppUiVerification.openUpdateEditor(host: Activity) {
    runOnMainSync { check(host.clickSemantics { it.tag == "nav-tab:2" }) }
    hostRunner.settleUi()
    click("账号菜单")
    hostRunner.settleAccessibility()
    click("更新 Cred")
    awaitPane(host, "更新账号")
    check(find("留空则保留当前 Cred 不变", exact = true) != null) { "Update helper missing" }
    check(credText(host).isEmpty()) { "Update must not prefill the stored Cred" }
}

private fun AppUiVerification.verifyPaste(host: Activity) {
    runner.awaitWindowFocus(host)
    val clipboard = checkNotNull(targetContext.getSystemService(ClipboardManager::class.java))
    var saved: ClipData? = null
    runOnMainSync {
        check(host.hasWindowFocus())
        saved = clipboard.primaryClip
        check(saved != null || !clipboard.hasPrimaryClip()) { "Cannot preserve clipboard" }
    }
    try {
        runOnMainSync { clipboard.setPrimaryClip(ClipData.newPlainText("check", PASTED)) }
        click("粘贴 Cred")
        frames(host)
        click("显示 Cred")
        frames(host)
        check(credText(host) == PASTED && find(PASTED, exact = true) != null) { "Paste did not fill the Cred" }
        click("隐藏 Cred")
        clearCred(host)
    } finally {
        runOnMainSync {
            val current = clipboard.primaryClip
            check(current?.itemCount == 1 && current.getItemAt(0).text?.toString() == PASTED) {
                "Clipboard changed outside the test; leaving the new clipboard untouched"
            }
            saved?.let(clipboard::setPrimaryClip) ?: clipboard.clearPrimaryClip()
            val restored = clipboard.primaryClip
            check(restored?.itemCount == saved?.itemCount &&
                restored?.description?.label?.toString() == saved?.description?.label?.toString()) { "Clipboard restoration failed" }
        }
    }
}

private fun AppUiVerification.clearCred(host: Activity) {
    runOnMainSync {
        val field = host.semanticsNodes().single { it.tag == "account-cred" }
        check(checkNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action).invoke(AnnotatedString("")))
    }
    frames(host)
    check(credText(host).isEmpty() && find("留空则保留当前 Cred 不变", exact = true) != null)
}

private fun AppUiVerification.verifyCredHandoff(host: Activity, view: WebView) {
    plantSession(view)
    val synthetic = UUID.randomUUID().toString()
    evaluate(view, "localStorage.setItem('SK_OAUTH_CRED_KEY','$synthetic')")
    awaitPane(host, "更新账号")
    awaitWiped()
    // No screenshots after planting the synthetic value. The hidden field exposes only masked characters.
    click("显示 Cred")
    frames(host)
    check(credText(host) == synthetic) { "Login did not hand the synthetic value to the editor" }
    click("隐藏 Cred")
    Thread.sleep(1000)
    val next = recreate(host)
    awaitPane(next, "更新账号")
    check(credText(next).isEmpty()) { "Cred survived editor recreation" }
    shell("input keyevent BACK")
    hostRunner.settleUi()
}

private fun AppUiVerification.openWebLogin(host: Activity): WebView {
    click(OPEN)
    return awaitLogin(host)
}

private fun AppUiVerification.awaitLogin(host: Activity): WebView {
    awaitPane(host, "网页登录")
    var view: WebView? = null
    framesUntilLong(host) {
        var ready = false
        runOnMainSync {
            host.window.decorView.findWebView()?.let {
                it.checkOffline()
                view = it
                ready = it.url == "about:blank" && it.progress == 100 && !it.canGoBack()
            }
        }
        ready && loginMarker.length() > 0
    }
    return checkNotNull(view).also { showDocument(host, it) }
}

private fun AppUiVerification.showDocument(host: Activity, view: WebView) {
    runOnMainSync { view.loadFixture() }
    framesUntilLong(host) {
        var loaded = false
        runOnMainSync {
            view.checkOffline()
            loaded = view.progress == 100 && view.url == START_URL && view.title == "Offline fixture"
        }
        loaded
    }
    // Replace the test-only blank page so Back reaches the editor after the first inline document.
    runOnMainSync { view.clearHistory() }
    frames(host, 12)
}

private fun AppUiVerification.verifyInPageBack(host: Activity, view: WebView) {
    // A distinct inline document makes a real history entry even on WebViews that coalesce script-only changes.
    runOnMainSync { view.loadFixture(history = true) }
    fun loaded(url: String, title: String): Boolean {
        var ready = false
        runOnMainSync {
            view.checkOffline()
            ready = view.progress == 100 && view.url == url && view.title == title
        }
        return ready
    }
    framesUntilLong(host) { loaded("${START_URL}?tsuki=history", "History fixture") }
    runOnMainSync { check(view.canGoBack()) { "Second page left no history" } }
    shell("input keyevent BACK")
    framesUntilLong(host) { loaded(START_URL, "Offline fixture") }
    runOnMainSync { check(!view.canGoBack()) { "Back did not return to the first document" } }
    check(find("网页登录", exact = true) != null)
}

private fun AppUiVerification.verifyLoadFailure(host: Activity, view: WebView, folder: File) {
    runOnMainSync {
        view.checkOffline()
        view.loadUrl("https://tsuki-check.invalid/")
    }
    framesUntilLong(host) { find("重试", exact = true) != null }
    capture(folder, "web-login-failure")
    click("重试")
    frames(host)
    framesUntilLong(host) { find("网页加载失败，请检查网络", exact = true) != null }
    showDocument(host, view)
    framesUntilLong(host) { find("重试", exact = true) == null }
}

private fun AppUiVerification.recreate(host: Activity): Activity {
    runOnMainSync { host.recreate() }
    val deadline = SystemClock.uptimeMillis() + 10_000
    while (hostRunner.uiActivity === host && SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
    val next = checkNotNull(hostRunner.uiActivity?.takeIf { it !== host }) { "Activity was not recreated" }
    hostRunner.settleUi()
    return next
}

private fun AppUiVerification.awaitPane(host: Activity, title: String, settle: Boolean = true) {
    framesUntilLong(host) {
        var ready = false
        runOnMainSync {
            ready = host.semanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.PaneTitle) == title &&
                    !node.config.contains(SemanticsProperties.HideFromAccessibility)
            }
        }
        ready
    }
    if (settle) hostRunner.settleAccessibility()
}

private fun AppUiVerification.framesUntilLong(host: Activity, condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 15_000
    while (!condition()) {
        check(SystemClock.uptimeMillis() < deadline) { "UI did not reach the requested state" }
        frames(host, 6)
    }
}

private fun AppUiVerification.credText(host: Activity): String {
    var text = ""
    runOnMainSync {
        val field = host.semanticsNodes().single { it.tag == "account-cred" }
        text = field.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    }
    return text
}

private fun View.findWebView(): WebView? =
    this as? WebView ?: (this as? ViewGroup)?.children?.firstNotNullOfOrNull { it.findWebView() }
