package io.github.jezdd.protecttv

import android.content.Context

data class AppSettings(
    val host: String = "",
    val apiKey: String = "",
    /** Play every grid tile live (heavier) instead of refreshing snapshots. */
    val liveGrid: Boolean = false,
    /** Use encrypted rtsps://:7441 instead of plain rtsp://:7447. */
    val useRtsps: Boolean = false,
    /** Play camera audio in full screen (off by default: it can delay or stall the stream). */
    val audio: Boolean = false,
) {
    val isConfigured: Boolean get() = host.isNotBlank() && apiKey.isNotBlank()
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("protect_prefs", Context.MODE_PRIVATE)

    fun load() = AppSettings(
        host = prefs.getString("ip", "") ?: "",
        apiKey = prefs.getString("key", "") ?: "",
        liveGrid = prefs.getBoolean("live_grid", false),
        useRtsps = prefs.getBoolean("use_rtsps", false),
        audio = prefs.getBoolean("audio", false),
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putString("ip", s.host.trim())
            .putString("key", s.apiKey.trim())
            .putBoolean("live_grid", s.liveGrid)
            .putBoolean("use_rtsps", s.useRtsps)
            .putBoolean("audio", s.audio)
            .apply()
    }
}
