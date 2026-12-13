/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.reference.browser.enterprise

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView
import mozilla.components.feature.enterprise.sso.store.SsoState
import org.mozilla.reference.browser.ext.components

/**
 * Shows the console SSO login page and the identity provider pages in an engine session that only this activity uses.
 * Desktop Felt uses a separate sign-in window for the same purpose.
 *
 * The session is not private. Thus the cookies of the identity provider go into the normal cookie jar, and web apps
 * that use the same identity provider can use them. Desktop Felt gets the same result when it copies the cookies of its
 * private sign-in window to the browser.
 *
 * The activity closes when the callback page was read, or when the sign-in failed.
 */
class EnterpriseSsoLoginActivity : AppCompatActivity() {
    private val scope = MainScope()
    private lateinit var engineView: EngineView
    private lateinit var session: EngineSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val loginUrl = intent.getStringExtra(EXTRA_LOGIN_URL)
        val sso = components.enterpriseSso
        if (loginUrl == null || sso.store.state.sso !is SsoState.AwaitingCallback) {
            finish()
            return
        }

        val engine = components.core.engine
        engineView = engine.createView(this)
        setContentView(engineView.asView())

        session = engine.createSession(private = false)
        sso.callbackFeature.attach(session)
        engineView.render(session)
        session.loadUrl(loginUrl)

        scope.launch {
            sso.store.stateFlow.first { it.sso !is SsoState.AwaitingCallback }
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        if (::session.isInitialized) {
            engineView.release()
            session.close()
            if (isFinishing) components.enterpriseSso.useCases.cancelSignIn()
        }
    }

    companion object {
        private const val EXTRA_LOGIN_URL = "login_url"

        /** Returns the intent that opens [loginUrl]. */
        fun intent(context: Context, loginUrl: String): Intent =
            Intent(context, EnterpriseSsoLoginActivity::class.java).putExtra(EXTRA_LOGIN_URL, loginUrl)
    }
}
