package com.music.spotui.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import app.myspoti.engine.BuildConfig
import app.myspoti.engine.R
import com.music.spotui.extensions.GatewayAuthClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ManifestFetchResult(
    val httpStatus: Int,
    val body: String = "",
    val etag: String = "",
)

data class ApkDownloadResponse(
    val httpStatus: Int,
    val inputStream: InputStream?,
    val contentLength: Long,
    val closeAction: () -> Unit,
)

interface UpdateTransport {
    fun fetchManifest(url: String, ifNoneMatch: String): ManifestFetchResult
    fun openApkStream(url: String, rangeStart: Long, ifRangeEtag: String): ApkDownloadResponse
}

interface ApkVerifier {
    fun verify(apkFile: File, expectedVersionCode: Int, currentVersionCode: Int, expectedSha256: String): Boolean
}

interface FreeSpaceProvider {
    fun availableBytes(dir: File): Long
}

class OkHttpUpdateTransport : UpdateTransport {
    private val manifestClient = app.myspoti.extensions.SharedHttp.baseClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private val downloadClient = app.myspoti.extensions.SharedHttp.baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    override fun fetchManifest(url: String, ifNoneMatch: String): ManifestFetchResult {
        val req = Request.Builder()
            .url(url)
            .apply {
                if (ifNoneMatch.isNotBlank()) header("If-None-Match", ifNoneMatch)
            }
            .get()
            .build()
        manifestClient.newCall(req).execute().use { resp ->
            val body = if (resp.code == 304) "" else resp.body?.string().orEmpty()
            return ManifestFetchResult(
                httpStatus = resp.code,
                body = body,
                etag = resp.header("ETag").orEmpty(),
            )
        }
    }

    override fun openApkStream(url: String, rangeStart: Long, ifRangeEtag: String): ApkDownloadResponse {
        val req = Request.Builder()
            .url(url)
            .apply {
                if (rangeStart > 0L) {
                    header("Range", "bytes=$rangeStart-")
                    if (ifRangeEtag.isNotBlank()) header("If-Range", ifRangeEtag)
                }
            }
            .get()
            .build()
        val resp = downloadClient.newCall(req).execute()
        val body = resp.body
        return ApkDownloadResponse(
            httpStatus = resp.code,
            inputStream = body?.byteStream(),
            contentLength = body?.contentLength() ?: -1L,
            closeAction = { resp.close() },
        )
    }
}

class AndroidApkVerifier(private val context: Context) : ApkVerifier {
    override fun verify(
        apkFile: File,
        expectedVersionCode: Int,
        currentVersionCode: Int,
        expectedSha256: String,
    ): Boolean {
        if (!apkFile.isFile || apkFile.length() <= 0L) return false
        val actualSha = sha256Hex(apkFile) ?: return false
        if (expectedSha256.isNotBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            return false
        }
        return runCatching {
            val pm = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            @Suppress("DEPRECATION")
            val archiveInfo: PackageInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return false
            if (archiveInfo.packageName != context.packageName) return false
            val archiveVc = archiveInfo.longVersionCode
            if (archiveVc <= currentVersionCode.toLong() || archiveVc < expectedVersionCode.toLong()) return false
            @Suppress("DEPRECATION")
            val installedInfo: PackageInfo = pm.getPackageInfo(context.packageName, flags) ?: return false
            val installedSigs = signingCertDigests(installedInfo)
            val archiveSigs = signingCertDigests(archiveInfo)
            installedSigs.isNotEmpty() && archiveSigs == installedSigs
        }.getOrDefault(false)
    }

    private fun signingCertDigests(info: PackageInfo): Set<String> {
        val signingInfo = info.signingInfo ?: return emptySet()
        val certs = if (signingInfo.hasMultipleSigners()) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory
        } ?: return emptySet()
        return certs.mapNotNull { sig ->
            runCatching {
                val md = MessageDigest.getInstance("SHA-256")
                md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }.toSet()
    }
}

class AndroidFreeSpaceProvider : FreeSpaceProvider {
    override fun availableBytes(dir: File): Long = runCatching {
        dir.mkdirs()
        val stat = StatFs(dir.absolutePath)
        stat.availableBlocksLong * stat.blockSizeLong
    }.getOrDefault(Long.MAX_VALUE)
}

internal fun sha256Hex(file: File): String? = runCatching {
    val md = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}.getOrNull()

/**
 * Pure, testable update state machine.
 * Handles throttling, ETag/304, snooze/skip/mandatory rules, resumable Range downloads,
 * silent SHA-256 + signing verification, and stale APK cleanup.
 */
class AppUpdateController(
    private val prefs: UpdatePrefsStore,
    private val transport: UpdateTransport,
    private val verifier: ApkVerifier,
    private val freeSpace: FreeSpaceProvider,
    private val updatesDir: File,
    private val baseUrlProvider: () -> String?,
    private val currentVersionCode: Int,
    private val abiProvider: () -> String,
    private val channel: String = "stable",
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val errorMessages: ErrorMessages = ErrorMessages(),
) {
    data class ErrorMessages(
        val noSpace: String = "Недостаточно свободного места для загрузки обновления.",
        val corrupt: String = "Файл обновления повреждён — попробуйте ещё раз.",
        val network: String = "Не удалось загрузить обновление. Проверьте сеть.",
        val unconfigured: String = "Адрес сервера обновлений не задан.",
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _sheetVisible = MutableStateFlow(false)
    val sheetVisible: StateFlow<Boolean> = _sheetVisible.asStateFlow()

    private val _justUpdatedRelease = MutableStateFlow<UpdateRelease?>(null)
    val justUpdatedRelease: StateFlow<UpdateRelease?> = _justUpdatedRelease.asStateFlow()

    private val _reminderVisible = MutableStateFlow(false)
    val reminderVisible: StateFlow<Boolean> = _reminderVisible.asStateFlow()

    private var bannerDismissedForCode = 0
    private var coldStartHandled = false
    private var pendingInstallOnResume = false
    private var lastAutoCheckInProcessMs = 0L

    private fun refreshBannerVisibility(nowMs: Long = clock()) {
        val relCode = availableOrReadyRelease()?.versionCode ?: 0
        _reminderVisible.value = !_sheetVisible.value &&
            shouldShowReminderBanner(nowMs) &&
            (relCode == 0 || relCode != bannerDismissedForCode)
    }

    fun dismissBannerForSession() {
        bannerDismissedForCode = availableOrReadyRelease()?.versionCode ?: -1
        refreshBannerVisibility()
    }

    fun onStartup() {
        cleanupOldApks()
        val prevCode = prefs.lastInstalledVersionCode
        if (prevCode in 1 until currentVersionCode) {
            val cached = decodeRelease(prefs.cachedReleaseJson)
            if (cached != null && cached.versionCode == currentVersionCode) {
                prefs.installedReleaseJson = prefs.cachedReleaseJson
                if (prefs.whatsNewDismissedForCode != currentVersionCode) {
                    _justUpdatedRelease.value = cached
                }
            }
            prefs.snoozedUntilMs = 0L
            prefs.skippedVersionCode = 0
        }
        prefs.lastInstalledVersionCode = currentVersionCode
        refreshBannerVisibility()
    }

    fun cleanupOldApks() {
        if (!updatesDir.isDirectory) return
        val fileRe = Regex("""^orpheus-(\d+)-([a-z0-9-]+)\.apk(\.part)?$""")
        updatesDir.listFiles()?.forEach { file ->
            val m = fileRe.matchEntire(file.name) ?: return@forEach
            val vc = m.groupValues[1].toIntOrNull() ?: return@forEach
            if (vc <= currentVersionCode) {
                runCatching { file.delete() }
            }
        }
    }

    fun currentInstalledRelease(): UpdateRelease? {
        val fromInstalled = decodeRelease(prefs.installedReleaseJson)
        if (fromInstalled != null && fromInstalled.versionCode == currentVersionCode) return fromInstalled
        val fromCached = decodeRelease(prefs.cachedReleaseJson)
        if (fromCached != null && fromCached.versionCode == currentVersionCode) return fromCached
        return null
    }

    fun dismissJustUpdatedBanner() {
        prefs.whatsNewDismissedForCode = currentVersionCode
        _justUpdatedRelease.value = null
    }

    fun availableOrReadyRelease(): UpdateRelease? = when (val st = _state.value) {
        is UpdateState.Available -> st.release
        is UpdateState.Downloading -> st.release
        is UpdateState.Verifying -> st.release
        is UpdateState.ReadyToInstall -> st.release
        is UpdateState.NeedsInstallPermission -> st.release
        is UpdateState.Error -> st.release
        else -> null
    }

    fun shouldShowReminderBanner(nowMs: Long = clock()): Boolean {
        val st = _state.value
        if (st is UpdateState.Downloading || st is UpdateState.ReadyToInstall || st is UpdateState.NeedsInstallPermission) {
            return true
        }
        if (st is UpdateState.Available) {
            val rel = st.release
            if (rel.mandatory) return true
            if (prefs.skippedVersionCode == rel.versionCode) return false
            if (prefs.snoozedUntilMs > nowMs) return false
            return prefs.sheetShownForCode == rel.versionCode
        }
        return false
    }

    fun openSheet() {
        _sheetVisible.value = true
        refreshBannerVisibility()
    }

    fun closeSheet() {
        _sheetVisible.value = false
        refreshBannerVisibility()
    }

    fun snooze(hours: Long = 24L) {
        val rel = availableOrReadyRelease()
        if (rel != null && !rel.mandatory) {
            prefs.snoozedUntilMs = clock() + TimeUnit.HOURS.toMillis(hours)
        }
        bannerDismissedForCode = rel?.versionCode ?: -1
        _sheetVisible.value = false
        refreshBannerVisibility()
    }

    fun skipCurrentVersion() {
        val rel = availableOrReadyRelease() ?: return
        if (rel.mandatory) return
        prefs.skippedVersionCode = rel.versionCode
        bannerDismissedForCode = rel.versionCode
        _sheetVisible.value = false
        refreshBannerVisibility()
    }

    fun markPendingInstallOnResume(pending: Boolean) {
        pendingInstallOnResume = pending
    }

    fun consumePendingInstallOnResume(): Boolean {
        val had = pendingInstallOnResume
        pendingInstallOnResume = false
        return had
    }

    fun shouldAutoCheck(manual: Boolean, nowMs: Long = clock()): Boolean {
        if (manual) return true
        val last = prefs.lastCheckAtMs
        if (last <= 0L) return true
        if (!coldStartHandled) {
            coldStartHandled = true
            return (nowMs - last) >= COLD_START_THROTTLE_MS
        }
        if (lastAutoCheckInProcessMs > 0L && (nowMs - lastAutoCheckInProcessMs) < CHECK_THROTTLE_MS) {
            return false
        }
        return (nowMs - last) >= CHECK_THROTTLE_MS
    }

    fun checkForUpdatesBlocking(manual: Boolean) {
        val cur = _state.value
        if (cur is UpdateState.Downloading || cur is UpdateState.Verifying) return

        val now = clock()
        if (!shouldAutoCheck(manual, now)) {
            restoreCachedIfAvailable(manual)
            return
        }

        val baseUrl = baseUrlProvider()?.trim()?.trimEnd('/')
        if (baseUrl.isNullOrEmpty()) {
            if (manual) {
                _state.value = UpdateState.Error(errorMessages.unconfigured, recoverable = false)
            }
            return
        }

        if (manual) {
            _state.value = UpdateState.Checking
        }

        val abi = abiProvider()
        val url = "$baseUrl/v1/app/update?versionCode=$currentVersionCode&abi=$abi&channel=$channel"
        val ifNoneMatch = if (manual) "" else prefs.etag
        val resp = try {
            transport.fetchManifest(url, ifNoneMatch)
        } catch (_: Exception) {
            if (manual) {
                _state.value = UpdateState.Error(errorMessages.network, release = availableOrReadyRelease())
            }
            return
        }

        if (!manual) {
            coldStartHandled = true
            lastAutoCheckInProcessMs = now
        }
        prefs.lastCheckAtMs = now

        when (resp.httpStatus) {
            304 -> {
                restoreCachedIfAvailable(manual)
                if (manual && _state.value is UpdateState.Checking) {
                    _state.value = UpdateState.UpToDate(currentInstalledRelease())
                }
            }
            200 -> {
                if (resp.etag.isNotBlank()) prefs.etag = resp.etag
                val manifest = runCatching {
                    json.decodeFromString<UpdateManifestResponse>(resp.body)
                }.getOrNull()
                if (manifest == null) {
                    if (manual) _state.value = UpdateState.Error(errorMessages.network)
                    return
                }
                val latest = manifest.latest
                if (latest != null) {
                    prefs.cachedReleaseJson = runCatching { json.encodeToString(latest) }.getOrDefault("")
                    if (latest.versionCode == currentVersionCode) {
                        prefs.installedReleaseJson = prefs.cachedReleaseJson
                    }
                } else {
                    prefs.cachedReleaseJson = ""
                }

                if (manifest.updateAvailable && latest != null && latest.versionCode > currentVersionCode && isSafeRelativeApkUrl(latest.apk.url)) {
                    if (latest.versionCode != bannerDismissedForCode) {
                        bannerDismissedForCode = 0
                    }
                    val readyFile = existingVerifiedApk(latest)
                    if (readyFile != null) {
                        _state.value = UpdateState.ReadyToInstall(latest, readyFile)
                    } else {
                        _state.value = UpdateState.Available(latest)
                    }
                    maybeAutoOpenSheet(latest, manual, now)
                } else {
                    _state.value = UpdateState.UpToDate(latest?.takeIf { it.versionCode == currentVersionCode } ?: currentInstalledRelease())
                }
                refreshBannerVisibility(now)
            }
            else -> {
                if (manual) {
                    _state.value = UpdateState.Error(errorMessages.network, release = availableOrReadyRelease())
                }
            }
        }
    }

    private fun restoreCachedIfAvailable(manual: Boolean) {
        val cached = decodeRelease(prefs.cachedReleaseJson) ?: return
        if (cached.versionCode > currentVersionCode && isSafeRelativeApkUrl(cached.apk.url)) {
            val ready = existingVerifiedApk(cached)
            _state.value = if (ready != null) {
                UpdateState.ReadyToInstall(cached, ready)
            } else {
                UpdateState.Available(cached)
            }
            if (manual) _sheetVisible.value = true
            refreshBannerVisibility()
        }
    }

    private fun maybeAutoOpenSheet(release: UpdateRelease, manual: Boolean, nowMs: Long) {
        if (manual) {
            _sheetVisible.value = true
            prefs.sheetShownForCode = release.versionCode
            return
        }
        if (release.mandatory) {
            _sheetVisible.value = true
            prefs.sheetShownForCode = release.versionCode
            return
        }
        if (prefs.skippedVersionCode == release.versionCode) return
        if (prefs.snoozedUntilMs > nowMs) return
        if (prefs.sheetShownForCode != release.versionCode) {
            prefs.sheetShownForCode = release.versionCode
            _sheetVisible.value = true
        }
    }

    private fun existingVerifiedApk(release: UpdateRelease): File? {
        val target = finalApkFile(release)
        if (!target.isFile || target.length() <= 0L) return null
        return if (verifier.verify(target, release.versionCode, currentVersionCode, release.apk.sha256)) {
            target
        } else {
            runCatching { target.delete() }
            null
        }
    }

    fun finalApkFile(release: UpdateRelease): File =
        File(updatesDir, "orpheus-${release.versionCode}-${release.apk.abi}.apk")

    fun partApkFile(release: UpdateRelease): File =
        File(updatesDir, "orpheus-${release.versionCode}-${release.apk.abi}.apk.part")

    fun downloadReleaseBlocking(
        release: UpdateRelease,
        canRequestInstalls: () -> Boolean,
        isCancelled: () -> Boolean = { false },
    ): File? {
        val baseUrl = baseUrlProvider()?.trim()?.trimEnd('/')
        if (baseUrl.isNullOrEmpty() || !isSafeRelativeApkUrl(release.apk.url)) {
            _state.value = UpdateState.Error(errorMessages.unconfigured, release, recoverable = false)
            return null
        }

        val ready = existingVerifiedApk(release)
        if (ready != null) {
            _state.value = if (canRequestInstalls()) {
                UpdateState.ReadyToInstall(release, ready)
            } else {
                UpdateState.NeedsInstallPermission(release, ready)
            }
            refreshBannerVisibility()
            return ready
        }

        val requiredFree = (release.apk.sizeBytes.coerceAtLeast(0L) * 2L) + FREE_SPACE_MARGIN_BYTES
        if (freeSpace.availableBytes(updatesDir) < requiredFree) {
            _state.value = UpdateState.Error(errorMessages.noSpace, release)
            return null
        }

        updatesDir.mkdirs()
        val partFile = partApkFile(release)
        val finalFile = finalApkFile(release)
        val expectedSha = release.apk.sha256.trim().lowercase(Locale.ROOT)
        val ifRange = if (expectedSha.length == 64) "\"$expectedSha\"" else ""
        val apkUrl = "$baseUrl${release.apk.url}"

        val existingBytes = if (partFile.isFile) partFile.length() else 0L
        bannerDismissedForCode = 0
        _state.value = UpdateState.Downloading(release, existingBytes, release.apk.sizeBytes)
        refreshBannerVisibility()

        var response = try {
            transport.openApkStream(apkUrl, existingBytes, ifRange)
        } catch (_: Exception) {
            _state.value = UpdateState.Error(errorMessages.network, release)
            return null
        }

        try {
            // If Range is unsatisfiable (416), wipe partial file and retry from byte 0 once.
            if (response.httpStatus == 416 && existingBytes > 0L) {
                response.closeAction()
                runCatching { partFile.delete() }
                response = try {
                    transport.openApkStream(apkUrl, 0L, "")
                } catch (_: Exception) {
                    _state.value = UpdateState.Error(errorMessages.network, release)
                    return null
                }
            }

            if (response.httpStatus != 200 && response.httpStatus != 206) {
                _state.value = UpdateState.Error(errorMessages.network, release)
                return null
            }

            val append = response.httpStatus == 206 && existingBytes > 0L
            if (!append && partFile.exists()) {
                runCatching { partFile.delete() }
            }
            var bytesRead = if (append) existingBytes else 0L
            val totalBytes = when {
                release.apk.sizeBytes > 0L -> release.apk.sizeBytes
                response.contentLength > 0L -> bytesRead + response.contentLength
                else -> 0L
            }

            val input = response.inputStream ?: run {
                _state.value = UpdateState.Error(errorMessages.network, release)
                return null
            }
            var lastEmitMs = 0L
            FileOutputStream(partFile, append).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (isCancelled()) {
                        _state.value = UpdateState.Available(release)
                        return null
                    }
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    bytesRead += n
                    val now = clock()
                    if (now - lastEmitMs >= PROGRESS_THROTTLE_MS || (totalBytes > 0L && bytesRead >= totalBytes)) {
                        lastEmitMs = now
                        _state.value = UpdateState.Downloading(release, bytesRead, totalBytes)
                    }
                }
                out.flush()
            }
        } catch (_: IOException) {
            if (isCancelled()) {
                _state.value = UpdateState.Available(release)
            } else {
                _state.value = UpdateState.Error(errorMessages.network, release)
            }
            return null
        } finally {
            response.closeAction()
        }

        _state.value = UpdateState.Verifying(release)
        val ok = verifier.verify(partFile, release.versionCode, currentVersionCode, expectedSha)
        if (!ok) {
            runCatching { partFile.delete() }
            _state.value = UpdateState.Error(errorMessages.corrupt, release)
            return null
        }

        if (finalFile.exists()) runCatching { finalFile.delete() }
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            runCatching { partFile.delete() }
        }

        _state.value = if (canRequestInstalls()) {
            UpdateState.ReadyToInstall(release, finalFile)
        } else {
            UpdateState.NeedsInstallPermission(release, finalFile)
        }
        bannerDismissedForCode = 0
        refreshBannerVisibility()
        return finalFile
    }

    private fun decodeRelease(raw: String): UpdateRelease? {
        if (raw.isBlank()) return null
        return runCatching { json.decodeFromString<UpdateRelease>(raw) }.getOrNull()
    }

    companion object {
        const val CHECK_THROTTLE_MS = 30L * 60L * 1000L
        const val COLD_START_THROTTLE_MS = 0L
        const val FREE_SPACE_MARGIN_BYTES = 50L * 1024L * 1024L
        const val PROGRESS_THROTTLE_MS = 100L

        internal fun isSafeRelativeApkUrl(url: String): Boolean {
            val trimmed = url.trim()
            return trimmed.matches(Regex("""^/v1/app/releases/\d+/(arm64-v8a|armeabi-v7a|universal)\.apk$"""))
        }
    }
}

/** Process-wide Android facade wired to `BuildConfig.SOURCES_GATEWAY_URL`. */
object AppUpdateManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var controller: AppUpdateController? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _sheetVisible = MutableStateFlow(false)
    val sheetVisible: StateFlow<Boolean> = _sheetVisible.asStateFlow()

    private val _justUpdatedRelease = MutableStateFlow<UpdateRelease?>(null)
    val justUpdatedRelease: StateFlow<UpdateRelease?> = _justUpdatedRelease.asStateFlow()

    private val _whatsNewSheetRelease = MutableStateFlow<UpdateRelease?>(null)
    val whatsNewSheetRelease: StateFlow<UpdateRelease?> = _whatsNewSheetRelease.asStateFlow()

    private val _reminderVisible = MutableStateFlow(false)
    val reminderVisible: StateFlow<Boolean> = _reminderVisible.asStateFlow()

    @Synchronized
    private fun ensure(context: Context): AppUpdateController {
        controller?.let { return it }
        val appCtx = context.applicationContext
        val updatesDir = File(appCtx.cacheDir, "updates")
        val ctrl = AppUpdateController(
            prefs = SharedPreferencesUpdateStore(appCtx),
            transport = OkHttpUpdateTransport(),
            verifier = AndroidApkVerifier(appCtx),
            freeSpace = AndroidFreeSpaceProvider(),
            updatesDir = updatesDir,
            baseUrlProvider = { GatewayAuthClient.validatePublicGatewayUrl(BuildConfig.SOURCES_GATEWAY_URL) },
            currentVersionCode = BuildConfig.VERSION_CODE,
            abiProvider = { selectDeviceAbi() },
            channel = "stable",
            errorMessages = AppUpdateController.ErrorMessages(
                noSpace = appCtx.getString(R.string.update_err_no_space),
                corrupt = appCtx.getString(R.string.update_err_corrupt),
                network = appCtx.getString(R.string.update_err_network),
                unconfigured = appCtx.getString(R.string.update_err_unconfigured),
            ),
        )
        ctrl.onStartup()
        controller = ctrl
        scope.launch { ctrl.state.collect { _state.value = it } }
        scope.launch { ctrl.sheetVisible.collect { _sheetVisible.value = it } }
        scope.launch { ctrl.justUpdatedRelease.collect { _justUpdatedRelease.value = it } }
        scope.launch { ctrl.reminderVisible.collect { _reminderVisible.value = it } }
        return ctrl
    }

    private fun selectDeviceAbi(): String {
        val supported = Build.SUPPORTED_ABIS ?: emptyArray()
        for (abi in supported) {
            if (abi == "arm64-v8a" || abi == "armeabi-v7a") return abi
        }
        return "universal"
    }

    fun init(context: Context) {
        ensure(context)
    }

    fun checkForUpdates(context: Context, manual: Boolean = false) {
        val ctrl = ensure(context)
        if (checkJob?.isActive == true && !manual) return
        checkJob?.cancel()
        checkJob = scope.launch {
            ctrl.checkForUpdatesBlocking(manual)
        }
    }

    fun startDownload(context: Context, release: UpdateRelease) {
        val ctrl = ensure(context)
        val appCtx = context.applicationContext
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            try {
                val file = ctrl.downloadReleaseBlocking(
                    release = release,
                    canRequestInstalls = { appCtx.packageManager.canRequestPackageInstalls() },
                    isCancelled = { !isActive },
                )
                if (file != null && appCtx.packageManager.canRequestPackageInstalls()) {
                    withContext(Dispatchers.Main) {
                        launchInstaller(appCtx, file)
                    }
                }
            } catch (_: CancellationException) {
                // Cancelled cleanly by user.
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun installNow(context: Context, release: UpdateRelease, apkFile: File) {
        val ctrl = ensure(context)
        val appCtx = context.applicationContext
        if (!appCtx.packageManager.canRequestPackageInstalls()) {
            ctrl.markPendingInstallOnResume(true)
            openUnknownSourcesSettings(appCtx)
            return
        }
        launchInstaller(appCtx, apkFile)
    }

    fun openInstallPermissionSettings(context: Context) {
        val ctrl = ensure(context)
        ctrl.markPendingInstallOnResume(true)
        openUnknownSourcesSettings(context.applicationContext)
    }

    fun onAppResumed(context: Context) {
        val ctrl = ensure(context)
        if (!ctrl.consumePendingInstallOnResume()) {
            checkForUpdates(context, manual = false)
            return
        }
        val cur = _state.value
        val file = when (cur) {
            is UpdateState.NeedsInstallPermission -> cur.apkFile
            is UpdateState.ReadyToInstall -> cur.apkFile
            else -> return
        }
        val rel = when (cur) {
            is UpdateState.NeedsInstallPermission -> cur.release
            is UpdateState.ReadyToInstall -> cur.release
            else -> return
        }
        if (context.packageManager.canRequestPackageInstalls()) {
            installNow(context, rel, file)
        }
    }

    fun shouldShowReminderBanner(context: Context): Boolean = ensure(context).shouldShowReminderBanner()

    fun dismissBanner(context: Context) {
        ensure(context).dismissBannerForSession()
    }

    fun openUpdateSheet(context: Context) {
        ensure(context).openSheet()
    }

    fun closeUpdateSheet(context: Context) {
        ensure(context).closeSheet()
    }

    fun snooze(context: Context) {
        ensure(context).snooze(24L)
    }

    fun skipCurrentVersion(context: Context) {
        ensure(context).skipCurrentVersion()
    }

    fun dismissJustUpdatedBanner(context: Context) {
        ensure(context).dismissJustUpdatedBanner()
    }

    fun openCurrentWhatsNew(context: Context) {
        val rel = ensure(context).currentInstalledRelease()
            ?: UpdateRelease(
                versionCode = BuildConfig.VERSION_CODE,
                versionName = BuildConfig.VERSION_NAME,
            )
        _whatsNewSheetRelease.value = rel
    }

    fun openWhatsNew(release: UpdateRelease) {
        _whatsNewSheetRelease.value = release
    }

    fun closeWhatsNew() {
        _whatsNewSheetRelease.value = null
    }

    fun hasPendingUpdate(): Boolean = when (_state.value) {
        is UpdateState.Available,
        is UpdateState.Downloading,
        is UpdateState.Verifying,
        is UpdateState.ReadyToInstall,
        is UpdateState.NeedsInstallPermission,
        -> true
        else -> false
    }

    private fun openUnknownSourcesSettings(context: Context) {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun launchInstaller(context: Context, apkFile: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
