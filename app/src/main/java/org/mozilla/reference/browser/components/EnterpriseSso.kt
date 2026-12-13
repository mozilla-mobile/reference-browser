/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.reference.browser.components

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.fetch.Client
import mozilla.components.feature.enterprise.sso.AndroidDevicePostureProvider
import mozilla.components.feature.enterprise.sso.ConsoleClient
import mozilla.components.feature.enterprise.sso.ConsoleConfig
import mozilla.components.feature.enterprise.sso.DeviceIdStorage
import mozilla.components.feature.enterprise.sso.EnterpriseSsoCallbackFeature
import mozilla.components.feature.enterprise.sso.EnterpriseSsoUseCases
import mozilla.components.feature.enterprise.sso.store.ActionLogMiddleware
import mozilla.components.feature.enterprise.sso.store.EnterpriseSsoMiddleware
import mozilla.components.feature.enterprise.sso.store.EnterpriseStore

/** Component group for the enterprise SSO prototype (`feature-enterprise-sso`). */
class EnterpriseSso(
    private val context: Context,
    private val engine: Engine,
    private val client: Client,
    private val applicationScope: CoroutineScope,
) {
    private val clientFactory: (ConsoleConfig) -> ConsoleClient = { config -> ConsoleClient(client, config) }

    /** A log of the dispatched actions, for the debug UI. */
    val actionLog by lazy { ActionLogMiddleware() }

    /** Holds the SSO state. The session tokens are kept in memory only. */
    val store by lazy {
        EnterpriseStore(
            middleware =
                listOf(
                    EnterpriseSsoMiddleware(clientFactory, AndroidDevicePostureProvider(context), applicationScope),
                    actionLog,
                ),
        )
    }

    /** The SSO use cases: sign-in, access token, console calls and sign-out. */
    val useCases by lazy {
        val deviceIdStorage = DeviceIdStorage(context)
        EnterpriseSsoUseCases(store, clientFactory, deviceIdStorage::getDeviceId)
    }

    /** Reads the one-time token from the console callback page. The built-in extension is installed on first use. */
    val callbackFeature by lazy { EnterpriseSsoCallbackFeature(engine, useCases).also { it.install() } }
}
