package cafe.miafetta.tsuki.ui.components

import cafe.miafetta.tsuki.ui.state.UiAccount
import cafe.miafetta.tsuki.ui.state.UiRole

import org.junit.Assert.*
import org.junit.Test

// The shared account row: an account goes by the same name on "我的" and on its reminder page.
class AccountRowTest {
    @Test fun invisibleAliasesUseTheSameFallbackAndNumberingAsBlankNames() {
        val names = listOf("", "\u200B", " \u2060\u200B ", "森空岛账号")
        val accounts = names.mapIndexed { index, alias -> UiAccount("a$index", alias, emptyList()) }
        accounts.forEachIndexed { index, account ->
            assertEquals("森空岛账号", accountTitle(account))
            assertEquals("${index + 1} · 森空岛账号", accountTitle(account, accounts))
        }
        assertEquals(names, accounts.map { it.name })
    }

    @Test fun duplicatesUseTheirListPositionWithoutChangingTheAliasOrExposingIds() {
        val accounts = listOf("", "主账号", " ", "备用", "备用", "森空岛账号").mapIndexed { index, name ->
            UiAccount("private-$index", name, emptyList())
        }
        assertEquals(listOf("1 · 森空岛账号", "2 · 主账号", "3 · 森空岛账号", "4 · 备用", "5 · 备用", "6 · 森空岛账号"),
            accounts.map { accountTitle(it, accounts) })
        assertEquals("", accounts.first().name)
        assertEquals("森空岛账号", accountTitle(accounts.first(), accounts.take(2)))
    }

    @Test fun aliasesThatLookLikeGeneratedTitlesCannotCollide() {
        val names = listOf("甲", "甲", "1 · 甲", "3 · 1 · 甲", "", "森空岛账号", "5 · 森空岛账号")
        val accounts = names.mapIndexed { index, name -> UiAccount("private-$index", name, emptyList()) }
        val titles = accounts.map { accountTitle(it, accounts) }
        assertEquals(listOf("1 · 甲", "2 · 甲", "3 · 1 · 甲", "4 · 3 · 1 · 甲", "5 · 森空岛账号",
            "6 · 森空岛账号", "7 · 5 · 森空岛账号"), titles)
        assertEquals(names, accounts.map { it.name })
        val unique = accounts.drop(1).take(3)
        assertEquals(unique.map { it.name }, unique.map { accountTitle(it, unique) })
    }

    @Test fun visuallyDuplicateTitlesAreNumberedWithoutRewritingAliases() {
        for ((first, second) in listOf("Café" to "Cafe\u0301", "甲" to "甲\u200B", "工作号" to "工作\u2060号")) {
            val accounts = listOf(UiAccount("a", first, emptyList()), UiAccount("b", second, emptyList()))
            assertEquals(listOf("1 · $first", "2 · $second"), accounts.map { accountTitle(it, accounts) })
            assertEquals(second, accountTitle(accounts.last(), accounts.takeLast(1)))
        }
    }

    @Test fun distinctAliasesKeepTheirAccentsAndShapingCharacters() {
        val names = listOf("Cafe", "Café", "👩\u200D💻", "👩💻", "می\u200Cروم", "میروم")
        val accounts = names.mapIndexed { index, name -> UiAccount("a$index", name, emptyList()) }
        assertEquals(names, accounts.map { accountTitle(it, accounts) })
    }

    @Test fun anAccountGoesByItsAliasOrItsPlatform() {
        val role = UiRole("a", "", "000000001", "测试博士 · 官服 · 000000001")
        assertEquals("主账号", accountTitle(UiAccount("a", "主账号", listOf(role))))
        // Unnamed: the platform, never one of its roles.
        assertEquals("森空岛账号", accountTitle(UiAccount("a", "", listOf(role))))
        assertEquals("森空岛账号", accountTitle(UiAccount("a", "  ", emptyList())))
    }
}
