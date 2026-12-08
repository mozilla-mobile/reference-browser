/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.feature.enterprise.sso

import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Collects the device posture that the client sends to the console with each token request. */
fun interface DevicePostureProvider {
    /**
     * Returns the posture as a JSON object.
     *
     * @param postureConfig the posture configuration from the console. It can tell which data to collect.
     */
    fun collect(postureConfig: JSONObject?): JSONObject
}

/**
 * Collects an Android version of the desktop `DevicePosture` (see `DevicePosture.sys.mjs` in enterprise-firefox).
 *
 * The top-level keys are the same as on desktop, so a console can read the posture of all platforms. Values that do not
 * apply on Android are null or empty. The `android` key has the values that only Android has.
 *
 * @param context the application context.
 * @param clientSessionId identifies this run of the application. Desktop uses the same field (`ClientSession`).
 */
class AndroidDevicePostureProvider(
    private val context: Context,
    private val clientSessionId: String = UUID.randomUUID().toString(),
) : DevicePostureProvider {
    override fun collect(postureConfig: JSONObject?): JSONObject {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val policyManager = context.getSystemService(DevicePolicyManager::class.java)

        return JSONObject()
            .put(
                "os",
                JSONObject()
                    .put("name", "Android")
                    .put("version", Build.VERSION.RELEASE)
                    .put("sdkVersion", Build.VERSION.SDK_INT)
                    .put("securityPatch", Build.VERSION.SECURITY_PATCH)
                    .put("locale", Locale.getDefault().toLanguageTag()),
            )
            .put(
                "security",
                JSONObject()
                    .put("antivirus", JSONObject.NULL)
                    .put("antispyware", JSONObject.NULL)
                    .put("firewall", JSONObject.NULL),
            )
            .put(
                "build",
                JSONObject()
                    .put("id", context.packageName)
                    .put("version", packageInfo.versionName ?: "")
                    .put("architecture", Build.SUPPORTED_ABIS.firstOrNull() ?: ""),
            )
            .put("network", JSONObject().put("mobileEquipmentId", "").put("interfaces", JSONObject.NULL))
            .put("extensions", JSONObject.NULL)
            .put("machineId", JSONObject.NULL)
            .put("secureBootEnabled", false)
            .put("isDomainJoined", false)
            .put("presentEdrs", JSONArray())
            .put("clientSessionId", clientSessionId)
            .put(
                "diskEncryption",
                JSONObject()
                    .put("status", encryptionStatus(policyManager?.storageEncryptionStatus))
                    .put("method", JSONObject.NULL),
            )
            .put(
                "android",
                JSONObject()
                    .put("manufacturer", Build.MANUFACTURER)
                    .put("model", Build.MODEL)
                    .put("isDeviceSecure", keyguard?.isDeviceSecure ?: false),
            )
    }

    private fun encryptionStatus(status: Int?): String =
        when (status) {
            DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE,
            DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_PER_USER -> "enabled"
            DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_DEFAULT_KEY -> "partial"
            DevicePolicyManager.ENCRYPTION_STATUS_INACTIVE -> "disabled"
            else -> "unknown"
        }
}

/**
 * Gives a random device identifier that stays the same for this installation. Desktop Felt keeps the same value in
 * `felt.json` (`FeltStorage.getDeviceId`).
 */
class DeviceIdStorage(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Returns the device identifier. Makes a new identifier the first time. */
    @Synchronized
    fun getDeviceId(): String =
        prefs.getString(KEY_DEVICE_ID, null)
            ?: UUID.randomUUID().toString().also { prefs.edit { putString(KEY_DEVICE_ID, it) } }

    private companion object {
        const val PREFS_NAME = "mozac_feature_enterprise_sso"
        const val KEY_DEVICE_ID = "device_id"
    }
}
