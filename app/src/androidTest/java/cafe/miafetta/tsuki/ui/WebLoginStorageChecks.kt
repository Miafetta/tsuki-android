package cafe.miafetta.tsuki.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import cafe.miafetta.tsuki.providers.SklandWebLogin.START_URL
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val KEY = "tsuki_wipe_check"
private const val DOCUMENT = "<!doctype html><meta charset=utf-8><title>Offline fixture</title><p>Offline fixture</p>"
private val ORIGIN = START_URL.removeSuffix("/")
private val AppUiVerification.receipt get() = File(targetContext.noBackupFilesDir, "web-login-test-receipt")
internal val AppUiVerification.loginMarker get() = File(targetContext.noBackupFilesDir, "web-login-dirty")

internal fun WebView.checkOffline() {
    check(settings.blockNetworkLoads && !settings.allowContentAccess && !settings.allowFileAccess &&
        settings.mixedContentMode == WebSettings.MIXED_CONTENT_NEVER_ALLOW) { "WebView is not isolated" }
}

internal fun WebView.loadFixture(history: Boolean = false) {
    checkOffline()
    val url = if (history) "${START_URL}?tsuki=history" else START_URL
    val html = if (history) DOCUMENT.replace("Offline fixture", "History fixture") else DOCUMENT
    loadDataWithBaseURL(url, html, "text/html", "UTF-8", url)
}

internal fun AppUiVerification.evaluate(view: WebView, script: String): String {
    val done = CountDownLatch(1)
    var value = ""
    runOnMainSync {
        view.checkOffline()
        view.evaluateJavascript(script) {
            value = it.orEmpty()
            done.countDown()
        }
    }
    check(done.await(5, TimeUnit.SECONDS)) { "Offline document did not answer" }
    return value
}

// Always require positive proof of origin and a working DOM store, including when checking for absence.
internal fun AppUiVerification.checkSession(view: WebView, token: String?) {
    val expected = if (token == null) "null" else "'$token'"
    val matches = "location.origin==='$ORIGIN' && document.title==='Offline fixture' && " +
        "localStorage.getItem('$KEY')===$expected && localStorage.getItem('SK_OAUTH_CRED_KEY')===null"
    check(evaluate(view, matches) == "true") { "Unexpected localStorage on the offline document" }
    runOnMainSync {
        val cookies = CookieManager.getInstance().getCookie(START_URL).orEmpty().split(';').map { it.trim() }
        val values = cookies.filter { it.startsWith("$KEY=") }.map { it.substringAfter('=') }
        check(values == listOfNotNull(token)) { "Unexpected session cookie" }
    }
}

internal fun AppUiVerification.plantSession(view: WebView): String {
    val token = randomId()
    val done = CountDownLatch(1)
    var written = false
    runOnMainSync {
        view.checkOffline()
        CookieManager.getInstance().setCookie(START_URL, "$KEY=$token; Max-Age=600; Secure; Path=/") {
            written = it
            done.countDown()
        }
    }
    check(done.await(5, TimeUnit.SECONDS) && written) { "Cannot plant the test cookie" }
    CookieManager.getInstance().flush()
    evaluate(view, "localStorage.setItem('$KEY','$token')")
    checkSession(view, token)
    return token
}

// A standalone read-only probe must not run the login page's preflight, which clears localStorage itself.
@SuppressLint("SetJavaScriptEnabled")
private fun AppUiVerification.probeStorage(token: String?) {
    val loaded = CountDownLatch(1)
    lateinit var probe: WebView
    runOnMainSync { probe = WebView(targetContext.applicationContext) }
    try {
        runOnMainSync {
            probe.settings.apply {
                blockNetworkLoads = true
                allowContentAccess = false
                allowFileAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                domStorageEnabled = true
                javaScriptEnabled = true
            }
            probe.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    if (view === probe && url == START_URL) loaded.countDown()
                }
            }
            probe.loadFixture()
        }
        check(loaded.await(10, TimeUnit.SECONDS)) { "Offline storage probe did not load" }
        checkSession(probe, token)
    } finally {
        runOnMainSync { probe.destroy() }
    }
}

internal fun AppUiVerification.awaitWiped() {
    val deadline = SystemClock.uptimeMillis() + 15_000
    while (loginMarker.exists() && SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
    check(!loginMarker.exists()) { "Cleanup marker still present" }
    runOnMainSync { check(!CookieManager.getInstance().hasCookies()) { "Cookies still present" } }
    probeStorage(null)
}

private fun randomId() = UUID.randomUUID().toString().replace("-", "")

internal fun AppUiVerification.killWithSession(view: WebView): Nothing {
    val token = plantSession(view)
    // DOM storage has no flush API. Allow its deferred write and verify it again in the next process before cleanup.
    Thread.sleep(2500)
    checkSession(view, token)
    check(loginMarker.length() > 0) { "Missing active session marker" }
    CookieManager.getInstance().flush()
    val proof = randomId()
    receipt.outputStream().use {
        it.write("$proof\n$token".toByteArray())
        it.fd.sync()
    }
    runner.sendStatus(1, Bundle().apply { putString("tsukiWebLoginKillReady", proof) })
    android.os.Process.killProcess(android.os.Process.myPid())
    error("Process survived killProcess")
}

// Before MainActivity can trigger wipeIfStale. Consume the receipt once, and reject runs that lost the actual data.
internal fun AppUiVerification.requireKilledSession() {
    check(receipt.isFile && receipt.length() == 65L) { "Missing kill receipt; run web-login-kill first" }
    val fields = receipt.readLines()
    check(fields.size == 2 && fields.all { it.matches(Regex("[0-9a-f]{32}")) }) { "Invalid kill receipt" }
    hostRunner.webLoginProof?.let { check(it == fields.first()) { "Kill receipt belongs to another run" } }
    check(receipt.delete()) { "Cannot consume kill receipt" }
    check(loginMarker.length() > 0) { "Missing marker before recovery" }
    probeStorage(fields.last())
}
