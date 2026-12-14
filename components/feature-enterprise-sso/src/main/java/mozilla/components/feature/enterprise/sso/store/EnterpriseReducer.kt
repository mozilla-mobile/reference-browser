/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso.store

/** The reducer of the [EnterpriseStore]. */
internal fun enterpriseReducer(state: EnterpriseState, action: EnterpriseAction): EnterpriseState =
    when (action) {
        is SsoAction -> state.copy(sso = ssoReducer(state.sso, action))
    }

/**
 * Gives the next [SsoState]. Each transition is allowed only from the expected state. While a network request is in
 * progress ([SsoState.isRequestInProgress]), only the result of that request changes the state.
 */
internal fun ssoReducer(state: SsoState, action: SsoAction): SsoState =
    when (action) {
        is SsoAction.SignInStarted -> if (state.isRequestInProgress) {
            state
        } else {
            SsoState.AwaitingCallback(action.console, action.email, action.loginUrl)
        }
        SsoAction.SignInCancelled -> if (state is SsoState.AwaitingCallback) {
            SsoState.SignedOut
        } else {
            state
        }
        is SsoAction.CallbackRejected,
        is SsoAction.ConsoleCallCompleted -> state
        is SsoAction.CallbackAccepted ->
            if (state is SsoState.AwaitingCallback) {
                SsoState.Redeeming(state.console, action.callback)
            } else {
                state
            }
        is SsoAction.TokensIssued ->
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
        is SsoAction.Failed -> SsoState.Failed(action.reason, action.type)
        is SsoAction.RefreshRequested ->
            if (state is SsoState.SignedIn && state.tokens.accessToken == action.staleAccessToken) {
                SsoState.Refreshing
            } else {
                state
            }
        is SsoAction.TokensRefreshed -> if (state is SsoState.Refreshing) {
            action.session
        } else {
            state
        }
        is SsoAction.SignOutCompleted -> if (state.isRequestInProgress) state else SsoState.SignedOut
    }
