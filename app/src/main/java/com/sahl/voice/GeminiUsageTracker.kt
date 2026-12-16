package com.sahl.voice

import android.content.Context
import android.content.SharedPreferences
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class GeminiUsageTracker(
    private val prefs: SharedPreferences,
    private val now: () -> Instant = Instant::now
) {
    constructor(context: Context) : this(context.getSharedPreferences("gemini_usage", Context.MODE_PRIVATE))

    data class DailyUsage(
        val requestsToday: Long,
        val tokensToday: Long,
        val learnedDailyLimit: Int?,
        val dailyLimit: Int? = learnedDailyLimit
    ) {
        val remainingRequests: Long?
            get() = dailyLimit?.let { (it - requestsToday).coerceAtLeast(0) }

        val usedFraction: Double?
            get() = dailyLimit?.let { if (it == 0) 1.0 else (requestsToday.toDouble() / it).coerceIn(0.0, 1.0) }
    }
    data class RequestDay(val date: LocalDate, val revision: Long)

    fun usage(model: String): DailyUsage = synchronized(lock) {
        val today = dateAt(now()).toString()
        val isToday = prefs.getString("$model.date", null) == today
        val learned = prefs.getInt("$model.limit", -1).takeIf { it >= 0 }
        DailyUsage(
            if (isToday) prefs.getLong("$model.requests", 0) else 0,
            if (isToday) prefs.getLong("$model.tokens", 0) else 0,
            learned,
            prefs.getInt("$model.customLimit", -1).takeIf { it >= 0 } ?: learned ?: defaultDailyLimits[model]
        )
    }

    fun recordRequest(model: String): RequestDay = synchronized(lock) {
        val date = dateAt(now())
        val sameDay = prefs.getString("$model.date", null) == date.toString()
        val edit = prefs.edit().putString("$model.date", date.toString())
        if (!sameDay) edit.putLong("$model.tokens", 0)
        val previous = if (sameDay) prefs.getLong("$model.requests", 0) else 0
        edit.putLong("$model.requests", previous + 1).apply()
        RequestDay(date, prefs.getLong("$model.revision", 0))
    }

    fun recordTokens(model: String, request: RequestDay, tokens: Long) = synchronized(lock) {
        if (tokens > 0 && prefs.getString("$model.date", null) == request.date.toString() &&
            prefs.getLong("$model.revision", 0) == request.revision
        ) {
            prefs.edit().putLong("$model.tokens", prefs.getLong("$model.tokens", 0) + tokens).apply()
        }
    }

    fun learnDailyLimit(model: String, limit: Int) = synchronized(lock) {
        prefs.edit().putInt("$model.limit", limit).remove("$model.customLimit").apply()
    }

    fun setCustomDailyLimit(model: String, limit: Int?) = synchronized(lock) {
        val edit = prefs.edit()
        if (limit == null) edit.remove("$model.customLimit") else edit.putInt("$model.customLimit", limit)
        edit.apply()
    }

    fun reset(model: String) = synchronized(lock) {
        prefs.edit().remove("$model.date").remove("$model.requests").remove("$model.tokens")
            .putLong("$model.revision", prefs.getLong("$model.revision", 0) + 1).apply()
    }

    companion object {
        private val lock = Any()
        private val defaultDailyLimits = mapOf(
            SecurePrefs.HYDROGEN_MODEL to 20,
            SecurePrefs.DEFAULT_MODEL to 1000,
            GeminiLiveTranscribeClient.MODEL_ID to 300
        )
        private val pacific = ZoneId.of("America/Los_Angeles")
        private fun dateAt(now: Instant) = now.atZone(pacific).toLocalDate()

        fun nextResetCountdown(now: Instant): Duration {
            val midnight = dateAt(now).plusDays(1).atStartOfDay(pacific).toInstant()
            return Duration.between(now, midnight)
        }
    }
}
