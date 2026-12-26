package com.hamrochurch.remote.network

import android.os.Build
import com.hamrochurch.remote.BuildConfig
import com.hamrochurch.remote.model.PromotionSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

enum class HeartbeatEvent(val wireValue: String) {
    START("start"),
    HEARTBEAT("heartbeat"),
    STOP("stop")
}

data class MobilePrivacySettings(
    val consent: Boolean?,
    val anonymousDeviceId: String,
    val consentUpdatedAt: String? = null
)

data class MobileDeleteAnalyticsResult(
    val success: Boolean,
    val anonymousDeviceId: String,
    val deleted: Int = 0,
    val error: String? = null
)

interface TelemetryStorage {
    fun getAnalyticsConsent(): Boolean?
    fun getAnalyticsConsentUpdatedAt(): String?
    fun setAnalyticsConsent(consent: Boolean, updatedAtIso: String)
    fun getOrCreateAnonymousDeviceId(): String
    fun rotateAnonymousDeviceId(): String
}

interface TelemetryTransport {
    suspend fun sendHeartbeat(payload: JSONObject, timeoutMs: Long = MobileHeartbeatClient.HEARTBEAT_TIMEOUT_MS): Boolean
    suspend fun deleteDeviceAnalytics(anonymousDeviceId: String): MobileDeleteAnalyticsResult
}

/**
 * Strictly isolated, Zero-PII anonymous runtime heartbeat client for Aradhana Studio Remote.
 *
 * Security & privacy invariants (parity with PC src/electron/utils/softwareHeartbeat.ts):
 * - Connects ONLY to https:// URLs (never cleartext http://).
 * - NEVER accesses or transmits ChurchPcProfile, LAN IP addresses, bearer tokens, phone name,
 *   hardware identifiers (Android ID / IMEI / MAC), locale, timezone, or church data.
 * - Transmits ONLY a local random UUID v4, os_platform ("Android"), normalized CPU arch,
 *   app_version, per-session UUID, session start ISO timestamp, elapsed duration, and event type.
 */
class MobileHeartbeatClient(
    private val heartbeatUrl: String = DEFAULT_HEARTBEAT_URL,
    private val deleteDeviceBaseUrl: String = DEFAULT_DELETE_DEVICE_BASE_URL,
    private val appVersion: String = BuildConfig.VERSION_NAME
) : TelemetryTransport {

    private val baseHttpClient = OkHttpClient.Builder()
        .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
        .readTimeout(HEARTBEAT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(5_000L, TimeUnit.MILLISECONDS)
        .build()

    private val userAgent: String = "AradhanaStudioRemote/$appVersion (Android)"

    override suspend fun sendHeartbeat(payload: JSONObject, timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        val safeUrl = PromotionSanitizer.sanitizeHttpsUrl(heartbeatUrl, null) ?: return@withContext false

        try {
            val effectiveTimeout = timeoutMs.coerceIn(1_500L, 15_000L)
            val callClient = baseHttpClient.newBuilder()
                .connectTimeout(minOf(5_000L, effectiveTimeout), TimeUnit.MILLISECONDS)
                .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                .writeTimeout(minOf(5_000L, effectiveTimeout), TimeUnit.MILLISECONDS)
                .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                .build()

            val request = Request.Builder()
                .url(safeUrl)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", userAgent)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            callClient.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        } catch (_: Exception) {
            // Remain completely silent when phone is offline on church Wi-Fi / hotspot
            false
        }
    }

    override suspend fun deleteDeviceAnalytics(anonymousDeviceId: String): MobileDeleteAnalyticsResult =
        withContext(Dispatchers.IO) {
            val cleanId = anonymousDeviceId.trim()
            if (!isValidUuidV4(cleanId)) {
                return@withContext MobileDeleteAnalyticsResult(
                    success = false,
                    anonymousDeviceId = cleanId,
                    error = "Invalid anonymous device ID."
                )
            }

            val safeBase = PromotionSanitizer.sanitizeHttpsUrl(deleteDeviceBaseUrl, null)
                ?: return@withContext MobileDeleteAnalyticsResult(
                    success = false,
                    anonymousDeviceId = cleanId,
                    error = "Insecure deletion endpoint blocked."
                )

            val encodedId = URLEncoder.encode(cleanId, "UTF-8")
            val targetUrl = "${safeBase.trimEnd('/')}/$encodedId"

            try {
                val callClient = baseHttpClient.newBuilder()
                    .connectTimeout(5_000L, TimeUnit.MILLISECONDS)
                    .readTimeout(DELETE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .callTimeout(DELETE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build()

                val request = Request.Builder()
                    .url(targetUrl)
                    .header("Accept", "application/json")
                    .header("User-Agent", userAgent)
                    .delete()
                    .build()

                callClient.newCall(request).execute().use { response ->
                    val bodyText = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext MobileDeleteAnalyticsResult(
                            success = false,
                            anonymousDeviceId = cleanId,
                            error = "HTTP ${response.code}"
                        )
                    }

                    val deletedCount = runCatching {
                        if (bodyText.isNotBlank()) JSONObject(bodyText).optInt("deleted", 0) else 0
                    }.getOrDefault(0)

                    MobileDeleteAnalyticsResult(
                        success = true,
                        anonymousDeviceId = cleanId,
                        deleted = deletedCount.coerceAtLeast(0)
                    )
                }
            } catch (e: Exception) {
                MobileDeleteAnalyticsResult(
                    success = false,
                    anonymousDeviceId = cleanId,
                    error = e.message ?: "Network error"
                )
            }
        }

    companion object {
        const val DEFAULT_HEARTBEAT_URL = "https://hamrocms.com/api/v1/software/heartbeat"
        const val DEFAULT_DELETE_DEVICE_BASE_URL = "https://hamrocms.com/api/analytics/device"
        const val OS_PLATFORM_ANDROID = "Android"

        const val INITIAL_START_DELAY_MS = 2_500L
        const val HEARTBEAT_INTERVAL_MS = 60_000L
        const val HEARTBEAT_TIMEOUT_MS = 8_000L
        const val STOP_TIMEOUT_MS = 2_500L
        const val DELETE_TIMEOUT_MS = 10_000L
        // Keep session live across brief app switches (e.g. checking browser/dashboard,
        // messages, or QR scanner) before emitting "stop" and halting timers after 60s.
        const val FOREGROUND_TRANSITION_GRACE_MS = 60_000L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val UUID_V4_REGEX = Regex(
            "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$",
            RegexOption.IGNORE_CASE
        )

        fun isValidUuidV4(value: String?): Boolean {
            if (value.isNullOrBlank()) return false
            return UUID_V4_REGEX.matches(value.trim())
        }

        fun resolveDeviceArch(): String {
            return normalizeAndroidArch(Build.SUPPORTED_ABIS ?: emptyArray())
        }

        fun normalizeAndroidArch(supportedAbis: Array<String>): String {
            val primary = supportedAbis.firstOrNull { it.isNotBlank() }?.trim()?.lowercase(Locale.US)
                ?: return "arm64"
            return when {
                primary.contains("arm64") || primary.contains("aarch64") -> "arm64"
                primary.contains("x86_64") || primary.contains("amd64") || primary == "x64" -> "x64"
                primary.contains("armeabi") || primary == "arm" -> "arm"
                primary.contains("x86") -> "x86"
                else -> "arm64"
            }
        }

        fun formatUtcIso(epochMs: Long): String {
            val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return formatter.format(Date(epochMs))
        }

        /**
         * Builds the strictly Zero-PII JSON payload matching desktop softwareHeartbeat.ts.
         */
        fun buildAnonymousTelemetryPayload(
            anonymousDeviceId: String,
            appVersion: String,
            sessionId: String,
            sessionStartedAtIso: String,
            elapsedSeconds: Long,
            event: HeartbeatEvent,
            arch: String = resolveDeviceArch()
        ): JSONObject {
            return JSONObject().apply {
                put("anonymous_device_id", anonymousDeviceId)
                put("os_platform", OS_PLATFORM_ANDROID)
                put("arch", arch)
                put("app_version", appVersion)
                put("session_id", sessionId)
                put("session_started_at", sessionStartedAtIso)
                put("session_duration", maxOf(2L, elapsedSeconds))
                put("event", event.wireValue)
            }
        }
    }
}
