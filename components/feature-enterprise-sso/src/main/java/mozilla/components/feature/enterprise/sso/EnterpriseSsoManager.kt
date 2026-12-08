/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mozilla.components.support.base.log.logger.Logger
import org.json.JSONException
import org.json.JSONObject

/** The state of the enterprise SSO session. */
sealed class SsoState {
    /** No session. */
    data object SignedOut : SsoState()

    /** The SSO login page is open. The client waits for the console callback page. */
    data class AwaitingCallback(val console: ConsoleConfig, val email: String, val loginUrl: String) : SsoState()

    /** The client got the one-time token and exchanges it for session tokens. */
    data class Redeeming(val console: ConsoleConfig, val callback: SsoCallbackData) : SsoState()

    /** The session is active. */
    data class SignedIn(
        val console: ConsoleConfig,
        val userId: String,
        val email: String?,
        val tokens: ConsoleTokens,
        val lastPosture: JSONObject?,
        val refreshCount: Int,
    ) : SsoState()

    /** The sign-in or the session failed. The user must sign in again. */
    data class Failed(val reason: String) : SsoState()
}

/** An entry in the debug event log of [EnterpriseSsoManager]. */
data class SsoEvent(val timeMillis: Long, val message: String)

/**
 * Controls the enterprise SSO flow of desktop Felt:
 *
 * 1. [beginSignIn] gives the console SSO login URL. The application opens it in an engine session that has
 *    [EnterpriseSsoCallbackFeature] attached.
 * 2. The console sends the user to the identity provider and then to the callback page. The callback feature reads the
 *    one-time token and calls [onCallbackPage].
 * 3. The manager exchanges the one-time token and the device posture for session tokens.
 * 4. [accessToken] and [callConsole] give a valid access token. They refresh the tokens before they expire.
 *
 * The tokens are kept in memory only, as in desktop Felt.
 *
 * @param clientFactory makes a [ConsoleClient] for a console address.
 * @param postureProvider collects the device posture.
 * @param deviceId gives the device identifier.
 * @param scope the scope for the token exchange that starts from [onCallbackPage].
 * @param clock gives the current time in milliseconds.
 * @param refreshMarginMillis the client refreshes the tokens when they expire in less than this time.
 */
@Suppress("TooManyFunctions")
class EnterpriseSsoManager(
    private val clientFactory: (ConsoleConfig) -> ConsoleClient,
    private val postureProvider: DevicePostureProvider,
    private val deviceId: () -> String,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val refreshMarginMillis: Long = DEFAULT_REFRESH_MARGIN_MILLIS,
) {
    private val logger = Logger("EnterpriseSso")

    // Only one refresh at a time: the console rotates the refresh token, so a second refresh with the same refresh
    // token fails. Desktop Felt uses `_feltRefreshPromise` for the same reason.
    private val refreshMutex = Mutex()

    private var consoleClient: ConsoleClient? = null

    private val _state = MutableStateFlow<SsoState>(SsoState.SignedOut)

    /** The current state. */
    val state: StateFlow<SsoState> = _state.asStateFlow()

    private val _events = MutableStateFlow<List<SsoEvent>>(emptyList())

    /** The most recent events, with the newest at the end. Secrets are masked. */
    val events: StateFlow<List<SsoEvent>> = _events.asStateFlow()

    /** The identifier that this device sends to the console. */
    val deviceIdentifier: String
        get() = deviceId()

    /**
     * Starts a sign-in and returns the SSO login URL to open. A session that is active is discarded.
     *
     * @param console the console address.
     * @param email the email address of the user.
     */
    fun beginSignIn(console: ConsoleConfig, email: String): String {
        val client = clientFactory(console)
        consoleClient = client
        val url = client.ssoLoginUrl(email, deviceId())
        _state.value = SsoState.AwaitingCallback(console, email, url)
        log("Sign-in started for $email on ${console.origin}")
        return url
    }

    /** Stops a sign-in that has not completed. */
    fun cancelSignIn() {
        if (_state.value is SsoState.AwaitingCallback) {
            _state.value = SsoState.SignedOut
            log("Sign-in cancelled")
        }
    }

    /**
     * Called when a page that has a `#token_data` element sends its content.
     *
     * The data is accepted only if a sign-in is in progress and [senderUrl] is the callback page of the console. Only
     * the first callback is used, as in desktop `FeltWindowChild`.
     *
     * @return true if the data was accepted.
     */
    @Suppress("ReturnCount") // Each guard clause rejects one kind of bad callback.
    fun onCallbackPage(senderUrl: String, rawTokenData: String): Boolean {
        val current = _state.value
        if (current !is SsoState.AwaitingCallback) {
            log("Ignored token data from $senderUrl: no sign-in in progress")
            return false
        }
        if (!current.console.isSsoCallback(senderUrl)) {
            log("Ignored token data from $senderUrl: not the callback page of ${current.console.origin}")
            return false
        }
        val callback = SsoCallbackData.parse(rawTokenData)
        if (callback == null) {
            log("Ignored token data from $senderUrl: no one-time token")
            return false
        }
        if (!_state.compareAndSet(current, SsoState.Redeeming(current.console, callback))) {
            return false
        }
        log("Got callback for ${callback.email ?: current.email}, one-time token ${mask(callback.oneTimeToken)}")
        scope.launch { redeem(current.console, callback) }
        return true
    }

    private suspend fun redeem(console: ConsoleConfig, callback: SsoCallbackData) {
        val client = requireNotNull(consoleClient)
        try {
            val posture = postureProvider.collect(callback.postureConfig)
            val tokens = client.redeemOneTimeToken(callback.oneTimeToken, posture)
            _state.value =
                SsoState.SignedIn(console, callback.userId, callback.email, tokens, posture, refreshCount = 0)
            log("Signed in. Access token ${mask(tokens.accessToken)}, expires at ${tokens.expiresAtMillis}")
        } catch (e: ConsoleException) {
            fail("Token redemption refused (HTTP ${e.status})", e)
        } catch (e: IOException) {
            fail("Token redemption failed: network error", e)
        } catch (e: JSONException) {
            fail("Token redemption failed: invalid response", e)
        }
    }

    /**
     * Returns an access token that is valid for at least the refresh margin. Refreshes the tokens if necessary.
     *
     * @throws IllegalStateException if there is no session.
     * @throws ReauthRequiredException if the console refuses the refresh token. The state changes to [SsoState.Failed].
     */
    suspend fun accessToken(): String {
        val signedIn = signedInOrThrow()
        if (!signedIn.tokens.expiresSoon(clock(), refreshMarginMillis)) return signedIn.tokens.accessToken
        return refresh(signedIn.tokens.accessToken).accessToken
    }

    /** Refreshes the tokens now, also if they do not expire soon. */
    suspend fun refreshNow(): ConsoleTokens = refresh(staleAccessToken = signedInOrThrow().tokens.accessToken)

    /**
     * Refreshes the tokens, unless another caller already refreshed them while this caller waited for the lock.
     *
     * @param staleAccessToken the access token that the caller wants to replace.
     */
    private suspend fun refresh(staleAccessToken: String): ConsoleTokens = refreshMutex.withLock {
        val signedIn = signedInOrThrow()
        if (signedIn.tokens.accessToken != staleAccessToken) return@withLock signedIn.tokens

        val client = requireNotNull(consoleClient)
        val posture = postureProvider.collect(signedIn.tokens.postureConfig)
        try {
            val tokens = client.refreshTokens(signedIn.tokens.refreshToken, posture)
            _state.update { state ->
                if (state is SsoState.SignedIn) {
                    state.copy(tokens = tokens, lastPosture = posture, refreshCount = state.refreshCount + 1)
                } else {
                    state
                }
            }
            log("Tokens refreshed. Access token ${mask(tokens.accessToken)}, expires at ${tokens.expiresAtMillis}")
            tokens
        } catch (e: ReauthRequiredException) {
            fail("Refresh token refused (HTTP ${e.status}). Sign in again.", e)
            throw e
        } catch (e: ConsoleException) {
            // Desktop Felt ends the session for all refresh errors (it has a TODO to change this). Here a
            // temporary error keeps the session, and the next call tries the refresh again.
            log("Token refresh failed (HTTP ${e.status}). The session is kept.")
            throw e
        }
    }

    /**
     * Sends an authenticated request to the console. If the console answers 401 or 403, the client refreshes the tokens
     * and sends the request one more time. Desktop `ConsoleClient._fetch` does the same.
     *
     * @param path the console path, for example [ConsolePaths.WHOAMI].
     * @param postBody the JSON body for a POST request, or null for a GET request.
     */
    suspend fun callConsole(path: String, postBody: JSONObject? = null): ConsoleResponse {
        val client = requireNotNull(consoleClient) { "No session" }
        suspend fun send(token: String) =
            if (postBody == null) client.get(path, token) else client.post(path, token, postBody)

        val token = accessToken()
        var response = send(token)
        if (response.status == HTTP_UNAUTHORIZED || response.status == HTTP_FORBIDDEN) {
            log("$path answered ${response.status}. Refreshing the tokens and trying again.")
            response = send(refresh(token).accessToken)
        }
        log("${if (postBody == null) "GET" else "POST"} $path -> HTTP ${response.status}")
        return response
    }

    /** Ends the session on the console and discards the tokens. */
    suspend fun signOut() {
        val signedIn = _state.value as? SsoState.SignedIn
        val client = consoleClient
        if (signedIn != null && client != null) {
            try {
                val response = client.logout(signedIn.tokens.accessToken)
                log("POST ${ConsolePaths.SSO_LOGOUT} -> HTTP ${response.status}")
            } catch (e: IOException) {
                logger.warn("Sign-out request failed", e)
                log("Sign-out request failed: network error. The local session is discarded.")
            }
        }
        _state.value = SsoState.SignedOut
        log("Signed out")
    }

    private fun signedInOrThrow(): SsoState.SignedIn =
        _state.value as? SsoState.SignedIn ?: throw IllegalStateException("No enterprise SSO session")

    private fun fail(reason: String, throwable: Throwable) {
        logger.error(reason, throwable)
        _state.value = SsoState.Failed(reason)
        log(reason)
    }

    private fun log(message: String) {
        logger.info(message)
        _events.update { (it + SsoEvent(clock(), message)).takeLast(MAX_EVENTS) }
    }

    private companion object {
        const val DEFAULT_REFRESH_MARGIN_MILLIS = 60_000L
        const val MAX_EVENTS = 100
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
    }
}
