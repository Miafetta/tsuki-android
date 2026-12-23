package cafe.miafetta.tsuki.ui.pages

import cafe.miafetta.tsuki.providers.SklandWebLogin
import cafe.miafetta.tsuki.ui.glass.rememberNavActive
import cafe.miafetta.tsuki.ui.state.WebLoginData
import cafe.miafetta.tsuki.ui.state.LoginStart

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.nav.gesture.PredictiveBackHandler
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.UUID
import kotlin.coroutines.resume

// Official web sign-in (docs/DEVELOPMENT_CONSTRAINTS.md §3).
@Composable
internal fun WebLoginPage(activity: Activity, onCred: (String) -> Unit, onBack: () -> Unit,
    startUrl: String = SklandWebLogin.START_URL, isTop: () -> Boolean = { true }) {
    val active = rememberNavActive()
    val session = rememberSaveable { UUID.randomUUID().toString() }
    val current by rememberUpdatedState { active && isTop() && !activity.isFinishing && !activity.isDestroyed }
    val state = remember { WebLoginState(session) { current() } }
    val currentOnCred by rememberUpdatedState(onCred)
    // System back steps back inside the page first; the top bar button always leaves.
    PredictiveBackHandler(enabled = active && state.canGoBack, onProgress = { events -> events.collect {} },
        onCommit = { state.view?.goBack() }, onCancel = {})
    SecondaryScaffold("网页登录", blurEnabled = false, active = active, onBack = {
        state.finish()
        onBack()
    }, scrollable = false,
        modifier = Modifier.imePadding().testTag("web-login-page")) {
        if (state.blocked || state.failed) LoadFailure(state.blocked, state::retry)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            WebLoginView(activity, startUrl, state) { currentOnCred(it) }
            if (state.progress < 100) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter), progress = state.progress / 100f)
            }
        }
    }
}

@Stable
private class WebLoginState(val session: String, val current: () -> Boolean) {
    var view by mutableStateOf<WebView?>(null)
    var progress by mutableIntStateOf(0)
    var failed by mutableStateOf(false)
    var canGoBack by mutableStateOf(false)
    var blocked by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
    var closed = false
    val navigation = WebLoginNavigation()
    // Whether the current page load has been zoomed out to fit; later zooming is left to the user.
    var fitted = false

    fun retry() {
        if (blocked) {
            blocked = false
            attempt++
        } else {
            failed = false
            view?.reload()
        }
    }

    fun finish(rotating: Boolean = false) {
        if (closed) return
        closed = true
        navigation.stop()
        view?.let { WebLoginData.close(it, rotating) }
    }
}

@Composable
private fun WebLoginView(activity: Activity, startUrl: String, state: WebLoginState, onCred: (String) -> Unit) {
    val background = MiuixTheme.colorScheme.surface.toArgb()
    val target = state.view
    LaunchedEffect(target, state.attempt) {
        val view = target ?: return@LaunchedEffect
        if (state.closed) return@LaunchedEffect
        val start = WebLoginData.open(view, state.session)
        if (state.closed || state.view !== view) {
            WebLoginData.close(view, false)
            return@LaunchedEffect
        }
        if (start == LoginStart.BLOCKED || start == LoginStart.NEW && !prepareOrigin(view, state)) {
            WebLoginData.close(view, false)
            state.blocked = true
            return@LaunchedEffect
        }
        if (state.closed || state.view !== view) return@LaunchedEffect
        view.webViewClient = LoginClient(state, onCred, clearPreparation = start == LoginStart.NEW)
        require(startUrl == SklandWebLogin.START_URL || startUrl == "about:blank")
        view.settings.blockNetworkLoads = startUrl == "about:blank"
        view.loadUrl(startUrl)
        // The desktop site signs in through a dialog without navigating.
        while (!state.closed) {
            delay(CRED_CHECK_MILLIS)
            state.view?.let {
                fitDesktop(it, state)
                readCred(it, state, onCred)
            }
        }
    }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
        loginWebView(context, background, LoginChrome(state)).also { state.view = it }
    }, onRelease = { view ->
        state.finish(activity.isChangingConfigurations)
        state.view = null
        view.destroy()
    })
}

@Composable
private fun LoadFailure(blocked: Boolean, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (blocked) "登录数据尚未清理，请关闭其他登录页后重试" else "网页加载失败，请检查网络",
            Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.error)
        TextButton("重试", onRetry)
    }
}

private const val CRED_CHECK_MILLIS = 1000L
private const val FIT_DELAY_MILLIS = 150L

// zoomBy clamps to the page's limits, so a small factor lands on the minimum scale: the page width fits the screen.
private const val FIT_ZOOM_FACTOR = 0.02f

private val loginOrigin = SklandWebLogin.START_URL.removeSuffix("/")

// WebStorage.deleteAllData has no completion callback. Clear and verify the one origin allowed to return a Cred
// in a script-free local document before loading the actual site.
private suspend fun prepareOrigin(view: WebView, state: WebLoginState): Boolean {
    val verified = withTimeoutOrNull(10_000L) {
        suspendCancellableCoroutine<Boolean> { done ->
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                override fun onPageFinished(view: WebView, url: String?) {
                    if (!done.isActive || state.view !== view || state.closed || url != SklandWebLogin.START_URL) return
                    val clear = "(function(){try{if(location.origin!=='$loginOrigin')return false;" +
                        "localStorage.clear();return localStorage.length===0}catch(e){return false}})()"
                    view.evaluateJavascript(clear) { result ->
                        if (done.isActive) done.resume(result == "true")
                    }
                }
            }
            val url = SklandWebLogin.START_URL
            view.loadDataWithBaseURL(url, "<!doctype html><title></title>", "text/html", "UTF-8", url)
        }
    }
    return verified == true && state.view === view && !state.closed && WebLoginData.ready(view, state.session)
}

internal class WebLoginNavigation {
    var page = 0
        private set
    private var committed = false

    fun start() = advance(true)

    fun stop() = advance(false)

    private fun advance(ready: Boolean) {
        page++
        committed = ready
    }

    fun accepts(expected: Int, url: String) = expected == page && committed && SklandWebLogin.isAllowedNavigation(url) &&
        URI(url).host.equals(URI(SklandWebLogin.START_URL).host, ignoreCase = true)
}

// The official page needs JavaScript and DOM storage; no JavaScript interface is ever added to this WebView.
// The desktop site is laid out for a wide window: it opens zoomed out to fit and can be pinch-zoomed.
@SuppressLint("SetJavaScriptEnabled")
private fun loginWebView(context: Context, background: Int, chrome: WebChromeClient) =
    WebView(context).apply {
        isSaveEnabled = false
        setBackgroundColor(background)
        settings.apply {
            blockNetworkLoads = true
            userAgentString = SklandWebLogin.desktopUserAgent(WebSettings.getDefaultUserAgent(context))
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
        webChromeClient = chrome
    }

private class LoginClient(private val state: WebLoginState, private val onCred: (String) -> Unit,
    private var clearPreparation: Boolean) : WebViewClient() {
    // Returning true cancels the navigation; subframes (verification widgets) are left to the page.
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        request.isForMainFrame && !SklandWebLogin.isAllowedNavigation(request.url.toString())

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        state.navigation.stop()
        state.failed = false
        state.fitted = false
    }

    override fun onPageCommitVisible(view: WebView, url: String?) {
        if (state.closed || state.view !== view || view.url != url || state.failed) return
        state.navigation.start()
        fitDesktop(view, state)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        fitDesktop(view, state)
        readCred(view, state, onCred)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        if (state.view !== view || state.closed) return
        if (clearPreparation) {
            clearPreparation = false
            view.clearHistory()
        }
        state.canGoBack = view.canGoBack()
        readCred(view, state, onCred)
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) {
            state.navigation.stop()
            state.failed = true
        }
    }
}

// Lays an official page out at the desktop width (see SklandWebLogin.VIEWPORT_SCRIPT), then once per load zooms out
// to the smallest allowed scale, which fits the page width to the screen. The rewrite is idempotent.
private fun fitDesktop(view: WebView, state: WebLoginState) {
    if (state.view !== view || state.closed || !SklandWebLogin.isAllowedNavigation(view.url.orEmpty())) return
    val page = state.navigation.page
    view.evaluateJavascript(SklandWebLogin.VIEWPORT_SCRIPT) {
        if (!state.fitted && state.view === view && !state.closed && page == state.navigation.page) {
            state.fitted = true
            // The new viewport needs a layout pass before the minimum scale reflects it.
            view.postDelayed({
                if (state.view === view && !state.closed && page == state.navigation.page) view.zoomBy(FIT_ZOOM_FACTOR)
            }, FIT_DELAY_MILLIS)
        }
    }
}

// Reads only while an official page is shown and delivers at most one Cred per page.
private fun readCred(view: WebView, state: WebLoginState, onCred: (String) -> Unit) {
    if (state.view !== view || state.closed) return
    val url = view.url ?: return
    val page = state.navigation.page
    fun current() = state.view === view && !state.closed && state.current() && view.url == url && state.navigation.accepts(page, url)
    if (!current()) return
    view.evaluateJavascript("location.origin==='$loginOrigin' ? ${SklandWebLogin.READ_SCRIPT} : null") { raw ->
        if (!current()) return@evaluateJavascript
        val cred = SklandWebLogin.parseScriptResult(raw)
        if (cred != null) {
            state.finish()
            onCred(cred)
        }
    }
}

private class LoginChrome(private val state: WebLoginState) : WebChromeClient() {
    override fun onProgressChanged(view: WebView, newProgress: Int) {
        state.progress = newProgress
    }
}
