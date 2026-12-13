/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EnterpriseSsoManagerTest {
    private val console = ConsoleConfig("https://console.example.com")
    private val callbackUrl = "https://console.example.com/sso/callback?code=abc"
    private val tokenData = """{"one_time_token":"ott-1","user_id":"u-42","email":"nobody@example.com","posture":{}}"""

    private var now = 1_000_000L
    private val fake = FakeConsole()
    private val postureCalls = mutableListOf<JsonObject?>()

    private fun TestScope.manager(): EnterpriseSsoManager {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return EnterpriseSsoManager(
            clientFactory = { ConsoleClient(fake, it, clock = { now }, ioDispatcher = dispatcher) },
            postureProvider = {
                postureCalls += it
                buildJsonObject { put("os", buildJsonObject { put("name", "Android") }) }
            },
            deviceId = { "device-1" },
            scope = this,
            clock = { now },
        )
    }

    @Test
    fun `login URL has the parameters that desktop Felt sends`() = runTest {
        val url = manager().beginSignIn(console, "a+b@example.com")
        assertEquals(
            "https://console.example.com/sso/login" +
                "?target=browser&email=a%2Bb%40example.com&deviceId=device-1&version=v2",
            url,
        )
    }

    @Test
    fun `callback redeems the one-time token with the posture`() = runTest {
        val manager = manager()
        manager.beginSignIn(console, "nobody@example.com")

        assertTrue(manager.onCallbackPage(callbackUrl, tokenData))
        advanceUntilIdle()

        val state = manager.state.value as SsoState.SignedIn
        assertEquals("u-42", state.userId)
        assertEquals("access-1", state.tokens.accessToken)
        assertEquals(now + 3600_000L, state.tokens.expiresAtMillis)

        val (request, body) = fake.requests.single()
        assertEquals("https://console.example.com/api/browser/sso/token", request.url)
        val json = parseJson(body)
        assertEquals("one_time_token", json.string("grant_type"))
        assertEquals("ott-1", json.string("one_time_token"))
        assertEquals("Android", json["posture"]?.jsonObject?.get("os")?.jsonObject?.string("name"))
        // Fields that are null are not sent.
        assertFalse(json.containsKey("refresh_token"))
        assertNull(request.headers?.get("Authorization"))
        // The posture config of the callback goes to the posture provider.
        assertEquals("{}", postureCalls.single().toString())
    }

    @Test
    fun `callback from another origin or path is ignored`() = runTest {
        val manager = manager()
        manager.beginSignIn(console, "nobody@example.com")

        assertFalse(manager.onCallbackPage("https://evil.example.com/sso/callback?x", tokenData))
        assertFalse(manager.onCallbackPage("http://console.example.com/sso/callback?x", tokenData))
        assertFalse(manager.onCallbackPage("https://console.example.com:8443/sso/callback?x", tokenData))
        assertFalse(manager.onCallbackPage("https://console.example.com/other?x", tokenData))
        assertFalse(manager.onCallbackPage("https://user@console.example.com/sso/callback", tokenData))
        advanceUntilIdle()

        assertTrue(manager.state.value is SsoState.AwaitingCallback)
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `callback without a sign-in, a token or a user id is ignored`() = runTest {
        val manager = manager()
        assertFalse(manager.onCallbackPage(callbackUrl, tokenData))

        manager.beginSignIn(console, "nobody@example.com")
        assertFalse(manager.onCallbackPage(callbackUrl, """{"one_time_token":"","user_id":"u"}"""))
        assertFalse(manager.onCallbackPage(callbackUrl, """{"one_time_token":"ott-1"}"""))
        assertFalse(manager.onCallbackPage(callbackUrl, "not json"))
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun `only the first callback is used`() = runTest {
        val manager = manager()
        manager.beginSignIn(console, "nobody@example.com")

        assertTrue(manager.onCallbackPage(callbackUrl, tokenData))
        assertFalse(manager.onCallbackPage(callbackUrl, tokenData))
        advanceUntilIdle()

        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `refused redemption fails the sign-in`() = runTest {
        val manager = manager()
        fake.tokenStatusOverride = 403
        manager.beginSignIn(console, "nobody@example.com")
        manager.onCallbackPage(callbackUrl, tokenData)
        advanceUntilIdle()

        assertEquals(
            SsoState.Failed("Token redemption failed: Console refused the one-time token (HTTP 403)"),
            manager.state.value,
        )
    }

    @Test
    fun `access token is refreshed when it expires soon`() = runTest {
        val manager = signedIn()

        assertEquals("access-1", manager.accessToken())
        now += 3600_000L - 30_000L // 30 seconds before expiry, inside the 60 second margin.
        assertEquals("access-2", manager.accessToken())

        val body = parseJson(fake.requests.last().second)
        assertEquals("refresh_token", body.string("grant_type"))
        assertEquals("refresh-1", body.string("refresh_token"))
        assertTrue(body.containsKey("posture"))
        assertFalse(body.containsKey("one_time_token"))
        assertEquals(1, (manager.state.value as SsoState.SignedIn).refreshCount)
    }

    @Test
    fun `concurrent refreshes send one refresh request`() = runTest {
        val manager = signedIn()
        now += 3600_000L

        val first = async { manager.accessToken() }
        val second = async { manager.accessToken() }

        assertEquals("access-2", first.await())
        assertEquals("access-2", second.await())
        assertEquals(
            1,
            fake.requests.count { parseJson(it.second).string("grant_type") == "refresh_token" },
        )
    }

    @Test
    fun `refused refresh token needs a new sign-in`() = runTest {
        val manager = signedIn()
        fake.refreshToken = "rotated-elsewhere"

        try {
            manager.refreshNow()
            fail("Expected ReauthRequiredException")
        } catch (e: ReauthRequiredException) {
            assertEquals(401, e.status)
        }
        assertTrue(manager.state.value is SsoState.Failed)
    }

    @Test
    fun `temporary refresh error keeps the session`() = runTest {
        val manager = signedIn()
        fake.tokenStatusOverride = 503

        try {
            manager.refreshNow()
            fail("Expected ConsoleException")
        } catch (e: ConsoleException) {
            assertEquals(503, e.status)
        }
        assertTrue(manager.state.value is SsoState.SignedIn)
    }

    @Test
    fun `console call sends the bearer token and retries one time after 401`() = runTest {
        val manager = signedIn()

        assertEquals(200, manager.callConsole(ConsolePaths.WHOAMI).status)
        assertEquals("Bearer access-1", fake.requests.last().first.headers?.get("Authorization"))

        // The console no longer accepts the access token. The manager refreshes and tries again with the new token.
        fake.accessToken = "revoked"
        fake.requests.clear()
        val response = manager.callConsole(ConsolePaths.WHOAMI)

        assertEquals(200, response.status)
        assertEquals(3, fake.requests.size)
        assertEquals("Bearer access-1", fake.requests[0].first.headers?.get("Authorization"))
        assertEquals("refresh_token", parseJson(fake.requests[1].second).string("grant_type"))
        assertEquals("Bearer access-2", fake.requests[2].first.headers?.get("Authorization"))
    }

    @Test
    fun `sign-out calls the console and discards the tokens`() = runTest {
        val manager = signedIn()
        manager.signOut()

        assertEquals(SsoState.SignedOut, manager.state.value)
        val (request, _) = fake.requests.last()
        assertEquals("https://console.example.com/sso/logout", request.url)
        assertEquals("", fake.accessToken)
    }

    @Test
    fun `secrets are masked in toString`() = runTest {
        val manager = signedIn()
        val text = (manager.state.value as SsoState.SignedIn).tokens.toString()
        assertFalse(text.contains("refresh-1"))
        assertFalse(manager.events.value.any { it.message.contains("ott-1") || it.message.contains("access-1") })
    }

    @Test
    fun `invalid token response fails the sign-in`() = runTest {
        val manager = manager()
        fake.tokenBodyOverride = """{"access_token":"a"}"""
        manager.beginSignIn(console, "nobody@example.com")
        manager.onCallbackPage(callbackUrl, tokenData)
        advanceUntilIdle()

        val state = manager.state.value as SsoState.Failed
        assertTrue(state.reason, state.reason.startsWith("Token redemption failed: Invalid token response"))
    }

    @Test
    fun `callback data with null or unknown fields is parsed`() {
        val data =
            SsoCallbackData.parse("""{"one_time_token":"t","user_id":"u","email":null,"posture":null,"extra":1}""")
        assertEquals(SsoCallbackData("t", "u", null, null), data)
        assertNull(SsoCallbackData.parse("""{"one_time_token":"t","user_id":null}"""))
        assertNull(SsoCallbackData.parse("""["not", "an", "object"]"""))
    }

    @Test
    fun `callback script message is parsed from its JSON text`() {
        // GeckoView gives an org.json object. Only its JSON text form is used, so a string stands in for it here.
        val message = """{"type":"token_data","data":"{\"one_time_token\":\"t\"}"}"""
        val parsed = EnterpriseSsoCallbackFeature.parseMessage(message)
        assertEquals("token_data", parsed?.type)
        assertEquals("""{"one_time_token":"t"}""", parsed?.data)
        assertNull(EnterpriseSsoCallbackFeature.parseMessage("not json"))
    }

    private suspend fun TestScope.signedIn(): EnterpriseSsoManager {
        val manager = manager()
        manager.beginSignIn(console, "nobody@example.com")
        manager.onCallbackPage(callbackUrl, tokenData)
        advanceUntilIdle()
        check(manager.state.value is SsoState.SignedIn)
        fake.requests.clear()
        return manager
    }
}
