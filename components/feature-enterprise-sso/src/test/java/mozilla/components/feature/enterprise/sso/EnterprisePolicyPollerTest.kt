/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import mozilla.components.feature.enterprise.sso.store.EnterpriseSsoMiddleware
import mozilla.components.feature.enterprise.sso.store.EnterpriseStore
import mozilla.components.feature.enterprise.sso.store.PolicyAction
import mozilla.components.feature.enterprise.sso.store.SsoState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class EnterprisePolicyPollerTest {
    private val console = ConsoleConfig("https://console.example.com")
    private val callbackUrl = "https://console.example.com/sso/callback"
    private val tokenData = """{"one_time_token":"ott-1","user_id":"u-42"}"""
    private val fake = FakeConsole().apply { policiesBody = """{"policies":{"PrivateBrowsingModeAvailability":1}}""" }
    private val dispatched = mutableListOf<PolicyAction>()
    private lateinit var store: EnterpriseStore
    private lateinit var useCases: EnterpriseSsoUseCases

    private val policyRequests: Int
        get() = fake.requests.count { it.first.url.endsWith(ConsolePaths.POLICIES) }

    private fun TestScope.poller(): EnterprisePolicyPoller {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clientFactory = { config: ConsoleConfig ->
            ConsoleClient(fake, config, clock = { testScheduler.currentTime }, ioDispatcher = dispatcher)
        }
        store =
            EnterpriseStore(
                middleware =
                    listOf(
                        EnterpriseSsoMiddleware(clientFactory, { JsonObject(emptyMap()) }, backgroundScope),
                        { _, next, action ->
                            if (action is PolicyAction) dispatched += action
                            next(action)
                        },
                    ),
            )
        useCases =
            EnterpriseSsoUseCases(
                store,
                clientFactory,
                deviceId = { "device-1" },
                clock = { testScheduler.currentTime },
            )
        return EnterprisePolicyPoller(store, useCases, backgroundScope, intervalMillis = INTERVAL)
    }

    private fun TestScope.signIn() {
        useCases.beginSignIn(console, "nobody@example.com")
        assertTrue(useCases.onCallbackPage(callbackUrl, tokenData))
        runCurrent()
        assertTrue(store.state.sso is SsoState.SignedIn)
    }

    @Test
    fun `no request without a session`() = runTest {
        poller().start()
        advanceTimeBy(INTERVAL * 3)
        assertEquals(0, policyRequests)
        assertNull(store.state.policies)
    }

    @Test
    fun `polls when the session starts and after each interval`() = runTest {
        poller().start()
        signIn()
        assertEquals(1, policyRequests)
        assertEquals(PrivateBrowsingModeAvailability.Disabled, store.state.privateBrowsingModeAvailability)

        fake.policiesBody = """{"policies":{"PrivateBrowsingModeAvailability":2}}"""
        advanceTimeBy(INTERVAL - 1)
        assertEquals(1, policyRequests)
        advanceTimeBy(2)
        assertEquals(2, policyRequests)
        assertEquals(PrivateBrowsingModeAvailability.Forced, store.state.privateBrowsingModeAvailability)
    }

    @Test
    fun `polling stops at sign-out and starts again at the next sign-in`() = runTest {
        poller().start()
        signIn()
        useCases.signOut()
        runCurrent()
        assertNull(store.state.policies)
        advanceTimeBy(INTERVAL * 3)
        assertEquals(1, policyRequests)

        fake.oneTimeToken = "ott-1"
        signIn()
        assertEquals(2, policyRequests)
        assertEquals(PrivateBrowsingModeAvailability.Disabled, store.state.privateBrowsingModeAvailability)
    }

    @Test
    fun `a failed request keeps the last policies`() = runTest {
        poller().start()
        signIn()
        fake.policiesStatus = 500
        advanceTimeBy(INTERVAL + 1)
        assertEquals(2, policyRequests)
        assertEquals(PrivateBrowsingModeAvailability.Disabled, store.state.privateBrowsingModeAvailability)
        assertEquals(
            PolicyAction.PolicyFetchFailed("Policies request failed: Policies request failed (HTTP 500)"),
            dispatched.last(),
        )
    }

    @Test
    fun `fetchNow without a session dispatches a failure`() = runTest {
        val poller = poller()
        assertFalse(poller.fetchNow())
        assertEquals(0, policyRequests)
        assertTrue(dispatched.single() is PolicyAction.PolicyFetchFailed)
    }

    @Test
    fun `fetchNow during a session gets the policies at once`() = runTest {
        val poller = poller()
        signIn()
        assertEquals(0, policyRequests)
        assertTrue(poller.fetchNow())
        assertEquals(PrivateBrowsingModeAvailability.Disabled, store.state.privateBrowsingModeAvailability)
    }

    private companion object {
        const val INTERVAL = 60_000L
    }
}
