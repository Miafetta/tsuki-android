package cafe.miafetta.tsuki.ui.state

import cafe.miafetta.tsuki.core.RefreshFailure
import cafe.miafetta.tsuki.core.RoleData
import cafe.miafetta.tsuki.core.WidgetMetric
import cafe.miafetta.tsuki.core.WidgetSnapshot
import cafe.miafetta.tsuki.ui.theme.Branding
import org.junit.Assert.*
import org.junit.Test

class RoleSelectionsTest {
    private val first = UiRole("a", "", "123", "博士")
    private val second = first.copy(id = "1234")
    private val other = first.copy(accountId = "a-1")
    private val endfield = UiRole("a", "", "1~123", "管理员", "skland.endfield", "官服")
    private val roles = listOf(first, second, other, endfield)
    private val game = UiPreferences.gameRole(Branding.GAME_ID)
    private val otherGame = UiPreferences.gameRole(Branding.ENDFIELD_ID)
    private val saved = mapOf(UiPreferences.ROLE to first.key, game to other.key, otherGame to endfield.key,
        UiPreferences.BLUR to true, "role.unknown" to first.key)

    @Test fun failedFirstReadDoesNotDiscardSelectionsAndLogoutOnlyForgetsItsAccount() {
        val selections = RoleSelections()
        assertTrue(selections.obsolete(saved).isEmpty())
        assertTrue(selections.allows(first.key))
        selections.forget(first.accountId)
        assertEquals(listOf(UiPreferences.ROLE, otherGame), selections.obsolete(saved))
        assertTrue(selections.allows(other.key))
    }

    @Test fun successfulRestartDropsHistoricalRolesAndKeepsOtherRolesOnTheSameAccount() {
        val selections = RoleSelections()
        selections.loaded(selections.generation, listOf(second, other))
        assertEquals(listOf(UiPreferences.ROLE, otherGame), selections.obsolete(saved))
        assertFalse(selections.allows(first.key))
        assertTrue(selections.allows(second.key))
    }

    @Test fun logoutBeforeReloadProtectsSimilarIdsAndOtherGames() {
        val selections = RoleSelections()
        selections.loaded(selections.generation, roles)
        selections.forget(other.accountId)
        assertEquals(listOf(game), selections.obsolete(saved))
        assertTrue(selections.allows(first.key))
        assertTrue(selections.allows(endfield.key))
        selections.forget(first.accountId)
        assertEquals(listOf(UiPreferences.ROLE, game, otherGame), selections.obsolete(saved))
        assertTrue(roles.none { selections.allows(it.key) })
    }

    @Test fun oldReadCannotRestoreDeletedRolesEvenWhenTheSameUidReturns() {
        val selections = RoleSelections()
        selections.loaded(selections.generation, roles)
        val old = selections.generation
        selections.forget(first.accountId)
        assertFalse(selections.loaded(old, roles))
        assertEquals(listOf(UiPreferences.ROLE, otherGame), selections.obsolete(saved))
        val added = first.copy(accountId = "new")
        assertTrue(selections.loaded(selections.generation, listOf(other, added)))
        assertTrue(selections.allows(added.key))
        assertFalse(selections.allows(first.key))
        assertFalse(selections.loaded(old, roles))
    }

    @Test fun resetClearsOnlyTheKnownSelectionSlotsEvenAfterAnUnreadableOverview() {
        val selections = RoleSelections()
        selections.forget(null)
        assertEquals(listOf(UiPreferences.ROLE, game, otherGame), selections.obsolete(saved))
        assertFalse(selections.allows(first.key))
    }

    @Test fun oldSessionAndWidgetsDropOnlyTheDeletedAccount() {
        val selections = RoleSelections()
        selections.loaded(selections.generation, roles)
        val session = UiSession(0, endfield.key, ConfigSheet.Closed())
        val widgets = listOf(first, endfield, first, other).mapIndexed { index, role ->
            UiWidget(index + 1, role.accountId, role.id, role.provider, "DARK", null, "NETWORK", false)
        }
        selections.forget(first.accountId)
        session.discardRemovedRoles(selections)
        assertEquals("", session.selectedKey)
        val restored = widgets.map { selections.unbindRemovedRole(it) }
        assertEquals(widgets.map { it.id }, restored.map { it.id })
        assertTrue(restored.take(3).all { it.accountId.isEmpty() && it.roleId.isEmpty() && it.failure.isEmpty() })
        assertEquals(widgets.last(), restored.last())
        session.selectedKey = other.key
        session.discardRemovedRoles(selections)
        assertEquals(other.key, session.selectedKey)
    }

    @Test fun refreshSuccessRequiresASnapshotAndNoFailure() {
        val data = RoleData(WidgetSnapshot("博士", listOf(WidgetMetric("理智", 1, 2)), 1000))
        assertTrue(dashboardRefreshSucceeded(data))
        assertFalse(dashboardRefreshSucceeded(null))
        assertFalse(dashboardRefreshSucceeded(RoleData()))
        RefreshFailure.entries.forEach { assertFalse(dashboardRefreshSucceeded(data.copy(failure = it))) }
    }

    @Test fun onlySuccessfulDashboardReadsCanRequestAutomaticRefresh() {
        assertFalse(shouldRefreshDashboard(null, 300000))
        assertFalse(shouldRefreshDashboard(RoleData(failure = RefreshFailure.NETWORK), 300000))
        assertTrue(shouldRefreshDashboard(RoleData(), 300000))
        val data = RoleData(WidgetSnapshot("博士", listOf(WidgetMetric("理智", 1, 2)), 1000))
        assertFalse(shouldRefreshDashboard(data, 300999))
        assertTrue(shouldRefreshDashboard(data, 301000))
    }
}
