package io.github.jezdd.protecttv

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

// ---------------------------------------------------------------------------------------------
// The update flow as a small state machine: check, download, verify, open the installer.
// Android is behind UpdatePlatform and the network behind UpdateSource, so this runs on the JVM
// in tests.
// ---------------------------------------------------------------------------------------------

/** What the update flow needs from Android. The real one is [AndroidUpdatePlatform]. */
interface UpdatePlatform {
    /** False where the signer of a file can't be checked: updates are then refused. */
    val supported: Boolean
    val packageName: String
    val installedVersionName: String
    val installedVersionCode: Long

    /** The certificates the installed app is signed with (DER). Empty when they can't be read. */
    fun installedSigners(): List<ByteArray>

    /** What the package manager makes of [apk]; null if it isn't a readable app. */
    fun inspect(apk: File): ApkInfo?

    /** Where a download is written, in the app's cache: a new, unique file on every call. */
    fun downloadFile(): File

    /** Deletes every downloaded file except [keep], the one the installer may still be reading. */
    fun clearDownloads(keep: File? = null)

    /** True if this app may ask the system to install a file ("Install unknown apps"). */
    fun canRequestInstall(): Boolean

    /** Opens the system installer on [apk]. The person at the TV confirms there. False if it couldn't be opened. */
    fun openInstaller(apk: File): Boolean
}

/** What is remembered between runs: when to look next, and what the last look found. */
interface UpdateStore {
    /** When the release was last read successfully; 0 if never. */
    var lastCheckMs: Long

    /** The earliest time the next automatic check may run; 0 if none is planned. */
    var nextAutoMs: Long

    /** GitHub asked this TV to wait until then; every check, automatic or asked for, honours it. */
    var blockedUntilMs: Long

    /** The newer version the last check found, kept so the notice survives a restart. */
    var availableVersion: String?
}

class PrefsUpdateStore(context: Context) : UpdateStore {
    private val prefs = context.applicationContext.getSharedPreferences("update_state", Context.MODE_PRIVATE)
    override var lastCheckMs: Long
        get() = prefs.getLong("last_check_ms", 0L)
        set(v) { prefs.edit().putLong("last_check_ms", v).apply() }
    override var nextAutoMs: Long
        get() = prefs.getLong("next_auto_ms", 0L)
        set(v) { prefs.edit().putLong("next_auto_ms", v).apply() }
    override var blockedUntilMs: Long
        get() = prefs.getLong("blocked_until_ms", 0L)
        set(v) { prefs.edit().putLong("blocked_until_ms", v).apply() }
    override var availableVersion: String?
        get() = prefs.getString("available_version", null)?.takeIf { UpdateLogic.parseVersion(it) != null }
        set(v) { prefs.edit().apply { if (v == null) remove("available_version") else putString("available_version", v) }.apply() }
}

enum class UpdatePhase { IDLE, CHECKING, DOWNLOADING, VERIFYING, INSTALLER_OPEN }

/**
 * @param availableVersion a newer version the last check found, or null.
 * @param lastCheckedMs when the release was last read successfully; 0 if never.
 * @param progressPct download progress while [phase] is [UpdatePhase.DOWNLOADING].
 * @param error one fixed sentence about the last attempt, or null.
 */
data class UpdateState(
    val phase: UpdatePhase,
    val installedVersion: String,
    val availableVersion: String? = null,
    val lastCheckedMs: Long = 0,
    val progressPct: Int? = null,
    val error: String? = null,
) {
    val busy: Boolean get() = phase == UpdatePhase.CHECKING || phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.VERIFYING
}

class UpdateController(
    private val platform: UpdatePlatform,
    private val store: UpdateStore,
    private val source: UpdateSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _state = MutableStateFlow(initial())
    val state: StateFlow<UpdateState> = _state

    private var job: Job? = null
    private var installerOpenedMs = 0L

    /** The file last handed to the installer; never deleted or rewritten by this run. */
    private var handedOver: File? = null

    /**
     * Anything left from an earlier run (an update that was installed, or one that was not) is
     * deleted off the caller's thread. Every check and install waits for it, so it can never
     * delete a download that has just begun.
     */
    private val startup: Job = scope.launch { runCatching { platform.clearDownloads() } }

    private fun initial(): UpdateState {
        val installed = platform.installedVersionName
        // A remembered notice is only shown while it is still newer than what runs now.
        val available = store.availableVersion?.takeIf { UpdateLogic.isNewer(it, installed) }
        if (available == null && store.availableVersion != null) store.availableVersion = null
        return UpdateState(UpdatePhase.IDLE, installed, available, store.lastCheckMs)
    }

    /** "Check now". Does nothing while a check or a download is running. */
    @Synchronized
    fun checkNow() {
        if (job?.isActive == true) return
        job = scope.launch { guarded { check() } }
    }

    /**
     * Call about once a minute while the app is on screen. When [autoCheck] is true and the daily
     * check is due, it runs. Also lets go of an installer screen that was left open for a while.
     * The file itself is not deleted then: the installer may still read it. It goes at the next start.
     * With [autoCheck] false the app never contacts GitHub on its own.
     */
    @Synchronized
    fun tick(autoCheck: Boolean) {
        val s = _state.value
        if (s.phase == UpdatePhase.INSTALLER_OPEN && clock() - installerOpenedMs >= INSTALLER_GRACE_MS) {
            _state.update { it.copy(phase = UpdatePhase.IDLE) }
        }
        val now = clock()
        if (autoCheck && _state.value.phase == UpdatePhase.IDLE && job?.isActive != true &&
            UpdateLogic.dueForCheck(now, store.nextAutoMs) && !UpdateLogic.isBlocked(now, store.blockedUntilMs)
        ) {
            job = scope.launch { guarded { check() } }
        }
    }

    /**
     * OK on "Update available": checks again, downloads, verifies, and opens the system
     * installer. Every failure deletes the download and leaves one sentence in the state.
     */
    @Synchronized
    fun install() {
        if (job?.isActive == true) return
        job = scope.launch { guarded { downloadAndInstall() } }
    }

    fun close() {
        scope.cancel()
    }

    /** Waits for the running check or install, for tests. */
    internal suspend fun join() {
        startup.join()
        job?.join()
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            startup.join()
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Class name only: an exception message could quote an address.
            Log.w(TAG, "update: ${e.javaClass.simpleName}")
            runCatching { platform.clearDownloads(handedOver) }
            fail(UpdateFailure.NETWORK)
        }
    }

    private fun fail(reason: UpdateFailure) {
        _state.update { it.copy(phase = UpdatePhase.IDLE, progressPct = null, error = reason.text) }
    }

    /** Reads the latest release. Returns the offer, or null (with the state already saying why). */
    private suspend fun check(thenDownload: Boolean = false): UpdateOffer? {
        val now = clock()
        if (UpdateLogic.isBlocked(now, store.blockedUntilMs)) {
            // GitHub said to wait; asking again would only make it longer.
            fail(UpdateFailure.RATE_LIMITED)
            return null
        }
        _state.update { it.copy(phase = UpdatePhase.CHECKING, error = null, progressPct = null) }
        // Planned before asking, so that a failure, a crash or a restart can't turn into a loop.
        store.nextAutoMs = now + UpdateLogic.RETRY_AFTER_FAILURE_MS
        val result = source.latest(now)
        if (result is LatestResult.Failed) {
            result.retryAtMs?.let {
                store.blockedUntilMs = it
                store.nextAutoMs = maxOf(store.nextAutoMs, it)
            }
            Log.w(TAG, "update check: ${result.reason.name}")
            fail(result.reason)
            return null
        }
        val offer = UpdateLogic.offer((result as LatestResult.Ok).release, platform.installedVersionName)
        store.lastCheckMs = now
        store.nextAutoMs = now + UpdateLogic.CHECK_INTERVAL_MS
        store.availableVersion = offer?.version
        // Straight on to the download when that is what was asked for, so the rows don't flicker.
        val downloading = thenDownload && offer != null
        _state.update {
            it.copy(
                phase = if (downloading) UpdatePhase.DOWNLOADING else UpdatePhase.IDLE,
                progressPct = if (downloading) 0 else null,
                availableVersion = offer?.version, lastCheckedMs = now, error = null,
            )
        }
        return offer
    }

    private suspend fun downloadAndInstall() {
        if (!platform.supported) return fail(UpdateFailure.UNSUPPORTED)
        // Asked before the download, so 30 MB aren't fetched for nothing.
        if (!platform.canRequestInstall()) return fail(UpdateFailure.INSTALL_NOT_ALLOWED)
        val offer = check(thenDownload = true) ?: return
        platform.clearDownloads(handedOver)
        val dest = platform.downloadFile()
        var lastPct = 0
        val size = offer.asset.size
        val result = source.download(offer.asset, dest) { bytes ->
            val pct = if (size > 0) (bytes * 100 / size).toInt().coerceIn(0, 100) else 0
            if (pct != lastPct) {
                lastPct = pct
                _state.update { it.copy(progressPct = pct) }
            }
        }
        if (result !is DownloadResult.Ok) {
            platform.clearDownloads(handedOver)
            return fail((result as DownloadResult.Failed).reason)
        }
        _state.update { it.copy(phase = UpdatePhase.VERIFYING, progressPct = null) }
        val refusal = try {
            UpdateLogic.verify(
                ownPackage = platform.packageName,
                ownVersionCode = platform.installedVersionCode,
                ownSigners = platform.installedSigners(),
                apk = platform.inspect(dest),
                offeredVersion = offer.version,
                fileSha256 = result.sha256,
                expectedSha256 = UpdateLogic.expectedSha256(offer.asset),
            )
        } catch (e: Exception) {
            UpdateFailure.SIGNER_UNKNOWN
        }
        if (refusal != null) {
            platform.clearDownloads(handedOver)
            Log.w(TAG, "update refused: ${refusal.name}")
            return fail(refusal)
        }
        if (!platform.openInstaller(dest)) {
            platform.clearDownloads(handedOver)
            return fail(UpdateFailure.NO_INSTALLER)
        }
        handedOver = dest
        installerOpenedMs = clock()
        _state.update { it.copy(phase = UpdatePhase.INSTALLER_OPEN, error = null) }
    }

    private companion object {
        const val TAG = "ProtectTV"

        /** How long after opening the installer the download is kept, once the app is back on screen. */
        const val INSTALLER_GRACE_MS = 2 * 60 * 1000L
    }
}

// ---------------------------------------------------------------------------------------------
// Words for the screen (pure, unit-tested)
// ---------------------------------------------------------------------------------------------

object UpdateText {
    const val TOGGLE_TITLE = "Check for updates"
    const val TOGGLE_SUBTITLE = "Once a day this TV asks github.com for a newer Protect TV · nothing is downloaded until you ask"
    const val CHECK_TITLE = "Check now"

    private fun age(seconds: Long): String = when {
        seconds < 90 -> "just now"
        seconds < 90 * 60 -> "${(seconds + 30) / 60} min ago"
        seconds < 36 * 3600 -> "${(seconds + 1800) / 3600} h ago"
        else -> "${(seconds + 43200) / 86400} days ago"
    }

    /** The subtitle of the "Check now" row. */
    fun checkSubtitle(state: UpdateState, nowMs: Long): String {
        val version = "Version ${state.installedVersion} is installed."
        return when {
            state.phase == UpdatePhase.CHECKING -> "$version Checking github.com…"
            state.error != null && state.availableVersion == null -> "$version ${state.error}"
            state.lastCheckedMs <= 0 -> "$version Not checked yet."
            state.availableVersion != null -> "$version Version ${state.availableVersion} is available."
            else -> "$version This is the newest version, checked ${age(((nowMs - state.lastCheckedMs) / 1000).coerceAtLeast(0))}."
        }
    }

    /** What OK does on the "Check now" row; null while it does nothing. */
    fun checkAction(state: UpdateState): String? = if (state.busy) null else "Check now"

    /** "Update available (2.0.1)", or null when there is no second row to show. */
    fun availableTitle(state: UpdateState): String? = state.availableVersion?.let { "Update available ($it)" }

    /** The subtitle of the "Update available" row. */
    fun availableSubtitle(state: UpdateState): String = when (state.phase) {
        UpdatePhase.CHECKING -> "Checking the release…"
        UpdatePhase.DOWNLOADING -> "Downloading… ${state.progressPct ?: 0}%"
        UpdatePhase.VERIFYING -> "Checking the download…"
        UpdatePhase.INSTALLER_OPEN -> "The installer is open. Confirm there to install."
        else -> state.error ?: "The download is checked (same app, same signing key) before anything is installed. You confirm on this TV."
    }

    fun availableAction(state: UpdateState): String? = when {
        state.busy -> null
        state.phase == UpdatePhase.INSTALLER_OPEN -> "Start again"
        else -> "Download and install"
    }

    /** The one-line header note on the main screens, or null when there is nothing newer. */
    fun headerNote(state: UpdateState?): String? = state?.availableVersion?.let { "Update $it available" }
}
