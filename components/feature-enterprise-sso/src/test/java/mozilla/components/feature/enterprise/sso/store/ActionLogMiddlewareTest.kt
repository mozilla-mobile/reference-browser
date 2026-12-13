/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.store

import kotlinx.serialization.json.JsonObject
import mozilla.components.feature.enterprise.sso.ConsoleConfig
import mozilla.components.feature.enterprise.sso.ConsoleTokens
import mozilla.components.feature.enterprise.sso.SsoCallbackData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ActionLogMiddlewareTest {
    private var now = 0L

    @Test
    fun `log has each action with its time and keeps the newest entries`() {
        val log = ActionLogMiddleware(clock = { now }, maxEntries = 3)
        val store = EnterpriseStore(middleware = listOf(log))

        val actions = (1..5).map { SsoAction.ConsoleCallCompleted("GET", "/path-$it", 200) }
        actions.forEach {
            now += 10
            store.dispatch(it)
        }

        assertEquals(listOf(30L, 40L, 50L), log.entries.value.map { it.timeMillis })
        assertEquals(actions.takeLast(3), log.entries.value.map { it.action })
    }

    @Test
    fun `log has actions that do not change the state`() {
        val log = ActionLogMiddleware(clock = { now })
        val store = EnterpriseStore(middleware = listOf(log))

        store.dispatch(SsoAction.SignInCancelled)

        assertEquals(SsoState.SignedOut, store.state.sso)
        assertEquals(listOf<EnterpriseAction>(SsoAction.SignInCancelled), log.entries.value.map { it.action })
    }

    @Test
    fun `logged actions do not show secrets`() {
        val console = ConsoleConfig("https://console.example.com")
        val callback = SsoCallbackData("ott-secret-1", "u-1", null, null)
        val tokens = ConsoleTokens("access-secret-1", "refresh-secret-1", "Bearer", 0L, null)
        val session = SsoState.SignedIn(console, "u-1", null, tokens, JsonObject(emptyMap()), 1)
        val actions =
            listOf(
                SsoAction.CallbackAccepted(callback),
                SsoAction.TokensIssued(callback, tokens, JsonObject(emptyMap())),
                SsoAction.RefreshRequested("access-secret-1"),
                SsoAction.TokensRefreshed(session),
            )

        for (text in actions.map { it.toString() }) {
            for (secret in listOf("ott-secret-1", "access-secret-1", "refresh-secret-1")) {
                assertFalse("$secret in $text", text.contains(secret))
            }
        }
    }
}
