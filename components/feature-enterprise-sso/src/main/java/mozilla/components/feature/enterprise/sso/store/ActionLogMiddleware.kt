/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.store

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import mozilla.components.lib.state.Middleware
import mozilla.components.lib.state.Store

/** An action that the [EnterpriseStore] dispatched at [timeMillis]. */
data class LoggedAction(val timeMillis: Long, val action: EnterpriseAction)

/**
 * Keeps a log of the dispatched actions for debugging. The log is not part of [EnterpriseState].
 *
 * @param clock gives the current time in milliseconds.
 * @param maxEntries the number of newest entries to keep.
 */
class ActionLogMiddleware(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : Middleware<EnterpriseState, EnterpriseAction> {
    private val _entries = MutableStateFlow<List<LoggedAction>>(emptyList())

    /** The logged actions, with the newest at the end. */
    val entries: StateFlow<List<LoggedAction>> = _entries.asStateFlow()

    override fun invoke(
        store: Store<EnterpriseState, EnterpriseAction>,
        next: (EnterpriseAction) -> Unit,
        action: EnterpriseAction,
    ) {
        next(action)
        _entries.update { (it + LoggedAction(clock(), action)).takeLast(maxEntries) }
    }

    private companion object {
        const val DEFAULT_MAX_ENTRIES = 100
    }
}
