/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.store

/**
 * The reducer of the [EnterpriseStore].
 * - The policies apply only while a session exists. When the session ends (sign-out, cancel or failure), the policies
 *   are cleared.
 * - [PolicyAction.PoliciesFetched] that arrives when no session exists does not change the state.
 * - [PolicyAction.PolicyFetchFailed] keeps the last policies.
 */
internal fun enterpriseReducer(state: EnterpriseState, action: EnterpriseAction): EnterpriseState =
    when (action) {
        is SsoAction -> {
            val sso = ssoReducer(state.sso, action)
            state.copy(sso = sso, policies = state.policies.takeIf { sso.hasSession })
        }

        is PolicyAction.PoliciesFetched -> if (state.sso.hasSession) state.copy(policies = action.policies) else state
        is PolicyAction.PolicyFetchFailed -> state
    }

/**
 * Gives the next [SsoState].
 * - A sign-in does not start while a redemption or a refresh is in progress.
 * - A refresh starts only from [SsoState.SignedIn] with the stale access token.
 * - [SsoAction.SignInCancelled] and [SsoAction.SignOutCompleted] end all states.
 * - [SsoAction.TokensIssued] and [SsoAction.Failed] apply only to the request in progress. If they arrive after a
 *   sign-out, the state does not change.
 * - [SsoAction.TokensRefreshed] applies in all states. If it arrives after a sign-out, the session starts again.
 *
 * @throws IllegalArgumentException for [SsoAction.CallbackAccepted] in a state that is not [SsoState.AwaitingCallback].
 */
internal fun ssoReducer(state: SsoState, action: SsoAction): SsoState =
    when (action) {
        is SsoAction.SignInStarted -> {
            when (state) {
                is SsoState.Redeeming,
                SsoState.Refreshing -> state
                else -> SsoState.AwaitingCallback(action.console, action.email, action.loginUrl)
            }
        }

        SsoAction.SignInCancelled -> SsoState.SignedOut
        is SsoAction.CallbackRejected,
        is SsoAction.ConsoleCallCompleted -> state

        is SsoAction.CallbackAccepted -> {
            require(state is SsoState.AwaitingCallback)
            SsoState.Redeeming(state.console, action.callback)
        }

        is SsoAction.TokensIssued -> {
            if (state is SsoState.Redeeming && state.callback == action.callback) {
                SsoState.SignedIn(
                    console = state.console,
                    userId = action.callback.userId,
                    email = action.callback.email,
                    tokens = action.tokens,
                    lastPosture = action.posture,
                    refreshCount = 0,
                )
            } else {
                state
            }
        }

        is SsoAction.Failed -> {
            if (state.isRequestOf(action.type)) {
                SsoState.Failed(action.reason, action.type)
            } else {
                state
            }
        }

        is SsoAction.RefreshRequested -> {
            if (state is SsoState.SignedIn && state.tokens.accessToken == action.staleAccessToken) {
                SsoState.Refreshing
            } else {
                state
            }
        }

        is SsoAction.TokensRefreshed -> action.session
        is SsoAction.SignOutCompleted -> SsoState.SignedOut
    }

/** True if [this] is the state of the request that fails with [type]. */
private fun SsoState.isRequestOf(type: FailureType): Boolean =
    when (type) {
        FailureType.SignIn -> this is SsoState.Redeeming
        FailureType.Refresh -> this is SsoState.Refreshing
    }
