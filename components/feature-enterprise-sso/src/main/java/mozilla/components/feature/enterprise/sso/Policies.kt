/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import mozilla.components.support.base.log.logger.Logger

/**
 * The availability of private browsing mode. It is the value of the `PrivateBrowsingModeAvailability` policy:
 * https://firefox-admin-docs.mozilla.org/reference/policies/privatebrowsingmodeavailability/
 *
 * @property value the number that the console sends.
 */
enum class PrivateBrowsingModeAvailability(val value: Int) {
    /** Private browsing mode is available. This is also the value when the console does not set the policy. */
    Available(0),

    /** Private browsing mode is not available. */
    Disabled(1),

    /** Private browsing mode is forced. All tabs are private. */
    Forced(2),
}

/**
 * The policies that the console sends at [ConsolePaths.POLICIES]. Desktop Felt gets the same set
 * (`ConsoleClient.getRemotePolicies()`).
 *
 * @property raw all the policies, by name. The client uses only some of them.
 */
data class EnterprisePolicies(val raw: JsonObject) {
    /** The value of the `PrivateBrowsingModeAvailability` policy. A missing or incorrect value gives `Available`. */
    val privateBrowsingModeAvailability: PrivateBrowsingModeAvailability =
        availabilityOf(raw[PRIVATE_BROWSING_MODE_AVAILABILITY])

    // The values can be large and are not useful in logs.
    override fun toString(): String = "EnterprisePolicies(names=${raw.keys.sorted()})"

    companion object {
        const val PRIVATE_BROWSING_MODE_AVAILABILITY = "PrivateBrowsingModeAvailability"

        private val logger = Logger("EnterpriseSso")

        /** No policies. */
        val NONE = EnterprisePolicies(JsonObject(emptyMap()))

        /**
         * Parses the response of [ConsolePaths.POLICIES]. The body must be `{"policies": {...}}`.
         *
         * @throws ConsoleException if the response is not a success, or if the body has no `policies` object.
         */
        fun parse(response: ConsoleResponse): EnterprisePolicies {
            if (!response.isSuccess) {
                throw ConsoleException(response.status, "Policies request failed (HTTP ${response.status})")
            }
            val policies =
                try {
                    consoleJson.decodeFromString<JsonObject>(response.body)["policies"] as? JsonObject
                } catch (_: IllegalArgumentException) {
                    // SerializationException is a subclass of IllegalArgumentException.
                    null
                }
            return EnterprisePolicies(
                policies ?: throw ConsoleException(response.status, "Invalid policies response: no policies object"),
            )
        }

        private fun availabilityOf(element: Any?): PrivateBrowsingModeAvailability {
            if (element == null) return PrivateBrowsingModeAvailability.Available
            // The policy schema has the type "number", thus 1.0 is the same as 1. A string is not a number.
            val number = (element as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
            val availability = PrivateBrowsingModeAvailability.entries.firstOrNull { it.value.toDouble() == number }
            if (availability == null) {
                logger.warn(
                    "Unknown $PRIVATE_BROWSING_MODE_AVAILABILITY value: $element. Private browsing stays available.",
                )
            }
            return availability ?: PrivateBrowsingModeAvailability.Available
        }
    }
}
