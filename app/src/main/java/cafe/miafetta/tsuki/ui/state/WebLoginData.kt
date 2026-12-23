package cafe.miafetta.tsuki.ui.state

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// WebView storage belongs to the process. Cleanup must outlive the departing activity and finish before another
// login starts. All session transitions run on the main thread.
internal object WebLoginData {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: WebLoginSession? = null

    private fun session(context: Context): WebLoginSession {
        val app = context.applicationContext
        return session ?: WebLoginSession(File(app.noBackupFilesDir, "web-login-dirty")) { cleared ->
            erase(app, cleared)
        }.also { session = it }
    }

    suspend fun open(view: WebView, id: String) = session(view.context).open(view, id) {
        CookieManager.getInstance().hasCookies()
    }

    fun ready(view: WebView, id: String) = session(view.context).ready(view, id)

    fun close(view: WebView, rotating: Boolean) {
        val current = session(view.context)
        if (rotating) current.detach(view)
        else if (current.owns(view)) {
            val cleared = try {
                view.stopLoading()
                view.clearHistory()
                view.clearFormData()
                view.clearCache(true)
                view.loadUrl("about:blank")
                true
            } catch (_: RuntimeException) { false }
            scope.launch { current.close(view, cleared) }
        }
    }

    fun wipeIfStale(context: Context) {
        val current = session(context)
        scope.launch { current.wipeIfStale() }
    }

    private suspend fun erase(context: Context, viewCleared: Boolean): Boolean {
        val cacheCleared = viewCleared || try {
            val blank = WebView(context)
            try { blank.clearCache(true) } finally { blank.destroy() }
            true
        } catch (_: RuntimeException) { false }
        val storageRequested = try {
            WebStorage.getInstance().deleteAllData()
            true
        } catch (_: RuntimeException) { false }
        val cookies = CookieManager.getInstance()
        // The Boolean says whether any cookie was removed. An empty jar also completes with false.
        withTimeoutOrNull(10_000L) {
            suspendCancellableCoroutine<Unit> { done -> cookies.removeAllCookies { done.resume(Unit) } }
        } ?: return false
        val empty = withContext(Dispatchers.IO) {
            cookies.flush()
            !cookies.hasCookies()
        }
        return cacheCleared && storageRequested && empty
    }
}

internal enum class LoginStart { NEW, RESUME, BLOCKED }

// Only a marker matching the restored page's random ID can resume. An empty marker (also the legacy format)
// means preparation or cleanup was interrupted. No URL, cookie or credential goes in saved state or this file.
internal class WebLoginSession(private val marker: File, private val erase: suspend (Boolean) -> Boolean) {
    private val lock = Mutex()
    private var owner: Any? = null

    fun owns(view: Any) = owner === view

    suspend fun open(view: Any, id: String, hasCookies: () -> Boolean = { false }): LoginStart = lock.withLock {
        if (owner != null) return@withLock LoginStart.BLOCKED
        val restored = id.isNotEmpty() && marker.exists() && attempt { marker.readText() == id }
        if (!restored) {
            val clean = !marker.exists() && attempt { !hasCookies() }
            if (!clean && !wipe()) return@withLock LoginStart.BLOCKED
            if (!mark("")) return@withLock LoginStart.BLOCKED
        }
        owner = view
        if (restored) LoginStart.RESUME else LoginStart.NEW
    }

    fun ready(view: Any, id: String) = owns(view) && id.isNotEmpty() && mark(id)

    fun detach(view: Any) {
        if (owns(view)) owner = null
    }

    suspend fun close(view: Any, cleared: Boolean = true): Unit = lock.withLock {
        if (owns(view)) {
            owner = null
            wipe(cleared, retry = !cleared)
        }
    }

    suspend fun wipeIfStale(): Unit = lock.withLock {
        if (owner == null && marker.exists()) wipe()
    }

    private suspend fun wipe(cleared: Boolean = false, retry: Boolean = false): Boolean {
        val marked = mark("")
        return attempt { erase(cleared) && marked && !retry && marker.delete() }
    }

    // Truncating first is intentional: an interrupted write must never look like a resumable session.
    private fun mark(value: String) = attempt {
        marker.writeText(value)
        true
    }

    private inline fun attempt(action: () -> Boolean): Boolean = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}
