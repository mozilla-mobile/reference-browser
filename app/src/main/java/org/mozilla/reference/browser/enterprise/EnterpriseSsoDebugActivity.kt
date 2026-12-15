/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.reference.browser.enterprise

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import mozilla.components.browser.state.selector.normalTabs
import mozilla.components.browser.state.selector.privateTabs
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.feature.enterprise.sso.ConsoleConfig
import mozilla.components.feature.enterprise.sso.ConsoleException
import mozilla.components.feature.enterprise.sso.ConsolePaths
import mozilla.components.feature.enterprise.sso.mask
import mozilla.components.feature.enterprise.sso.store.EnterpriseState
import mozilla.components.feature.enterprise.sso.store.SsoState
import org.mozilla.reference.browser.ext.components

/**
 * Debug UI for the enterprise SSO prototype. It shows the SSO state of the store, the masked tokens, the posture that
 * was sent, the console responses and the log of dispatched actions. The text is not localized because this screen is
 * for developers only.
 *
 * For automated tests, these intent extras are accepted (the debug build exports this activity):
 * - `console_url` and `email` fill in the fields.
 * - `auto_sign_in=true` starts the sign-in.
 * - `auto_verify=true` calls whoami, refreshes the tokens and calls whoami again after sign-in.
 * - `fetch_policies=true` gets the policies from the console now, and applies them.
 * - `auto_sign_out=true` signs out.
 */
@SuppressLint("SetTextI18n")
class EnterpriseSsoDebugActivity : AppCompatActivity() {
    private val scope = MainScope()
    private val sso
        get() = components.enterpriseSso

    private val useCases
        get() = sso.useCases

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private lateinit var consoleUrlField: EditText
    private lateinit var emailField: EditText
    private lateinit var stateView: TextView
    private lateinit var responseView: TextView
    private lateinit var postureView: TextView
    private lateinit var actionLogView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Enterprise SSO (prototype)"
        setContentView(buildLayout())

        // Add the sink before handleIntent(), so that it also gets the actions of an automatic sign-in.
        val actionLog = sso.actionLogSink.lines
        scope.launch {
            combine(sso.store.stateFlow, actionLog, components.core.store.stateFlow, ::Triple).collect {
                (state, log, browserState) ->
                render(state, log, browserState)
            }
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun handleIntent(intent: Intent) {
        intent.getStringExtra(EXTRA_CONSOLE_URL)?.let { consoleUrlField.setText(it) }
        intent.getStringExtra(EXTRA_EMAIL)?.let { emailField.setText(it) }
        val autoVerify = intent.getBooleanExtra(EXTRA_AUTO_VERIFY, false)
        if (intent.getBooleanExtra(EXTRA_AUTO_SIGN_IN, false)) signIn()
        if (autoVerify) scope.launch { verify() }
        if (intent.getBooleanExtra(EXTRA_FETCH_POLICIES, false)) scope.launch { fetchPolicies() }
        if (intent.getBooleanExtra(EXTRA_AUTO_SIGN_OUT, false)) scope.launch { useCases.signOut() }
    }

    private suspend fun fetchPolicies() {
        val applied = sso.policyPoller.fetchNow()
        responseView.text = "Fetch policies\n" + if (applied) "applied" else "failed (see the dispatched actions)"
    }

    private fun signIn() {
        val console =
            try {
                ConsoleConfig(consoleUrlField.text.toString().trim())
            } catch (e: IllegalArgumentException) {
                responseView.text = "Invalid console address: ${e.message}"
                return
            }
        val email = emailField.text.toString().trim()
        prefs.edit {
            putString(EXTRA_CONSOLE_URL, console.baseUrl)
            putString(EXTRA_EMAIL, email)
        }
        val loginUrl =
            try {
                useCases.beginSignIn(console, email)
            } catch (e: IllegalStateException) {
                responseView.text = e.message
                return
            }
        startActivity(EnterpriseSsoLoginActivity.intent(this, loginUrl))
    }

    /** Waits for the sign-in to complete, then checks the access token, the refresh and the rotated access token. */
    private suspend fun verify() {
        val state = sso.store.stateFlow.first { it.sso is SsoState.SignedIn || it.sso is SsoState.Failed }.sso
        if (state !is SsoState.SignedIn) return
        call("GET ${ConsolePaths.WHOAMI}") {
            useCases.callConsole(ConsolePaths.WHOAMI).let { "HTTP ${it.status}\n${it.body}" }
        }
        call("Refresh") { useCases.refreshNow().toString() }
        call("GET ${ConsolePaths.WHOAMI} (after refresh)") {
            useCases.callConsole(ConsolePaths.WHOAMI).let { "HTTP ${it.status}\n${it.body}" }
        }
        responseView.append("\n\nverify: done")
    }

    private suspend fun call(label: String, block: suspend () -> String) {
        val result =
            try {
                block()
            } catch (e: ConsoleException) {
                "Console error: HTTP ${e.status}: ${e.message}"
            } catch (e: IOException) {
                "Network error: ${e.message}"
            } catch (e: IllegalStateException) {
                "Error: ${e.message}"
            }
        responseView.text = "$label\n${prettyJson(result)}"
    }

    private fun render(enterpriseState: EnterpriseState, log: List<ActionLogLine>, browserState: BrowserState) {
        val state = enterpriseState.sso
        val lines = mutableListOf("device id: ${useCases.deviceIdentifier}")
        when (state) {
            SsoState.SignedOut -> lines.add(0, "state: SIGNED_OUT")
            is SsoState.AwaitingCallback -> {
                lines.add(0, "state: AWAITING_CALLBACK")
                lines += "console: ${state.console.origin}"
                lines += "login url: ${state.loginUrl}"
            }
            is SsoState.Redeeming -> {
                lines.add(0, "state: REDEEMING")
                lines += "user id: ${state.callback.userId}"
            }
            is SsoState.SignedIn -> {
                val remaining = (state.tokens.expiresAtMillis - System.currentTimeMillis()) / MILLIS_PER_SECOND
                lines.add(0, "state: SIGNED_IN")
                lines += "console: ${state.console.origin}"
                lines += "user id: ${state.userId}"
                lines += "email: ${state.email}"
                lines += "access token: ${mask(state.tokens.accessToken)}"
                lines += "refresh token: ${mask(state.tokens.refreshToken)}"
                lines +=
                    "expires: ${DateFormat.getDateTimeInstance().format(Date(state.tokens.expiresAtMillis))} " +
                        "(in ${remaining}s)"
                lines += "refresh count: ${state.refreshCount}"
                lines += "posture config: ${state.tokens.postureConfig ?: "none"}"
            }
            SsoState.Refreshing -> lines.add(0, "state: REFRESHING")
            is SsoState.Failed -> {
                lines.add(0, "state: FAILED")
                lines += "type: ${state.type}"
                lines += "reason: ${state.reason}"
            }
        }
        lines += "policies: ${enterpriseState.policies?.raw?.keys?.sorted() ?: "none"}"
        lines += "private browsing: ${enterpriseState.privateBrowsingModeAvailability.name.uppercase()}"
        lines += "tabs: normal=${browserState.normalTabs.size} private=${browserState.privateTabs.size}"
        stateView.text = lines.joinToString("\n")
        postureView.text =
            (state as? SsoState.SignedIn)?.lastPosture?.let {
                prettyPrinter.encodeToString(JsonObject.serializer(), it)
            } ?: "(not sent yet)"
        val format = DateFormat.getTimeInstance(DateFormat.MEDIUM)
        actionLogView.text =
            log.asReversed().joinToString("\n") { "${format.format(Date(it.timeMillis))}  ${it.message}" }
    }

    private fun buildLayout(): View {
        val padding = (PADDING_DP * resources.displayMetrics.density).toInt()
        val column =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding, padding, padding)
            }

        consoleUrlField =
            EditText(this).apply {
                hint = "Console address"
                inputType = InputType.TYPE_TEXT_VARIATION_URI
                setText(prefs.getString(EXTRA_CONSOLE_URL, DEFAULT_CONSOLE_URL))
            }
        emailField =
            EditText(this).apply {
                hint = "Email"
                inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                setText(prefs.getString(EXTRA_EMAIL, DEFAULT_EMAIL))
            }
        column.addView(consoleUrlField)
        column.addView(emailField)

        val actions =
            listOf<Pair<String, () -> Unit>>(
                "Sign in" to { signIn() },
                "Refresh tokens" to { scope.launch { call("Refresh") { useCases.refreshNow().toString() } } },
                "GET whoami" to { consoleCall(ConsolePaths.WHOAMI) },
                "GET config" to { consoleCall(ConsolePaths.CONFIG) },
                "Fetch policies" to { scope.launch { fetchPolicies() } },
                "Sign out" to { scope.launch { useCases.signOut() } },
            )
        actions.chunked(BUTTONS_PER_ROW).forEach { row ->
            val rowLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEach { (label, action) ->
                rowLayout.addView(
                    Button(this).apply {
                        text = label
                        isAllCaps = false
                        setOnClickListener { action() }
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            column.addView(rowLayout)
        }

        stateView = section(column, "Session")
        responseView = section(column, "Last console response")
        postureView = section(column, "Last posture sent")
        actionLogView = section(column, "Dispatched actions (newest first)")

        return ScrollView(this).apply { addView(column) }
    }

    private fun consoleCall(path: String) {
        scope.launch { call("GET $path") { useCases.callConsole(path).let { "HTTP ${it.status}\n${it.body}" } } }
    }

    private fun section(parent: LinearLayout, title: String): TextView {
        parent.addView(
            TextView(this).apply {
                text = title
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, (SECTION_GAP_DP * resources.displayMetrics.density).toInt(), 0, 0)
            },
        )
        return TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            parent.addView(this)
        }
    }

    /** Formats the JSON body after the first line of [text]. Returns [text] unchanged if the body is not JSON. */
    private fun prettyJson(text: String): String {
        val body = text.substringAfter('\n', "")
        return try {
            val element = Json.parseToJsonElement(body)
            text.substringBefore('\n') + "\n" + prettyPrinter.encodeToString(JsonElement.serializer(), element)
        } catch (_: SerializationException) {
            text
        }
    }

    companion object {
        private val prettyPrinter = Json { prettyPrint = true }
        private const val PREFS_NAME = "enterprise_sso_debug"
        private const val EXTRA_CONSOLE_URL = "console_url"
        private const val EXTRA_EMAIL = "email"
        private const val EXTRA_AUTO_SIGN_IN = "auto_sign_in"
        private const val EXTRA_AUTO_VERIFY = "auto_verify"
        private const val EXTRA_AUTO_SIGN_OUT = "auto_sign_out"
        private const val EXTRA_FETCH_POLICIES = "fetch_policies"
        private const val DEFAULT_CONSOLE_URL = "http://localhost:8765"
        private const val DEFAULT_EMAIL = "nobody@example.com"
        private const val PADDING_DP = 16
        private const val SECTION_GAP_DP = 16
        private const val BUTTONS_PER_ROW = 3
        private const val MILLIS_PER_SECOND = 1000L
    }
}
