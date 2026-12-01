package cafe.miafetta.tsuki

import cafe.miafetta.tsuki.StorageContract as Storage
import cafe.miafetta.tsuki.core.AccountProblem
import cafe.miafetta.tsuki.core.RefreshFailure
import org.junit.Assert.*
import org.junit.Test

class StorageCallsTest {
    // A refused account is reported in its own words, not as a generic widget storage error.
    @Test fun everyAccountProblemHasItsOwnTextAndOtherFailuresKeepTheirs() {
        val texts = AccountProblem.entries.map { requireNotNull(accountProblemText(it.name)) { it.name } }
        assertEquals(texts.size, texts.toSet().size)
        assertTrue(texts.first().contains("10"))
        for (failure in RefreshFailure.entries.map { it.name } + listOf(null, "", "UNKNOWN")) {
            assertNull(accountProblemText(failure))
        }
    }

    @Test fun contextualFailureTextsSplitByUiContainerAndAvoidWidgetLeakage() {
        assertEquals("授权已失效", shortFailureText("AUTH_EXPIRED"))
        assertEquals("", shortFailureText("RATE_LIMIT"))
        assertEquals("数据读取失败", shortFailureText(null))
        assertEquals("", appFailureText("RATE_LIMIT"))
        assertFalse(appFailureText(null).contains("小部件"))
        assertFalse(actionFailureText(Storage.LOGIN, null).contains("小部件"))
        assertNotEquals(actionFailureText(Storage.LOGIN, "AUTH_EXPIRED"), actionFailureText(Storage.REVERIFY, "AUTH_EXPIRED"))
        assertEquals(accountProblemText(AccountProblem.ACCOUNT_CONFLICT.name),
            actionFailureText(Storage.LOGIN, AccountProblem.ACCOUNT_CONFLICT.name))
    }
}
