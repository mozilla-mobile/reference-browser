/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import mozilla.components.concept.fetch.Client
import mozilla.components.concept.fetch.MutableHeaders
import mozilla.components.concept.fetch.Request
import mozilla.components.concept.fetch.Response
import org.json.JSONObject

/**
 * A [Client] that acts as the console. It has the same rules as `ConsoleHttpHandler` in enterprise-firefox
 * `testing/enterprise/felt_tests.py`: the one-time token works one time, and each token request rotates both tokens.
 */
class FakeConsole : Client() {
    val requests = mutableListOf<Pair<Request, String?>>()
    var oneTimeToken: String? = "ott-1"
    var accessToken = ""
    var refreshToken = ""
    var expiresIn = 3600L
    var tokenStatusOverride: Int? = null
    private var counter = 0

    override fun fetch(request: Request): Response {
        val body = request.body?.useStream { it.readBytes().toString(Charsets.UTF_8) }
        requests += request to body
        val path = request.url.substringAfter("://").substringAfter('/').let { "/" + it.substringBefore('?') }
        return when (path) {
            ConsolePaths.TOKEN -> token(JSONObject(requireNotNull(body)))
            ConsolePaths.WHOAMI -> authenticated(request) { JSONObject().put("email", "nobody@example.com").toString() }
            ConsolePaths.SSO_LOGOUT ->
                authenticated(request) {
                    accessToken = ""
                    refreshToken = ""
                    "null"
                }
            else -> response(request, 404, "")
        }
    }

    private fun token(json: JSONObject): Response {
        val request = Request(ConsolePaths.TOKEN)
        tokenStatusOverride?.let {
            return response(request, it, "")
        }
        val valid =
            when (json.getString("grant_type")) {
                "one_time_token" -> json.getString("one_time_token") == oneTimeToken
                "refresh_token" -> refreshToken.isNotEmpty() && json.getString("refresh_token") == refreshToken
                else -> false
            }
        if (!valid) return response(request, 401, "")
        if (json.getString("grant_type") == "one_time_token") oneTimeToken = null
        counter++
        accessToken = "access-$counter"
        refreshToken = "refresh-$counter"
        val reply =
            JSONObject()
                .put("access_token", accessToken)
                .put("token_type", "Bearer")
                .put("expires_in", expiresIn)
                .put("refresh_token", refreshToken)
                .put("posture", JSONObject().put("edr_agents", org.json.JSONArray()))
        return response(request, 200, reply.toString())
    }

    private fun authenticated(request: Request, body: () -> String): Response {
        val auth = request.headers?.get("Authorization")
        return if (accessToken.isNotEmpty() && auth == "Bearer $accessToken") {
            response(request, 200, body())
        } else {
            response(request, 401, "")
        }
    }

    private fun response(request: Request, status: Int, body: String) =
        Response(request.url, status, MutableHeaders(), Response.Body(body.byteInputStream()))
}
