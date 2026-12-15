/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import mozilla.components.feature.enterprise.sso.store.EnterpriseAction
import mozilla.components.feature.enterprise.sso.store.EnterpriseState
import mozilla.components.feature.enterprise.sso.store.PolicyAction
import mozilla.components.lib.state.Store
import mozilla.components.support.base.log.logger.Logger

/**
 * Gets the policies from the console while an SSO session exists. It sends one request when the session starts, and
 * then one request each [intervalMillis]. Desktop Felt does the same (`RemotePoliciesProvider`, every 60 s by default).
 * The result goes into [store] as [PolicyAction.PoliciesFetched] or [PolicyAction.PolicyFetchFailed].
 *
 * The poller is not a middleware, because [useCases] need the store.
 *
 * @param store the store. It must be the store of [useCases].
 * @param useCases sends the authenticated requests. They refresh the tokens when necessary.
 * @param scope the scope for the requests. Use a scope that lives as long as the store.
 * @param intervalMillis the time between two requests.
 */
class EnterprisePolicyPoller(
    private val store: Store<EnterpriseState, EnterpriseAction>,
    private val useCases: EnterpriseSsoUseCases,
    private val scope: CoroutineScope,
    private val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
) {
    private val logger = Logger("EnterpriseSso")
    private var job: Job? = null

    /** Starts to watch the session. When a session starts, the polling starts. When it ends, the polling stops. */
    fun start() {
        if (job != null) return
        job = scope.launch {
            store.stateFlow
                .map { it.sso.hasSession }
                .distinctUntilChanged()
                .collectLatest { hasSession ->
                    while (hasSession) {
                        fetchNow()
                        delay(intervalMillis)
                    }
                }
        }
    }

    /** Stops the polling. */
    fun stop() {
        job?.cancel()
        job = null
    }

    /**
     * Gets the policies now and puts them into the store.
     *
     * @return true if the console sent valid policies.
     */
    suspend fun fetchNow(): Boolean {
        val result =
            try {
                PolicyAction.PoliciesFetched(EnterprisePolicies.parse(useCases.callConsole(ConsolePaths.POLICIES)))
            } catch (e: CancellationException) {
                // CancellationException is a subclass of IllegalStateException. Do not catch it below.
                throw e
            } catch (e: ConsoleException) {
                logger.error("Policies request failed", e)
                PolicyAction.PolicyFetchFailed("Policies request failed: ${e.message}")
            } catch (e: IOException) {
                logger.error("Policies request failed", e)
                PolicyAction.PolicyFetchFailed("Policies request failed: network error")
            } catch (e: IllegalStateException) {
                // There is no session, also when the token refresh failed.
                logger.warn("Policies request not sent", e)
                PolicyAction.PolicyFetchFailed("Policies request not sent: ${e.message}")
            }
        store.dispatch(result)
        return result is PolicyAction.PoliciesFetched
    }

    private companion object {
        /** Desktop Felt uses the same default (`enterprise.policies.live.polling_interval`). */
        const val DEFAULT_INTERVAL_MILLIS = 60_000L
    }
}
