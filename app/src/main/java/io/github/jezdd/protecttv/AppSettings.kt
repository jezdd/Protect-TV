package io.github.jezdd.protecttv

import android.content.Context

/** The screen shown when the app starts. */
enum class StartScreen {
    WALL, CAMERAS, NETWORK;

    companion object {
        val DEFAULT = CAMERAS

        /** Reads a stored name; anything missing or unrecognised gives the default. */
        fun fromStored(name: String?): StartScreen = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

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
    /** Show network monitoring (read-only, from the UniFi Network API), including console status. */
    val showNetwork: Boolean = true,
    /** Which screen the app opens on. */
    val startScreen: StartScreen = StartScreen.CAMERAS,
    /**
     * Once a day, ask github.com whether a newer Protect TV has been released. Off by default:
     * the app otherwise only talks to the console. Nothing is downloaded until the user asks.
     */
    val checkUpdates: Boolean = false,
) {
    val isConfigured: Boolean get() = host.isNotBlank() && apiKey.isNotBlank()

    companion object {
        /** A FireStick can't reliably decode more live streams than this at once. */
        const val MAX_LIVE_GRID_CAMERAS = 4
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
        // "show_network" replaced "console_status" (1.3.x); an existing choice carries over.
        showNetwork = if (prefs.contains("show_network")) prefs.getBoolean("show_network", true)
        else prefs.getBoolean("console_status", true),
        startScreen = StartScreen.fromStored(prefs.getString("start_screen", null)),
        checkUpdates = prefs.getBoolean("check_updates", false),
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putString("ip", s.host.trim())
            .putString("key", s.apiKey.trim())
            .putBoolean("live_grid", s.liveGrid)
            .putInt("snapshot_secs", s.snapshotSeconds)
            .putBoolean("use_rtsps", s.useRtsps)
            .putBoolean("audio", s.audio)
            .putBoolean("show_network", s.showNetwork)
            .putBoolean("console_status", s.showNetwork) // still written, for older versions
            .putString("start_screen", s.startScreen.name)
            .putBoolean("check_updates", s.checkUpdates)
            .apply()
    }
}
