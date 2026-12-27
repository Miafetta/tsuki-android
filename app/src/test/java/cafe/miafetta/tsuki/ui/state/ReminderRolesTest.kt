package cafe.miafetta.tsuki.ui.state

import cafe.miafetta.tsuki.core.reminder.ReminderSubject
import cafe.miafetta.tsuki.providers.FakeArknightsAdapter
import cafe.miafetta.tsuki.providers.SklandArknightsAdapter
import cafe.miafetta.tsuki.providers.SklandGame
import org.junit.Assert.*
import org.junit.Test

// The role groups of the reminder settings page: their titles, telling same-named roles apart, and their order.
class ReminderRolesTest {
    private val doctor = UiRole("a", "", "000000001", "测试博士 · 官服 · 000000001")
    private val admin = UiRole("a", "", "1~000000011", "测试管理员", SklandGame.ENDFIELD.providerId, "官服")
    private val fake = UiRole("debug", "", "999", "模拟博士 · 官服 · 999", FakeArknightsAdapter.ID)

    @Test fun labelsNameTheRoleAndItsGame() {
        val options = ReminderRoles.options(listOf(doctor, admin))
        assertEquals(listOf("测试博士（明日方舟）", "测试管理员（终末地）"), options.map { it.label })
        assertEquals(listOf(SklandGame.ARKNIGHTS, SklandGame.ENDFIELD), options.map { it.game })
        assertEquals(listOf(doctor.key, admin.key), options.map { it.key })
        // The legacy Arknights label carries "·" as a delimiter; it never reaches a group title.
        assertTrue(options.none { "·" in it.label })
    }

    @Test fun sameNamedRolesGetServerAndUid() {
        val twin = UiRole("b", "", "000000002", "测试博士 · B服 · 000000002")
        val sameNameOtherGame = UiRole("a", "", "1~000000012", "测试博士", SklandGame.ENDFIELD.providerId, "官服")
        val options = ReminderRoles.options(listOf(doctor, twin, sameNameOtherGame))
        assertEquals(listOf("测试博士（明日方舟） 官服 UID 000000001", "测试博士（明日方舟） B服 UID 000000002", "测试博士（终末地）"),
            options.map { it.label })
        assertTrue(options.none { "·" in it.label })
    }

    @Test fun menusDisambiguateOnlyWhenNeededEvenWithEqualUidSuffixes() {
        val otherServer = doctor.copy(accountId = "b", id = "100000001", label = "测试博士 · B服 · 100000001")
        val sameServer = doctor.copy(accountId = "c", id = "200000001")
        assertEquals("测试博士", doctor.menuLabel(listOf(doctor)))
        val pair = listOf(doctor, otherServer)
        assertEquals(listOf("测试博士 官服", "测试博士 B服"), pair.map { it.menuLabel(pair) })
        val three = pair + sameServer
        assertEquals("测试博士 官服 UID 000000001", doctor.menuLabel(three))
        assertEquals("测试博士 官服 UID 200000001", sameServer.menuLabel(three))
        assertEquals("官服 UID 000000001", doctor.menuServer(three, withAccount = true))
        assertEquals("官服", doctor.menuServer(pair + sameServer.copy(accountName = "其他"), withAccount = true))
        val admins = listOf(admin, admin.copy(id = "1~200000011"))
        assertEquals("测试管理员 官服 UID 000000011", admin.menuLabel(admins))
    }

    @Test fun overviewShowsBothUidsWhenAliasesLookTheSame() {
        for ((first, second) in listOf("Café" to "Cafe\u0301", "甲" to "甲\u200B", "工作号" to "工作\u2060号")) {
            val roles = listOf(doctor.copy(accountName = first), doctor.copy(accountId = "b", accountName = second, id = "100000001"))
            assertEquals(listOf("官服 UID 000000001", "官服 UID 100000001"), roles.map { it.menuServer(roles, withAccount = true) })
        }
    }

    @Test fun theDebugFixtureIsNotListed() {
        assertEquals(listOf(doctor.key), ReminderRoles.options(listOf(fake, doctor)).map { it.key })
        assertTrue(ReminderRoles.options(listOf(fake)).isEmpty())
    }

    // Arknights groups first, then Endfield; within a game the order of the accounts and their roles is kept.
    @Test fun groupsGoGameByGameInListOrder() {
        val second = UiRole("b", "", "1~000000021", "第二管理员", SklandGame.ENDFIELD.providerId, "官服")
        val twin = UiRole("b", "", "000000002", "第二博士 · B服 · 000000002")
        val options = ReminderRoles.options(listOf(admin, doctor, fake, second, twin))
        assertEquals(listOf(doctor.key, twin.key, admin.key, second.key), options.map { it.key })
        assertEquals(listOf("测试博士（明日方舟）", "第二博士（明日方舟）", "测试管理员（终末地）", "第二管理员（终末地）"),
            options.map { it.label })
    }

    @Test fun withoutRolesNothingIsListed() {
        assertTrue(ReminderRoles.options(emptyList()).isEmpty())
    }

    @Test fun aRolesSubjectUsesItsDataSourceAccountAndId() {
        assertEquals(ReminderSubject(SklandArknightsAdapter.ID, "a", "000000001"), doctor.reminderSubject())
        assertEquals(ReminderSubject(SklandGame.ENDFIELD.providerId, "a", "1~000000011"), admin.reminderSubject())
    }
}
