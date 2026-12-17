package com.music.spotui.data.offline

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.repository.TrackMatcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Why a track did not obtain a verified FLAC file (distinct from whether a compressed copy was saved). */
enum class FlacMissReason {
    NONE,
    NO_OFFER,
    FILE_REJECTED,
    TIMEOUT,
    RATE_LIMITED,
    AUTH_REQUIRED,
    OFFLINE,
    UNKNOWN;

    /** Technical/provider failure (not ordinary single-track absence or offline state). */
    val isTechnicalFailure: Boolean
        get() = this == FILE_REJECTED || this == TIMEOUT || this == RATE_LIMITED || this == AUTH_REQUIRED

    companion object {
        fun of(name: String?): FlacMissReason =
            entries.firstOrNull { it.name == name } ?: NONE
    }
}

/** A song kept for offline listening, in the app's private storage. */
data class OfflineTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val durationMs: Long,
    val coverUrl: String,
    /** Audio file name in [OfflineStore]'s audio folder. */
    val file: String,
    /** Cover file name in the covers folder, empty when it could not be fetched. */
    val cover: String,
    /** Where the audio came from (the download-source extension's provider, or "podcast"). */
    val source: String,
    /** The extension found the file by the song's ISRC (older downloads: checked against a preview). */
    val verified: Boolean,
    val bytes: Long,
    val addedAt: Long,
    /**
     * Music or podcast episode. Entries written before this field existed are music, so an
     * older index stays valid (and its files are not swept as strays).
     */
    val kind: String = KIND_MUSIC,
    /**
     * The id of the download-source extension that supplied the file. Null when unknown: a
     * podcast episode, or a download made before this field existed.
     */
    val providerId: String? = null,
    /**
     * The download-source extension's own quality setting when the file was fetched
     * ("Quality: FLAC", manifest `role: quality`), for Stats for nerds; null without one.
     */
    val extensionQuality: String? = null,
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val bitrateKbps: Int? = null,
    /** Actual saved codec/format label (e.g. FLAC, OPUS, AAC, MP3), never hardcoded AAC or fake FLAC. */
    val formatLabel: String? = null,
    /** Persisted reason why FLAC was not obtained for this track (NONE if saved as verified FLAC or lossy requested). */
    val flacMissReason: FlacMissReason = FlacMissReason.NONE,
    /** Playback copy only. Never persisted or used to address the physical download. */
    val catalogKey: String? = null,
) {
    val playbackKey: String get() = catalogKey ?: trackId

    fun forPlayback(key: String): OfflineTrack =
        if (isEpisode || key.isBlank() || key == trackId) this else copy(catalogKey = key)

    val isEpisode: Boolean get() = kind == KIND_PODCAST
    val isFlac: Boolean get() = file.endsWith(".flac", ignoreCase = true) || formatLabel.equals("FLAC", ignoreCase = true)
    val actualCodecLabel: String
        get() = formatLabel?.takeIf { it.isNotBlank() }
            ?: OfflineStore.codecLabelFor(file.substringAfterLast('.', ""), null)

    fun toJson(): JSONObject = JSONObject()
        .put("id", trackId).put("title", title).put("artist", artist).put("album", album)
        .put("albumId", albumId).put("duration", durationMs).put("coverUrl", coverUrl)
        .put("file", file).put("cover", cover).put("source", source).put("verified", verified)
        .put("bytes", bytes).put("added", addedAt).put("kind", kind)
        .apply { providerId?.let { put("providerId", it) } }
        .apply { extensionQuality?.let { put("extQuality", it) } }
        .apply { bitDepth?.let { put("bitDepth", it) } }
        .apply { sampleRate?.let { put("sampleRate", it) } }
        .apply { bitrateKbps?.let { put("bitrateKbps", it) } }
        .apply { formatLabel?.takeIf { it.isNotBlank() }?.let { put("formatLabel", it) } }
        .apply { if (flacMissReason != FlacMissReason.NONE) put("flacMissReason", flacMissReason.name) }

    companion object {
        const val KIND_MUSIC = "MUSIC"
        const val KIND_PODCAST = "PODCAST"

        fun fromJson(o: JSONObject) = OfflineTrack(
            trackId = o.getString("id"), title = o.optString("title"), artist = o.optString("artist"),
            album = o.optString("album"), albumId = o.optString("albumId"), durationMs = o.optLong("duration"),
            coverUrl = o.optString("coverUrl"), file = o.getString("file"), cover = o.optString("cover"),
            source = o.optString("source"), verified = o.optBoolean("verified"), bytes = o.optLong("bytes"),
            addedAt = o.optLong("added"),
            // Absent in an index written before podcasts: those entries are all music.
            kind = o.optString("kind").ifBlank { KIND_MUSIC },
            // Absent in an index written before it was kept: unknown.
            providerId = o.optString("providerId").ifBlank { null },
            extensionQuality = o.optString("extQuality").ifBlank { null },
            bitDepth = o.optInt("bitDepth", 0).takeIf { it > 0 },
            sampleRate = o.optInt("sampleRate", 0).takeIf { it > 0 },
            bitrateKbps = o.optInt("bitrateKbps", 0).takeIf { it > 0 },
            formatLabel = o.optString("formatLabel").ifBlank { null },
            flacMissReason = FlacMissReason.of(o.optString("flacMissReason").ifBlank { null }),
        )
    }
}

/** Where a download stands, for the badges and buttons. */
sealed interface OfflineStatus {
    data object Queued : OfflineStatus
    /** [progress] 0..1, or -1 while the source is looked up / checked. */
    data class Downloading(val progress: Float) : OfflineStatus
    data object Done : OfflineStatus
    /** No recording that matches the Spotify track was found. */
    data object Unavailable : OfflineStatus
    /** Network or storage error: can be tried again. */
    data object Failed : OfflineStatus
}

/**
 * Downloaded songs. Files live in the app's private storage (filesDir/offline), so
 * only Orpheus plays them: they are not in the phone's Music folder or MediaStore.
 */
object OfflineStore {
    private lateinit var root: File
    private val lock = Any()

    /** Pre-normalized offline track entry stored in [indexedById] / [titleIndex] for O(1) lookup. */
    private class IndexedOfflineTrack(
        val track: OfflineTrack,
        val normTitle: String,
        val normArtists: List<String>,
        val primaryArtist: String,
        val normAlbum: String,
        val variantMask: Long,
        val extraVariantMask: Int,
        val installments: Set<Pair<String, String>>,
    )

    private val tracksVersionCounter = AtomicInteger(0)
    private val _tracksVersion = mutableIntStateOf(0)
    /** Monotonically incremented on [tracks] or index mutations for lightweight Compose observation. */
    val tracksVersion: Int get() = _tracksVersion.intValue

    private val statusVersionCounter = AtomicInteger(0)
    private val _statusVersion = mutableIntStateOf(0)
    /** Monotonically incremented on [status] updates via [OfflineStore] helpers. */
    val statusVersion: Int get() = _statusVersion.intValue

    private fun bumpTracksVersion() {
        _tracksVersion.intValue = tracksVersionCounter.incrementAndGet()
    }

    private fun bumpStatusVersion() {
        _statusVersion.intValue = statusVersionCounter.incrementAndGet()
    }

    /** Downloaded songs by Spotify track id; every screen reads this. */
    val tracks: SnapshotStateMap<String, OfflineTrack> = mutableStateMapOf()
    /** Normalized-title index for fast cross-service offline matching, updated incrementally under [lock]. */
    private val indexedById = HashMap<String, IndexedOfflineTrack>()
    private val titleIndex = ConcurrentHashMap<String, List<IndexedOfflineTrack>>()
    /** Cross-catalog alias map (`requestedKey -> matchedOfflineTrackId`) cleared whenever the index mutates. */
    private val crossCatalogAliases = ConcurrentHashMap<String, String>()
    /** Songs in the download queue, or whose last attempt did not succeed. */
    val status: SnapshotStateMap<String, OfflineStatus> = mutableStateMapOf()
    /** The download sources a [OfflineStatus.Failed] song waits for (not answering, inactive, still starting), by track id. */
    val notAnswering: SnapshotStateMap<String, String> = mutableStateMapOf()
    /** Per-track FLAC miss reason for tracks skipped, failed, or saved as compressed fallback. */
    val missReasons: SnapshotStateMap<String, FlacMissReason> = mutableStateMapOf()

    /** Real codec label derived from measured MIME type or container extension (never fakes FLAC or hardcodes AAC). */
    fun codecLabelFor(extension: String?, mimeType: String?): String {
        val ext = extension?.trim()?.lowercase()?.removePrefix(".").orEmpty()
        val mime = mimeType?.trim()?.lowercase().orEmpty()
        val fromMime = when {
            mime == "audio/flac" || mime == "audio/x-flac" -> if (ext.isBlank() || ext == "flac") "FLAC" else ext.uppercase()
            mime.contains("opus") -> "OPUS"
            mime.contains("vorbis") -> "VORBIS"
            mime == "audio/mpeg" || mime.contains("mp3") -> "MP3"
            mime.contains("mp4a") || mime.contains("aac") -> "AAC"
            mime.contains("alac") -> "ALAC"
            mime == "audio/mp4" -> "AAC"
            else -> null
        }
        if (fromMime != null) return fromMime
        return when (ext) {
            "flac" -> "FLAC"
            "opus", "webm" -> "OPUS"
            "ogg" -> "OGG"
            "mp3" -> "MP3"
            "m4a", "aac", "mp4" -> "AAC"
            "" -> "AUDIO"
            else -> ext.uppercase()
        }
    }

    fun init(context: Context) {
        if (::root.isInitialized) return
        val plain = load(File(context.filesDir, "offline"))
        // Songs downloaded before encryption existed: encrypted once, in the background. One file at a
        // time under [folderLock], and not after the folder was moved (another account's in its place,
        // where a file of the same name would be read as this one's): what is left goes at the next launch.
        val start = moves
        if (plain.isNotEmpty()) Thread {
            for (f in plain) {
                val done = synchronized(folderLock) {
                    if (moves != start) return@synchronized false
                    val stillTracked = synchronized(lock) { tracks.values.any { it.file == f.name } }
                    if (!stillTracked || !f.isFile) return@synchronized true
                    runCatching { OfflineCrypto.encryptInPlace(context.applicationContext, f) }
                        .onFailure { android.util.Log.w("Offline", "could not encrypt ${f.name}: ${it.message}") }
                    true
                }
                if (!done) break
            }
        }.apply { name = "offline-encrypt"; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Held while a downloaded file is encrypted in place, and while the downloads folder is moved. */
    private val folderLock = Any()
    /** How many times the downloads folder was moved (see [moving]). */
    @Volatile private var moves = 0

    /** Runs [block], which moves the downloads folder (OfflineAccounts), never during a file's encryption. */
    internal fun <T> moving(block: () -> T): T = synchronized(folderLock) { moves++; block() }

    @Volatile private var indexKnownValid = false

    /** Reads the downloads folder again (main thread): another account's downloads were put in its place. */
    fun reopen(context: Context) {
        synchronized(lock) {
            status.clear()
            notAnswering.clear()
            missReasons.clear()
            bumpStatusVersion()
        }
        load(File(context.filesDir, "offline"))
    }

    /** Reads the downloads in [dir] into [tracks]; returns the audio files of the songs found. */
    internal fun load(dir: File): List<File> = synchronized(lock) {
        root = dir
        indexKnownValid = false
        tracks.clear()
        indexedById.clear()
        titleIndex.clear()
        crossCatalogAliases.clear()
        audioDir.mkdirs(); coverDir.mkdirs()
        // The index lists only finished files; anything else in the folders is a leftover.
        // An index that cannot be read fully is never trusted to delete anything: the last
        // good copy is used instead, and if that fails too the files are all kept. Only the
        // index itself, read in full, sweeps leftovers: the last good copy is older and lacks
        // the songs added since, so with it (or with no index) the files it does not list are
        // moved to the recovered folder, which nothing deletes, rather than swept by a later load.
        val read = readIndex(indexFile) ?: run {
            if (indexFile.exists()) {
                indexFile.copyTo(File(root, "index.corrupt-${System.currentTimeMillis()}.json"), overwrite = true)
                runCatching { android.util.Log.w("Offline", "download index unreadable; using the backup, no file deleted") }
            }
            readIndex(backupFile)
        }
        val list = read?.tracks.orEmpty()
        val kept = list.filter { File(audioDir, it.file).isFile }
        missReasons.clear()
        kept.forEach {
            tracks[it.trackId] = it
            if (it.flacMissReason != FlacMissReason.NONE) missReasons[it.trackId] = it.flacMissReason
        }
        val names = kept.map { it.file }.toSet()
        val covers = kept.map { it.cover }.toSet()
        val lyrics = kept.map { lyricsName(it.trackId) }.toSet()
        if (read != null && read.complete && read.file == indexFile) {
            indexKnownValid = true
            if (kept.size != list.size) writeIndex()
            audioDir.listFiles()?.forEach { if (it.name !in names) it.delete() }
            coverDir.listFiles()?.forEach { if (it.name !in covers) it.delete() }
            lyricsDir.listFiles()?.forEach { if (it.name !in lyrics) it.delete() }
        } else {
            val aside = keepAside(audioDir, names, File(recoveredDir, "audio")) +
                keepAside(coverDir, covers, File(recoveredDir, "covers")) +
                keepAside(lyricsDir, lyrics, File(recoveredDir, "lyrics"))
            if (aside > 0) runCatching { app.myspoti.host.android.Logbook.log("offline: download index not read in full; $aside files the index does not list kept in ${recoveredDir.name}/") }
            if (read != null && read.complete) writeIndex()
        }
        rebuildIndexLocked()
        bumpTracksVersion()
        kept.map { File(audioDir, it.file) }
    }

    /**
     * Moves the files of [from] not in [listed] to [to], under another name when one is in the way;
     * returns how many. A file that cannot be moved stays where it is.
     */
    private fun keepAside(from: File, listed: Set<String>, to: File): Int =
        from.listFiles()?.filter { it.name !in listed }?.count { f ->
            to.mkdirs()
            val target = File(to, f.name).takeUnless { it.exists() } ?: File(to, "${System.currentTimeMillis()}-${f.name}")
            f.renameTo(target)
        } ?: 0

    val audioDir: File get() = File(root, "audio")
    val coverDir: File get() = File(root, "covers")
    /** The lyrics kept with the downloaded songs (see LyricsApi.keepForOffline), one file each. */
    private val lyricsDir: File get() = File(root, "lyrics")
    private fun lyricsName(trackId: String) = "${PodcastDownloader.safeName(trackId)}.json"

    /** Where [trackId]'s lyrics are kept with its download; null for no id, one unfit for a file name, or before [init]. */
    fun lyricsFile(trackId: String): File? {
        if (!::root.isInitialized) return null
        val valid = trackId.matches(SAFE_ID) ||
            (isYtmKey(trackId) && trackId.removePrefix(YTM_PREFIX).matches(SAFE_YTM_ID))
        return if (!valid) null else File(lyricsDir, lyricsName(trackId))
    }

    private val SAFE_ID = Regex("[A-Za-z0-9]{1,64}")
    private val SAFE_YTM_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val indexFile: File get() = File(root, "index.json")
    /** The index before the last write, the fallback when [indexFile] is damaged. */
    private val backupFile: File get() = File(root, "index.json.bak")
    /** Files an index read only in part (or its older copy) did not list: kept, never swept. */
    internal val recoveredDir: File get() = File(root, "recovered")
    internal val pendingFile: File get() = File(root, "pending.json")
    /** The podcast queue: kept apart so a restart resumes episodes without touching music. */
    internal val podcastPendingFile: File get() = File(root, "podcasts-pending.json")
    val tmpDir: File get() = File(root, "tmp").apply { mkdirs() }

    fun setStatus(trackId: String, value: OfflineStatus?) {
        if (trackId.isBlank()) return
        if (value == null) {
            if (status.remove(trackId) != null) bumpStatusVersion()
        } else {
            val prev = status.put(trackId, value)
            if (prev != value) bumpStatusVersion()
        }
    }

    fun clearStatus() {
        if (status.isNotEmpty()) {
            status.clear()
            bumpStatusVersion()
        }
    }

    internal fun canonicalTrackKey(rawKey: String): String {
        val trimmed = rawKey.trim()
        return when {
            trimmed.startsWith("spotify:track:") -> trimmed.removePrefix("spotify:track:")
            trimmed.startsWith("ytmusic:track:") -> YTM_PREFIX + trimmed.removePrefix("ytmusic:track:").substringBefore('|')
            else -> trimmed
        }
    }

    internal fun crossCatalogAliasFor(key: String): String? {
        val norm = canonicalTrackKey(key)
        if (norm.isBlank()) return null
        val target = crossCatalogAliases[norm] ?: return null
        return if (tracks.containsKey(target)) target else {
            crossCatalogAliases.remove(norm, target)
            null
        }
    }

    internal fun reverseAliasesFor(targetTrackId: String): Set<String> {
        val norm = canonicalTrackKey(targetTrackId)
        if (norm.isBlank() || crossCatalogAliases.isEmpty()) return emptySet()
        val out = HashSet<String>()
        for ((alias, target) in crossCatalogAliases) {
            if (target == norm) out += alias
        }
        return out
    }

    internal fun isDownloadedOrCrossCatalog(key: String): Boolean {
        val norm = canonicalTrackKey(key)
        if (norm.isBlank()) return false
        if (tracks.containsKey(norm)) return true
        return crossCatalogAliasFor(norm) != null
    }

    fun isDownloaded(trackId: String) = trackId.isNotBlank() && tracks.containsKey(trackId)

    /** What the UI shows for a track: downloaded, in the queue, failed… or nothing. */
    fun statusOf(trackId: String): OfflineStatus? =
        if (isDownloaded(trackId)) OfflineStatus.Done else status[trackId]

    private val EXTRA_VARIANT_PATTERNS: List<Regex> = listOf(
        Regex("""\bremix(?:ed)?\b"""),
        Regex("""\blive\b"""),
        Regex("""\bacoustic\b"""),
        Regex("""\bdemo\b"""),
        Regex("""\bvip\b"""),
        Regex("""\bfull\s+ver(?:sion)?\b"""),
        Regex("""\btv\s+size\b"""),
    )

    private fun extraVariantBitmask(foldedText: String): Int {
        var mask = 0
        for (i in EXTRA_VARIANT_PATTERNS.indices) {
            if (EXTRA_VARIANT_PATTERNS[i].containsMatchIn(foldedText)) {
                mask = mask or (1 shl i)
            }
        }
        return mask
    }

    private const val CROSS_SERVICE_DURATION_TOLERANCE_MS = 4_000L

    private fun buildIndexedEntry(t: OfflineTrack): IndexedOfflineTrack {
        val normTitle = TrackMatcher.normalizeTitle(t.title)
        val normArtists = TrackMatcher.normalizeArtists(t.artist)
        val primaryArtist = normArtists.firstOrNull().orEmpty()
        val normAlbum = TrackMatcher.normalizeTitle(t.album)
        val foldedFull = TrackMatcher.fold("${t.title} ${t.artist} ${t.album}")
        val foldedTitleArtist = TrackMatcher.fold("${t.title} ${t.artist}")
        return IndexedOfflineTrack(
            track = t,
            normTitle = normTitle,
            normArtists = normArtists,
            primaryArtist = primaryArtist,
            normAlbum = normAlbum,
            variantMask = TrackMatcher.variantBitmask(foldedFull),
            extraVariantMask = extraVariantBitmask(foldedTitleArtist),
            installments = TrackMatcher.extractInstallments(foldedFull),
        )
    }

    private fun indexPutLocked(t: OfflineTrack) {
        indexRemoveLocked(t.trackId)
        if (t.isEpisode) return
        val entry = buildIndexedEntry(t)
        indexedById[t.trackId] = entry
        if (entry.normTitle.isNotBlank()) {
            titleIndex.compute(entry.normTitle) { _, existing ->
                if (existing == null) listOf(entry) else existing + entry
            }
        }
        crossCatalogAliases.clear()
    }

    private fun indexRemoveLocked(trackId: String) {
        val old = indexedById.remove(trackId) ?: return
        if (old.normTitle.isNotBlank()) {
            titleIndex.computeIfPresent(old.normTitle) { _, existing ->
                val filtered = existing.filterNot { it.track.trackId == trackId }
                if (filtered.isEmpty()) null else filtered
            }
        }
        crossCatalogAliases.clear()
    }

    private fun rebuildIndexLocked() {
        indexedById.clear()
        titleIndex.clear()
        crossCatalogAliases.clear()
        val grouped = HashMap<String, MutableList<IndexedOfflineTrack>>(tracks.size)
        for (t in tracks.values) {
            if (t.isEpisode) continue
            val entry = buildIndexedEntry(t)
            indexedById[t.trackId] = entry
            if (entry.normTitle.isNotBlank()) {
                grouped.getOrPut(entry.normTitle) { ArrayList(2) }.add(entry)
            }
        }
        for ((k, list) in grouped) {
            titleIndex[k] = list
        }
    }

    private fun ensureIndexSynced() {
        if (tracks.size != indexedById.size || (titleIndex.isEmpty() && tracks.isNotEmpty())) {
            synchronized(lock) {
                if (tracks.size != indexedById.size || (titleIndex.isEmpty() && tracks.isNotEmpty())) {
                    rebuildIndexLocked()
                }
            }
        }
    }

    /**
     * Looks up a downloaded track by exact [exactKey], or falls back to a cross-service metadata
     * match (normalized title + primary artist + `±4s` duration tolerance, rejecting mismatched
     * variants/editions). When multiple candidates remain, normalized [album] disambiguates if
     * unique; otherwise ambiguous ties are rejected (`null`). Reads [tracks] so Compose observers
     * recompose on changes.
     */
    fun findDownloaded(
        title: String,
        artist: String,
        durationMs: Long,
        exactKey: String = "",
        album: String = "",
    ): OfflineTrack? {
        if (tracks.isEmpty()) return null
        if (exactKey.isNotBlank()) {
            tracks[exactKey]?.let { return it }
        }
        val normTitle = TrackMatcher.normalizeTitle(title)
        if (normTitle.isBlank()) return null
        ensureIndexSynced()
        var candidates = titleIndex[normTitle] ?: return null
        // Guard against direct map replacement in tests without add/remove.
        if (candidates.any { tracks[it.track.trackId] !== it.track }) {
            synchronized(lock) { rebuildIndexLocked() }
            candidates = titleIndex[normTitle] ?: return null
        }
        val srcArtists = TrackMatcher.normalizeArtists(artist)
        val srcPrimary = srcArtists.firstOrNull().orEmpty()
        if (srcPrimary.isBlank()) return null

        val srcFoldedFull = TrackMatcher.fold("$title $artist $album")
        val srcVariantMask = TrackMatcher.variantBitmask(srcFoldedFull)
        val srcInstallments = TrackMatcher.extractInstallments(srcFoldedFull)
        val srcFoldedTitleArtist = TrackMatcher.fold("$title $artist")
        val srcExtraMask = extraVariantBitmask(srcFoldedTitleArtist)

        val validCandidates = ArrayList<IndexedOfflineTrack>(2)
        for (c in candidates) {
            if (c.track.isEpisode) continue
            if (durationMs > 0L && c.track.durationMs > 0L && kotlin.math.abs(durationMs - c.track.durationMs) > CROSS_SERVICE_DURATION_TOLERANCE_MS) {
                continue
            }
            val primaryOk = c.primaryArtist == srcPrimary || c.primaryArtist in srcArtists || srcPrimary in c.normArtists
            if (!primaryOk) continue

            if (srcVariantMask != c.variantMask) continue
            if (srcInstallments != c.installments) continue
            if (srcExtraMask != c.extraVariantMask) continue

            if (validCandidates.none { it.track.trackId == c.track.trackId }) {
                validCandidates.add(c)
            }
        }
        val matched = when {
            validCandidates.isEmpty() -> null
            validCandidates.size == 1 -> validCandidates[0].track
            else -> {
                val srcAlbum = TrackMatcher.normalizeTitle(album)
                if (srcAlbum.isNotBlank()) {
                    val albumMatches = validCandidates.filter { cand ->
                        cand.normAlbum.isNotBlank() && cand.normAlbum == srcAlbum
                    }
                    if (albumMatches.size == 1) albumMatches[0].track else null
                } else {
                    null
                }
            }
        }
        if (matched != null && exactKey.isNotBlank()) {
            val normExact = canonicalTrackKey(exactKey)
            if (normExact.isNotBlank() && normExact != matched.trackId) {
                crossCatalogAliases[normExact] = matched.trackId
            }
        }
        return matched
    }

    fun findDownloaded(song: SongsModel): OfflineTrack? {
        val exactKey = episodeKeyOf(song) ?: downloadKeyOf(song)
        return findDownloaded(
            title = song.title,
            artist = song.singer,
            durationMs = song.durationMs.toLong(),
            exactKey = exactKey,
            album = song.album,
        )
    }

    fun forPlayback(song: SongsModel): OfflineTrack? =
        findDownloaded(song)?.forPlayback(downloadKeyOf(song))

    fun isDownloaded(song: SongsModel): Boolean = findDownloaded(song) != null

    fun statusOf(song: SongsModel): OfflineStatus? {
        if (findDownloaded(song) != null) return OfflineStatus.Done
        val key = episodeKeyOf(song) ?: downloadKeyOf(song)
        return if (key.isBlank()) null else status[key]
    }

    fun add(t: OfflineTrack) {
        var replacedOldFile: File? = null
        synchronized(folderLock) {
            synchronized(lock) {
                if (::root.isInitialized && (t.file.isBlank() || !File(audioDir, t.file).isFile)) {
                    val stale = tracks.remove(t.trackId)
                    val statusRemoved = status.remove(t.trackId) != null
                    missReasons.remove(t.trackId)
                    if (stale != null) {
                        indexRemoveLocked(t.trackId)
                        writeIndex()
                        bumpTracksVersion()
                    }
                    if (statusRemoved) bumpStatusVersion()
                    return
                }
                val previous = tracks[t.trackId]
                tracks[t.trackId] = t
                val statusRemoved = status.remove(t.trackId) != null
                if (t.flacMissReason == FlacMissReason.NONE) missReasons.remove(t.trackId)
                else missReasons[t.trackId] = t.flacMissReason
                indexPutLocked(t)
                val saved = writeIndex()
                if (saved && previous != null && previous.file.isNotBlank() && previous.file != t.file && ::root.isInitialized) {
                    if (tracks.values.none { it.file == previous.file }) {
                        val oldFile = File(audioDir, previous.file)
                        oldFile.delete()
                        replacedOldFile = oldFile
                    }
                }
                bumpTracksVersion()
                if (statusRemoved) bumpStatusVersion()
            }
        }
        replacedOldFile?.let { replaced(it, t) }
    }

    /** Physical storage check ONLY on explicit storage reconcile (never during UI draw). */
    fun reconcileStorage(): Int {
        if (!::root.isInitialized) return 0
        return synchronized(folderLock) {
            synchronized(lock) {
                val missing = tracks.values.filter { !File(audioDir, it.file).isFile }
                if (missing.isEmpty()) return@synchronized 0
                missing.forEach {
                    tracks.remove(it.trackId)
                    missReasons.remove(it.trackId)
                    indexRemoveLocked(it.trackId)
                }
                writeIndex()
                bumpTracksVersion()
                deleted(missing)
                missing.size
            }
        }
    }

    /** Checks physical file existence ONLY for [trackIds] on background/IO (never during UI draw). */
    fun reconcileTracks(trackIds: Collection<String>): Int {
        if (!::root.isInitialized || trackIds.isEmpty()) return 0
        return synchronized(folderLock) {
            synchronized(lock) {
                val missing = ArrayList<OfflineTrack>()
                for (raw in trackIds) {
                    val key = canonicalTrackKey(raw)
                    val t = tracks[key] ?: continue
                    if (!File(audioDir, t.file).isFile) {
                        missing += t
                    }
                }
                if (missing.isEmpty()) return@synchronized 0
                missing.forEach {
                    tracks.remove(it.trackId)
                    missReasons.remove(it.trackId)
                    indexRemoveLocked(it.trackId)
                }
                writeIndex()
                bumpTracksVersion()
                deleted(missing)
                missing.size
            }
        }
    }

    /** Physical storage check ONLY when playback reports an open error for [trackId]. */
    fun reportMissingFile(trackId: String): Boolean {
        if (!::root.isInitialized || trackId.isBlank()) return false
        return synchronized(folderLock) {
            synchronized(lock) {
                val t = tracks[trackId] ?: return@synchronized false
                if (File(audioDir, t.file).isFile) return@synchronized false
                tracks.remove(trackId)
                missReasons.remove(trackId)
                indexRemoveLocked(trackId)
                writeIndex()
                bumpTracksVersion()
                deleted(listOf(t))
                true
            }
        }
    }

    fun remove(trackId: String) {
        synchronized(folderLock) {
            synchronized(lock) {
                val t = tracks.remove(trackId) ?: return
                missReasons.remove(trackId)
                indexRemoveLocked(trackId)
                File(audioDir, t.file).delete()
                if (t.cover.isNotBlank()) File(coverDir, t.cover).delete()
                lyricsFile(trackId)?.delete()
                writeIndex()
                bumpTracksVersion()
                deleted(listOf(t))
            }
        }
    }

    fun removeAll() {
        synchronized(folderLock) {
            synchronized(lock) {
                val all = tracks.values.toList()
                val hadStatus = status.isNotEmpty()
                tracks.clear()
                status.clear()
                notAnswering.clear()
                missReasons.clear()
                indexedById.clear()
                titleIndex.clear()
                crossCatalogAliases.clear()
                audioDir.listFiles()?.forEach { it.delete() }
                coverDir.listFiles()?.forEach { it.delete() }
                lyricsDir.listFiles()?.forEach { it.delete() }
                writeIndex()
                bumpTracksVersion()
                if (hadStatus) bumpStatusVersion()
                deleted(all)
            }
        }
    }

    internal var onReplacedForTests: ((oldFile: File, replacement: OfflineTrack) -> Unit)? = null

    /**
     * A downloaded track's audio file was replaced (e.g., compressed -> FLAC upgrade): notify
     * [LocalPlayer] on Main to swap any queued URI pointing at [oldFile] to [toLocalTrack(replacement)].
     */
    private fun replaced(oldFile: File, replacement: OfflineTrack) {
        onReplacedForTests?.let { it(oldFile, replacement); return }
        val looper = runCatching { android.os.Looper.getMainLooper() }.getOrNull() ?: return
        val oldUri = Uri.fromFile(oldFile).toString()
        val localTrack = toLocalTrack(replacement)
        android.os.Handler(looper).post { com.music.spotui.di.LocalPlayer.downloadReplaced(oldUri, localTrack) }
    }

    /**
     * Downloads [gone] were deleted: the local player's queue stops pointing at their files (see
     * LocalPlayer.downloadsDeleted), on the main thread. Their file, and the song each one is.
     */
    private fun deleted(gone: List<OfflineTrack>) {
        if (gone.isEmpty()) return
        val looper = runCatching { android.os.Looper.getMainLooper() }.getOrNull() ?: return
        val songs = gone.associate { Uri.fromFile(audioFile(it)).toString() to toSong(it) }
        android.os.Handler(looper).post { com.music.spotui.di.LocalPlayer.downloadsDeleted(songs) }
    }

    fun totalBytes(): Long = tracks.values.sumOf { it.bytes }

    /** Raw network availability without checking Data Saver (for Wi-Fi wait loops). */
    fun hasNetwork(context: Context): Boolean {
        if (NetworkMonitor.isInitialized && !NetworkMonitor.online.value) return false
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** A working internet connection reaching Spotify (else downloaded songs play from the phone). */
    fun isOnline(context: Context): Boolean {
        // The data saver on mobile data: the app behaves as offline.
        if (com.music.spotui.data.DataSaver.active) return false
        return hasNetwork(context)
    }

    fun snapshotTracks(): List<OfflineTrack> = synchronized(lock) { tracks.values.toList() }

    /** Downloaded songs, newest first. */
    fun list(): List<OfflineTrack> = tracks.values.sortedByDescending { it.addedAt }

    fun audioFile(t: OfflineTrack) = File(audioDir, t.file)

    /**
     * Returns the downloaded audio file [Uri] for [trackUri] or [spotifyTrackId] if present on disk.
     */
    fun offlineUriForTrack(trackUri: String, spotifyTrackId: String? = null): Uri? {
        if (tracks.isEmpty()) return null
        val key = when {
            trackUri.startsWith("ytmusic:track:") -> YTM_PREFIX + trackUri.removePrefix("ytmusic:track:")
            !spotifyTrackId.isNullOrBlank() -> spotifyTrackId.trim()
            trackUri.startsWith("spotify:track:") -> trackUri.removePrefix("spotify:track:")
            else -> ""
        }
        if (key.isBlank()) return null
        val offline = tracks[key] ?: return null
        val file = audioFile(offline)
        return if (file.isFile) Uri.fromFile(file) else null
    }
    fun coverFile(t: OfflineTrack): File? = t.cover.takeIf { it.isNotBlank() }?.let { File(coverDir, it) }?.takeIf { it.isFile }

    /** For the local player (player, mini player, notification…). */
    fun toLocalTrack(t: OfflineTrack): LocalTrack {
        val resolvedCover = coverFile(t)?.let { Uri.fromFile(it).toString() }
            ?: app.myspoti.api.resolveYtmCoverUri(t.coverUrl, t.trackId)
        return LocalTrack(
            id = localIdOf(t.trackId),
            uri = Uri.fromFile(audioFile(t)),
            title = t.title,
            artist = t.artist,
            album = t.album,
            durationMs = t.durationMs,
            artUri = Uri.parse(app.myspoti.host.android.Covers.large(resolvedCover)),
            speech = t.isEpisode,
            catalogKey = t.catalogKey,
        )
    }

    fun toSong(t: OfflineTrack): SongsModel {
        val isYtm = isYtmKey(t.trackId)
        val ytmId = if (isYtm) t.trackId.removePrefix(YTM_PREFIX) else ""
        val trackUrl = when {
            t.isEpisode -> t.trackId
            isYtm -> "ytmusic:track:$ytmId"
            else -> "spotify:track:${t.trackId}"
        }
        val resolvedCover = coverFile(t)?.let { Uri.fromFile(it).toString() }
            ?: app.myspoti.api.resolveYtmCoverUri(t.coverUrl, trackUrl)
        return SongsModel(
            id = if (isYtm) t.trackId.hashCode() and 0x7fffffff else "track:${t.trackId}".hashCode() and 0x7fffffff,
            title = t.title, album = t.album, singer = t.artist,
            coverUri = resolvedCover,
            // An episode is keyed "episode:<id>" and YTM tracks "ytm:<videoId>": neither uses a Spotify track id.
            url = trackUrl,
            spotifyTrackId = if (t.isEpisode || isYtm) "" else t.trackId,
            durationMs = t.durationMs.toInt(), albumId = t.albumId,
        )
    }

    /** Negative 63-bit hash, so it never collides with a MediaStore id (Local Files) or another track. */
    fun localIdOf(trackId: String): Long {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(trackId.toByteArray(Charsets.UTF_8))
        var hash63 = 0L
        for (i in 0 until 8) {
            hash63 = (hash63 shl 8) or (digest[i].toLong() and 0xFFL)
        }
        return -1L - (hash63 and 0x7fffffffffffffffL)
    }

    /** The downloaded track a local id plays, or null for files outside the downloads. */
    fun byLocalId(id: Long): OfflineTrack? =
        tracks.values.firstOrNull { localIdOf(it.trackId) == id }

    /** An index read from [file]; [complete] is false when some entries could not be read. */
    internal class IndexRead(val file: File, val tracks: List<OfflineTrack>, val complete: Boolean)

    /** [file] read, an empty index when it does not exist and media dirs are empty, else null. */
    internal fun readIndex(file: File): IndexRead? {
        if (!file.exists()) {
            val emptyMedia = audioDir.listFiles().isNullOrEmpty() &&
                coverDir.listFiles().isNullOrEmpty() &&
                lyricsDir.listFiles().isNullOrEmpty()
            return if (file == indexFile && !backupFile.exists() && emptyMedia) IndexRead(file, emptyList(), true) else null
        }
        return runCatching {
            val a = JSONArray(file.readText())
            val all = (0 until a.length()).map { runCatching { OfflineTrack.fromJson(a.getJSONObject(it)) }.getOrNull() }
            IndexRead(file, all.filterNotNull(), all.none { it == null })
        }.getOrNull()
    }

    private fun writeIndex(): Boolean {
        if (!::root.isInitialized) return false
        val a = JSONArray()
        tracks.values.forEach { a.put(it.toJson()) }
        if (indexFile.exists() && (indexKnownValid || readIndex(indexFile)?.complete == true)) {
            runCatching { indexFile.copyTo(backupFile, overwrite = true) }
        }
        // A failed write keeps the last good index (and its backup) rather than a half-moved one.
        return runCatching {
            com.music.spotui.data.writeTextSafely(indexFile, a.toString())
            indexKnownValid = true
            true
        }.getOrElse {
            indexKnownValid = false
            runCatching { app.myspoti.host.android.Logbook.log("offline: index not saved: ${it.message}") }
            false
        }
    }
}
