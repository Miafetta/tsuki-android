package cafe.miafetta.tsuki.ui.pages

import cafe.miafetta.tsuki.providers.SklandWebLogin
import org.junit.Assert.*
import org.junit.Test

class WebLoginNavigationTest {
    private val home = SklandWebLogin.START_URL

    @Test fun staleScriptResultsCannotDeliverAfterNavigationOrRelease() {
        val navigation = WebLoginNavigation()
        val initial = navigation.page
        assertFalse(navigation.accepts(initial, home))
        navigation.start()
        val first = navigation.page
        assertTrue(navigation.accepts(first, home))
        navigation.start()
        assertFalse(navigation.accepts(first, home))
        assertTrue(navigation.accepts(navigation.page, home + "path"))
        navigation.stop()
        assertFalse(navigation.accepts(navigation.page, home))
    }

    @Test fun onlyTheOriginCheckedBeforeLoginMaySupplyACred() {
        val navigation = WebLoginNavigation()
        navigation.start()
        val page = navigation.page
        assertTrue(navigation.accepts(page, home))
        assertTrue(navigation.accepts(page, "https://www.skland.com:443/path"))
        assertFalse(navigation.accepts(page, "https://other.skland.com/"))
        assertFalse(navigation.accepts(page, "https://www.skland.com.invalid/"))
        assertFalse(navigation.accepts(page, "https://www.skland.com@invalid/"))
        assertFalse(navigation.accepts(page, "about:blank"))
    }
}
