/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import mozilla.components.feature.enterprise.sso.ConsoleClient
import mozilla.components.feature.enterprise.sso.ConsoleConfig
import mozilla.components.feature.enterprise.sso.ConsoleTokens
import mozilla.components.feature.enterprise.sso.FakeConsole
import mozilla.components.feature.enterprise.sso.SsoCallbackData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class EnterpriseSsoMiddlewareTest {
    private val console = ConsoleConfig("https://console.example.com")
    private val fake =
        FakeConsole().apply {
            accessToken = "access-0"
            refreshToken = "refresh-0"
        }
    private val session =
        SsoState.SignedIn(
            console = console,
            userId = "u-1",
            email = null,
            tokens = ConsoleTokens("access-0", "refresh-0", "Bearer", 0L, null),
            lastPosture = null,
            refreshCount = 0,
        )

    private fun TestScope.store(
        initial: SsoState = session,
        scope: CoroutineScope = this,
    ): EnterpriseStore {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val middleware =
            EnterpriseSsoMiddleware(
                clientFactory = { ConsoleClient(fake, it, ioDispatcher = dispatcher) },
                postureProvider = { JsonObject(emptyMap()) },
                scope = scope,
            )
        return EnterpriseStore(EnterpriseState(initial), listOf(middleware))
    }

    @Test
    fun `many refresh requests start one refresh`() = runTest {
        val store = store()
        repeat(3) { store.dispatch(SsoAction.RefreshRequested("access-0")) }
        advanceUntilIdle()

        assertEquals(1, fake.requests.size)
        val state = store.state.sso as SsoState.SignedIn
        assertEquals("access-1", state.tokens.accessToken)
        assertEquals(1, state.refreshCount)
    }

    @Test
    fun `refresh request with a replaced access token starts no refresh`() = runTest {
        val store = store()
        store.dispatch(SsoAction.RefreshRequested("access-old"))
        advanceUntilIdle()

        assertTrue(fake.requests.isEmpty())
        assertEquals(session, store.state.sso)
    }

    @Test
    fun `refused refresh token ends the session`() = runTest {
        fake.refreshToken = "rotated-elsewhere"
        assertRefreshFails(expectedText = "HTTP 401")
    }

    @Test
    fun `temporary refresh error ends the session`() = runTest {
        fake.tokenStatusOverride = 503
        assertRefreshFails(expectedText = "HTTP 503")
    }

    @Test
    fun `cancelled refresh ends the session`() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val store = store(scope = scope)
        store.dispatch(SsoAction.RefreshRequested("access-0"))
        assertEquals(SsoState.Refreshing, store.state.sso)

        // The scope is cancelled before the refresh coroutine starts, so the coroutine body never runs.
        scope.cancel()
        advanceUntilIdle()

        val state = store.state.sso as SsoState.Failed
        assertEquals(FailureType.Refresh, state.type)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `many accepted callbacks start one redemption`() = runTest {
        fake.oneTimeToken = "ott-1"
        val store = store(initial = SsoState.AwaitingCallback(console, "nobody@example.com", "https://login"))
        val callback = SsoCallbackData("ott-1", "u-1", null, null)
        repeat(2) { store.dispatch(SsoAction.CallbackAccepted(callback)) }
        advanceUntilIdle()

        assertEquals(1, fake.requests.size)
        assertTrue(store.state.sso is SsoState.SignedIn)
    }

    private fun TestScope.assertRefreshFails(expectedText: String) {
        val store = store()
        store.dispatch(SsoAction.RefreshRequested("access-0"))
        advanceUntilIdle()

        val state = store.state.sso as SsoState.Failed
        assertEquals(FailureType.Refresh, state.type)
        assertTrue(state.reason, state.reason.contains(expectedText))
    }
}
