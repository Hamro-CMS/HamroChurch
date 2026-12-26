package com.hamrochurch.remote

import com.hamrochurch.remote.network.HeartbeatChannel
import com.hamrochurch.remote.network.HeartbeatEvent
import com.hamrochurch.remote.network.MobileDeleteAnalyticsResult
import com.hamrochurch.remote.network.MobileHeartbeatClient
import com.hamrochurch.remote.network.MobileRuntimeTracker
import com.hamrochurch.remote.network.TelemetryStorage
import com.hamrochurch.remote.network.TelemetryTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class MobileRuntimeTrackerTest {

    private class FakeTelemetryStorage(
        initialConsent: Boolean? = null
    ) : TelemetryStorage {
        private var consent: Boolean? = initialConsent
        private var updatedAt: String? = null
        private var deviceId: String = UUID.randomUUID().toString()

        override fun getAnalyticsConsent(): Boolean? = consent
        override fun getAnalyticsConsentUpdatedAt(): String? = updatedAt
        override fun setAnalyticsConsent(consent: Boolean, updatedAtIso: String) {
            this.consent = consent
            this.updatedAt = updatedAtIso
        }

        override fun getOrCreateAnonymousDeviceId(): String = deviceId
        override fun rotateAnonymousDeviceId(): String {
            deviceId = UUID.randomUUID().toString()
            return deviceId
        }
    }

    private class FakeTelemetryTransport : TelemetryTransport {
        val sentPayloads = mutableListOf<JSONObject>()
        val deletedIds = mutableListOf<String>()
        var sendShouldSucceed = true
        var deleteShouldSucceed = true
        var deletedCount = 3

        override suspend fun sendHeartbeat(payload: JSONObject, timeoutMs: Long): Boolean {
            if (!sendShouldSucceed) return false
            sentPayloads.add(JSONObject(payload.toString()))
            return true
        }

        override suspend fun deleteDeviceAnalytics(anonymousDeviceId: String): MobileDeleteAnalyticsResult {
            deletedIds.add(anonymousDeviceId)
            return if (deleteShouldSucceed) {
                MobileDeleteAnalyticsResult(
                    success = true,
                    anonymousDeviceId = anonymousDeviceId,
                    deleted = deletedCount
                )
            } else {
                MobileDeleteAnalyticsResult(
                    success = false,
                    anonymousDeviceId = anonymousDeviceId,
                    error = "HTTP 503"
                )
            }
        }
    }

    @Test
    fun payloadBuilder_producesStrictlyZeroPiiAndroidPayloadMatchingDesktopSchema() {
        val deviceId = UUID.randomUUID().toString()
        val sessionId = UUID.randomUUID().toString()
        val iso = MobileHeartbeatClient.formatUtcIso(1_796_000_000_000L)

        val payload = MobileHeartbeatClient.buildAnonymousTelemetryPayload(
            anonymousDeviceId = deviceId,
            appVersion = "1.7.52",
            sessionId = sessionId,
            sessionStartedAtIso = iso,
            elapsedSeconds = 0L, // Must clamp to >= 2s
            event = HeartbeatEvent.START,
            arch = "arm64"
        )

        val expectedKeys = setOf(
            "anonymous_device_id",
            "os_platform",
            "arch",
            "app_version",
            "session_id",
            "session_started_at",
            "session_duration",
            "event"
        )
        val actualKeys = buildSet {
            val iter = payload.keys()
            while (iter.hasNext()) add(iter.next())
        }
        assertEquals(expectedKeys, actualKeys)
        assertEquals(deviceId, payload.getString("anonymous_device_id"))
        assertEquals("Android", payload.getString("os_platform"))
        assertEquals("arm64", payload.getString("arch"))
        assertEquals("1.7.52", payload.getString("app_version"))
        assertEquals(sessionId, payload.getString("session_id"))
        assertEquals(iso, payload.getString("session_started_at"))
        assertEquals(2L, payload.getLong("session_duration"))
        assertEquals("start", payload.getString("event"))

        // Verify ABI normalization
        assertEquals("arm64", MobileHeartbeatClient.normalizeAndroidArch(arrayOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("arm", MobileHeartbeatClient.normalizeAndroidArch(arrayOf("armeabi-v7a")))
        assertEquals("x64", MobileHeartbeatClient.normalizeAndroidArch(arrayOf("x86_64")))
        assertEquals("x86", MobileHeartbeatClient.normalizeAndroidArch(arrayOf("x86")))
        assertEquals("arm64", MobileHeartbeatClient.normalizeAndroidArch(emptyArray()))
        assertEquals(60_000L, MobileHeartbeatClient.FOREGROUND_TRANSITION_GRACE_MS)
    }

    @Test
    fun consentGate_sendsZeroRequestsUnlessExplicitlyOptedIn() = runTest {
        val storage = FakeTelemetryStorage(initialConsent = null)
        val transport = FakeTelemetryTransport()
        var nowMs = 1_796_000_000_000L

        val tracker = MobileRuntimeTracker(
            storage = storage,
            transport = transport,
            appVersion = "1.7.52",
            arch = "arm64",
            scope = backgroundScope,
            clockMs = { nowMs },
            initialDelayMs = 2_500L,
            heartbeatIntervalMs = 60_000L,
            backgroundGraceMs = 750L
        )

        tracker.onAppForegrounded()
        nowMs += 120_000L
        advanceTimeBy(120_000L)
        runCurrent()
        assertTrue("Expected zero pings when consent is null", transport.sentPayloads.isEmpty())

        tracker.setAnalyticsConsent(false)
        nowMs += 120_000L
        advanceTimeBy(120_000L)
        runCurrent()
        tracker.onAppBackgrounded()
        advanceTimeBy(2_000L)
        runCurrent()
        assertTrue("Expected zero pings when consent is false", transport.sentPayloads.isEmpty())
    }

    @Test
    fun foregroundLifecycle_emitsStartHeartbeatStopAndPreservesSessionAcrossShortTransition() = runTest {
        val storage = FakeTelemetryStorage(initialConsent = true)
        val transport = FakeTelemetryTransport()
        var nowMs = 1_796_000_000_000L

        val tracker = MobileRuntimeTracker(
            storage = storage,
            transport = transport,
            appVersion = "1.7.52",
            arch = "arm64",
            scope = backgroundScope,
            clockMs = { nowMs },
            initialDelayMs = 2_500L,
            heartbeatIntervalMs = 60_000L,
            backgroundGraceMs = 750L
        )

        tracker.onAppForegrounded()
        nowMs += 2_500L
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(1, transport.sentPayloads.size)
        assertEquals("start", transport.sentPayloads[0].getString("event"))
        val firstSessionId = transport.sentPayloads[0].getString("session_id")

        // Short activity switch (e.g. launching QrCaptureActivity) within 750ms must NOT stop or split session
        tracker.onAppBackgrounded()
        nowMs += 300L
        advanceTimeBy(300L)
        tracker.onAppForegrounded()
        runCurrent()
        assertEquals(1, transport.sentPayloads.size)

        // Advance past 60s heartbeat interval
        nowMs += 60_000L
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, transport.sentPayloads.size)
        assertEquals("heartbeat", transport.sentPayloads[1].getString("event"))
        assertEquals(firstSessionId, transport.sentPayloads[1].getString("session_id"))
        assertTrue(transport.sentPayloads[1].getLong("session_duration") >= 60L)

        // Genuine background -> waits 750ms grace then sends stop and halts all timers
        tracker.onAppBackgrounded()
        nowMs += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(3, transport.sentPayloads.size)
        assertEquals("stop", transport.sentPayloads[2].getString("event"))
        assertEquals(firstSessionId, transport.sentPayloads[2].getString("session_id"))

        // Staying in background for 5 minutes must emit zero pings
        nowMs += 300_000L
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals(3, transport.sentPayloads.size)

        // Returning to foreground starts a brand new session_id
        tracker.onAppForegrounded()
        nowMs += 2_500L
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(4, transport.sentPayloads.size)
        assertEquals("start", transport.sentPayloads[3].getString("event"))
        assertNotEquals(firstSessionId, transport.sentPayloads[3].getString("session_id"))
    }

    @Test
    fun optOutAndDeleteServerData_haltsImmediatelyAndRotatesUuid() = runTest {
        val storage = FakeTelemetryStorage(initialConsent = null)
        val transport = FakeTelemetryTransport()
        var nowMs = 1_796_000_000_000L

        val tracker = MobileRuntimeTracker(
            storage = storage,
            transport = transport,
            appVersion = "1.7.52",
            arch = "arm64",
            scope = backgroundScope,
            clockMs = { nowMs },
            initialDelayMs = 2_500L,
            heartbeatIntervalMs = 60_000L,
            backgroundGraceMs = 750L
        )

        val originalId = storage.getOrCreateAnonymousDeviceId()
        assertTrue(MobileHeartbeatClient.isValidUuidV4(originalId))

        // App starts foregrounded, user clicks Accept -> starts tracking immediately
        tracker.onAppForegrounded()
        tracker.setAnalyticsConsent(true)
        runCurrent()
        assertEquals(1, transport.sentPayloads.size)
        assertEquals("start", transport.sentPayloads[0].getString("event"))
        assertEquals(originalId, transport.sentPayloads[0].getString("anonymous_device_id"))
        assertEquals(HeartbeatChannel.DIRECT, tracker.syncState.value.lastChannel)

        // Opting out immediately stops all pings without sending a stop network ping
        tracker.setAnalyticsConsent(false)
        nowMs += 120_000L
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(1, transport.sentPayloads.size)
        assertFalse(tracker.privacySettings.value.consent == true)

        // Delete server data calls DELETE with originalId and rotates to a fresh UUID v4
        val deleteResult = tracker.deleteServerData()
        assertTrue(deleteResult.success)
        assertEquals(3, deleteResult.deleted)
        assertEquals(listOf(originalId), transport.deletedIds)
        assertNotEquals(originalId, deleteResult.anonymousDeviceId)
        assertTrue(MobileHeartbeatClient.isValidUuidV4(deleteResult.anonymousDeviceId))
        assertEquals(deleteResult.anonymousDeviceId, storage.getOrCreateAnonymousDeviceId())
    }

    @Test
    fun offlinePhone_retriesStartAndFallsBackToPcLanRelay() = runTest {
        val storage = FakeTelemetryStorage(initialConsent = true)
        val transport = FakeTelemetryTransport().apply { sendShouldSucceed = false }
        val relayedPayloads = mutableListOf<JSONObject>()
        var pcConnected = false
        var nowMs = 1_796_000_000_000L

        val tracker = MobileRuntimeTracker(
            storage = storage,
            transport = transport,
            appVersion = "1.7.54",
            arch = "arm64",
            scope = backgroundScope,
            clockMs = { nowMs },
            initialDelayMs = 2_500L,
            retryDelayMs = 15_000L,
            heartbeatIntervalMs = 60_000L,
            backgroundGraceMs = 750L
        )
        tracker.setPcRelayFallback { payload ->
            if (!pcConnected) {
                false
            } else {
                relayedPayloads.add(JSONObject(payload.toString()))
                true
            }
        }

        // Launch offline -> initial start fails, syncState marks failed, hasSentStart remains false
        tracker.onAppForegrounded()
        nowMs += 2_500L
        advanceTimeBy(2_500L)
        runCurrent()
        assertTrue(transport.sentPayloads.isEmpty())
        assertTrue(relayedPayloads.isEmpty())
        assertTrue(tracker.syncState.value.lastAttemptFailed)

        // Phone pairs with an online Church PC -> nudgeSyncIfNeeded immediately relays "start"
        pcConnected = true
        nowMs += 3_000L
        tracker.nudgeSyncIfNeeded()
        runCurrent()
        assertEquals(1, relayedPayloads.size)
        assertEquals("start", relayedPayloads[0].getString("event"))
        assertEquals("Android", relayedPayloads[0].getString("os_platform"))
        assertEquals(HeartbeatChannel.PC_RELAY, tracker.syncState.value.lastChannel)
        assertFalse(tracker.syncState.value.lastAttemptFailed)

        // Manual syncNow sends heartbeat over PC relay
        nowMs += 5_000L
        val synced = tracker.syncNow()
        assertTrue(synced)
        assertEquals(2, relayedPayloads.size)
        assertEquals("heartbeat", relayedPayloads[1].getString("event"))
    }
}
