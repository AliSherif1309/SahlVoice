package com.sahl.voice

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant

class GeminiUsageTrackerTest {
    private val prefs = InMemoryVoicePreferences().prefs
    private var now = Instant.parse("2026-12-09T07:59:00Z")
    private val tracker = GeminiUsageTracker(prefs) { now }

    @Test fun countsRequestsAndTokensByModelAcrossTrackerInstances() {
        val first = tracker.recordRequest("flash")
        val other = tracker.recordRequest("custom")
        val another = tracker.recordRequest("flash")
        tracker.recordTokens("flash", first, 390)
        tracker.recordTokens("flash", another, 30)
        tracker.recordTokens("custom", other, 110)

        val reopened = GeminiUsageTracker(prefs) { now }
        assertEquals(GeminiUsageTracker.DailyUsage(2, 420, null), reopened.usage("flash"))
        assertEquals(GeminiUsageTracker.DailyUsage(1, 110, null), reopened.usage("custom"))
    }

    @Test fun defaultLimitsExposeRemainingRequestsAndClampAtZero() {
        val hydrogen = "gemini-4-hydrogen"
        val flashLite = "gemini-3.5-flash-lite"

        assertEquals(20, tracker.usage(hydrogen).dailyLimit)
        assertEquals(1000, tracker.usage(flashLite).dailyLimit)
        assertNull(tracker.usage("unknown").remainingRequests)
        assertNull(tracker.usage("unknown").usedFraction)
        repeat(15) { tracker.recordRequest(hydrogen) }
        assertEquals(5L, tracker.usage(hydrogen).remainingRequests)
        assertEquals(0.75, tracker.usage(hydrogen).usedFraction!!, 0.0)
        repeat(6) { tracker.recordRequest(hydrogen) }
        assertEquals(0L, tracker.usage(hydrogen).remainingRequests)
        assertEquals(1.0, tracker.usage(hydrogen).usedFraction!!, 0.0)
        assertEquals(1000L, tracker.usage(flashLite).remainingRequests)
    }

    @Test fun manualAndLearnedLimitsOverrideDefaultsAndPersistPerModel() {
        val model = "gemini-3.5-flash-lite"
        tracker.learnDailyLimit(model, 90)
        tracker.setCustomDailyLimit(model, 50)
        tracker.setCustomDailyLimit("custom", 40)
        val reopened = GeminiUsageTracker(prefs) { now }
        assertEquals(50, reopened.usage(model).dailyLimit)
        assertEquals(40L, reopened.usage("custom").remainingRequests)

        reopened.setCustomDailyLimit(model, null)
        assertEquals(90, reopened.usage(model).dailyLimit)
        reopened.setCustomDailyLimit(model, 50)
        reopened.learnDailyLimit(model, 0)
        assertEquals(0L, reopened.usage(model).remainingRequests)
        assertEquals(1.0, reopened.usage(model).usedFraction!!, 0.0)
        reopened.learnDailyLimit(model, 120)
        assertEquals(120, reopened.usage(model).dailyLimit)
    }

    @Test fun rollsOverAtPacificMidnightAndRetainsLearnedLimit() {
        val yesterday = tracker.recordRequest("flash")
        tracker.recordTokens("flash", yesterday, 300)
        tracker.learnDailyLimit("flash", 40)
        assertEquals(GeminiUsageTracker.DailyUsage(1, 300, 40), tracker.usage("flash"))

        now = Instant.parse("2026-12-09T08:00:00Z")
        val reopened = GeminiUsageTracker(prefs) { now }
        assertEquals(GeminiUsageTracker.DailyUsage(0, 0, 40), reopened.usage("flash"))
        val today = reopened.recordRequest("flash")
        tracker.recordTokens("flash", yesterday, 10)
        reopened.recordTokens("flash", today, 200)
        assertEquals(GeminiUsageTracker.DailyUsage(1, 200, 40), reopened.usage("flash"))
    }

    @Test fun midnightCountdownUsesPacificTimeAndBothDaylightSavingTransitions() {
        assertEquals(Duration.ofMinutes(1), GeminiUsageTracker.nextResetCountdown(now))
        assertEquals(Duration.ofHours(24), GeminiUsageTracker.nextResetCountdown(Instant.parse("2026-12-09T08:00:00Z")))
        assertEquals(Duration.ofHours(23), GeminiUsageTracker.nextResetCountdown(Instant.parse("2026-03-08T08:00:00Z")))
        assertEquals(Duration.ofHours(25), GeminiUsageTracker.nextResetCountdown(Instant.parse("2026-11-01T07:00:00Z")))
    }

    @Test fun manualResetOnlyClearsActiveModelCountersAndIgnoresLateTokens() {
        tracker.learnDailyLimit("flash", 20)
        val inFlight = tracker.recordRequest("flash")
        tracker.recordRequest("other")
        tracker.reset("flash")
        tracker.recordRequest("flash")
        tracker.recordTokens("flash", inFlight, 200)

        assertEquals(GeminiUsageTracker.DailyUsage(1, 0, 20), tracker.usage("flash"))
        assertEquals(GeminiUsageTracker.DailyUsage(1, 0, null), tracker.usage("other"))
    }

    @Test fun securePrefsPersistsLegacyModelMigrationAndKeepsCustomModels() {
        assertEquals("gemini-3.5-flash-lite", SecurePrefs(prefs).model)
        prefs.edit().putString("model", "gemini-3.8-flash").apply()
        assertEquals("gemini-3.5-flash-lite", SecurePrefs(prefs).model)
        assertEquals("gemini-3.5-flash-lite", prefs.getString("model", null))

        SecurePrefs(prefs).model = "models-custom-01"
        assertEquals("models-custom-01", SecurePrefs(prefs).model)
    }
}

internal class InMemoryVoicePreferences {
    private val values = mutableMapOf<String, Any?>()
    val prefs = proxy(SharedPreferences::class.java) { method, args ->
        when (method) {
            "getString", "getLong", "getInt" -> values[args[0] as String] ?: args[1]
            "edit" -> editor()
            else -> error("Unexpected SharedPreferences method: $method")
        }
    }

    private fun editor(): SharedPreferences.Editor {
        val pending = mutableMapOf<String, Any?>()
        lateinit var editor: SharedPreferences.Editor
        editor = proxy(SharedPreferences.Editor::class.java) { method, args ->
            when (method) {
                "putString", "putInt", "putLong" -> editor.also { pending[args[0] as String] = args[1] }
                "remove" -> editor.also { pending[args[0] as String] = null }
                "apply" -> pending.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
                else -> error("Unexpected SharedPreferences.Editor method: $method")
            }
        }
        return editor
    }

    private fun <T> proxy(type: Class<T>, handle: (String, Array<out Any?>) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            handle(method.name, args ?: emptyArray())
        })
}
