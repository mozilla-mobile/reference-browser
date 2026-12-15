/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.policy

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.browser.state.state.createCustomTab
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.feature.enterprise.sso.ConsoleConfig
import mozilla.components.feature.enterprise.sso.ConsoleTokens
import mozilla.components.feature.enterprise.sso.EnterprisePolicies
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability
import mozilla.components.feature.enterprise.sso.store.EnterpriseState
import mozilla.components.feature.enterprise.sso.store.EnterpriseStore
import mozilla.components.feature.enterprise.sso.store.PolicyAction
import mozilla.components.feature.enterprise.sso.store.SsoAction
import mozilla.components.feature.enterprise.sso.store.SsoState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class PrivateBrowsingPolicyFeatureTest {
    private val signedIn =
        SsoState.SignedIn(
            ConsoleConfig("https://console.example.com"),
            "u-1",
            null,
            ConsoleTokens("access-1", "refresh-1", "Bearer", Long.MAX_VALUE, null),
            null,
            0,
        )
    private val enterpriseStore = EnterpriseStore(EnterpriseState(signedIn))
    private val normal = createTab("https://normal.example.com", id = "normal")
    private val private = createTab("https://private.example.com", id = "private", private = true)
    private val custom = createCustomTab("https://custom.example.com", id = "custom")
    private val privateCustom = createCustomTab("https://custom.example.com", id = "private-custom", private = true)

    private fun TestScope.feature(browserStore: BrowserStore): PrivateBrowsingPolicyFeature =
        PrivateBrowsingPolicyFeature(enterpriseStore, browserStore, backgroundScope).also { it.start() }

    private fun setPolicy(value: Int) =
        enterpriseStore.dispatch(
            PolicyAction.PoliciesFetched(
                EnterprisePolicies(JsonObject(mapOf("PrivateBrowsingModeAvailability" to JsonPrimitive(value)))),
            ),
        )

    private fun BrowserStore.ids() = state.tabs.map { it.id } to state.customTabs.map { it.id }

    @Test
    fun `Disabled removes the private tabs`() =
        runTest(UnconfinedTestDispatcher()) {
            val browserStore =
                BrowserStore(BrowserState(listOf(normal, private), customTabs = listOf(custom, privateCustom)))
            val feature = feature(browserStore)
            setPolicy(1)
            assertEquals(PrivateBrowsingModeAvailability.Disabled, feature.availability.value)
            assertEquals(listOf("normal") to listOf("custom"), browserStore.ids())
        }

    @Test
    fun `Forced removes the normal tabs`() =
        runTest(UnconfinedTestDispatcher()) {
            val browserStore =
                BrowserStore(BrowserState(listOf(normal, private), customTabs = listOf(custom, privateCustom)))
            feature(browserStore)
            setPolicy(2)
            assertEquals(listOf("private") to listOf("private-custom"), browserStore.ids())
        }

    @Test
    fun `a permitted tab is added and selected when no tab remains`() =
        runTest(UnconfinedTestDispatcher()) {
            val browserStore = BrowserStore(BrowserState(listOf(normal), selectedTabId = "normal"))
            feature(browserStore)
            setPolicy(2)
            val tab = browserStore.state.tabs.single()
            assertEquals("about:privatebrowsing" to true, tab.content.url to tab.content.private)
            assertEquals(tab.id, browserStore.state.selectedTabId)

            setPolicy(1)
            val blank = browserStore.state.tabs.single()
            assertEquals("about:blank" to false, blank.content.url to blank.content.private)
            assertEquals(blank.id, browserStore.state.selectedTabId)
        }

    @Test
    fun `no tab is added when the policy removes nothing`() =
        runTest(UnconfinedTestDispatcher()) {
            val browserStore = BrowserStore()
            feature(browserStore)
            setPolicy(2)
            setPolicy(1)
            assertEquals(emptyList<String>() to emptyList<String>(), browserStore.ids())
        }

    @Test
    fun `sign-out makes private browsing available and keeps the tabs`() =
        runTest(UnconfinedTestDispatcher()) {
            val browserStore = BrowserStore(BrowserState(listOf(normal)))
            val feature = feature(browserStore)
            setPolicy(1)
            enterpriseStore.dispatch(SsoAction.SignOutCompleted(200))
            assertEquals(PrivateBrowsingModeAvailability.Available, feature.availability.value)
            assertEquals(listOf("normal") to emptyList<String>(), browserStore.ids())
        }
}
