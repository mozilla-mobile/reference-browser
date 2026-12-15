/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mozilla.components.feature.enterprise.sso.ConsoleConfig
import mozilla.components.feature.enterprise.sso.ConsoleTokens
import mozilla.components.feature.enterprise.sso.EnterprisePolicies
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability
import mozilla.components.feature.enterprise.sso.SsoCallbackData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EnterpriseReducerTest {
    private val console = ConsoleConfig("https://console.example.com")
    private val callback = SsoCallbackData("ott-1", "u-1", "nobody@example.com", null)
    private val tokens = ConsoleTokens("access-1", "refresh-1", "Bearer", 1000L, null)
    private val awaiting = SsoState.AwaitingCallback(console, "nobody@example.com", "https://login")
    private val redeeming = SsoState.Redeeming(console, callback)
    private val signedIn = SsoState.SignedIn(console, "u-1", "nobody@example.com", tokens, null, 0)
    private val allStates =
        listOf(
            SsoState.SignedOut,
            awaiting,
            redeeming,
            signedIn,
            SsoState.Refreshing,
            SsoState.Failed("x", FailureType.SignIn),
        )

    @Test
    fun `enterprise reducer reduces the sso state`() {
        val state = enterpriseReducer(EnterpriseState(), SsoAction.SignInStarted(console, "e", "https://login"))
        assertEquals(EnterpriseState(SsoState.AwaitingCallback(console, "e", "https://login")), state)
    }

    @Test
    fun `sign-in start replaces all states except a request in progress`() {
        for (state in allStates) {
            val next = ssoReducer(state, SsoAction.SignInStarted(console, awaiting.email, awaiting.loginUrl))
            if (state is SsoState.Redeeming || state is SsoState.Refreshing) {
                assertSame(state, next)
            } else {
                assertEquals(awaiting, next)
            }
        }
    }

    @Test
    fun `cancel ends all states`() {
        // EnterpriseSsoUseCases.cancelSignIn() dispatches the action only while the state is AwaitingCallback.
        for (state in allStates) {
            assertEquals("$state", SsoState.SignedOut, ssoReducer(state, SsoAction.SignInCancelled))
        }
    }

    @Test
    fun `log-only actions do not change the state`() {
        for (state in allStates) {
            assertSame("$state", state, ssoReducer(state, SsoAction.CallbackRejected("https://x", "reason")))
            assertSame("$state", state, ssoReducer(state, SsoAction.ConsoleCallCompleted("GET", "/x", 200)))
        }
    }

    @Test
    fun `callback is accepted only while awaiting it`() {
        assertEquals(redeeming, ssoReducer(awaiting, SsoAction.CallbackAccepted(callback)))
        // EnterpriseSsoUseCases.onCallbackPage() dispatches the action only while the state is AwaitingCallback.
        for (state in allStates - awaiting) {
            assertThrows(state.toString(), IllegalArgumentException::class.java) {
                ssoReducer(state, SsoAction.CallbackAccepted(callback))
            }
        }
    }

    @Test
    fun `issued tokens sign in only for the callback that is redeemed`() {
        assertEquals(
            signedIn.copy(lastPosture = emptyPosture),
            ssoReducer(redeeming, SsoAction.TokensIssued(callback, tokens, emptyPosture)),
        )
        val other = SsoCallbackData("ott-2", "u-2", null, null)
        assertSame(redeeming, ssoReducer(redeeming, SsoAction.TokensIssued(other, tokens, emptyPosture)))
        assertEquals(
            SsoState.SignedOut,
            ssoReducer(SsoState.SignedOut, SsoAction.TokensIssued(callback, tokens, emptyPosture)),
        )
    }

    @Test
    fun `refresh starts only from a session with the stale access token`() {
        assertEquals(SsoState.Refreshing, ssoReducer(signedIn, SsoAction.RefreshRequested("access-1")))
        // The tokens were already replaced: no new refresh.
        assertSame(signedIn, ssoReducer(signedIn, SsoAction.RefreshRequested("access-0")))
        // A refresh is in progress: no second refresh.
        assertEquals(SsoState.Refreshing, ssoReducer(SsoState.Refreshing, SsoAction.RefreshRequested("access-1")))
        assertEquals(SsoState.SignedOut, ssoReducer(SsoState.SignedOut, SsoAction.RefreshRequested("access-1")))
    }

    @Test
    fun `refreshed tokens give the refreshed session`() {
        val refreshed = signedIn.copy(tokens = tokens.copy(accessToken = "access-2"), refreshCount = 1)
        assertEquals(refreshed, ssoReducer(SsoState.Refreshing, SsoAction.TokensRefreshed(refreshed)))
    }

    @Test
    fun `sign-out ends all states`() {
        for (state in allStates) {
            assertEquals(SsoState.SignedOut, ssoReducer(state, SsoAction.SignOutCompleted(200)))
        }
    }

    @Test
    fun `failure applies only to the request in progress`() {
        val requestOf = mapOf(FailureType.SignIn to redeeming, FailureType.Refresh to SsoState.Refreshing)
        for ((type, request) in requestOf) {
            val action = SsoAction.Failed("reason", type)
            for (state in allStates) {
                val next = ssoReducer(state, action)
                if (state == request) {
                    assertEquals(SsoState.Failed("reason", type), next)
                } else {
                    // For example, a result that arrives after a sign-out.
                    assertSame(state, next)
                }
            }
        }
    }

    @Test
    fun `policies apply only while a session exists`() {
        val action = PolicyAction.PoliciesFetched(forced)
        for (state in allStates) {
            val next = enterpriseReducer(EnterpriseState(state), action)
            if (state.hasSession) {
                assertEquals("$state", EnterpriseState(state, forced), next)
            } else {
                // For example, a result that arrives after a sign-out.
                assertEquals("$state", EnterpriseState(state), next)
            }
        }
    }

    @Test
    fun `policies are cleared when the session ends`() {
        val withPolicies = EnterpriseState(signedIn, forced)
        val endActions =
            listOf(
                SsoAction.SignOutCompleted(200),
                SsoAction.SignInCancelled,
                SsoAction.SignInStarted(console, "e", "u"),
            )
        for (action in endActions) {
            assertNull("$action", enterpriseReducer(withPolicies, action).policies)
        }
        val refreshing = enterpriseReducer(withPolicies, SsoAction.RefreshRequested("access-1"))
        assertEquals(EnterpriseState(SsoState.Refreshing, forced), refreshing)
        val failed = enterpriseReducer(refreshing, SsoAction.Failed("reason", FailureType.Refresh))
        assertEquals(EnterpriseState(SsoState.Failed("reason", FailureType.Refresh)), failed)
        assertEquals(PrivateBrowsingModeAvailability.Available, failed.privateBrowsingModeAvailability)
    }

    @Test
    fun `policies stay after a refresh and after a failed policies request`() {
        val withPolicies = EnterpriseState(SsoState.Refreshing, forced)
        val refreshed = enterpriseReducer(withPolicies, SsoAction.TokensRefreshed(signedIn))
        assertEquals(EnterpriseState(signedIn, forced), refreshed)
        assertEquals(PrivateBrowsingModeAvailability.Forced, refreshed.privateBrowsingModeAvailability)
        assertSame(refreshed, enterpriseReducer(refreshed, PolicyAction.PolicyFetchFailed("reason")))
    }

    private companion object {
        val forced = EnterprisePolicies(JsonObject(mapOf("PrivateBrowsingModeAvailability" to JsonPrimitive(2))))
        val emptyPosture = JsonObject(emptyMap())
    }
}
