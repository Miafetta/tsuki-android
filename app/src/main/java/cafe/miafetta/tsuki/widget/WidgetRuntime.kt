package cafe.miafetta.tsuki.widget

import android.app.Application
import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import cafe.miafetta.tsuki.core.FileWidgetRepository
import cafe.miafetta.tsuki.core.RefreshFailure
import cafe.miafetta.tsuki.core.RefreshState
import cafe.miafetta.tsuki.core.ReminderStore
import cafe.miafetta.tsuki.core.RoleData
import cafe.miafetta.tsuki.core.RoleDataStore
import cafe.miafetta.tsuki.core.WidgetDefinition
import cafe.miafetta.tsuki.core.WidgetInstanceConfig
import cafe.miafetta.tsuki.core.WidgetPinRequest
import cafe.miafetta.tsuki.core.WidgetRecord
import cafe.miafetta.tsuki.core.WidgetSnapshot
import cafe.miafetta.tsuki.core.WidgetTheme
import cafe.miafetta.tsuki.core.WidgetUpdateCoordinator
import cafe.miafetta.tsuki.providers.ARKNIGHTS_SOURCE_IDS
import cafe.miafetta.tsuki.providers.AccountRepository
import cafe.miafetta.tsuki.providers.AndroidCredentialKey
import cafe.miafetta.tsuki.providers.AvatarCache
import cafe.miafetta.tsuki.providers.CredentialCipher
import cafe.miafetta.tsuki.providers.FakeArknightsAdapter
import cafe.miafetta.tsuki.providers.FileAccountRepository
import cafe.miafetta.tsuki.providers.SklandArknightsAdapter
import cafe.miafetta.tsuki.providers.SklandClient
import cafe.miafetta.tsuki.providers.SklandEndfieldAdapter
import cafe.miafetta.tsuki.providers.SklandGame
import cafe.miafetta.tsuki.providers.SklandHttpsTransport
import java.io.File
import java.util.concurrent.Executors

// Process-wide state of the :widgetProvider process. Account sign-in and sign-out live in WidgetRuntimeAccounts.kt.
internal class WidgetRuntime private constructor(internal val application: Application) {
    internal val repository = FileWidgetRepository(File(application.noBackupFilesDir, "widgets"))
    internal val pinRequest = WidgetPinRequest(File(application.noBackupFilesDir, "pending-pin.properties"))
    internal val accounts: AccountRepository = FileAccountRepository(File(application.noBackupFilesDir, "accounts/v1.bin"),
        CredentialCipher(AndroidCredentialKey::get))
    internal val client = SklandClient(SklandHttpsTransport())
    private val fake = FakeArknightsAdapter()
    internal val roleData = RoleDataStore(File(application.noBackupFilesDir, "roles"), SklandArknightsAdapter.ID)
    internal val reminders = ReminderStore(File(application.noBackupFilesDir, "reminders/v1.json"))
    internal val reminderServices = ReminderServices(application)
    // Every new snapshot also calibrates the role's reminders (WidgetRuntimeReminderChecks.kt).
    internal val skland = SklandArknightsAdapter(accounts, client, onSnapshot = { account, role, snapshot ->
        roleData.write(SklandArknightsAdapter.ID, account, role, RoleData(snapshot))
        calibrateReminders(SklandArknightsAdapter.ID, account, role, snapshot)
    })
    internal val endfield = SklandEndfieldAdapter(accounts, client, onSnapshot = { account, role, snapshot ->
        roleData.write(SklandGame.ENDFIELD.providerId, account, role, RoleData(snapshot))
        calibrateReminders(SklandGame.ENDFIELD.providerId, account, role, snapshot)
    })
    // Every Skland game; account changes reset all of them.
    internal val sklandGames = listOf(skland, endfield)
    private val adapters = listOf(fake) + sklandGames
    internal val roleFetchers = sklandGames.associate { it.id to it::fetchRole }
    // The Arknights widget also serves the other Arknights data sources (the debug fixture).
    internal val coordinator = WidgetUpdateCoordinator(repository, mapOf(
        FEATURE to WidgetDefinition(FEATURE, skland.id, ARKNIGHTS_SOURCE_IDS - skland.id),
        ENDFIELD_FEATURE to WidgetDefinition(ENDFIELD_FEATURE, endfield.id),
    ), adapters.associateBy { it.id })
    private val avatars = AvatarCache(File(application.cacheDir, "official-avatars"),
        background = Executors.newSingleThreadExecutor { Thread(it, "tsuki-avatars") })
    private val renderer = StatusWidgetRenderer(avatars)
    internal val scheduler: JobScheduler = application.getSystemService(JobScheduler::class.java)
    // Bumped by every account change so that requests started earlier cannot write stale results.
    @Volatile internal var accountGeneration = 0L

    private fun bootCount() = Settings.Global.getInt(application.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun owned() = StatusWidgetProvider.owned(application)

    @Synchronized fun preparePin(token: String, config: WidgetInstanceConfig) {
        require(config.providerId == fake.id || !config.simulateFailure)
        coordinator.validate(config)
        pinRequest.prepare(token, config, owned().toSet(), SystemClock.elapsedRealtime(), bootCount())
    }

    @Synchronized fun clearPin(token: String? = null, before: Long? = null) = pinRequest.clear(token, before)

    @Synchronized fun configurePin(config: WidgetInstanceConfig, token: String) {
        if (repository.read(config.widgetId) == null) configure(config)
        pinRequest.clear(token)
    }

    private fun recoverPin(id: Int) {
        if (!pinRequest.pending) return
        val owned = owned().associateWith { StatusWidgetProvider.theme(application, it) }
        val features = owned.keys.associateWith { StatusWidgetProvider.feature(application, it) }
        val configured = owned.keys.filter { repository.read(it) != null }.toSet()
        val config = pinRequest.candidate(owned, configured, SystemClock.elapsedRealtime(), bootCount(), features) ?: return
        if (config.widgetId != id) return
        // HyperOS may bind the widget without delivering requestPinAppWidget's success callback.
        coordinator.configure(config)
        pinRequest.clear()
    }

    @Synchronized fun read(id: Int, accountIds: Set<String>? = null): WidgetRecord? {
        val record = repository.read(id)
        val config = record?.config
        if (config != null && config.providerId in SklandGame.providerIds &&
            !(accountIds?.contains(config.accountId) ?: accounts.list().any { it.id == config.accountId })) {
            coordinator.delete(id)
            return null
        }
        return record
    }

    @Synchronized fun configure(config: WidgetInstanceConfig) {
        require(config.providerId == fake.id || !config.simulateFailure)
        if (coordinator.configure(config)) update(config.widgetId)
        else render(config.widgetId, read(config.widgetId))
    }

    fun update(id: Int, force: Boolean = false) = update(id, force, dataOnly = false)
    fun refreshData(id: Int, force: Boolean = false) = update(id, force, dataOnly = true)

    @Synchronized private fun update(id: Int, force: Boolean, dataOnly: Boolean) {
        if (id !in owned()) return
        storageSafe(id) {
            recoverPin(id)
            val record = read(id)
            when {
                record == null || record.config.providerId in SklandGame.providerIds &&
                    accounts.list().none { it.id == record.config.accountId } -> render(id, record)
                record.config.providerId == fake.id -> render(id, coordinator.refresh(id, System.currentTimeMillis()))
                else -> scheduleRefresh(id, record, force, dataOnly)
            }
        }
    }

    // Reuse pending jobs, including the one retry after a rate limit. A forced refresh replaces them.
    private fun scheduleRefresh(id: Int, record: WidgetRecord, force: Boolean, dataOnly: Boolean) {
        val pending = !force && scheduler.getPendingJob(id) != null && !WidgetRefreshJob.downloadingAvatars(id)
        val waiting = if (pending) record else coordinator.queued(id)
        val touchExploration = application.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled
        if (RefreshJobs.renderWhileWaiting(waiting, dataOnly, pending, touchExploration)) render(id, waiting)
        else if (!pending) notifyStorageChanged()
        if (pending) return
        if (scheduler.schedule(RefreshJobs.info(application, id)) != JobScheduler.RESULT_SUCCESS) {
            repository.write(record.copy(state = RefreshState.ERROR, failure = RefreshFailure.NETWORK))
            render(id, repository.read(id))
        }
    }

    fun runRefresh(id: Int): Boolean {
        if (id !in owned()) return false
        var stale = false
        try { stale = coordinator.refresh(id, System.currentTimeMillis()) == null }
        catch (_: java.io.IOException) { synchronized(this) { render(id, null, true) } }
        catch (_: IllegalArgumentException) { synchronized(this) { render(id, null, true) } }
        finally {
            synchronized(this) {
                if (id in owned()) storageSafe(id) {
                    val current = read(id)
                    stale = stale && current?.state == RefreshState.LOADING
                    if (!stale || current?.snapshot == null) render(id, current)
                }
            }
        }
        return stale
    }

    fun refreshAvatars(id: Int) {
        val original = synchronized(this) { if (id in owned()) read(id) else null } ?: return
        val snapshot = original.snapshot ?: return
        if (original.state != RefreshState.READY) return
        fun stillShown(current: WidgetRecord?) = current?.config?.sameDataBinding(original.config) == true && current.snapshot == snapshot
        var changed = false
        listOfNotNull(snapshot.avatarUrl, trainingAvatar(original)).distinct().forEach { url ->
            if (Thread.currentThread().isInterrupted) return
            if (!synchronized(this) { stillShown(read(id)) }) return
            changed = avatars.prepare(url) || changed
        }
        if (changed) synchronized(this) {
            if (id in owned()) read(id)?.takeIf(::stillShown)?.let { render(id, it) }
        }
    }

    @Synchronized fun redraw(id: Int) {
        if (id !in owned()) return
        storageSafe(id) { render(id, read(id)) }
    }

    // Unreadable widget storage is shown on the widget instead of failing the caller.
    private inline fun storageSafe(id: Int, block: () -> Unit) {
        try { block() }
        catch (_: java.io.IOException) { render(id, null, true) }
        catch (_: IllegalArgumentException) { render(id, null, true) }
    }

    internal fun render(id: Int, record: WidgetRecord?, storageError: Boolean = false) {
        val manager = AppWidgetManager.getInstance(application)
        val options = manager.getAppWidgetOptions(id)
        val editUri = widgetConfigureUri(id)
        if (options.getString("miuiEditUri") != editUri) {
            options.putString("miuiEditUri", editUri)
            manager.updateAppWidgetOptions(id, options)
        }
        manager.updateAppWidget(id, renderer.render(application, id, record, storageError))
        notifyStorageChanged()
    }

    private fun notifyStorageChanged() = application.contentResolver.notifyChange(WidgetStorageProvider.URI, null)

    @Synchronized fun stopRefresh(id: Int) {
        coordinator.cancel(id)
    }

    @Synchronized fun delete(id: Int) {
        coordinator.delete(id)
        scheduler.cancel(id)
    }

    @Synchronized fun remap(oldIds: IntArray, newIds: IntArray) {
        coordinator.remap(oldIds, newIds)
        oldIds.filter { it !in newIds }.forEach { scheduler.cancel(it) }
    }

    fun listAccounts() = accounts.list()
    // Each choice is paired with the ID of the adapter that listed it, so callers never guess the data source.
    fun characters() = adapters.flatMap { adapter -> adapter.characters.map { adapter.id to it } }

    @Synchronized fun dashboard(providerId: String, accountId: String, characterId: String): RoleData {
        val game = requireNotNull(SklandGame.fromProvider(providerId))
        val currentAccounts = accounts.list()
        require(currentAccounts.any { it.id == accountId && it.roles.any { role -> role.game == game && role.uid == characterId } })
        val accountIds = currentAccounts.map { it.id }.toSet()
        val saved = roleData.read(providerId, accountId, characterId)
        val cached = owned().toList().mapNotNull { id ->
            read(id, accountIds)?.takeIf { it.config.binds(providerId, accountId, characterId) }?.snapshot
        }.maxByOrNull { it.fetchedAt }
        return saved.copy(snapshot = listOfNotNull(saved.snapshot, cached).maxByOrNull { it.fetchedAt })
    }

    fun refreshRole(providerId: String, accountId: String, characterId: String) {
        val adapter = requireNotNull(sklandGames.singleOrNull { it.id == providerId }) { "Unsupported data source" }
        val (generation, previous) = synchronized(this) {
            accountGeneration to dashboard(providerId, accountId, characterId)
        }
        adapter.refreshOverview(accountId, characterId) { failure ->
            if (generation == accountGeneration) {
                val saved = roleData.read(providerId, accountId, characterId)
                val latest = listOfNotNull(saved.snapshot, previous.snapshot).maxByOrNull { it.fetchedAt }
                roleData.write(providerId, accountId, characterId,
                    RoleData(latest, failure.reason, failure.retryAt))
            }
        }
        synchronized(this) {
            if (generation != accountGeneration) return
            owned().filter { id -> read(id)?.config?.binds(providerId, accountId, characterId) == true }
                .forEach { refreshData(it, force = true) }
        }
    }

    private fun WidgetInstanceConfig.binds(providerId: String, accountId: String, characterId: String) =
        this.providerId == providerId && this.accountId == accountId && this.characterId == characterId

    fun avatar(url: String?): ByteArray? = avatars.read(url)
    fun prepareAvatar(url: String?) {
        avatars.prepare(url)
    }
    fun prepareAvatarForRead(url: String?) = avatars.prepareForRead(url)

    // The preview is shared with the app process; a shared copy avoids keeping two large bitmaps alive.
    fun preview(snapshot: WidgetSnapshot?, theme: WidgetTheme, feature: String = FEATURE): Bitmap {
        val bitmap = renderer.preview(application, snapshot, theme, feature)
        val shared = try {
            bitmap.asShared()
        } catch (failure: Exception) {
            bitmap.recycle()
            throw failure
        }
        if (shared !== bitmap) bitmap.recycle()
        return shared
    }

    companion object {
        const val FEATURE = "skland.arknights.status"
        const val ENDFIELD_FEATURE = "skland.endfield.status"

        // Widget feature of a role's data source; the debug fixture shares the Arknights widget.
        fun featureFor(providerId: String) = when (providerId) {
            SklandGame.ENDFIELD.providerId -> ENDFIELD_FEATURE
            else -> FEATURE
        }

        private var instance: WidgetRuntime? = null
        @Synchronized fun get(context: Context): WidgetRuntime = instance
            ?: WidgetRuntime(context.applicationContext as Application).also { instance = it }
    }
}
