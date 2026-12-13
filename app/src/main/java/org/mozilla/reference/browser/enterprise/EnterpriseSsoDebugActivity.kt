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
import mozilla.components.feature.enterprise.sso.ConsoleConfig
import mozilla.components.feature.enterprise.sso.ConsoleException
import mozilla.components.feature.enterprise.sso.ConsolePaths
import mozilla.components.feature.enterprise.sso.SsoEvent
import mozilla.components.feature.enterprise.sso.SsoState
import mozilla.components.feature.enterprise.sso.mask
import org.mozilla.reference.browser.ext.components

/**
 * Debug UI for the enterprise SSO prototype. It shows the SSO state, the masked tokens, the posture that was sent, the
 * console responses and an event log. The text is not localized because this screen is for developers only.
 *
 * For automated tests, these intent extras are accepted (the debug build exports this activity):
 * - `console_url` and `email` fill in the fields.
 * - `auto_sign_in=true` starts the sign-in.
 * - `auto_verify=true` calls whoami, refreshes the tokens and calls whoami again after sign-in.
 * - `auto_sign_out=true` signs out.
 */
@SuppressLint("SetTextI18n")
class EnterpriseSsoDebugActivity : AppCompatActivity() {
    private val scope = MainScope()
    private val manager
        get() = components.enterpriseSso.manager

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private lateinit var consoleUrlField: EditText
    private lateinit var emailField: EditText
    private lateinit var stateView: TextView
    private lateinit var responseView: TextView
    private lateinit var postureView: TextView
    private lateinit var eventsView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Enterprise SSO (prototype)"
        setContentView(buildLayout())

        scope.launch {
            manager.state.combine(manager.events, ::Pair).collect { (state, events) -> render(state, events) }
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
        if (intent.getBooleanExtra(EXTRA_AUTO_SIGN_OUT, false)) scope.launch { manager.signOut() }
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
        val loginUrl = manager.beginSignIn(console, email)
        startActivity(EnterpriseSsoLoginActivity.intent(this, loginUrl))
    }

    /** Waits for the sign-in to complete, then checks the access token, the refresh and the rotated access token. */
    private suspend fun verify() {
        val state = manager.state.first { it is SsoState.SignedIn || it is SsoState.Failed }
        if (state !is SsoState.SignedIn) return
        call("GET ${ConsolePaths.WHOAMI}") {
            manager.callConsole(ConsolePaths.WHOAMI).let { "HTTP ${it.status}\n${it.body}" }
        }
        call("Refresh") { manager.refreshNow().toString() }
        call("GET ${ConsolePaths.WHOAMI} (after refresh)") {
            manager.callConsole(ConsolePaths.WHOAMI).let { "HTTP ${it.status}\n${it.body}" }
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

    private fun render(state: SsoState, events: List<SsoEvent>) {
        val lines = mutableListOf("device id: ${manager.deviceIdentifier}")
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
            is SsoState.Failed -> {
                lines.add(0, "state: FAILED")
                lines += "reason: ${state.reason}"
            }
        }
        stateView.text = lines.joinToString("\n")
        postureView.text =
            (state as? SsoState.SignedIn)?.lastPosture?.let {
                prettyPrinter.encodeToString(JsonObject.serializer(), it)
            } ?: "(not sent yet)"
        val format = DateFormat.getTimeInstance(DateFormat.MEDIUM)
        eventsView.text =
            events.asReversed().joinToString("\n") { "${format.format(Date(it.timeMillis))}  ${it.message}" }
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
                "Refresh tokens" to { scope.launch { call("Refresh") { manager.refreshNow().toString() } } },
                "GET whoami" to { consoleCall(ConsolePaths.WHOAMI) },
                "GET config" to { consoleCall(ConsolePaths.CONFIG) },
                "GET policies" to { consoleCall(ConsolePaths.POLICIES) },
                "Sign out" to { scope.launch { manager.signOut() } },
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
        eventsView = section(column, "Events (newest first)")

        return ScrollView(this).apply { addView(column) }
    }

    private fun consoleCall(path: String) {
        scope.launch { call("GET $path") { manager.callConsole(path).let { "HTTP ${it.status}\n${it.body}" } } }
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
        private const val DEFAULT_CONSOLE_URL = "http://localhost:8765"
        private const val DEFAULT_EMAIL = "nobody@example.com"
        private const val PADDING_DP = 16
        private const val SECTION_GAP_DP = 16
        private const val BUTTONS_PER_ROW = 3
        private const val MILLIS_PER_SECOND = 1000L
    }
}
