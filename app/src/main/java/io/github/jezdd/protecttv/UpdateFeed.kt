package io.github.jezdd.protecttv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// ---------------------------------------------------------------------------------------------
// App updates from the public releases of github.com/jezdd/Protect-TV.
//
// This is the only code that talks to the internet; everything else talks to your console. It is
// fenced in tightly and sends nothing about the console, the API key or the user:
//   1. GET api.github.com/repos/jezdd/Protect-TV/releases/latest        (no credentials)
//   2. GET github.com/jezdd/Protect-TV/releases/download/<tag>/<file>   GitHub answers with a
//      redirect to a signed address on a *.githubusercontent.com host. It is NOT followed
//      automatically: the Location is read here and checked.
//   3. GET that address through a second client that is limited to *.githubusercontent.com.
//      At most 60 MB, into the app's cache folder.
//   4. The file must be this app (same package), a higher version, and signed with the same
//      certificate(s) as the installed app. Any doubt fails. See UpdateLogic.verify.
//   5. The system installer is opened and the person at the TV confirms. Nothing installs silently.
//
// The clients here are built from nothing: no shared interceptors, no console pinning and no
// custom certificate or host-name checks, just the platform's own. Everything in UpdateLogic is
// pure and unit-tested; Android calls sit behind UpdatePlatform.
// ---------------------------------------------------------------------------------------------

/** One file attached to a release. */
data class ReleaseAsset(val name: String, val size: Long, val url: String, val digest: String? = null)

/** The newest published release. Drafts and pre-releases are never returned by the parser. */
data class Release(val tag: String, val assets: List<ReleaseAsset>)

/** A newer version that can be downloaded. */
data class UpdateOffer(val version: String, val asset: ReleaseAsset)

/** What Android says about a downloaded file. [signers] are the DER certificates it is signed with. */
class ApkInfo(val packageName: String, val versionName: String?, val versionCode: Long, val signers: List<ByteArray>)

/** Why an update did not happen. [text] is a fixed sentence: never an address or a reply. */
enum class UpdateFailure(val text: String) {
    UNSUPPORTED("This device can't verify updates, so the app doesn't install them."),
    NOT_FOUND("No release found on GitHub."),
    RATE_LIMITED("GitHub asked this TV to slow down. Try again later."),
    NETWORK("Couldn't reach GitHub. Check this TV's internet connection."),
    BAD_REPLY("Unexpected reply from GitHub."),
    BLOCKED("The download address wasn't one this app accepts. Nothing was downloaded."),
    TOO_LARGE("The update file is larger than this app accepts."),
    INCOMPLETE("The download didn't finish. Try again."),
    STORAGE("Couldn't save the update. This TV may be out of space."),
    NOT_AN_APP("The downloaded file isn't an installable app. It was deleted."),
    WRONG_APP("The downloaded file is a different app. It was deleted."),
    NOT_NEWER("The downloaded file isn't newer than this version. It was deleted."),
    MISLABELED("The downloaded file isn't the version the release announced. It was deleted."),
    SIGNER_UNKNOWN("Couldn't check who signed the update. It was deleted."),
    SIGNER_MISMATCH("This update is signed with a different key than this app, so it can't be installed over it. It was deleted."),
    HASH_MISMATCH("The update doesn't match the checksum GitHub lists for it. It was deleted."),
    INSTALL_NOT_ALLOWED("Allow installs first: this TV's settings, Install unknown apps, Protect TV. Then try again."),
    NO_INSTALLER("Couldn't open the installer on this device."),
}

object UpdateLogic {
    const val OWNER = "jezdd"
    const val REPO = "Protect-TV"
    const val API_HOST = "api.github.com"
    const val WEB_HOST = "github.com"

    /** Signed release downloads are served from hosts under this suffix. */
    const val DOWNLOAD_HOST_SUFFIX = ".githubusercontent.com"
    const val MAX_APK_BYTES = 60L * 1024 * 1024
    const val MAX_REPLY_BYTES = 1L * 1024 * 1024
    const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    /** After a failed automatic check the next one waits this long, not a day and not a minute. */
    const val RETRY_AFTER_FAILURE_MS = 6L * 60 * 60 * 1000
    const val DEFAULT_RATE_LIMIT_WAIT_MS = 60L * 60 * 1000
    const val MIN_RATE_LIMIT_WAIT_MS = 60L * 1000
    const val MAX_RATE_LIMIT_WAIT_MS = 24L * 60 * 60 * 1000
    private const val MAX_REDIRECT_LENGTH = 4096

    const val LATEST_PATH = "/repos/$OWNER/$REPO/releases/latest"
    private const val DOWNLOAD_PREFIX = "/$OWNER/$REPO/releases/download/"

    private val VERSION = Regex("[vV]?(\\d{1,5}(?:\\.\\d{1,2}){0,2})")
    private val TAG = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private val ASSET_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")
    private val DIGEST = Regex("sha256:([0-9a-f]{64})")

    fun userAgent(appVersion: String): String =
        "ProtectTV/${appVersion.filter { it.isLetterOrDigit() || it == '.' || it == '-' }.ifEmpty { "unknown" }} (+https://github.com/$OWNER/$REPO)"

    // ---- versions ----

    /**
     * "v2.0.1" or "2.0.1" as numbers. Null for anything else, so "2.1.0-rc1" is never offered.
     *
     * At most three parts, the second and third below 100: that is exactly what the build turns
     * into a version code (major*10000 + minor*100 + patch). A tag outside it, such as "2.0.0.1"
     * or "2.100.0", could look newer by name while its file is not newer to the installer, so it
     * is never offered either.
     */
    fun parseVersion(text: String?): List<Int>? {
        val m = VERSION.matchEntire(text?.trim().orEmpty()) ?: return null
        return m.groupValues[1].split('.').map { it.toInt() }
    }

    /** Missing parts count as zero: 1.2 equals 1.2.0, and 1.10 is higher than 1.9. */
    fun compareVersions(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val c = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    /** True only when both are readable versions and [candidate] is the higher one. */
    fun isNewer(candidate: String?, installed: String?): Boolean {
        val c = parseVersion(candidate) ?: return false
        val i = parseVersion(installed) ?: return false
        return compareVersions(c, i) > 0
    }

    /** "2.0.1" for a tag "v2.0.1". */
    fun versionText(tag: String?): String? = parseVersion(tag)?.joinToString(".")

    // ---- release and asset ----

    /** The only address a release file may be downloaded from before the redirect. */
    fun downloadUrl(tag: String, name: String): String? =
        if (TAG.matches(tag) && ASSET_NAME.matches(name)) "https://$WEB_HOST$DOWNLOAD_PREFIX$tag/$name" else null

    /** The release in a "releases/latest" reply, or null for a draft, a pre-release or an unreadable reply. */
    fun parseRelease(body: String): Release? {
        val o = try {
            JSONObject(body)
        } catch (e: RuntimeException) {
            return null
        }
        val tag = o.opt("tag_name") as? String ?: return null
        if (o.optBoolean("draft", false) || o.optBoolean("prerelease", false)) return null
        val assets = ArrayList<ReleaseAsset>()
        val array = o.optJSONArray("assets")
        for (i in 0 until minOf(array?.length() ?: 0, 50)) {
            val a = array?.optJSONObject(i) ?: continue
            val name = a.opt("name") as? String ?: continue
            val url = a.opt("browser_download_url") as? String ?: continue
            if (!ASSET_NAME.matches(name)) continue
            // Only finished uploads, and only addresses of the exact form this app downloads from.
            if (a.has("state") && a.opt("state") != "uploaded") continue
            if (url != downloadUrl(tag, name)) continue
            assets += ReleaseAsset(name, a.optLong("size", 0), url, a.opt("digest") as? String)
        }
        return Release(tag, assets)
    }

    /**
     * The file to install: "ProtectTV-<version>.apk" if the release has it, otherwise its only
     * ".apk". Several unrelated ".apk" files are ambiguous, so none is chosen.
     */
    fun chooseAsset(version: String, assets: List<ReleaseAsset>): ReleaseAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.size in 1..MAX_APK_BYTES }
        return apks.firstOrNull { it.name == "ProtectTV-$version.apk" } ?: apks.singleOrNull()
    }

    /** The update [release] offers to an app at [installedVersion], or null if there is none. */
    fun offer(release: Release?, installedVersion: String?): UpdateOffer? {
        if (release == null || !isNewer(release.tag, installedVersion)) return null
        val version = versionText(release.tag) ?: return null
        val asset = chooseAsset(version, release.assets) ?: return null
        return UpdateOffer(version, asset)
    }

    /** The SHA-256 GitHub reports for the asset ("sha256:<hex>"), if it reports a well-formed one. */
    fun expectedSha256(asset: ReleaseAsset): String? =
        asset.digest?.let { DIGEST.matchEntire(it.trim().lowercase()) }?.groupValues?.get(1)

    // ---- what the app may ask for ----

    private fun plain(url: HttpUrl): Boolean =
        url.scheme == "https" && url.port == 443 && url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() &&
            url.fragment == null && '%' !in url.encodedPath && '\\' !in url.encodedPath

    /** api.github.com, exactly the latest-release path, no query. */
    fun apiAllowed(method: String, url: HttpUrl): Boolean =
        method == "GET" && plain(url) && url.host == API_HOST && url.encodedPath == LATEST_PATH && url.query == null

    /** github.com, below this repository's release downloads: /<owner>/<repo>/releases/download/<tag>/<file>. */
    fun webAllowed(method: String, url: HttpUrl): Boolean {
        if (method != "GET" || !plain(url) || url.host != WEB_HOST || url.query != null) return false
        if (!url.encodedPath.startsWith(DOWNLOAD_PREFIX)) return false
        val rest = url.pathSegments.drop(4)
        return rest.size == 2 && TAG.matches(rest[0]) && ASSET_NAME.matches(rest[1])
    }

    /**
     * The signed download address: GET, https on 443, a host with at least one plain label in
     * front of ".githubusercontent.com", no credentials in the address.
     */
    fun cdnAllowed(method: String, url: HttpUrl): Boolean {
        if (method != "GET" || url.scheme != "https" || url.port != 443) return false
        if (url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty() || url.fragment != null) return false
        val host = url.host
        if (!host.endsWith(DOWNLOAD_HOST_SUFFIX) || host.length == DOWNLOAD_HOST_SUFFIX.length) return false
        val prefix = host.removeSuffix(DOWNLOAD_HOST_SUFFIX)
        return prefix.split('.').all { label -> label.isNotEmpty() && label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } }
    }

    /** Any of the three allowed kinds of request. */
    fun anyAllowed(method: String, url: HttpUrl): Boolean =
        apiAllowed(method, url) || webAllowed(method, url) || cdnAllowed(method, url)

    /**
     * The address in a redirect's Location header, if it is a complete https address on the
     * download hosts. A relative one is refused: it would point back at GitHub itself.
     */
    fun redirectTarget(location: String?): HttpUrl? {
        val raw = location?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > MAX_REDIRECT_LENGTH || !raw.startsWith("https://", ignoreCase = true)) return null
        return raw.toHttpUrlOrNull()?.takeIf { cdnAllowed("GET", it) }
    }

    // ---- rate limits ----

    /**
     * When GitHub wants to be asked again, or null if the reply isn't a rate-limit answer.
     * 429 always is; 403 is when it carries Retry-After or says no requests remain. The wait is
     * kept between a minute and a day.
     */
    fun rateLimitUntil(code: Int, retryAfter: String?, remaining: String?, reset: String?, nowMs: Long): Long? {
        val after = retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
        val exhausted = remaining?.trim() == "0"
        if (code != 429 && !(code == 403 && (after != null || exhausted))) return null
        val resetMs = reset?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { it * 1000 }
        val wait = when {
            after != null -> after.coerceAtMost(MAX_RATE_LIMIT_WAIT_MS / 1000) * 1000
            exhausted && resetMs != null -> resetMs - nowMs
            else -> DEFAULT_RATE_LIMIT_WAIT_MS
        }
        return nowMs + wait.coerceIn(MIN_RATE_LIMIT_WAIT_MS, MAX_RATE_LIMIT_WAIT_MS)
    }

    // ---- who signed it ----

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /**
     * True while a rate-limit block is in force. A block further ahead than the longest wait we
     * ever store was written under a clock that has since moved, so it counts as over.
     */
    fun isBlocked(nowMs: Long, blockedUntilMs: Long): Boolean =
        blockedUntilMs > nowMs && blockedUntilMs - nowMs <= MAX_RATE_LIMIT_WAIT_MS

    /**
     * Which certificate list to trust. Android 10 and later fill signingInfo for installed and
     * archive files alike. On Android 9, getPackageArchiveInfo only collects certificates for
     * GET_SIGNATURES, so signingInfo can be null there: the legacy list is used for both files,
     * and signingInfo only if that is empty. Older versions have just the legacy list.
     */
    fun pickSigners(sdk: Int, signingInfo: List<ByteArray>?, legacy: List<ByteArray>?): List<ByteArray> {
        val modern = signingInfo.orEmpty()
        val old = legacy.orEmpty()
        return if (sdk >= 29) modern.ifEmpty { old } else old.ifEmpty { modern }
    }

    /**
     * True only if both lists are non-empty and hold exactly the same certificates (compared by
     * SHA-256). An app signed by A and an update signed by A and B do not match.
     */
    fun sameSigners(installed: List<ByteArray>, candidate: List<ByteArray>): Boolean {
        if (installed.isEmpty() || candidate.isEmpty() || installed.any { it.isEmpty() } || candidate.any { it.isEmpty() }) return false
        return installed.map { sha256Hex(it) }.toSet() == candidate.map { sha256Hex(it) }.toSet()
    }

    /**
     * Decides whether a downloaded file may be handed to the installer. Null means yes; anything
     * else is the reason it must be deleted instead. Every doubt is a refusal.
     */
    fun verify(
        ownPackage: String,
        ownVersionCode: Long,
        ownSigners: List<ByteArray>,
        apk: ApkInfo?,
        offeredVersion: String,
        fileSha256: String,
        expectedSha256: String?,
    ): UpdateFailure? = when {
        apk == null -> UpdateFailure.NOT_AN_APP
        ownPackage.isEmpty() || apk.packageName != ownPackage -> UpdateFailure.WRONG_APP
        ownVersionCode <= 0 || apk.versionCode <= ownVersionCode -> UpdateFailure.NOT_NEWER
        versionText(apk.versionName) != offeredVersion -> UpdateFailure.MISLABELED
        ownSigners.isEmpty() || apk.signers.isEmpty() -> UpdateFailure.SIGNER_UNKNOWN
        !sameSigners(ownSigners, apk.signers) -> UpdateFailure.SIGNER_MISMATCH
        expectedSha256 != null && expectedSha256 != fileSha256.lowercase() -> UpdateFailure.HASH_MISMATCH
        else -> null
    }

    // ---- schedule ----

    /** Once a day; also when the clock went backwards or nothing was ever checked. [nextMs] is the stored "not before". */
    fun dueForCheck(nowMs: Long, nextMs: Long): Boolean =
        nextMs <= 0 || nowMs >= nextMs || nextMs - nowMs > CHECK_INTERVAL_MS
}

// ---------------------------------------------------------------------------------------------
// HTTP
// ---------------------------------------------------------------------------------------------

class RequestBlockedException(message: String) : IOException(message)
class BodyTooLargeException : IOException("Reply too large")

/** Refuses any request [allowed] refuses, and any request that carries credentials or cookies. */
internal class GuardInterceptor(private val allowed: (String, HttpUrl) -> Boolean) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val credentials = request.header("Authorization") != null || request.header("Cookie") != null ||
            request.header("Proxy-Authorization") != null
        if (credentials || !allowed(request.method, request.url)) throw RequestBlockedException("Blocked update request")
        return chain.proceed(request)
    }
}

sealed class DownloadResult {
    /** The file is complete. [sha256] was computed while it was written. */
    data class Ok(val sha256: String, val bytes: Long) : DownloadResult()
    data class Failed(val reason: UpdateFailure) : DownloadResult()
}

internal object UpdateHttp {
    /**
     * A client for update traffic: platform certificate validation and the default host-name
     * verifier (nothing is overridden), no redirects, no cookies, no authenticator. [allowed]
     * is checked for every request and again on the wire. [terminal], for tests, answers
     * instead of the network.
     */
    fun client(allowed: (String, HttpUrl) -> Boolean, terminal: Interceptor? = null): OkHttpClient {
        val guard = GuardInterceptor(allowed)
        return OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .addInterceptor(guard)
            .addNetworkInterceptor(guard)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.MINUTES)
            .apply { if (terminal != null) addInterceptor(terminal) }
            .build()
    }

    /** api.github.com, github.com and *.githubusercontent.com, nothing else. */
    fun mainClient(terminal: Interceptor? = null): OkHttpClient = client(UpdateLogic::anyAllowed, terminal)

    /** Only the signed download hosts. */
    fun cdnClient(terminal: Interceptor? = null): OkHttpClient = client(UpdateLogic::cdnAllowed, terminal)

    suspend fun await(client: OkHttpClient, request: Request): Response = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }
}

/** What the controller needs from the network. The real one is [GithubUpdateSource]. */
interface UpdateSource {
    /** The latest published release; Ok(null) when the newest one is a draft or a pre-release. */
    suspend fun latest(nowMs: Long): LatestResult

    /** Downloads [asset] to [dest]. The file exists afterwards only for [DownloadResult.Ok]. */
    suspend fun download(asset: ReleaseAsset, dest: File, onProgress: (Long) -> Unit): DownloadResult
}

sealed class LatestResult {
    data class Ok(val release: Release?) : LatestResult()
    data class Failed(val reason: UpdateFailure, val retryAtMs: Long? = null) : LatestResult()
}

class GithubUpdateSource internal constructor(
    private val appVersion: String,
    private val mainClient: () -> OkHttpClient,
    private val cdnClient: () -> OkHttpClient,
) : UpdateSource {
    constructor(appVersion: String) : this(appVersion, { UpdateHttp.mainClient() }, { UpdateHttp.cdnClient() })

    private val agent = UpdateLogic.userAgent(appVersion)
    private val redirects = setOf(301, 302, 303, 307, 308)

    private fun request(url: HttpUrl, accept: String) = Request.Builder().url(url)
        .header("User-Agent", agent).header("Accept", accept).get().build()

    override suspend fun latest(nowMs: Long): LatestResult = withContext(Dispatchers.IO) {
        val url = HttpUrl.Builder().scheme("https").host(UpdateLogic.API_HOST).encodedPath(UpdateLogic.LATEST_PATH).build()
        val req = request(url, "application/vnd.github+json").newBuilder().header("X-GitHub-Api-Version", "2022-11-28").build()
        try {
            UpdateHttp.await(mainClient(), req).use { r ->
                val limit = UpdateLogic.rateLimitUntil(
                    r.code, r.header("Retry-After"), r.header("X-RateLimit-Remaining"), r.header("X-RateLimit-Reset"), nowMs,
                )
                when {
                    limit != null -> LatestResult.Failed(UpdateFailure.RATE_LIMITED, limit)
                    r.code == 404 -> LatestResult.Failed(UpdateFailure.NOT_FOUND)
                    !r.isSuccessful -> LatestResult.Failed(UpdateFailure.BAD_REPLY)
                    else -> {
                        val body = readCapped(r, UpdateLogic.MAX_REPLY_BYTES)
                        try {
                            JSONObject(body) // an unreadable reply is a failure, not "no update"
                            LatestResult.Ok(UpdateLogic.parseRelease(body))
                        } catch (e: JSONException) {
                            LatestResult.Failed(UpdateFailure.BAD_REPLY)
                        }
                    }
                }
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: RequestBlockedException) {
            LatestResult.Failed(UpdateFailure.BLOCKED)
        } catch (e: BodyTooLargeException) {
            LatestResult.Failed(UpdateFailure.BAD_REPLY)
        } catch (e: IOException) {
            LatestResult.Failed(UpdateFailure.NETWORK)
        }
    }

    private fun readCapped(r: Response, cap: Long): String {
        val body = r.body ?: return ""
        if (body.contentLength() > cap) throw BodyTooLargeException()
        if (body.source().request(cap + 1)) throw BodyTooLargeException()
        return body.string()
    }

    override suspend fun download(asset: ReleaseAsset, dest: File, onProgress: (Long) -> Unit): DownloadResult =
        withContext(Dispatchers.IO) {
            val result = try {
                dest.parentFile?.mkdirs()
                dest.delete()
                fetch(asset, dest, onProgress)
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                dest.delete()
                throw e
            } catch (e: RequestBlockedException) {
                DownloadResult.Failed(UpdateFailure.BLOCKED)
            } catch (e: BodyTooLargeException) {
                DownloadResult.Failed(UpdateFailure.TOO_LARGE)
            } catch (e: StorageException) {
                DownloadResult.Failed(UpdateFailure.STORAGE)
            } catch (e: IOException) {
                DownloadResult.Failed(UpdateFailure.NETWORK)
            } catch (e: IllegalArgumentException) {
                DownloadResult.Failed(UpdateFailure.BLOCKED)
            }
            if (result !is DownloadResult.Ok) dest.delete()
            result
        }

    private class StorageException : IOException("Could not write the update")

    private suspend fun fetch(asset: ReleaseAsset, dest: File, onProgress: (Long) -> Unit): DownloadResult {
        // The address must be exactly the one a release asset has; anything else is refused.
        val first = asset.url.toHttpUrlOrNull()?.takeIf { UpdateLogic.webAllowed("GET", it) }
            ?: return DownloadResult.Failed(UpdateFailure.BLOCKED)
        val target: HttpUrl = UpdateHttp.await(mainClient(), request(first, "application/octet-stream")).use { r ->
            when {
                r.code in redirects -> UpdateLogic.redirectTarget(r.header("Location"))
                    ?: return DownloadResult.Failed(UpdateFailure.BLOCKED)
                r.code == 403 || r.code == 429 -> return DownloadResult.Failed(UpdateFailure.RATE_LIMITED)
                r.code == 404 -> return DownloadResult.Failed(UpdateFailure.NOT_FOUND)
                else -> return DownloadResult.Failed(UpdateFailure.BAD_REPLY)
            }
        }
        // A new request, built from the address alone: no header of the first one is carried over.
        UpdateHttp.await(cdnClient(), request(target, "application/octet-stream")).use { r ->
            return if (r.code == 200) save(r, asset, dest, onProgress) else DownloadResult.Failed(UpdateFailure.INCOMPLETE)
        }
    }

    private suspend fun save(response: Response, asset: ReleaseAsset, dest: File, onProgress: (Long) -> Unit): DownloadResult {
        val body = response.body ?: return DownloadResult.Failed(UpdateFailure.INCOMPLETE)
        val cap = UpdateLogic.MAX_APK_BYTES
        if (body.contentLength() > cap) throw BodyTooLargeException()
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val out = try {
            dest.outputStream()
        } catch (e: IOException) {
            throw StorageException()
        }
        out.use { file ->
            val source = body.byteStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val n = source.read(chunk)
                if (n < 0) break
                total += n
                if (total > cap) throw BodyTooLargeException()
                try {
                    file.write(chunk, 0, n)
                } catch (e: IOException) {
                    throw StorageException()
                }
                digest.update(chunk, 0, n)
                onProgress(total)
            }
        }
        // The size GitHub listed for the file is the size that must arrive.
        if (total == 0L || (asset.size > 0 && total != asset.size)) return DownloadResult.Failed(UpdateFailure.INCOMPLETE)
        return DownloadResult.Ok(UpdateLogic.hex(digest.digest()), total)
    }
}
