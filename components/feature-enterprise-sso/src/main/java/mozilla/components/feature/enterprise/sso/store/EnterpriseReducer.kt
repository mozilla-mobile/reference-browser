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
 * Gives the next [SsoState]. Each transition is allowed only from the expected state. Thus an action that comes too
 * late (for example, a refresh result after a sign-out) does not change the state.
 */
internal fun ssoReducer(state: SsoState, action: SsoAction): SsoState =
    when (action) {
        is SsoAction.SignInStarted -> SsoState.AwaitingCallback(action.console, action.email, action.loginUrl)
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
        is SsoAction.SignInFailed ->
            if (state is SsoState.Redeeming) {
                SsoState.Failed(action.reason, FailureType.SignIn)
            } else {
                state
            }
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
        is SsoAction.RefreshFailed ->
            if (state is SsoState.Refreshing) {
                SsoState.Failed(action.reason, FailureType.Refresh)
            } else {
                state
            }
        is SsoAction.SignOutCompleted -> SsoState.SignedOut
    }
