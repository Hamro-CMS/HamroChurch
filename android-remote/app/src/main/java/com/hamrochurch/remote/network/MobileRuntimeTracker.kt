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

enum class HeartbeatChannel {
    NONE,
    DIRECT,
    PC_RELAY
}

data class MobileTelemetrySyncState(
    val lastSyncedAtMs: Long? = null,
    val lastChannel: HeartbeatChannel = HeartbeatChannel.NONE,
    val lastAttemptFailed: Boolean = false
)

/**
 * Tracks active foreground runtime sessions for Aradhana Studio Remote in exact parity
 * with the PC desktop heartbeat tracker (`src/electron/utils/softwareHeartbeat.ts`).
 *
 * Lifecycle behavior:
 * - Strict opt-in consent gate: NEVER sends any network request unless consent == true.
 * - Starts a foreground session after 2.5s delay (`event = "start"`, passes >1s bot filter),
 *   or immediately when the user accepts the first-launch consent prompt after >= 2s foreground.
 * - Sends periodic `event = "heartbeat"` pings every 60s while the app stays in foreground.
 * - Retries failed initial `start` pings cleanly (every 15s) and falls back to relaying via
 *   the connected Church PC over LAN when the phone has no direct internet access.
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
    private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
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
    @Volatile
    private var pcRelayFallback: (suspend (JSONObject) -> Boolean)? = null

    private val _privacySettings = MutableStateFlow(readPrivacySettings())
    val privacySettings: StateFlow<MobilePrivacySettings> = _privacySettings.asStateFlow()

    private val _syncState = MutableStateFlow(MobileTelemetrySyncState())
    val syncState: StateFlow<MobileTelemetrySyncState> = _syncState.asStateFlow()

    init {
        // Ensure local random UUID v4 exists (strictly local — zero network calls)
        storage.getOrCreateAnonymousDeviceId()
        _privacySettings.value = readPrivacySettings()
    }

    fun setPcRelayFallback(relay: (suspend (JSONObject) -> Boolean)?) {
        pcRelayFallback = relay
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

            if (storage.getAnalyticsConsent() == true && heartbeatJob?.isActive != true) {
                shouldStartLoop = true
            }
        }

        if (shouldStartLoop) {
            startHeartbeatLoop(immediateStart = false)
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
            deliverHeartbeat(stopPayload, MobileHeartbeatClient.STOP_TIMEOUT_MS)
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
                        startFreshSessionLocked(nowMs - 2_000L)
                    } else if (nowMs - sessionStartedAtMs < 2_000L) {
                        // Ensure elapsed duration is at least 2s if the user just accepted on launch
                        sessionStartedAtMs = nowMs - 2_000L
                        sessionStartedIso = MobileHeartbeatClient.formatUtcIso(sessionStartedAtMs)
                    }
                    if (heartbeatJob?.isActive != true) {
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
                _syncState.value = MobileTelemetrySyncState()
            }
        }

        val updated = readPrivacySettings()
        _privacySettings.value = updated

        if (shouldStartLoop) {
            // Send immediately when user explicitly accepts while already in foreground
            startHeartbeatLoop(immediateStart = true)
        }

        return updated
    }

    /**
     * Nudges an immediate retry if the app is foregrounded, opted in, and hasn't yet delivered
     * a successful `start` ping (for example right after pairing with an online Church PC).
     */
    fun nudgeSyncIfNeeded() {
        val needsNudge = synchronized(stateLock) {
            isForeground && sessionActive && !hasSentStart && storage.getAnalyticsConsent() == true
        }
        if (!needsNudge) return

        scope.launch {
            sendSinglePingNow()
        }
    }

    /**
     * Triggers an immediate manual heartbeat sync (used by Privacy dialog "Sync Now" check).
     * Strictly honors the opt-in consent gate.
     */
    suspend fun syncNow(): Boolean {
        if (storage.getAnalyticsConsent() != true) return false
        synchronized(stateLock) {
            if (!sessionActive) {
                startFreshSessionLocked(clockMs() - 2_000L)
            }
        }
        return sendSinglePingNow()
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

        _syncState.value = MobileTelemetrySyncState()
        _privacySettings.value = readPrivacySettings()
        return result.copy(anonymousDeviceId = rotatedId)
    }

    private fun startFreshSessionLocked(startMs: Long) {
        sessionActive = true
        hasSentStart = false
        sessionId = UUID.randomUUID().toString()
        sessionStartedAtMs = startMs
        sessionStartedIso = MobileHeartbeatClient.formatUtcIso(startMs)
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

    private suspend fun sendSinglePingNow(): Boolean {
        val pair = synchronized(stateLock) {
            if (!sessionActive || storage.getAnalyticsConsent() != true) {
                null
            } else {
                val event = if (hasSentStart) HeartbeatEvent.HEARTBEAT else HeartbeatEvent.START
                event to buildCurrentPayloadLocked(event)
            }
        } ?: return false

        val (event, payload) = pair
        val ok = deliverHeartbeat(payload, MobileHeartbeatClient.HEARTBEAT_TIMEOUT_MS)
        if (ok && event == HeartbeatEvent.START) {
            synchronized(stateLock) {
                if (sessionActive && payload.optString("session_id") == sessionId) {
                    hasSentStart = true
                }
            }
        }
        return ok
    }

    private suspend fun deliverHeartbeat(payload: JSONObject, timeoutMs: Long): Boolean {
        val directOk = transport.sendHeartbeat(payload, timeoutMs)
        if (directOk) {
            _syncState.value = MobileTelemetrySyncState(
                lastSyncedAtMs = clockMs(),
                lastChannel = HeartbeatChannel.DIRECT,
                lastAttemptFailed = false
            )
            return true
        }

        val relay = pcRelayFallback
        if (relay != null) {
            val relayOk = runCatching { relay.invoke(payload) }.getOrDefault(false)
            if (relayOk) {
                _syncState.value = MobileTelemetrySyncState(
                    lastSyncedAtMs = clockMs(),
                    lastChannel = HeartbeatChannel.PC_RELAY,
                    lastAttemptFailed = false
                )
                return true
            }
        }

        _syncState.value = _syncState.value.copy(lastAttemptFailed = true)
        return false
    }

    private fun startHeartbeatLoop(immediateStart: Boolean) {
        synchronized(stateLock) {
            if (heartbeatJob?.isActive == true) return
            if (!isForeground || storage.getAnalyticsConsent() != true) return

            heartbeatJob = launchHeartbeatJob(immediateStart)
        }
    }

    private fun launchHeartbeatJob(immediateStart: Boolean): Job {
        lateinit var launchedJob: Job
        launchedJob = scope.launch {
            try {
                if (!immediateStart) {
                    val needsInitialWait = synchronized(stateLock) { !hasSentStart }
                    if (needsInitialWait && initialDelayMs > 0L) {
                        delay(initialDelayMs)
                    }
                }

                while (isActive) {
                    val activeAndAllowed = synchronized(stateLock) {
                        isForeground && sessionActive && storage.getAnalyticsConsent() == true
                    }
                    if (!activeAndAllowed) break

                    val ok = sendSinglePingNow()
                    val startedNow = synchronized(stateLock) { hasSentStart }
                    val nextDelay = if (!startedNow && !ok && retryDelayMs > 0L) {
                        minOf(retryDelayMs, heartbeatIntervalMs)
                    } else {
                        heartbeatIntervalMs
                    }
                    delay(nextDelay)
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
        const val DEFAULT_RETRY_DELAY_MS = 15_000L

        fun createDefault(context: Context, profileStore: ProfileStore = ProfileStore(context)): MobileRuntimeTracker {
            return MobileRuntimeTracker(
                storage = profileStore,
                transport = MobileHeartbeatClient()
            )
        }
    }
}
