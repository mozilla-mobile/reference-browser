/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import java.net.URI
import java.net.URLEncoder

/**
 * The address of the enterprise console that controls the SSO flow.
 *
 * Desktop Felt reads the same value from the `enterprise.console.address` pref.
 *
 * @property baseUrl the console address, for example `https://console.example.com`. Only `https` is accepted, but
 *   `http` is accepted for `localhost` and `127.0.0.1` so that a local test console can be used.
 */
data class ConsoleConfig(val baseUrl: String) {
    private val uri: URI = URI(baseUrl.trimEnd('/'))

    init {
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        require(host != null) { "Console address has no host: $baseUrl" }
        require(uri.userInfo == null) { "Console address must not contain user info" }
        require(scheme == "https" || (scheme == "http" && host in LOCAL_HOSTS)) {
            "Console address must use https (http is only accepted for a local host): $baseUrl"
        }
    }

    /** The origin of the console (scheme, host and port), with no trailing slash. */
    val origin: String = requireNotNull(uri.origin())

    /** Returns the absolute URL of [path] on the console, with the [query] parameters in the given order. */
    fun url(path: String, query: List<Pair<String, String>> = emptyList()): String = buildString {
        append(origin)
        append(path)
        if (query.isNotEmpty()) {
            append('?')
            append(query.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" })
        }
    }

    /**
     * Returns true if [url] is the SSO callback page of this console. The same origin and the callback path are
     * necessary. Desktop Felt uses a match pattern on the same values to attach its JSWindowActor.
     */
    fun isSsoCallback(url: String): Boolean {
        val candidate = runCatching { URI(url) }.getOrNull() ?: return false
        if (candidate.userInfo != null) return false
        return candidate.origin() == origin && candidate.path == ConsolePaths.SSO_CALLBACK
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

    private companion object {
        /** Returns `scheme://host[:port]` in lower case, or null if the URI has no scheme or host. */
        fun URI.origin(): String? {
            val scheme = scheme ?: return null
            val host = host ?: return null
            val port = if (port == -1) "" else ":$port"
            return "${scheme.lowercase()}://${host.lowercase()}$port"
        }

        val LOCAL_HOSTS = setOf("localhost", "127.0.0.1")
    }
}

/** Paths of the console endpoints. They are the same as `ConsoleClient._paths` in desktop Felt. */
object ConsolePaths {
    const val SSO_LOGIN = "/sso/login"
    const val SSO_LOGOUT = "/sso/logout"
    const val SSO_CALLBACK = "/sso/callback"
    const val TOKEN = "/api/browser/sso/token"
    const val CONFIG = "/api/browser/config"
    const val POLICIES = "/api/browser/policies"
    const val WHOAMI = "/api/browser/whoami"
}
