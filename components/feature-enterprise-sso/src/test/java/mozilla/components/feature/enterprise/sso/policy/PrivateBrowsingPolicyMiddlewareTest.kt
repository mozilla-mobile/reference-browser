/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.policy

import androidx.test.ext.junit.runners.AndroidJUnit4
import mozilla.components.browser.state.action.CustomTabListAction
import mozilla.components.browser.state.action.TabListAction
import mozilla.components.browser.state.state.createCustomTab
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.state.recover.RecoverableTab
import mozilla.components.browser.state.state.recover.TabState
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability.Available
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability.Disabled
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability.Forced
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateBrowsingPolicyMiddlewareTest {
    private var mode = Available
    private val store = BrowserStore(middleware = listOf(PrivateBrowsingPolicyMiddleware { mode }))

    private val normal = createTab("https://normal.example.com", id = "normal")
    private val private = createTab("https://private.example.com", id = "private", private = true)

    private fun privateFlags(): List<Pair<String, Boolean>> = store.state.tabs.map { it.id to it.content.private }

    private fun addBoth(availability: PrivateBrowsingModeAvailability) {
        mode = availability
        store.dispatch(TabListAction.AddTabAction(normal))
        store.dispatch(TabListAction.AddTabAction(private, select = true))
    }

    @Test
    fun `Available adds all tabs without a change`() {
        addBoth(Available)
        assertEquals(listOf(normal, private), store.state.tabs)
        assertEquals("private", store.state.selectedTabId)
    }

    @Test
    fun `Disabled does not add private tabs`() {
        addBoth(Disabled)
        assertEquals(listOf("normal" to false), privateFlags())
        // The store selects the first tab. The private tab that asked for the selection was not added.
        assertEquals("normal", store.state.selectedTabId)

        store.dispatch(TabListAction.AddMultipleTabsAction(listOf(private, normal.copy(id = "normal-2"))))
        assertEquals(listOf("normal" to false, "normal-2" to false), privateFlags())
    }

    @Test
    fun `Forced adds normal tabs as private tabs`() {
        addBoth(Forced)
        assertEquals(listOf("normal" to true, "private" to true), privateFlags())
        assertEquals(normal.content.url, store.state.tabs.first().content.url)

        store.dispatch(TabListAction.AddMultipleTabsAction(listOf(normal.copy(id = "normal-2"))))
        assertEquals(true, store.state.tabs.last().content.private)
    }

    @Test
    fun `custom tabs follow the policy`() {
        val custom = createCustomTab("https://custom.example.com", id = "custom")
        val privateCustom = createCustomTab("https://custom.example.com", id = "private-custom", private = true)

        mode = Disabled
        store.dispatch(CustomTabListAction.AddCustomTabAction(privateCustom))
        store.dispatch(CustomTabListAction.AddCustomTabAction(custom))
        assertEquals(listOf("custom" to false), store.state.customTabs.map { it.id to it.content.private })

        mode = Forced
        store.dispatch(CustomTabListAction.AddCustomTabAction(custom.copy(id = "custom-2")))
        assertEquals(true, store.state.customTabs.last().content.private)
    }

    @Test
    fun `restore adds only the permitted tabs and does not select a removed tab`() {
        val tabs =
            listOf(
                RecoverableTab(null, TabState(id = "normal", url = "https://normal.example.com")),
                RecoverableTab(null, TabState(id = "private", url = "https://private.example.com", private = true)),
            )
        mode = Disabled
        store.dispatch(TabListAction.RestoreAction(tabs, "private", TabListAction.RestoreAction.RestoreLocation.END))
        assertEquals(listOf("normal" to false), privateFlags())
        assertNull(store.state.selectedTabId)

        store.dispatch(TabListAction.RemoveAllTabsAction())
        mode = Forced
        store.dispatch(TabListAction.RestoreAction(tabs, "private", TabListAction.RestoreAction.RestoreLocation.END))
        assertEquals(listOf("private" to true), privateFlags())
        assertEquals("private", store.state.selectedTabId)
    }
}
