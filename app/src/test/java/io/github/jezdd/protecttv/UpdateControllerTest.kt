package io.github.jezdd.protecttv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UpdateControllerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val cert = byteArrayOf(7, 7, 7)
    private val asset = ReleaseAsset("ProtectTV-1.5.0.apk", 4, "https://github.com/jezdd/Protect-TV/releases/download/v1.5.0/ProtectTV-1.5.0.apk")

    private class FakeStore : UpdateStore {
        override var lastCheckMs = 0L
        override var nextAutoMs = 0L
        override var blockedUntilMs = 0L
        override var availableVersion: String? = null
    }

    private inner class FakePlatform : UpdatePlatform {
        override var supported = true
        override val packageName = "io.github.jezdd.protecttv"
        override val installedVersionName = "1.4.0"
        override val installedVersionCode = 10400L
        var signers = listOf(cert)
        var info: ApkInfo? = ApkInfo(packageName, "1.5.0", 10500, listOf(cert))
        var canInstall = true
        var installerWorks = true
        var opened = 0
        var cleared = 0
        override fun installedSigners() = signers
        override fun inspect(apk: File) = info
        var counter = 0
        override fun downloadFile() = File(tmp.root, "update-${++counter}.apk")
        override fun clearDownloads(keep: File?) {
            cleared++
            tmp.root.listFiles()?.forEach { if (keep == null || it.name != keep.name) it.delete() }
        }
        override fun canRequestInstall() = canInstall
        override fun openInstaller(apk: File): Boolean { if (installerWorks) opened++; return installerWorks }
    }

    private class FakeSource : UpdateSource {
        var latest: LatestResult = LatestResult.Ok(null)
        var download: DownloadResult = DownloadResult.Ok("x", 4)
        var latestCalls = 0
        var downloadCalls = 0
        override suspend fun latest(nowMs: Long): LatestResult { latestCalls++; return latest }
        override suspend fun download(asset: ReleaseAsset, dest: File, onProgress: (Long) -> Unit): DownloadResult {
            downloadCalls++
            if (download is DownloadResult.Ok) { dest.writeText("data"); onProgress(2); onProgress(4) }
            return download
        }
    }

    private class Rig(val platform: FakePlatform, val store: FakeStore, val source: FakeSource, var now: Long, val controller: UpdateController)

    private fun rig(now: Long = 1_000_000L, setup: (FakePlatform, FakeStore, FakeSource) -> Unit = { _, _, _ -> }): Rig {
        val p = FakePlatform(); val st = FakeStore(); val src = FakeSource()
        setup(p, st, src)
        lateinit var r: Rig
        val c = UpdateController(p, st, src, { r.now }, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        r = Rig(p, st, src, now, c)
        return r
    }

    private fun newer() = LatestResult.Ok(Release("v1.5.0", listOf(asset)))

    @Test fun startsIdleAndDropsStaleNotice() {
        val r = rig { _, st, _ -> st.availableVersion = "1.4.0"; st.lastCheckMs = 5 }
        assertEquals(UpdatePhase.IDLE, r.controller.state.value.phase)
        assertNull(r.controller.state.value.availableVersion)
        assertNull(r.store.availableVersion)
        val s = rig { _, st, _ -> st.availableVersion = "1.6.0" }
        assertEquals("1.6.0", s.controller.state.value.availableVersion)
    }

    @Test fun checkNowFindsNothingNewer() = runBlocking {
        val r = rig()
        r.controller.checkNow(); r.controller.join()
        val s = r.controller.state.value
        assertEquals(UpdatePhase.IDLE, s.phase)
        assertNull(s.availableVersion); assertNull(s.error)
        assertEquals(r.now, s.lastCheckedMs)
        assertEquals(r.now + UpdateLogic.CHECK_INTERVAL_MS, r.store.nextAutoMs)
        assertEquals(0, r.source.downloadCalls)
    }

    @Test fun checkNowRemembersAnOffer() = runBlocking {
        val r = rig { _, _, src -> src.latest = newer() }
        r.controller.checkNow(); r.controller.join()
        assertEquals("1.5.0", r.controller.state.value.availableVersion)
        assertEquals("1.5.0", r.store.availableVersion)
        assertEquals(0, r.source.downloadCalls) // nothing downloaded until asked
        assertEquals(0, r.platform.opened)
    }

    @Test fun autoCheckOffNeverAsks() = runBlocking {
        val r = rig()
        r.controller.tick(autoCheck = false); r.controller.join()
        assertEquals(0, r.source.latestCalls)
        r.controller.tick(autoCheck = true); r.controller.join()
        assertEquals(1, r.source.latestCalls)
    }

    @Test fun autoCheckRunsOncePerDay() = runBlocking {
        val r = rig()
        r.controller.tick(true); r.controller.join()
        r.now += 3_600_000
        r.controller.tick(true); r.controller.join()
        assertEquals(1, r.source.latestCalls)
        r.now += UpdateLogic.CHECK_INTERVAL_MS
        r.controller.tick(true); r.controller.join()
        assertEquals(2, r.source.latestCalls)
    }

    @Test fun failedChecksWaitHoursNotMinutes() = runBlocking {
        val r = rig { _, _, src -> src.latest = LatestResult.Failed(UpdateFailure.NETWORK) }
        r.controller.tick(true); r.controller.join()
        assertEquals(UpdateFailure.NETWORK.text, r.controller.state.value.error)
        assertEquals(UpdatePhase.IDLE, r.controller.state.value.phase)
        repeat(30) { r.now += 60_000; r.controller.tick(true); r.controller.join() }
        assertEquals(1, r.source.latestCalls)
        r.now += UpdateLogic.RETRY_AFTER_FAILURE_MS
        r.controller.tick(true); r.controller.join()
        assertEquals(2, r.source.latestCalls)
    }

    @Test fun rateLimitBlocksEveryCheckUntilItEnds() = runBlocking {
        val until = 1_000_000L + 7_200_000
        val r = rig { _, _, src -> src.latest = LatestResult.Failed(UpdateFailure.RATE_LIMITED, until) }
        r.controller.checkNow(); r.controller.join()
        assertEquals(until, r.store.blockedUntilMs)
        assertEquals(UpdateFailure.RATE_LIMITED.text, r.controller.state.value.error)
        // Neither the daily timer nor the button asks again while blocked.
        r.now += 3_600_000
        r.controller.tick(true); r.controller.join()
        r.controller.checkNow(); r.controller.join()
        assertEquals(1, r.source.latestCalls)
        assertEquals(UpdateFailure.RATE_LIMITED.text, r.controller.state.value.error)
        r.now = until + 1
        r.source.latest = LatestResult.Ok(null)
        r.controller.checkNow(); r.controller.join()
        assertEquals(2, r.source.latestCalls)
        assertNull(r.controller.state.value.error)
    }

    @Test fun installHappyPath() = runBlocking {
        val r = rig { _, _, src -> src.latest = newer() }
        r.controller.install(); r.controller.join()
        assertEquals(UpdatePhase.INSTALLER_OPEN, r.controller.state.value.phase)
        assertEquals(1, r.platform.opened)
        assertTrue(File(tmp.root, "update-1.apk").exists())
    }

    @Test fun installRefusesWhenNotAllowedBeforeDownloading() = runBlocking {
        val r = rig { p, _, src -> src.latest = newer(); p.canInstall = false }
        r.controller.install(); r.controller.join()
        assertEquals(UpdateFailure.INSTALL_NOT_ALLOWED.text, r.controller.state.value.error)
        assertEquals(0, r.source.downloadCalls)
        assertEquals(0, r.source.latestCalls)
        val u = rig { p, _, src -> src.latest = newer(); p.supported = false }
        u.controller.install(); u.controller.join()
        assertEquals(UpdateFailure.UNSUPPORTED.text, u.controller.state.value.error)
        assertEquals(0, u.source.downloadCalls)
    }

    @Test fun installWithoutNewerVersionDownloadsNothing() = runBlocking {
        val r = rig()
        r.controller.install(); r.controller.join()
        assertEquals(0, r.source.downloadCalls)
        assertEquals(0, r.platform.opened)
    }

    private fun refused(setup: (FakePlatform, FakeSource) -> Unit, reason: UpdateFailure) = runBlocking {
        val r = rig { p, _, src -> src.latest = newer(); setup(p, src) }
        r.controller.install(); r.controller.join()
        assertEquals(reason.text, r.controller.state.value.error)
        assertEquals(UpdatePhase.IDLE, r.controller.state.value.phase)
        assertEquals(0, r.platform.opened)
        assertTrue(tmp.root.listFiles().isNullOrEmpty())
    }

    @Test fun differentSigningKeyIsRefusedAndDeleted() =
        refused({ p, _ -> p.info = ApkInfo(p.packageName, "1.5.0", 10500, listOf(byteArrayOf(1))) }, UpdateFailure.SIGNER_MISMATCH)

    @Test fun otherPackageIsRefused() =
        refused({ p, _ -> p.info = ApkInfo("com.evil", "1.5.0", 10500, listOf(cert)) }, UpdateFailure.WRONG_APP)

    @Test fun olderVersionCodeIsRefused() =
        refused({ p, _ -> p.info = ApkInfo(p.packageName, "1.5.0", 10400, listOf(cert)) }, UpdateFailure.NOT_NEWER)

    @Test fun notAnApkIsRefused() = refused({ p, _ -> p.info = null }, UpdateFailure.NOT_AN_APP)

    @Test fun unreadableOwnSignersAreRefused() = refused({ p, _ -> p.signers = emptyList() }, UpdateFailure.SIGNER_UNKNOWN)

    @Test fun downloadFailureIsReportedAndCleaned() =
        refused({ _, s -> s.download = DownloadResult.Failed(UpdateFailure.BLOCKED) }, UpdateFailure.BLOCKED)

    @Test fun installerThatWontOpenIsReportedAndCleaned() =
        refused({ p, _ -> p.installerWorks = false }, UpdateFailure.NO_INSTALLER)

    @Test fun installerFileSurvivesTheGraceTimer() = runBlocking {
        val r = rig { _, _, src -> src.latest = newer() }
        r.controller.install(); r.controller.join()
        r.now += 60_000
        r.controller.tick(false)
        assertEquals(UpdatePhase.INSTALLER_OPEN, r.controller.state.value.phase)
        r.now += 120_000
        r.controller.tick(false)
        assertEquals(UpdatePhase.IDLE, r.controller.state.value.phase)
        // Released from the installer state, but the file the installer may be reading stays.
        assertTrue(File(tmp.root, "update-1.apk").exists())
    }

    @Test fun startAgainNeverRewritesOrDeletesTheHandedOverFile() = runBlocking {
        val r = rig { _, _, src -> src.latest = newer() }
        r.controller.install(); r.controller.join()
        val first = File(tmp.root, "update-1.apk")
        assertEquals("data", first.readText())
        r.controller.install(); r.controller.join()
        assertTrue(first.exists())
        assertEquals("data", first.readText())
        assertTrue(File(tmp.root, "update-2.apk").exists())
        assertEquals(2, r.platform.opened)
    }

    @Test fun failedSecondAttemptKeepsTheHandedOverFile() = runBlocking {
        val r = rig { _, _, src -> src.latest = newer() }
        r.controller.install(); r.controller.join()
        r.platform.info = ApkInfo(r.platform.packageName, "1.5.0", 10500, listOf(byteArrayOf(1)))
        r.controller.install(); r.controller.join()
        assertEquals(UpdateFailure.SIGNER_MISMATCH.text, r.controller.state.value.error)
        assertTrue(File(tmp.root, "update-1.apk").exists())
        assertFalse(File(tmp.root, "update-2.apk").exists())
    }

    @Test fun blockWrittenUnderAWrongClockExpires() = runBlocking {
        val r = rig(now = 1_000_000L) { _, st, _ ->
            st.blockedUntilMs = 1_000_000L + UpdateLogic.MAX_RATE_LIMIT_WAIT_MS + 5_000_000L // weeks ahead
        }
        r.controller.checkNow(); r.controller.join()
        assertEquals(1, r.source.latestCalls)
        r.store.nextAutoMs = 0
        r.controller.tick(true); r.controller.join()
        assertEquals(2, r.source.latestCalls)
    }

    @Test fun wordsForTheScreen() {
        val idle = UpdateState(UpdatePhase.IDLE, "1.4.0")
        assertEquals("Version 1.4.0 is installed. Not checked yet.", UpdateText.checkSubtitle(idle, 0))
        assertEquals("Check now", UpdateText.checkAction(idle))
        assertNull(UpdateText.checkAction(idle.copy(phase = UpdatePhase.CHECKING)))
        assertNull(UpdateText.availableTitle(idle))
        assertNull(UpdateText.headerNote(idle))
        assertNull(UpdateText.headerNote(null))
        val found = idle.copy(availableVersion = "1.5.0", lastCheckedMs = 1000)
        assertEquals("Update available (1.5.0)", UpdateText.availableTitle(found))
        assertEquals("Update 1.5.0 available", UpdateText.headerNote(found))
        assertEquals("Version 1.4.0 is installed. Version 1.5.0 is available.", UpdateText.checkSubtitle(found, 5000))
        assertEquals("Download and install", UpdateText.availableAction(found))
        assertEquals("Downloading… 42%", UpdateText.availableSubtitle(found.copy(phase = UpdatePhase.DOWNLOADING, progressPct = 42)))
        assertEquals("Version 1.4.0 is installed. This is the newest version, checked just now.",
            UpdateText.checkSubtitle(idle.copy(lastCheckedMs = 1000), 5000))
        assertEquals("Version 1.4.0 is installed. ${UpdateFailure.NETWORK.text}", UpdateText.checkSubtitle(idle.copy(error = UpdateFailure.NETWORK.text), 0))
        assertEquals("Wall · Update 1.5.0 available", withUpdateNote("Wall", "Update 1.5.0 available"))
        assertEquals("Wall", withUpdateNote("Wall", null))
    }
}
