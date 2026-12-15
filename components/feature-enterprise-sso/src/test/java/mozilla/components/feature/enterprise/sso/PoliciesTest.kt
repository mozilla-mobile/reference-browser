/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability.Available
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability.Disabled
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability.Forced
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PoliciesTest {
    private fun availability(value: String): PrivateBrowsingModeAvailability =
        EnterprisePolicies.parse(ConsoleResponse(200, """{"policies":{"PrivateBrowsingModeAvailability":$value}}"""))
            .privateBrowsingModeAvailability

    @Test
    fun `PrivateBrowsingModeAvailability values are parsed`() {
        assertEquals(Available, availability("0"))
        assertEquals(Disabled, availability("1"))
        assertEquals(Forced, availability("2"))
        // The policy schema has the type "number".
        assertEquals(Forced, availability("2.0"))
    }

    @Test
    fun `missing or incorrect PrivateBrowsingModeAvailability gives Available`() {
        for (value in listOf("7", "-1", "1.5", "\"1\"", "true", "null", "{}", "[1]")) {
            assertEquals(value, Available, availability(value))
        }
        val other = EnterprisePolicies.parse(ConsoleResponse(200, """{"policies":{"DisableTelemetry":true}}"""))
        assertEquals(Available, other.privateBrowsingModeAvailability)
        assertEquals(Available, EnterprisePolicies.NONE.privateBrowsingModeAvailability)
    }

    @Test
    fun `unknown keys are kept and toString shows only the names`() {
        val policies =
            EnterprisePolicies.parse(
                ConsoleResponse(200, """{"policies":{"B":{"secret":"x"},"A":1},"relaunch":null}"""),
            )
        assertEquals(setOf("A", "B"), policies.raw.keys)
        assertEquals("EnterprisePolicies(names=[A, B])", policies.toString())
    }

    @Test
    fun `a response without a policies object is refused`() {
        for (body in listOf("", "not json", "[]", "{}", """{"policies":null}""", """{"policies":[1]}""")) {
            assertThrows(body, ConsoleException::class.java) { EnterprisePolicies.parse(ConsoleResponse(200, body)) }
        }
        val error =
            assertThrows(ConsoleException::class.java) {
                EnterprisePolicies.parse(ConsoleResponse(500, """{"policies":{}}"""))
            }
        assertEquals(500, error.status)
    }
}
