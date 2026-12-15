/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.policy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import mozilla.components.browser.state.action.CustomTabListAction
import mozilla.components.browser.state.action.TabListAction
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability
import mozilla.components.feature.enterprise.sso.store.EnterpriseAction
import mozilla.components.feature.enterprise.sso.store.EnterpriseState
import mozilla.components.lib.state.Store
import mozilla.components.support.base.log.logger.Logger

/**
 * Applies the `PrivateBrowsingModeAvailability` policy to the tabs that exist when the policy changes. Use it with
 * [PrivateBrowsingPolicyMiddleware], which applies the policy to the new tabs.
 * - [PrivateBrowsingModeAvailability.Disabled]: removes the private tabs and the private custom tabs.
 * - [PrivateBrowsingModeAvailability.Forced]: removes the normal tabs and the normal custom tabs.
 *
 * If the feature removed tabs and no tab remains, it adds one tab that the policy permits and selects it, as the "new
 * tab" button of the tabs tray does.
 *
 * @param enterpriseStore the store that has the policies.
 * @param browserStore the store that has the tabs.
 * @param scope the scope that watches the policy. Use a scope that lives as long as the stores.
 */
class PrivateBrowsingPolicyFeature(
    enterpriseStore: Store<EnterpriseState, EnterpriseAction>,
    private val browserStore: BrowserStore,
    private val scope: CoroutineScope,
) {
    private val logger = Logger("EnterpriseSso")
    private var job: Job? = null

    /** The current value of the policy, for the UI. */
    val availability: StateFlow<PrivateBrowsingModeAvailability> =
        enterpriseStore.stateFlow
            .map { it.privateBrowsingModeAvailability }
            .stateIn(scope, SharingStarted.Eagerly, enterpriseStore.state.privateBrowsingModeAvailability)

    /** Starts to watch the policy. Each change of the policy removes the tabs that it does not permit. */
    fun start() {
        if (job != null) return
        job = scope.launch { availability.collect(::apply) }
    }

    /** Stops to watch the policy. */
    fun stop() {
        job?.cancel()
        job = null
    }

    private fun apply(mode: PrivateBrowsingModeAvailability) {
        val removePrivate =
            when (mode) {
                PrivateBrowsingModeAvailability.Available -> return
                PrivateBrowsingModeAvailability.Disabled -> true
                PrivateBrowsingModeAvailability.Forced -> false
            }
        val state = browserStore.state
        val tabsToRemove = state.tabs.count { it.content.private == removePrivate }
        val customTabsToRemove = state.customTabs.filter { it.content.private == removePrivate }
        if (tabsToRemove == 0 && customTabsToRemove.isEmpty()) return

        logger.info(
            "PrivateBrowsingModeAvailability=$mode: removing $tabsToRemove tabs and ${customTabsToRemove.size} custom tabs",
        )
        browserStore.dispatch(
            if (removePrivate) TabListAction.RemoveAllPrivateTabsAction else TabListAction.RemoveAllNormalTabsAction,
        )
        customTabsToRemove.forEach { browserStore.dispatch(CustomTabListAction.RemoveCustomTabAction(it.id)) }

        if (browserStore.state.tabs.isEmpty()) {
            val tab = if (removePrivate) createTab(BLANK_PAGE) else createTab(PRIVATE_PAGE, private = true)
            browserStore.dispatch(TabListAction.AddTabAction(tab, select = true))
        }
    }

    private companion object {
        const val BLANK_PAGE = "about:blank"
        const val PRIVATE_PAGE = "about:privatebrowsing"
    }
}
