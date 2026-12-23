package io.github.jezdd.protecttv

import android.content.Context

data class AppSettings(
    val host: String = "",
    val apiKey: String = "",
    /** Play grid tiles live (only honoured with [MAX_LIVE_GRID_CAMERAS] cameras or fewer). */
    val liveGrid: Boolean = false,
    /** How often grid snapshots refresh, in seconds. One of [SNAPSHOT_INTERVALS]. */
    val snapshotSeconds: Int = DEFAULT_SNAPSHOT_SECONDS,
    /** Use encrypted rtsps://:7441 instead of plain rtsp://:7447. */
    val useRtsps: Boolean = false,
    /** Play camera audio in full screen (off by default: it can delay or stall the stream). */
    val audio: Boolean = false,
    /** Show the console's CPU, memory and uptime on the grid header (read from the Network API). */
    val showConsoleStatus: Boolean = true,
) {
    val isConfigured: Boolean get() = host.isNotBlank() && apiKey.isNotBlank()

    companion object {
        /** A FireStick can't reliably decode more live streams than this at once. */
        const val MAX_LIVE_GRID_CAMERAS = 4
        /** Filled in on first-time setup: the usual address of a UniFi console. */
        const val DEFAULT_HOST = "192.168.1.1"
        const val DEFAULT_SNAPSHOT_SECONDS = 30
        val SNAPSHOT_INTERVALS = listOf(1, 2, 5, 10, 30, 60)
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("protect_prefs", Context.MODE_PRIVATE)

    fun load() = AppSettings(
        host = prefs.getString("ip", "") ?: "",
        apiKey = prefs.getString("key", "") ?: "",
        liveGrid = prefs.getBoolean("live_grid", false),
        snapshotSeconds = prefs.getInt("snapshot_secs", AppSettings.DEFAULT_SNAPSHOT_SECONDS)
            .takeIf { it in AppSettings.SNAPSHOT_INTERVALS } ?: AppSettings.DEFAULT_SNAPSHOT_SECONDS,
        useRtsps = prefs.getBoolean("use_rtsps", false),
        audio = prefs.getBoolean("audio", false),
        showConsoleStatus = prefs.getBoolean("console_status", true),
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putString("ip", s.host.trim())
            .putString("key", s.apiKey.trim())
            .putBoolean("live_grid", s.liveGrid)
            .putInt("snapshot_secs", s.snapshotSeconds)
            .putBoolean("use_rtsps", s.useRtsps)
            .putBoolean("audio", s.audio)
            .putBoolean("console_status", s.showConsoleStatus)
            .apply()
    }
}
