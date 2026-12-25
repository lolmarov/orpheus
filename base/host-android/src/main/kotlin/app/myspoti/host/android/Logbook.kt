package app.myspoti.host.android

import android.content.Context
import app.myspoti.spotify.bridge.LogMask
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The engine's own log, kept in memory so a tester can hand it back as a file.
 *
 * The WebView bridge is invisible on a phone: the only evidence of a refused playback
 * command (`402 COMMAND_FAILED`) or of a sign-in that stalls is these lines, and until now
 * they were reachable only through `adb logcat` ([WebPlayerHost.LOG]) — which the person
 * reporting the bug cannot run. Every line is mirrored to Logcat with the very same text
 * ([log]) and kept in a bounded ring buffer that [export] writes to a shareable file, so
 * the report a tester sends is the app's own log and nothing else has to change.
 */
/**
 * Strict redaction helper for structured diagnostic events (§ 3).
 * Guarantees that URLs, tokens, signature parameters, personal playlist names,
 * and stable track/video/device IDs never appear in exported structured events.
 */
internal object LogbookRedaction {
    private val URL_RE = Regex("""(?i)\b(?:https?|ytmusic|spotify|file|content|ext)://\S+""")
    private val SIG_QUERY_RE = Regex("""(?i)([?&;](?:sig|signature|lsig|n|po_?token|pot|sp|sparams|lsparams|expire|exp|key|token|access_?token|refresh_?token|id_?token|auth|authorization|cookie|sp_dc|sp_key|code|verifier|secret)=)[^&\s"'\]\)]+""")
    private val SIG_KV_RE = Regex("""(?i)\b(sig|signature|lsig|po_?token|access_?token|refresh_?token|id_?token|token|sp_dc|sp_key|cookie|authorization|password|secret)\s*[:=]\s*[^\s,;\]\)]+""")
    private val SPOTIFY_URI_RE = Regex("""(?i)\bspotify:(?:track|album|playlist|artist|episode|show|user):[A-Za-z0-9]+""")
    private val YTM_URI_RE = Regex("""(?i)\bytm(?:usic)?:(?:track|native|playlist|album|artist):[A-Za-z0-9_:-]+""")
    private val UUID_RE = Regex("""(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""")
    private val BASE62_ID_RE = Regex("""\b(?=[A-Za-z0-9]{22}\b)(?=.*\d)(?=.*[A-Za-z])[A-Za-z0-9]{22}\b""")
    private val LONG_HEX_RE = Regex("""(?i)\b[0-9a-f]{16,}\b""")
    private val EMAIL_RE = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")
    private val ALLOWED_SHORT_TOKENS = setOf("unknown", "accepted", "rejected", "true", "false")

    fun sanitizeText(raw: String, maxLen: Int = 240): String {
        if (raw.isEmpty()) return raw
        var out = LogMask.redact(raw)
        out = URL_RE.replace(out, "[url]")
        out = SIG_QUERY_RE.replace(out) { "${it.groupValues[1]}(redacted)" }
        out = SIG_KV_RE.replace(out) { "${it.groupValues[1]}=(redacted)" }
        out = SPOTIFY_URI_RE.replace(out, "[spotify-ref]")
        out = YTM_URI_RE.replace(out, "[ytm-ref]")
        out = UUID_RE.replace(out, "[uuid]")
        out = BASE62_ID_RE.replace(out, "[id]")
        out = LONG_HEX_RE.replace(out, "[hex]")
        out = EMAIL_RE.replace(out, "[email]")
        return if (out.length <= maxLen) out else out.take(maxLen) + "…"
    }

    fun sanitizeMetricValue(key: String, value: String): String {
        val k = key.lowercase(Locale.US)
        if (k in setOf("url", "uri", "token", "sig", "signature", "cookie", "auth", "playlist", "playlistname", "contextname", "title", "artist", "videoid", "trackid", "userid", "accountid", "deviceid")) {
            return "(redacted)"
        }
        val clean = value.trim()
        if (clean.isEmpty()) return "unknown"
        if (clean.lowercase(Locale.US) in ALLOWED_SHORT_TOKENS) return clean
        return sanitizeText(clean, maxLen = 80)
    }

    fun sanitizeAlias(alias: String): String {
        val clean = alias.trim()
        if (clean.isEmpty()) return "none"
        return if (Regex("""^(?:t|pl|ctx|d)\d{1,6}$""").matches(clean)) clean else "redacted"
    }
}

/** Ephemeral session-scoped alias generator (t1, t2, ...; pl1, pl2, ...) with zero persistence. */
internal class EphemeralAliasMap(private val prefix: String = "t", private val maxEntries: Int = 512) {
    private val map = LinkedHashMap<String, String>(64, 0.75f, true)
    private var nextId = 1L

    @Synchronized
    fun aliasFor(rawId: String?): String {
        val key = rawId?.trim().orEmpty()
        if (key.isEmpty()) return "none"
        map[key]?.let { return it }
        val alias = "$prefix${nextId++}"
        map[key] = alias
        while (map.size > maxEntries) {
            val first = map.entries.iterator()
            if (first.hasNext()) { first.next(); first.remove() }
        }
        return alias
    }

    @Synchronized
    fun clear() {
        map.clear()
        nextId = 1L
    }
}

/** Immutable correlation context threaded from tap to playback, stall, or cancel. */
data class PlaybackAttempt(
    val attemptId: Long,
    val qGen: Long,
    val trackAlias: String,
    val role: String,
    val startedAtMs: Long,
)

/** Structured diagnostic event kept inside the bounded 2m pre-fault + 30s post-fault ring buffer. */
internal data class DiagnosticEvent(
    val monotonicMs: Long,
    val sessionId: Long,
    val queueGen: Long,
    val transitionId: Long,
    val itemIndex: Int,
    val catalog: String,
    val engine: String,
    val mode: String,
    val commandSource: String,
    val clipAttempt: Long,
    val surfaceGen: Long,
    val category: String,
    val stage: String,
    val trackAlias: String,
    val decision: String,
    val reason: String,
    val metrics: Map<String, String>,
    val postFault: Boolean = false,
) {
    fun format(): String = buildString {
        append("t=").append(monotonicMs)
        append(" sess=").append(sessionId)
        append(" qGen=").append(queueGen)
        append(" tr=").append(transitionId)
        append(" item=").append(itemIndex)
        append(" cat=").append(catalog.ifBlank { "unknown" })
        append(" eng=").append(engine.ifBlank { "unknown" })
        append(" mode=").append(mode.ifBlank { "unknown" })
        append(" src=").append(commandSource.ifBlank { "unknown" })
        if (clipAttempt > 0L) append(" clip=").append(clipAttempt)
        if (surfaceGen > 0L) append(" surf=").append(surfaceGen)
        append(" kind=").append(category.ifBlank { "unknown" })
        append(" stage=").append(stage.ifBlank { "unknown" })
        append(" ref=").append(LogbookRedaction.sanitizeAlias(trackAlias))
        if (decision.isNotBlank()) append(" dec=").append(decision)
        if (reason.isNotBlank()) append(" reason=").append(reason)
        if (postFault) append(" postFault=true")
        for ((k, v) in metrics) {
            append(' ').append(k).append('=').append(v.ifBlank { "unknown" })
        }
    }
}

/**
 * Pure JVM-testable bounded ring buffer keeping the last 2 minutes pre-fault
 * and capturing an extra 30 seconds post-fault with monotonic timestamps.
 */
internal class DiagnosticEventBuffer(
    private val preFaultWindowMs: Long = 120_000L,
    private val postFaultWindowMs: Long = 30_000L,
    private val maxEvents: Int = 2500,
    private val maxFaultSnapshotEvents: Int = 1200,
) {
    private val events = ArrayDeque<DiagnosticEvent>(256)
    private val faultSnapshot = ArrayDeque<DiagnosticEvent>(256)
    private var faultAtMs: Long? = null
    private var faultReason: String = ""

    @Synchronized
    fun record(raw: DiagnosticEvent): DiagnosticEvent {
        val fAt = faultAtMs
        val inPostFault = fAt != null && raw.monotonicMs >= fAt && (raw.monotonicMs - fAt) <= postFaultWindowMs
        val safe = raw.copy(
            catalog = LogbookRedaction.sanitizeText(raw.catalog, 24),
            engine = LogbookRedaction.sanitizeText(raw.engine, 24),
            mode = LogbookRedaction.sanitizeText(raw.mode, 24),
            commandSource = LogbookRedaction.sanitizeText(raw.commandSource, 32),
            category = LogbookRedaction.sanitizeText(raw.category, 24),
            stage = LogbookRedaction.sanitizeText(raw.stage, 24),
            trackAlias = LogbookRedaction.sanitizeAlias(raw.trackAlias),
            decision = LogbookRedaction.sanitizeText(raw.decision, 24),
            reason = LogbookRedaction.sanitizeText(raw.reason, 120),
            metrics = raw.metrics.entries.associate { (k, v) ->
                LogbookRedaction.sanitizeText(k, 24) to LogbookRedaction.sanitizeMetricValue(k, v)
            },
            postFault = inPostFault,
        )
        events.addLast(safe)
        pruneLocked(safe.monotonicMs)
        if (fAt != null) {
            if (inPostFault) {
                faultSnapshot.addLast(safe)
                while (faultSnapshot.size > maxFaultSnapshotEvents) faultSnapshot.removeFirst()
            } else if (raw.monotonicMs - fAt > postFaultWindowMs) {
                faultAtMs = null
            }
        }
        return safe
    }

    @Synchronized
    fun markFault(monotonicMs: Long, reason: String) {
        val safeReason = LogbookRedaction.sanitizeText(reason, 120)
        faultAtMs = monotonicMs
        faultReason = safeReason
        faultSnapshot.clear()
        val cutoff = monotonicMs - preFaultWindowMs
        for (ev in events) {
            if (ev.monotonicMs in cutoff..monotonicMs) {
                faultSnapshot.addLast(ev)
                while (faultSnapshot.size > maxFaultSnapshotEvents) faultSnapshot.removeFirst()
            }
        }
    }

    @Synchronized
    fun snapshotLines(): List<String> {
        val src = if (faultSnapshot.isNotEmpty()) faultSnapshot else events
        return buildList {
            if (faultReason.isNotBlank() && faultSnapshot.isNotEmpty()) {
                add("fault_reason=$faultReason")
            }
            for (ev in src) add(ev.format())
        }
    }

    @Synchronized
    fun snapshotEvents(): List<DiagnosticEvent> = (if (faultSnapshot.isNotEmpty()) faultSnapshot else events).toList()

    @Synchronized
    fun recentEvents(): List<DiagnosticEvent> = events.toList()

    @Synchronized
    fun clear() {
        events.clear()
        faultSnapshot.clear()
        faultAtMs = null
        faultReason = ""
    }

    private fun pruneLocked(nowMs: Long) {
        val retentionCutoff = nowMs - (preFaultWindowMs + postFaultWindowMs)
        while (events.size > maxEvents) events.removeFirst()
        while (events.isNotEmpty() && events.first().monotonicMs < retentionCutoff) {
            events.removeFirst()
        }
    }
}

object Logbook {
    /**
     * Only the tail is kept: a report is read from the end, and an unbounded buffer would
     * grow for the whole life of the process (the page can run for hours).
     */
    private const val MAX_LINES = 6000

    /** The longest line kept; the longest ones written on purpose (devices, identity) stay under it. */
    private const val MAX_LINE = 2000

    /** Guarded by its own monitor: [log] is called from the main thread, OkHttp threads and coroutines. */
    private val lines = ArrayDeque<String>(MAX_LINES)
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val fileStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    private val sessionSeq = java.util.concurrent.atomic.AtomicLong(1L)
    private val attemptSeq = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var currentSessionId: Long = 1L
    @Volatile internal var elapsedClockMs: () -> Long = {
        runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(System.currentTimeMillis())
    }
    private val trackAliases = EphemeralAliasMap("t")
    private val contextAliases = EphemeralAliasMap("pl")
    private val eventBuffer = DiagnosticEventBuffer()

    fun newSessionId(): Long = sessionSeq.incrementAndGet().also { currentSessionId = it }
    fun sessionId(): Long = currentSessionId
    fun nextAttemptId(): Long = attemptSeq.incrementAndGet()

    fun newAttempt(
        trackIdOrAlias: String?,
        role: String,
        qGen: Long = 0L,
        startedAtMs: Long = elapsedClockMs(),
    ): PlaybackAttempt = PlaybackAttempt(
        attemptId = nextAttemptId(),
        qGen = qGen,
        trackAlias = if (trackIdOrAlias != null && Regex("""^(?:t|pl|ctx|d)\d{1,6}$""").matches(trackIdOrAlias)) {
            trackIdOrAlias
        } else {
            aliasFor(trackIdOrAlias)
        },
        role = role,
        startedAtMs = startedAtMs,
    )

    /** Records a redacted milestone correlated by [attempt] with monotonic elapsed `dtMs`. */
    fun milestone(
        attempt: PlaybackAttempt,
        category: String,
        stage: String,
        decision: String = "",
        reason: String = "",
        catalog: String = "unknown",
        engine: String = "unknown",
        mode: String = "unknown",
        commandSource: String = "unknown",
        clipAttempt: Long = 0L,
        surfaceGen: Long = 0L,
        metrics: Map<String, String> = emptyMap(),
    ) {
        val now = elapsedClockMs()
        val dtMs = (now - attempt.startedAtMs).coerceAtLeast(0L)
        val merged = LinkedHashMap<String, String>(metrics.size + 2)
        merged["role"] = attempt.role
        merged["dtMs"] = dtMs.toString()
        merged.putAll(metrics)
        event(
            category = category,
            stage = stage,
            queueGen = attempt.qGen,
            transitionId = attempt.attemptId,
            catalog = catalog,
            engine = engine,
            mode = mode,
            commandSource = commandSource,
            clipAttempt = clipAttempt,
            surfaceGen = surfaceGen,
            trackIdOrAlias = attempt.trackAlias,
            decision = decision,
            reason = reason,
            metrics = merged,
        )
    }

    fun aliasFor(rawId: String?): String = trackAliases.aliasFor(rawId)
    fun contextAliasFor(rawNameOrId: String?): String = contextAliases.aliasFor(rawNameOrId)

    /** Marks a fault point: preserves 2 min pre-fault and captures 30s post-fault with a marker. */
    fun markFault(reason: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        eventBuffer.markFault(now, reason)
        log("fault: ${LogbookRedaction.sanitizeText(reason, 120)}")
    }

    /** Records a redacted structured playback diagnostic event with monotonic timestamp. */
    fun event(
        category: String,
        stage: String,
        sessionId: Long = currentSessionId,
        queueGen: Long = 0L,
        transitionId: Long = 0L,
        itemIndex: Int = -1,
        catalog: String = "unknown",
        engine: String = "unknown",
        mode: String = "unknown",
        commandSource: String = "unknown",
        clipAttempt: Long = 0L,
        surfaceGen: Long = 0L,
        trackIdOrAlias: String? = null,
        decision: String = "",
        reason: String = "",
        metrics: Map<String, String> = emptyMap(),
    ) {
        val alias = if (trackIdOrAlias != null && Regex("""^(?:t|pl|ctx|d)\d{1,6}$""").matches(trackIdOrAlias)) {
            trackIdOrAlias
        } else {
            aliasFor(trackIdOrAlias)
        }
        val ev = eventBuffer.record(
            DiagnosticEvent(
                monotonicMs = elapsedClockMs(),
                sessionId = sessionId,
                queueGen = queueGen,
                transitionId = transitionId,
                itemIndex = itemIndex,
                catalog = catalog,
                engine = engine,
                mode = mode,
                commandSource = commandSource,
                clipAttempt = clipAttempt,
                surfaceGen = surfaceGen,
                category = category,
                stage = stage,
                trackAlias = alias,
                decision = decision,
                reason = reason,
                metrics = metrics,
            ),
        )
        log("ev ${ev.format()}")
    }

    /**
     * Records [line] and mirrors it to Logcat with the same message, so the exported report
     * and `adb logcat -s Orpheus` show the same thing. Safe from any thread.
     */
    fun log(raw: String) {
        // Secrets are hidden and a huge line cut here, once, for every caller (see LogMask).
        val line = LogMask.shown(raw, MAX_LINE)
        android.util.Log.d(WebPlayerHost.LOG, line)
        synchronized(lines) {
            lines.addLast("${stamp.format(Date())} $line")
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
    }

    /**
     * [url] without its query string and fragment: they carry tokens, ids and search terms, and a
     * report is handed to other people. For every URL put in a log line.
     */
    fun noQuery(url: String): String = url.substringBefore('#').substringBefore('?')

    /** When each [logEvery] key last wrote, and how many lines it held back since. */
    private val every = HashMap<String, LongArray>()

    /**
     * [line] at most once per [intervalMs] for [key]: a steady stream (play reports, state PUTs
     * answered 2xx) shows that it runs and how often, without filling the ring buffer. The next
     * line written says how many were held back.
     */
    fun logEvery(key: String, intervalMs: Long, line: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val held = synchronized(every) {
            val e = every.getOrPut(key) { longArrayOf(Long.MIN_VALUE / 2, 0) }
            if (now - e[0] < intervalMs) { e[1]++; return }
            val n = e[1]
            e[0] = now; e[1] = 0
            n
        }
        log(if (held > 0) "$line (+$held like it since)" else line)
    }

    /**
     * What the report's header says of this session, kept apart from the log (which may have cut
     * the line long ago): the account, the network, the devices, the registration... Set from
     * where it is known, the latest value wins.
     */
    private val facts = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun fact(key: String, value: String) { facts[key] = LogMask.redact(value) }

    /** More header lines the app knows of (its extensions), asked when the report is written. */
    @Volatile var headerExtras: (() -> List<Pair<String, String>>)? = null

    /** The buffered lines, oldest first. */
    fun recent(): String = synchronized(lines) { lines.joinToString("\n") }

    /**
     * Writes the report (device and version header, then [recent]) to the app's own external
     * files directory, so it can be handed to the share sheet through the FileProvider.
     * Returns the file for the caller to share.
     */
    fun export(context: Context): File {
        // The external dir is what a FileProvider can expose; the internal one is the
        // fallback for a device with no external storage.
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(dir, "diagnostic-${fileStamp.format(Date())}.txt")
        file.writeText(report(context))
        return file
    }

    /**
     * What the device's Widevine is (security level, HDCP, version): a 403 on the audio licence
     * (seen on a new sign-in, Android 11) or a silent stream cannot be told from the log alone.
     * Read once; a MediaDrm failure is itself the answer.
     */
    private val drmFact: String? by lazy {
        runCatching {
            val drm = android.media.MediaDrm(java.util.UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
            try {
                fun p(k: String) = runCatching { drm.getPropertyString(k) }.getOrNull() ?: "?"
                "widevine ${p("version")} level=${p("securityLevel")} hdcp=${p("hdcpLevel")}/${p("maxHdcpLevel")} vendor=${p("vendor")} algorithms=${p("algorithms")}"
            } finally { if (android.os.Build.VERSION.SDK_INT >= 28) drm.close() else @Suppress("DEPRECATION") drm.release() }
        }.getOrElse { "MediaDrm failed: ${it.javaClass.simpleName} ${it.message?.take(80)}" }
    }

    /** Where the sound goes: a silent music volume or a route to a sink that makes none reads as "plays, no sound". */
    private fun audioDetails(context: Context): String? = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).joinToString(",") { it.type.toString() }
        val v = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        "music volume $v/$max muted=${am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)} mode=${am.mode} output types=$outs"
    }.getOrNull()

    /**
     * What decides whether Android lets the app run with the screen off: the battery exemption, the
     * standby bucket, the power saver, the process importance, the maker's name (Samsung and others
     * add their own sleeping lists). Music that stops a few seconds after the lock cannot be told
     * apart without them.
     */
    private fun powerLines(context: Context): List<Pair<String, String>> = buildList {
        runCatching {
            val pm = context.getSystemService(android.os.PowerManager::class.java)
            add("exempt" to "ignoring battery optimizations=${pm.isIgnoringBatteryOptimizations(context.packageName)}")
            add("saver" to "power save mode=${pm.isPowerSaveMode} device idle=${pm.isDeviceIdleMode}")
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) runCatching {
            val bucket = context.getSystemService(android.app.usage.UsageStatsManager::class.java).appStandbyBucket
            val name = when (bucket) {
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working set"
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
                android.app.usage.UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "restricted"
                else -> "other"
            }
            val restricted = context.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted
            add("standby" to "bucket $bucket ($name) background restricted=$restricted")
        }
        runCatching {
            val me = android.app.ActivityManager.RunningAppProcessInfo().also { android.app.ActivityManager.getMyMemoryState(it) }
            val importance = when (me.importance) {
                android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "foreground"
                android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "foreground service"
                android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
                android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "perceptible"
                android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "service"
                android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "cached"
                else -> "other"
            }
            add("process" to "importance ${me.importance} ($importance)")
        }
        add("maker" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
    }

    /** The lines the 402 analyses read: refusals, the matrix, registration, clusters, licences, routes, ads. */
    private val RELEVANT_402 = Regex("""(?i)refus|\b402\b|registration|cluster:|licence|command headers|commands from the page|relay route|relay: |audio after|ad break|page ready|connect/transfer|previous player device""")
    private const val RELEVANT_LINES = 50

    /** An age in coarse buckets: never a date. */
    internal fun ageBucket(ms: Long): String {
        val days = ms / 86_400_000L
        return when {
            days < 1 -> "<1 d ago"
            days < 7 -> "1-7 d ago"
            days < 30 -> "7-30 d ago"
            days < 180 -> "1-6 months ago"
            else -> ">6 months ago"
        }
    }

    private val FACT_ORDER = listOf("account", "network", "registration", "devices", "relay route")

    private fun report(context: Context): String {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val versionName = info?.versionName ?: "?"
        val versionCode = info?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) } ?: 0L
        // The player's page URL tells which Spotify screen the app was on; read only when the
        // runtime started, or the not-yet-initialized host would crash the export.
        val pageUrl = if (MyspotiRuntime.isStarted) runCatching { MyspotiRuntime.host.url.value }.getOrNull() else null
        val tail = synchronized(lines) { lines.toList() }
        val webView = runCatching { android.webkit.WebView.getCurrentWebViewPackage() }.getOrNull()
        val widevine = if (MyspotiRuntime.isStarted) runCatching {
            if (MyspotiRuntime.spotify.player.drmMissing.value) "missing (nothing Spotify streams can play)" else null
        }.getOrNull() else null
        val header = buildList {
            add("app" to "$versionName ($versionCode)")
            add("android" to "${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
            add("device" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            add("webview" to (webView?.let { "${it.packageName} ${it.versionName}" } ?: "?"))
            add("locale" to Locale.getDefault().toLanguageTag())
            if (!pageUrl.isNullOrEmpty()) add("page" to pageUrl)
            for (key in FACT_ORDER) facts[key]?.let { add(key to it) }
            facts.keys.filter { it !in FACT_ORDER }.sorted().forEach { add(it to facts.getValue(it)) }
            add("widevine" to (widevine ?: facts["widevine"] ?: "not reported missing"))
            drmFact?.let { add("drm" to it) }
            audioDetails(context)?.let { add("audio" to it) }
            runCatching { headerExtras?.invoke() }.getOrNull()?.let { addAll(it) }
        }
        // With how long ago this WebView was signed in (a new sign-in had its licences refused, 30/10).
        val signedIn = if (MyspotiRuntime.isStarted) runCatching { MyspotiRuntime.host.signedInSince }.getOrNull() else null
        val signedInAge = when {
            signedIn == null || signedIn == 0L -> null
            signedIn < 0 -> "signed in here before this was noted"
            else -> "signed in here ${ageBucket(System.currentTimeMillis() - signedIn)}"
        }
        val installAge = info?.firstInstallTime?.let { ageBucket(System.currentTimeMillis() - it) }
            ?.let { age -> listOfNotNull(age, signedInAge).joinToString(", ") }
        val summary = app.myspoti.spotify.report.Refusal402.summary(facts["account"], installAge)
        // Masked and cut down (DiagnosticDigest): small enough to paste, nothing that opens an account.
        return buildString {
            appendLine("Orpheus diagnostic report")
            // The 402 questions answered in one screen (Refusal402), before anything else.
            appendLine("--- 402 summary ---")
            summary.forEach { (k, v) -> appendLine("${k.padEnd(12)}: ${app.myspoti.spotify.report.DiagnosticDigest.mask(v)}") }
            appendLine()
            header.forEach { (k, v) -> appendLine("${k.padEnd(12)}: ${app.myspoti.spotify.report.DiagnosticDigest.mask(v)}") }
            appendLine()
            appendLine("--- power ---")
            powerLines(context).forEach { (k, v) -> appendLine("${k.padEnd(12)}: ${app.myspoti.spotify.report.DiagnosticDigest.mask(v)}") }
            val relevant = tail.filter { RELEVANT_402.containsMatchIn(it.drop(13)) }.takeLast(RELEVANT_LINES)
            if (relevant.isNotEmpty()) {
                appendLine()
                appendLine("--- 402 lines (last $RELEVANT_LINES) ---")
                relevant.forEach { appendLine(app.myspoti.spotify.report.DiagnosticDigest.mask(it).take(400)) }
            }
            // Keep individual requests visible even if the general digest samples them out.
            val ytTrace = tail.filter { " yt_trace: " in it || " clip_start: " in it ||
                " stage=open " in it || " stage=cache " in it || " clip: metadata=" in it ||
                " clip: -" in it || " clip: +" in it }.takeLast(180)
            if (ytTrace.isNotEmpty()) {
                appendLine()
                appendLine("--- YT Music audio + video (ref = track alias, tr = transition, gen = clip attempt) ---")
                ytTrace.forEach { appendLine(app.myspoti.spotify.report.DiagnosticDigest.mask(it).take(400)) }
            }
            val timeline = eventBuffer.snapshotLines()
            if (timeline.isNotEmpty()) {
                appendLine()
                appendLine("--- playback timeline (2m pre + 30s post fault) ---")
                timeline.forEach { appendLine(app.myspoti.spotify.report.DiagnosticDigest.mask(it).take(400)) }
            }
            appendLine()
            appendLine("--- log ---")
            append(app.myspoti.spotify.report.DiagnosticDigest.digest(tail))
        }
    }
}
