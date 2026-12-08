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
import mozilla.components.feature.enterprise.sso.DeviceIdStorage
import mozilla.components.feature.enterprise.sso.EnterpriseSsoCallbackFeature
import mozilla.components.feature.enterprise.sso.EnterpriseSsoManager

/** Component group for the enterprise SSO prototype (`feature-enterprise-sso`). */
class EnterpriseSso(
    private val context: Context,
    private val engine: Engine,
    private val client: Client,
    private val applicationScope: CoroutineScope,
) {
    /** Keeps the SSO state and the session tokens (in memory only). */
    val manager by lazy {
        val deviceIdStorage = DeviceIdStorage(context)
        EnterpriseSsoManager(
            clientFactory = { console -> ConsoleClient(client, console) },
            postureProvider = AndroidDevicePostureProvider(context),
            deviceId = deviceIdStorage::getDeviceId,
            scope = applicationScope,
        )
    }

    /** Reads the one-time token from the console callback page. The built-in extension is installed on first use. */
    val callbackFeature by lazy { EnterpriseSsoCallbackFeature(engine, manager).also { it.install() } }
}
