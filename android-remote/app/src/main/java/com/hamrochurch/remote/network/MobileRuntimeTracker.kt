package com.hamrochurch.remote.network

import android.content.Context
import com.hamrochurch.remote.BuildConfig
import com.hamrochurch.remote.data.ProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/**
 * Tracks active foreground runtime sessions for Aradhana Studio Remote in exact parity
 * with the PC desktop heartbeat tracker (`src/electron/utils/softwareHeartbeat.ts`).
 *
 * Lifecycle behavior:
 * - Strict opt-in consent gate: NEVER sends any network request unless consent == true.
 * - Starts a foreground session after 2.5s delay (`event = "start"`, passes >1s bot filter).
 * - Sends periodic `event = "heartbeat"` pings every 60s while the app stays in foreground.
 * - Uses a 750ms background grace window so switching between MainActivity and QrCaptureActivity
 *   (or rotating the screen) does NOT split a single worship session.
 * - Immediately stops timers and emits a final `event = "stop"` when the app moves to background,
 *   ensuring zero background battery drain and accurate foreground runtime totals.
 */
class MobileRuntimeTracker(
    private val storage: TelemetryStorage,
    private val transport: TelemetryTransport,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val arch: String = MobileHeartbeatClient.resolveDeviceArch(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val initialDelayMs: Long = MobileHeartbeatClient.INITIAL_START_DELAY_MS,
    private val heartbeatIntervalMs: Long = MobileHeartbeatClient.HEARTBEAT_INTERVAL_MS,
    private val backgroundGraceMs: Long = MobileHeartbeatClient.FOREGROUND_TRANSITION_GRACE_MS
) {
    private val stateLock = Any()

    private var isForeground: Boolean = false
    private var sessionActive: Boolean = false
    private var hasSentStart: Boolean = false
    private var sessionId: String = UUID.randomUUID().toString()
    private var sessionStartedAtMs: Long = clockMs()
    private var sessionStartedIso: String = MobileHeartbeatClient.formatUtcIso(sessionStartedAtMs)

    private var heartbeatJob: Job? = null
    private var backgroundStopJob: Job? = null

    private val _privacySettings = MutableStateFlow(readPrivacySettings())
    val privacySettings: StateFlow<MobilePrivacySettings> = _privacySettings.asStateFlow()

    init {
        // Ensure local random UUID v4 exists (strictly local — zero network calls)
        storage.getOrCreateAnonymousDeviceId()
        _privacySettings.value = readPrivacySettings()
    }

    fun readPrivacySettings(): MobilePrivacySettings {
        return MobilePrivacySettings(
            consent = storage.getAnalyticsConsent(),
            anonymousDeviceId = storage.getOrCreateAnonymousDeviceId(),
            consentUpdatedAt = storage.getAnalyticsConsentUpdatedAt()
        )
    }

    fun onAppForegrounded() {
        var shouldStartLoop = false

        synchronized(stateLock) {
            backgroundStopJob?.cancel()
            backgroundStopJob = null
            isForeground = true

            if (!sessionActive) {
                startFreshSessionLocked(clockMs())
            }

            if (storage.getAnalyticsConsent() == true && heartbeatJob == null) {
                shouldStartLoop = true
            }
        }

        if (shouldStartLoop) {
            startHeartbeatLoop()
        }
    }

    fun onAppBackgrounded() {
        synchronized(stateLock) {
            isForeground = false
            backgroundStopJob?.cancel()
            backgroundStopJob = launchBackgroundStopJob()
        }
    }

    private fun launchBackgroundStopJob(): Job = scope.launch {
        if (backgroundGraceMs > 0L) {
            delay(backgroundGraceMs)
        }
        val stopPayload: JSONObject? = synchronized(stateLock) {
            if (isForeground) {
                null
            } else {
                heartbeatJob?.cancel()
                heartbeatJob = null

                val payload = if (sessionActive && hasSentStart && storage.getAnalyticsConsent() == true) {
                    buildCurrentPayloadLocked(HeartbeatEvent.STOP)
                } else {
                    null
                }
                sessionActive = false
                hasSentStart = false
                payload
            }
        }

        if (stopPayload != null) {
            transport.sendHeartbeat(stopPayload, MobileHeartbeatClient.STOP_TIMEOUT_MS)
        }
    }

    fun setAnalyticsConsent(consent: Boolean): MobilePrivacySettings {
        val nowMs = clockMs()
        val nowIso = MobileHeartbeatClient.formatUtcIso(nowMs)
        storage.setAnalyticsConsent(consent, nowIso)

        var shouldStartLoop = false
        synchronized(stateLock) {
            if (consent) {
                if (isForeground) {
                    if (!sessionActive) {
                        startFreshSessionLocked(nowMs)
                    } else if (nowMs - sessionStartedAtMs < 2_000L) {
                        // Ensure elapsed duration is at least 2s if the user just accepted on launch
                        sessionStartedAtMs = nowMs - 2_000L
                        sessionStartedIso = MobileHeartbeatClient.formatUtcIso(sessionStartedAtMs)
                    }
                    if (heartbeatJob == null) {
                        shouldStartLoop = true
                    }
                }
            } else {
                // Immediately halt all background pings without sending any network request
                heartbeatJob?.cancel()
                heartbeatJob = null
                backgroundStopJob?.cancel()
                backgroundStopJob = null
                hasSentStart = false
            }
        }

        val updated = readPrivacySettings()
        _privacySettings.value = updated

        if (shouldStartLoop) {
            startHeartbeatLoop()
        }

        return updated
    }

    suspend fun deleteServerData(): MobileDeleteAnalyticsResult {
        val currentId = storage.getOrCreateAnonymousDeviceId()
        val result = transport.deleteDeviceAnalytics(currentId)
        if (!result.success) {
            return result
        }

        val rotatedId = storage.rotateAnonymousDeviceId()
        val nowMs = clockMs()
        synchronized(stateLock) {
            // Stop active session pings so deletion does not immediately re-create server logs
            heartbeatJob?.cancel()
            heartbeatJob = null
            backgroundStopJob?.cancel()
            backgroundStopJob = null
            sessionActive = false
            hasSentStart = false
            sessionId = UUID.randomUUID().toString()
            sessionStartedAtMs = nowMs
            sessionStartedIso = MobileHeartbeatClient.formatUtcIso(nowMs)
        }

        _privacySettings.value = readPrivacySettings()
        return result.copy(anonymousDeviceId = rotatedId)
    }

    private fun startFreshSessionLocked(nowMs: Long) {
        sessionActive = true
        hasSentStart = false
        sessionId = UUID.randomUUID().toString()
        sessionStartedAtMs = nowMs
        sessionStartedIso = MobileHeartbeatClient.formatUtcIso(nowMs)
    }

    private fun buildCurrentPayloadLocked(event: HeartbeatEvent): JSONObject {
        val elapsedSeconds = ((clockMs() - sessionStartedAtMs) / 1000L).coerceAtLeast(2L)
        return MobileHeartbeatClient.buildAnonymousTelemetryPayload(
            anonymousDeviceId = storage.getOrCreateAnonymousDeviceId(),
            appVersion = appVersion,
            sessionId = sessionId,
            sessionStartedAtIso = sessionStartedIso,
            elapsedSeconds = elapsedSeconds,
            event = event,
            arch = arch
        )
    }

    private fun startHeartbeatLoop() {
        synchronized(stateLock) {
            if (heartbeatJob?.isActive == true) return
            if (!isForeground || storage.getAnalyticsConsent() != true) return

            heartbeatJob = launchHeartbeatJob()
        }
    }

    private fun launchHeartbeatJob(): Job {
        lateinit var launchedJob: Job
        launchedJob = scope.launch {
            try {
                val needsStart = synchronized(stateLock) { !hasSentStart }
                if (needsStart) {
                    if (initialDelayMs > 0L) {
                        delay(initialDelayMs)
                    }
                    val startPayload: JSONObject? = synchronized(stateLock) {
                        if (!isForeground || !sessionActive || storage.getAnalyticsConsent() != true) {
                            null
                        } else {
                            hasSentStart = true
                            buildCurrentPayloadLocked(HeartbeatEvent.START)
                        }
                    }
                    if (startPayload == null) return@launch

                    transport.sendHeartbeat(startPayload, MobileHeartbeatClient.HEARTBEAT_TIMEOUT_MS)
                }

                while (isActive) {
                    delay(heartbeatIntervalMs)
                    val pingPayload: JSONObject? = synchronized(stateLock) {
                        if (!isForeground || !sessionActive || storage.getAnalyticsConsent() != true) {
                            null
                        } else {
                            buildCurrentPayloadLocked(HeartbeatEvent.HEARTBEAT)
                        }
                    }
                    if (pingPayload == null) break

                    transport.sendHeartbeat(pingPayload, MobileHeartbeatClient.HEARTBEAT_TIMEOUT_MS)
                }
            } finally {
                synchronized(stateLock) {
                    if (heartbeatJob === launchedJob) {
                        heartbeatJob = null
                    }
                }
            }
        }
        return launchedJob
    }

    companion object {
        fun createDefault(context: Context, profileStore: ProfileStore = ProfileStore(context)): MobileRuntimeTracker {
            return MobileRuntimeTracker(
                storage = profileStore,
                transport = MobileHeartbeatClient()
            )
        }
    }
}
