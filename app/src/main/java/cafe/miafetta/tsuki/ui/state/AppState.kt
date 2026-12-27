package cafe.miafetta.tsuki.ui.state

import cafe.miafetta.tsuki.StorageContract as Storage

import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import android.app.Application
import cafe.miafetta.tsuki.core.*
import cafe.miafetta.tsuki.actionFailureText
import cafe.miafetta.tsuki.appFailureText
import cafe.miafetta.tsuki.storageCall
import cafe.miafetta.tsuki.providers.SklandArknightsAdapter
import cafe.miafetta.tsuki.providers.SklandGame
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class AppState(context: Context, val notifier: UiNotifier = ToastUiNotifier(context),
    val selections: RoleSelections = RoleSelections(),
    private val call: (String, Bundle) -> Bundle = { method, extras -> context.applicationContext.storageCall(method,
        extras) }) : AndroidViewModel(context.applicationContext as Application) {
    var accounts by mutableStateOf(emptyList<UiAccount>())
    var widgets by mutableStateOf(emptyList<UiWidget>())
    var choices by mutableStateOf(emptyList<UiRole>())
    var busy by mutableStateOf(false)
    var placing = false
    var refreshing by mutableStateOf(false)
        private set
    private var refreshedKey by mutableStateOf<String?>(null)
    var completedAction by mutableStateOf<String?>(null)
    val previewCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(8)
    var loaded by mutableStateOf(false)
    // Overview reads that ran to completion, successful or not; a cancelled read lists nothing and is not counted.
    var finishedLoads by mutableIntStateOf(0)
    val messages = UiMessages()
    private val readFailures = ReadFailureMessages(messages)
    // The reminder settings page; its limits come from the same cached snapshot read as the catalog previews.
    val reminders = ReminderSettings(getApplication<Application>(), ReminderCalls(call), messages, viewModelScope) {
        previewSnapshot(it)
    }
    var error by mutableStateOf("")
    var data by mutableStateOf(RoleData())
    var dataKey by mutableStateOf("")
    // The last data read for each role in this process, so switching game tabs or roles shows it at once instead of an
    // empty card until the read returns. Cleared when the accounts change.
    private val shownData = mutableMapOf<String, RoleData>()
    private var request = 0
    private var refreshingRole = ""
    private var initialLoad: Deferred<Unit>? = null
    val roles get() = accounts.flatMap { it.roles }

    // Starts the first overview read as soon as the screen asks for its state, so the IPC and a cold :widgetProvider
    // start overlap the first composition. Later calls are no-ops.
    fun startInitialLoad() {
        if (initialLoad == null && !loaded) initialLoad = viewModelScope.async { read() }
    }

    // Startup can join the first read; a storage notification needs data read after that notification.
    suspend fun load(joinInitial: Boolean = false) {
        initialLoad?.takeIf { joinInitial && it.isActive }?.let {
            it.await()
            return
        }
        read()
    }

    private suspend fun read() = selections.overviewRead.withLock {
        val generation = selections.generation
        try {
            val result = withContext(Dispatchers.IO) { call(Storage.OVERVIEW, Bundle()) }
            if (result.getBoolean(Storage.ERROR)) {
                appFailureText(result.getString(Storage.FAILURE)).takeIf { it.isNotEmpty() }?.let(messages::send)
                return@withLock
            }
            // Parsing, including widget snapshots, stays off the main thread; only the state assignment runs there.
            val (loadedAccounts, loadedWidgets) = withContext(Dispatchers.Default) {
                val json = JSONObject(result.getString(Storage.JSON, "{}"))
                parseAccounts(json) to parseWidgets(json)
            }
            val loadedChoices = if (cafe.miafetta.tsuki.BuildConfig.DEBUG) readChoices() else loadedAccounts.flatMap { it.roles }
            if (!selections.loaded(generation, loadedAccounts.flatMap { it.roles })) return@withLock
            clearRemovedData()
            accounts = loadedAccounts
            widgets = loadedWidgets
            choices = loadedChoices
        } catch (_: org.json.JSONException) { messages.send("本地数据读取失败，请重试") }
        catch (_: IllegalArgumentException) { messages.send("本地数据读取失败，请重试") }
        finally {
            if (currentCoroutineContext().isActive) {
                loaded = true
                finishedLoads++
            }
        }
    }

    private fun clearRemovedData() {
        if (roles.any { !selections.allows(it.key) }) previewCache.evictAll()
        shownData.keys.retainAll { selections.allows(it) }
        if (dataKey.isNotEmpty() && !selections.allows(dataKey)) {
            request++
            dataKey = ""
            data = RoleData()
            readFailures.clear()
        }
    }

    // A successful logout is authoritative even when the following overview cannot be read.
    fun discardRemovedRoles() {
        clearRemovedData()
        accounts = accounts.mapNotNull { account ->
            val kept = account.roles.filter { selections.allows(it.key) }
            if (kept.isEmpty()) null else account.copy(roles = kept)
        }
        choices = choices.filter { it.provider !in SHOWN_PROVIDERS || selections.allows(it.key) }
        widgets = widgets.map(selections::unbindRemovedRole)
    }

    private suspend fun readChoices(): List<UiRole> {
        val characters = withContext(Dispatchers.IO) { call(Storage.CHARACTERS, Bundle()) }
        val ids = characters.getStringArrayList(Storage.ACCOUNT_IDS) ?: arrayListOf()
        val roles = characters.getStringArrayList(Storage.CHARACTER_IDS) ?: arrayListOf()
        val labels = characters.getStringArrayList(Storage.LABELS) ?: arrayListOf()
        val providers = characters.getStringArrayList(Storage.PROVIDER_IDS) ?: arrayListOf()
        require(listOf(roles, labels, providers).all { it.size == ids.size })
        return ids.indices.map { i -> UiRole(ids[i], labels[i].substringBefore(" · "), roles[i], labels[i], providers[i]) }
    }

    fun refreshSucceededFor(role: UiRole?) = role != null && refreshedKey == role.key && dataKey == role.key && data.failure == null

    // A failed or superseded request may leave an older, valid snapshot on screen.
    fun refreshDashboard(role: UiRole, reloadOverview: Boolean) {
        if (refreshing) return
        refreshing = true
        refreshedKey = null
        viewModelScope.launch {
            try {
                val result = dashboard(role, true)
                if (reloadOverview) load()
                if (dashboardRefreshSucceeded(result)) refreshedKey = role.key
            } finally {
                refreshing = false
            }
        }
    }

    suspend fun dashboard(role: UiRole, refresh: Boolean = false): RoleData? {
        if (refreshingRole == role.key || !selections.allows(role.key)) return null
        val token = ++request
        val generation = selections.generation
        fun current() = token == request && dataKey == role.key && generation == selections.generation && selections.allows(role.key)
        if (dataKey != role.key) {
            readFailures.clear()
            data = shownData[role.key] ?: RoleData()
            dataKey = role.key
        }
        if (refresh) refreshingRole = role.key
        val result = try {
            withContext(Dispatchers.IO) { call(if (refresh) Storage.REFRESH_ROLE else Storage.DASHBOARD, role.extras()) }
        } finally { if (refresh && refreshingRole == role.key) refreshingRole = "" }
        if (!current()) return null
        fun reportFailure(text: String) {
            if (refresh) messages.send(text) else readFailures.send(role, text)
        }
        if (result.getBoolean(Storage.ERROR)) {
            appFailureText(result.getString(Storage.FAILURE)).takeIf { it.isNotEmpty() }?.let(::reportFailure)
            return null
        }
        try {
            val parsed = withContext(Dispatchers.Default) {
                RoleData(result.getString(Storage.SNAPSHOT)?.let { SnapshotJson.read(JSONObject(it)) },
                    result.getString(Storage.FAILURE)?.let(RefreshFailure::valueOf), result.getLong(Storage.RETRY_AT))
            }
            // Parsing suspended; a newer request or role switch wins.
            if (!current()) return null
            data = parsed
            shownData[role.key] = parsed
            readFailures.clear()
            if (refresh) data.failure?.let { appFailureText(it.name) }?.takeIf { it.isNotEmpty() }?.let(messages::send)
            return parsed
        } catch (_: org.json.JSONException) { if (current()) reportFailure("本地数据异常，请刷新") }
        catch (_: IllegalArgumentException) { if (current()) reportFailure("本地数据异常，请刷新") }
        return null
    }

    suspend fun previewSnapshot(role: UiRole): WidgetSnapshot? = withContext(Dispatchers.IO) {
        val result = call(Storage.DASHBOARD, role.extras())
        if (result.getBoolean(Storage.ERROR)) return@withContext null
        try { result.getString(Storage.SNAPSHOT)?.let { SnapshotJson.read(JSONObject(it)) } }
        catch (_: org.json.JSONException) { null }
        catch (_: IllegalArgumentException) { null }
    }.takeIf { selections.allows(role.key) }

    // The Skland nickname for a Cred in the account editor, or null when it cannot be read. It is only a suggestion for
    // the optional name, so a failure is not reported and does not touch busy: adding the account stays available.
    suspend fun platformName(cred: String): String? {
        val extras = Bundle().apply { putString(Storage.CRED, cred) }
        return try {
            val result = withContext(Dispatchers.IO) { call(Storage.PLATFORM_NAME, extras) }
            if (result.getBoolean(Storage.ERROR)) null else result.getString(Storage.NAME)?.takeIf { it.isNotBlank() }
        } finally { extras.clear() }
    }

    suspend fun action(method: String, extras: Bundle, inlineError: Boolean = false): Boolean {
        if (busy) return false
        busy = true
        error = ""
        return try {
            val result = withContext(Dispatchers.IO) { call(method, extras) }
            if (result.getBoolean(Storage.ERROR)) {
                val failure = result.getString(Storage.FAILURE)
                val message = actionFailureText(method, failure)
                if (inlineError) error = message else messages.send(message)
                false
            } else {
                if (method == Storage.LOGOUT || method == Storage.RESET_ACCOUNTS) {
                    selections.forget(if (method == Storage.LOGOUT) requireNotNull(extras.getString(Storage.ACCOUNT_ID)) else null)
                    discardRemovedRoles()
                }
                load()
                completedAction = method
                true
            }
        } finally {
            extras.clear()
            busy = false
        }
    }
}

internal fun dashboardRefreshSucceeded(result: RoleData?) = result?.snapshot != null && result.failure == null

private fun parseAccounts(json: JSONObject): List<UiAccount> {
    val values = json.getJSONArray(Storage.ACCOUNTS)
    return (0 until values.length()).map { index ->
        val account = values.getJSONObject(index)
        val id = account.getString(Storage.ID)
        val name = account.getString(Storage.NAME)
        val roles = account.getJSONArray(Storage.ROLES)
        UiAccount(id, name, (0 until roles.length()).map { ri ->
            val role = roles.getJSONObject(ri)
            UiRole(id, name, role.getString(Storage.ID), role.getString(Storage.LABEL),
                role.optString(Storage.PROVIDER_ID, SklandArknightsAdapter.ID),
                role.optString(Storage.SERVER).takeIf { it.isNotEmpty() })
        }.filter { it.provider in SHOWN_PROVIDERS })
    }
}

// Games with an overview and a desktop widget. Roles of other games stay stored on the account but are not listed
// until their game is added here.
private val SHOWN_PROVIDERS = setOf(SklandArknightsAdapter.ID, SklandGame.ENDFIELD.providerId)

private fun parseWidgets(json: JSONObject): List<UiWidget> {
    val instances = json.getJSONArray(Storage.WIDGETS)
    return (0 until instances.length()).map { index ->
        val widget = instances.getJSONObject(index)
        UiWidget(widget.getInt(Storage.ID), widget.optString(Storage.ACCOUNT_ID), widget.optString(Storage.CHARACTER_ID),
            widget.optString(Storage.PROVIDER_ID), widget.optString(Storage.THEME, "DARK"),
            widget.optJSONObject(Storage.SNAPSHOT)?.let(SnapshotJson::read), widget.optString(Storage.FAILURE),
            widget.optBoolean(Storage.SIMULATE_FAILURE))
    }
}
