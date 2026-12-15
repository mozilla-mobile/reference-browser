/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.policy

import mozilla.components.browser.state.action.BrowserAction
import mozilla.components.browser.state.action.CustomTabListAction
import mozilla.components.browser.state.action.TabListAction
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.browser.state.state.ContentState
import mozilla.components.browser.state.state.SessionState
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability
import mozilla.components.lib.state.Middleware
import mozilla.components.lib.state.Store
import mozilla.components.support.base.log.logger.Logger

/**
 * A `BrowserStore` middleware that applies the `PrivateBrowsingModeAvailability` policy to each new tab. All the ways
 * to open a tab (the tabs tray, links from other apps, custom tabs, web extensions and the context menu) dispatch one
 * of the actions below, thus one middleware is sufficient.
 * - [PrivateBrowsingModeAvailability.Disabled]: a private tab is not added.
 * - [PrivateBrowsingModeAvailability.Forced]: a normal tab is added as a private tab. If the normal tab already has an
 *   engine session, it is not added, because an engine session cannot change to private.
 *
 * Put this middleware before the engine middleware, so that the engine session is made for the changed tab.
 *
 * [PrivateBrowsingPolicyFeature] removes the tabs that already exist when the policy changes.
 *
 * @param availability gives the current value of the policy.
 */
class PrivateBrowsingPolicyMiddleware(
    private val availability: () -> PrivateBrowsingModeAvailability,
) : Middleware<BrowserState, BrowserAction> {
    private val logger = Logger("EnterpriseSso")

    override fun invoke(
        store: Store<BrowserState, BrowserAction>,
        next: (BrowserAction) -> Unit,
        action: BrowserAction,
    ) {
        val mode = availability()
        if (mode == PrivateBrowsingModeAvailability.Available) {
            next(action)
            return
        }
        val permitted =
            when (action) {
                is TabListAction.AddTabAction ->
                    action.tab.permitted(mode) { copy(content = it) }?.let { action.copy(tab = it) }

                is TabListAction.AddMultipleTabsAction ->
                    action
                        .copy(tabs = action.tabs.mapNotNull { tab -> tab.permitted(mode) { copy(content = it) } })
                        .takeIf { it.tabs.isNotEmpty() }

                is CustomTabListAction.AddCustomTabAction ->
                    action.tab.permitted(mode) { copy(content = it) }?.let { action.copy(tab = it) }

                is TabListAction.RestoreAction -> action.restoredFor(mode)
                else -> action
            }
        if (permitted == null) {
            logger.info("PrivateBrowsingModeAvailability=$mode: the tab is not added (${action::class.simpleName})")
            return
        }
        next(permitted)
    }

    /**
     * Returns this tab if [mode] permits it, a private copy of it if [mode] forces private tabs, or null.
     *
     * @param withContent makes a copy of the tab with other content.
     */
    private fun <T : SessionState> T.permitted(
        mode: PrivateBrowsingModeAvailability,
        withContent: T.(ContentState) -> T,
    ): T? =
        when {
            mode == PrivateBrowsingModeAvailability.Disabled -> takeUnless { content.private }
            content.private -> this
            engineState.engineSession != null -> null
            else -> withContent(content.copy(private = true))
        }

    /**
     * Restores only the tabs that [mode] permits. A restored tab has saved engine state, thus a normal tab does not
     * change to private: it is not restored.
     */
    private fun TabListAction.RestoreAction.restoredFor(mode: PrivateBrowsingModeAvailability): TabListAction? {
        val forced = mode == PrivateBrowsingModeAvailability.Forced
        val tabs = tabs.filter { it.state.private == forced }
        if (tabs.isEmpty()) return null
        val selected = selectedTabId?.takeIf { id -> tabs.any { it.state.id == id } }
        return copy(tabs = tabs, selectedTabId = selected)
    }
}
