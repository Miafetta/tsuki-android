package cafe.miafetta.tsuki.ui.state

import android.content.SharedPreferences
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import cafe.miafetta.tsuki.StorageContract as Storage
import cafe.miafetta.tsuki.providers.SklandGame
import kotlinx.coroutines.sync.Mutex

// Activities share the latest role membership, so a paused screen cannot write back a deleted role.
// Null membership means no overview has succeeded. Injected AppStates have their own in-memory selection.
internal class RoleSelections(val preferences: SharedPreferences? = null) {
    val overviewRead = Mutex()
    var generation by mutableLongStateOf(0L)
        private set
    private var keys by mutableStateOf<Set<String>?>(null)
    private var removed by mutableStateOf(emptySet<String>())

    fun allows(key: String) = keys?.contains(key) ?: (accountOf(key) !in removed)

    fun loaded(start: Long, roles: List<UiRole>): Boolean {
        if (start != generation) return false
        val next = roles.map { it.key }.toSet()
        if (keys == null || keys?.any { it !in next } == true) generation++
        update(next)
        return true
    }

    fun forget(accountId: String?) {
        generation++
        if (accountId != null && keys == null) removed = removed + accountId
        update(if (accountId == null) emptySet() else keys?.filterNot { accountOf(it) == accountId }?.toSet())
    }

    fun obsolete(saved: Map<String, *>) = UiPreferences.roleKeys.filter { slot ->
        val key = saved[slot] as? String
        key != null && !allows(key)
    }

    private fun update(next: Set<String>?) {
        keys = next
        if (next != null) removed = emptySet()
        val prefs = preferences ?: return
        val slots = obsolete(prefs.all)
        if (slots.isNotEmpty()) prefs.edit { slots.forEach { remove(it) } }
    }

    // UiRole.key puts the account immediately before the final slash in both formats.
    private fun accountOf(key: String) = key.substringBeforeLast('/').substringAfterLast('/')

    fun remember(role: UiRole) {
        if (!allows(role.key)) return
        preferences?.edit {
            putString(UiPreferences.ROLE, role.key)
            putString(UiPreferences.gameRole(role.game), role.key)
        }
    }

    fun unbindRemovedRole(widget: UiWidget): UiWidget = with(widget) {
        if (provider !in SklandGame.providerIds || allows(roleKey(provider, accountId, roleId))) widget
        else copy(accountId = "", roleId = "", provider = "", snapshot = null, failure = "", simulateFailure = false)
    }

    fun allowsPin(config: Bundle): Boolean {
        val provider = config.getString(Storage.PROVIDER_ID) ?: return config.getBoolean("probe")
        return provider !in SklandGame.providerIds ||
            allows(roleKey(provider, config.getString(Storage.ACCOUNT_ID).orEmpty(), config.getString(Storage.CHARACTER_ID).orEmpty()))
    }
}
