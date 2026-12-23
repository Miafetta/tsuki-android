package cafe.miafetta.tsuki.ui.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebLoginSessionTest {
    @get:Rule val directory = TemporaryFolder()
    private val marker get() = directory.root.resolve("web-login-dirty")
    private val first = Any()
    private val next = Any()

    @Test fun immediateReentryWaitsForCookieVerificationAndIgnoresDuplicateClose() = runBlocking {
        val done = CompletableDeferred<Boolean>()
        var calls = 0
        val session = WebLoginSession(marker) {
            calls++
            done.await()
        }
        assertEquals(LoginStart.NEW, session.open(first, "one"))
        assertTrue(session.ready(first, "one"))
        val closing = async(start = CoroutineStart.UNDISPATCHED) { session.close(first) }
        assertTrue(marker.exists())
        assertNotEquals("one", marker.readText())
        val opening = async(start = CoroutineStart.UNDISPATCHED) { session.open(next, "two") }
        assertFalse(opening.isCompleted)
        done.complete(true)
        closing.await()
        assertEquals(LoginStart.NEW, opening.await())
        assertTrue(session.ready(next, "two"))
        session.close(first)
        session.wipeIfStale()
        assertEquals("two", marker.readText())
        assertEquals(1, calls)
    }

    @Test fun onlyTheSameRestoredPageMayContinueAReadySession() = runBlocking {
        val session = WebLoginSession(marker) { error("Must not wipe on rotation") }
        assertEquals(LoginStart.NEW, session.open(first, "one"))
        assertTrue(session.ready(first, "one"))
        assertEquals(LoginStart.BLOCKED, session.open(next, "two"))
        session.detach(first)
        assertEquals(LoginStart.RESUME, session.open(next, "one"))
        val restored = WebLoginSession(marker) { error("Must not wipe a restored page") }
        assertEquals(LoginStart.RESUME, restored.open(first, "one"))
    }

    @Test fun failuresAndInterruptedCleanupStayDirtyEvenWhenTheLoginRouteIsRestored() = runBlocking {
        var clean = false
        val session = WebLoginSession(marker) { clean }
        assertEquals(LoginStart.NEW, session.open(first, "one"))
        assertTrue(session.ready(first, "one"))
        session.close(first)
        assertTrue(marker.exists())
        val restored = WebLoginSession(marker) { clean }
        assertEquals(LoginStart.BLOCKED, restored.open(next, "one"))
        clean = true
        assertEquals(LoginStart.NEW, restored.open(next, "one"))
        assertTrue(restored.ready(next, "one"))
        restored.close(next)
        assertFalse(marker.exists())
    }

    @Test fun oldEmptyMarkerAndKilledPreflightAreNeverResumed() = runBlocking {
        marker.createNewFile()
        var calls = 0
        val session = WebLoginSession(marker) { ++calls > 1 }
        session.wipeIfStale()
        assertTrue(marker.exists())
        assertEquals(LoginStart.NEW, session.open(first, "one"))
        val restored = WebLoginSession(marker) { ++calls > 1 }
        assertEquals(LoginStart.NEW, restored.open(next, "one"))
        assertEquals(3, calls)
    }

    @Test fun cleanupExceptionRetainsTheMarkerUntilANonLoginRestartSucceeds() = runBlocking {
        marker.writeText("one")
        WebLoginSession(marker) { throw IllegalStateException() }.wipeIfStale()
        assertTrue(marker.exists())
        WebLoginSession(marker) { true }.wipeIfStale()
        assertFalse(marker.exists())
    }

    @Test fun olderVersionsMayLeaveCookiesWithoutAMarkerAndViewFailureRequiresRetry() = runBlocking {
        var succeeds = false
        val session = WebLoginSession(marker) { succeeds }
        assertEquals(LoginStart.BLOCKED, session.open(first, "one") { true })
        assertTrue(marker.exists())
        succeeds = true
        assertEquals(LoginStart.NEW, session.open(first, "one"))
        session.close(first, cleared = false)
        assertTrue(marker.exists())
        session.wipeIfStale()
        assertFalse(marker.exists())
    }
}
