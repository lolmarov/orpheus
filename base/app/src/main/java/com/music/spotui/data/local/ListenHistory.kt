package com.music.spotui.data.local

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * Every listen on this phone, whatever the source (Spotify, YouTube Music, downloads, local files),
 * for in-app statistics and recap. Stays on the phone; nothing is reported externally.
 * A listen counts after 30 s, like most services.
 *
 * Preserves the legacy v1 API (`Listen`, `Source`, `record`, `all`, `weekly`, `recap`) while
 * backing new analytics and backup/restore with the profile-scoped v2 [ListeningEvent] ledger.
 */
object ListenHistory {
    enum class Source { SPOTIFY, DOWNLOAD, LOCAL, YTM }

    data class Listen(
        val atMs: Long,
        val key: String,
        val title: String,
        val artist: String,
        val album: String,
        val cover: String,
        val playedMs: Long,
        val source: Source,
        /** Each credited artist on its own, for the top artists; just the line's first one for older listens. */
        val artists: List<String> = listOf(artist.substringBefore(",").trim()),
    )

    /**
     * The artists of a song credited as [line] ("A, B") with [ids] artist ids: split only when the
     * names and the ids agree in number, so a name with a comma in it ("Tyler, The Creator", one id)
     * stays whole.
     */
    fun artistsOf(line: String, ids: List<String>): List<String> {
        val names = line.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
        return if (ids.size > 1 && names.size == ids.size) names else listOf(line.trim()).filter { it.isNotEmpty() }
    }

    const val MIN_PLAYED_MS = 30_000L
    private var file: File? = null
    private var eventsFile: File? = null
    private var ytmFile: File? = null
    private var ytmEventsFile: File? = null
    private var pendingYtmKey: String? = null
    private val lock = Any()

    /** When true, local listening history recording is paused (private session). */
    @Volatile
    var privateSession: Boolean = false

    fun init(context: Context) {
        synchronized(lock) {
            val dir = context.filesDir
            file = File(dir, "listen_history.jsonl")
            eventsFile = File(dir, "listen_events_v2.jsonl")
            ytmFile = File(dir, "ytm_listen_history.jsonl")
            ytmEventsFile = File(dir, "ytm_listen_events_v2.jsonl")
            loaded = null
            loadedEvents = null
            loadedYtm = null
            loadedYtmEvents = null
            pendingYtmKey?.let { claimYtmLocked(it) }
        }
    }

    /** JVM test initializer backed by a plain directory without requiring Android [Context]. */
    fun initForTest(dir: File) {
        synchronized(lock) {
            dir.mkdirs()
            file = File(dir, "listen_history.jsonl")
            eventsFile = File(dir, "listen_events_v2.jsonl")
            ytmFile = File(dir, "ytm_listen_history.jsonl")
            ytmEventsFile = File(dir, "ytm_listen_events_v2.jsonl")
            pendingYtmKey = null
            privateSession = false
            loaded = null
            loadedEvents = null
            loadedYtm = null
            loadedYtmEvents = null
        }
    }

    private fun isYtmListen(listen: Listen): Boolean =
        listen.source == Source.YTM || listen.key.startsWith("ytmusic:")

    private fun isYtmEvent(event: ListeningEvent): Boolean =
        event.catalog == ListeningCatalog.YTM || event.trackKey.startsWith("ytmusic:")

    private fun listenToJsonLine(listen: Listen): String = JSONObject()
        .put("at", listen.atMs).put("key", listen.key).put("title", listen.title).put("artist", listen.artist)
        .put("album", listen.album).put("cover", listen.cover).put("ms", listen.playedMs).put("src", listen.source.name)
        .put("artists", JSONArray(listen.artists))
        .toString()

    fun record(listen: Listen) {
        if (privateSession || listen.playedMs < MIN_PLAYED_MS || listen.title.isBlank()) return
        val ytm = isYtmListen(listen)
        val line = listenToJsonLine(listen)
        synchronized(lock) {
            val f = (if (ytm) ytmFile else file) ?: return
            f.parentFile?.mkdirs()
            f.appendText(line + "\n")
            if (ytm) {
                loadedYtm?.let { loadedYtm = it + listen }
            } else {
                loaded?.let { loaded = it + listen }
            }
        }
    }

    private fun isEventOwnerCurrentLocked(event: ListeningEvent): Boolean {
        return if (isYtmEvent(event)) {
            val activeYtm = ytmOwnerKey() ?: pendingYtmKey ?: "default"
            val explicitOwner = event.serviceOwnerKey?.trim()?.takeIf { it.isNotBlank() }
                ?: event.profileId.takeIf { it.startsWith("ytm_channel_") || it.startsWith("ytm_") }
            explicitOwner == null || explicitOwner == activeYtm
        } else {
            val activeProfile = ownerKey() ?: "default"
            val eventOwner = event.serviceOwnerKey?.trim()?.takeIf { it.isNotBlank() } ?: event.profileId
            eventOwner == activeProfile
        }
    }

    fun recordEvent(event: ListeningEvent) {
        if (privateSession) return
        if (!event.legacy && event.playedMs < MIN_PLAYED_MS) return
        if (event.title.isBlank()) return
        val ytm = isYtmEvent(event)
        val line = event.toJson().toString()
        synchronized(lock) {
            if (!isEventOwnerCurrentLocked(event)) return
            val f = (if (ytm) ytmEventsFile else eventsFile) ?: return
            val current = if (ytm) readYtmV2Locked() else readV2Locked()
            if (current.any { it.eventId == event.eventId }) return
            f.parentFile?.mkdirs()
            f.appendText(line + "\n")
            if (ytm) {
                loadedYtmEvents = current + event
            } else {
                loadedEvents = current + event
            }
        }
    }

    /** Idempotent merge by [ListeningEvent.eventId]: re-importing the same archive adds 0 duplicates. */
    fun importEvents(events: List<ListeningEvent>): Int = synchronized(lock) {
        val f = eventsFile ?: return@synchronized 0
        val yf = ytmEventsFile
        val existingShared = readV2Locked()
        val existingYtm = readYtmV2Locked()
        val seen = (existingShared + existingYtm).map { it.eventId }.toHashSet()
        seen.addAll(readLegacyLocked().map { legacyEventId(it) })
        seen.addAll(readYtmLegacyLocked().map { legacyEventId(it) })

        val toAddShared = ArrayList<ListeningEvent>()
        val toAddYtm = ArrayList<ListeningEvent>()
        for (e in events) {
            if (e.eventId.isBlank() || e.title.isBlank()) continue
            if (!e.legacy && e.playedMs < MIN_PLAYED_MS) continue
            if (!seen.add(e.eventId)) continue
            if (isYtmEvent(e) && yf != null) toAddYtm += e else toAddShared += e
        }
        if (toAddShared.isEmpty() && toAddYtm.isEmpty()) return@synchronized 0

        if (toAddShared.isNotEmpty()) {
            val mergedShared = existingShared + toAddShared
            writeV2AtomicallyLocked(f, mergedShared)
            loadedEvents = mergedShared
        }
        if (toAddYtm.isNotEmpty() && yf != null) {
            val mergedYtm = existingYtm + toAddYtm
            writeV2AtomicallyLocked(yf, mergedYtm)
            loadedYtmEvents = mergedYtm
        }
        toAddShared.size + toAddYtm.size
    }

    /** Runs [block] while holding the history lock so read-merge-replace cannot lose a concurrent append. */
    internal inline fun <T> withHistoryLock(block: () -> T): T = synchronized(lock) { block() }

    /** Replaces v2 events atomically (used for backup rollback). */
    fun replaceEvents(events: List<ListeningEvent>) = synchronized(lock) {
        val f = eventsFile ?: return@synchronized
        val yf = ytmEventsFile
        val (ytmList, sharedList) = if (yf != null) events.partition(::isYtmEvent) else (emptyList<ListeningEvent>() to events)
        writeV2AtomicallyLocked(f, sharedList)
        loadedEvents = sharedList.toList()
        if (yf != null) {
            writeV2AtomicallyLocked(yf, ytmList)
            loadedYtmEvents = ytmList.toList()
        }
    }

    fun currentProfileId(): String = synchronized(lock) {
        ownerKey() ?: "default"
    }

    fun currentYtmAccountKey(): String? = synchronized(lock) {
        ytmOwnerKey() ?: pendingYtmKey
    }

    /** The v1 history as last read, kept while the file only grows by [record]. */
    private var loaded: List<Listen>? = null
    private var loadedEvents: List<ListeningEvent>? = null
    private var loadedYtm: List<Listen>? = null
    private var loadedYtmEvents: List<ListeningEvent>? = null

    /** Returns all listens (legacy v1 + v2 events mapped cleanly for legacy screens like RecapScreen). */
    fun all(): List<Listen> = synchronized(lock) {
        val legacy = readLegacyLocked() + readYtmLegacyLocked()
        val v2 = readV2Locked() + readYtmV2Locked()
        if (v2.isEmpty()) return@synchronized legacy
        val legacyIds = legacy.map { legacyEventId(it) }.toHashSet()
        val mappedV2 = v2
            .filterNot { it.eventId in legacyIds }
            .map { e ->
                Listen(
                    atMs = e.startedAtMs,
                    key = e.trackKey,
                    title = e.title,
                    artist = e.artist,
                    album = e.album,
                    cover = e.cover,
                    playedMs = e.playedMs,
                    source = toLegacySource(e.catalog, e.delivery),
                    artists = e.artists.ifEmpty { listOf(e.artist.substringBefore(",").trim()) },
                )
            }
        legacy + mappedV2
    }

    /**
     * Returns all profile-scoped [ListeningEvent]s, optionally including lazily migrated legacy v1
     * entries without fabricating clip views, genres, 90% coverage, or catalog guesses.
     */
    fun allEvents(includeMigratedLegacy: Boolean = true): List<ListeningEvent> = synchronized(lock) {
        val v2 = readV2Locked() + readYtmV2Locked()
        if (!includeMigratedLegacy) return@synchronized v2
        val seen = v2.map { it.eventId }.toHashSet()
        val profile = ownerKey() ?: "default"
        val activeYtm = ytmOwnerKey() ?: pendingYtmKey ?: "default"
        val migrated = (readLegacyLocked() + readYtmLegacyLocked()).mapNotNull { l ->
            val id = legacyEventId(l)
            if (!seen.add(id)) return@mapNotNull null
            val migratedEvent = migrateLegacyListen(l, id, profile)
            if (isYtmListen(l)) migratedEvent.copy(serviceOwnerKey = activeYtm) else migratedEvent
        }
        migrated + v2
    }

    /** Clears active Spotify/local listening history and owner stamp without touching YTM history or owner. */
    fun clearSpotify() = synchronized(lock) {
        extractYtmFromSharedLocked()
        loaded = null
        loadedEvents = null
        file?.delete()
        eventsFile?.delete()
        owner()?.delete()
        Unit
    }

    /** Clears both Spotify/local and YTM listening history and owner stamps. */
    fun clearAll() = synchronized(lock) {
        loaded = null
        loadedEvents = null
        loadedYtm = null
        loadedYtmEvents = null
        pendingYtmKey = null
        file?.delete()
        eventsFile?.delete()
        owner()?.delete()
        ytmFile?.delete()
        ytmEventsFile?.delete()
        ytmOwner()?.delete()
        Unit
    }

    fun clear() = clearAll()

    /*
     * The history belongs to the account it was heard on, as the downloads do (OfflineAccounts): on an
     * account switch it is put aside under that account's key (`listen-history/<key>.jsonl` and
     * `listen-history/<key>.v2.jsonl`) and the next account's comes back.
     */
    private fun owner(): File? = file?.let { File(it.parentFile, "listen_history.owner") }
    private fun parked(key: String): File? = file?.let { File(it.parentFile, "listen-history/$key.jsonl") }
    private fun parkedV2(key: String): File? = file?.let { File(it.parentFile, "listen-history/$key.v2.jsonl") }
    private fun ownerKey(): String? = owner()?.takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }?.ifBlank { null }

    private fun safeKey(key: String): String =
        key.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "unknown" }

    private fun ytmOwner(): File? = ytmFile?.let { File(it.parentFile, "ytm_listen_history.owner") }
    private fun parkedYtm(key: String): File? = ytmFile?.let { File(it.parentFile, "listen-history/ytm-${safeKey(key)}.jsonl") }
    private fun parkedYtmV2(key: String): File? = ytmFile?.let { File(it.parentFile, "listen-history/ytm-${safeKey(key)}.v2.jsonl") }
    private fun ytmOwnerKey(): String? = ytmOwner()?.takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }?.ifBlank { null }

    /** [from] is put after what [to] already holds (a copy left by an earlier move that went wrong), then removed. */
    private fun moveInto(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (!to.exists() && from.renameTo(to)) return
        to.appendText(from.readText())
        from.delete()
    }

    /**
     * Moves any legacy YTM listens/events stored in the shared Spotify/local ledger out to the
     * dedicated YTM ledger without altering Spotify or local entries.
     */
    private fun extractYtmFromSharedLocked() {
        val f = file
        val yf = ytmFile
        if (f != null && yf != null && f.exists()) {
            val allLegacy = readLegacyLocked()
            val (ytmLegacy, sharedLegacy) = allLegacy.partition(::isYtmListen)
            if (ytmLegacy.isNotEmpty()) {
                yf.parentFile?.mkdirs()
                yf.appendText(ytmLegacy.joinToString("") { listenToJsonLine(it) + "\n" }, Charsets.UTF_8)
                loadedYtm = null
                if (sharedLegacy.isEmpty()) {
                    f.delete()
                } else {
                    val tmp = File(f.parentFile, "${f.name}.tmp")
                    val content = sharedLegacy.joinToString("") { listenToJsonLine(it) + "\n" }
                    tmp.writeText(content, Charsets.UTF_8)
                    if (!tmp.renameTo(f)) {
                        f.writeText(content, Charsets.UTF_8)
                        tmp.delete()
                    }
                }
                loaded = sharedLegacy
            }
        }
        val ef = eventsFile
        val yef = ytmEventsFile
        if (ef != null && yef != null && ef.exists()) {
            val allV2 = readV2Locked()
            val (ytmV2, sharedV2) = allV2.partition(::isYtmEvent)
            if (ytmV2.isNotEmpty()) {
                val existingYtm = readYtmV2Locked()
                val seen = existingYtm.map { it.eventId }.toHashSet()
                val mergedYtm = existingYtm + ytmV2.filter { seen.add(it.eventId) }
                writeV2AtomicallyLocked(yef, mergedYtm)
                loadedYtmEvents = mergedYtm
                if (sharedV2.isEmpty()) {
                    ef.delete()
                } else {
                    writeV2AtomicallyLocked(ef, sharedV2)
                }
                loadedEvents = sharedV2
            }
        }
    }

    /** Leaving the account [key] (its stamp wins): its history goes aside, the next account starts with none. */
    fun park(key: String?) = synchronized(lock) {
        val f = file ?: return@synchronized
        val ef = eventsFile
        extractYtmFromSharedLocked()
        val owner = ownerKey() ?: key ?: "unclaimed-${java.util.UUID.randomUUID()}"
        runCatching { if (f.exists()) moveInto(f, parked(owner)!!) }
        runCatching { if (ef != null && ef.exists()) moveInto(ef, parkedV2(owner)!!) }
        owner()?.delete()
        loaded = null
        loadedEvents = null
    }

    /** The account [key] is signed in: its own history is the one shown; one with no owner yet becomes its own. */
    fun claim(key: String) = synchronized(lock) {
        val f = file ?: return@synchronized
        val ef = eventsFile
        val owner = ownerKey()
        if (owner == key) return@synchronized
        runCatching {
            if (owner != null && f.exists()) moveInto(f, parked(owner)!!)
            if (owner != null && ef != null && ef.exists()) moveInto(ef, parkedV2(owner)!!)
            parked(key)?.takeIf { it.exists() }?.let { moveInto(it, f) }
            if (ef != null) parkedV2(key)?.takeIf { it.exists() }?.let { moveInto(it, ef) }
            owner()?.writeText(key)
        }
        loaded = null
        loadedEvents = null
    }

    /** The account [key] is removed from the phone: its history put aside goes with it. */
    fun forget(key: String) = synchronized(lock) {
        parked(key)?.delete()
        parkedV2(key)?.delete()
        Unit
    }

    /**
     * An uninterrupted login may keep its active pre-upgrade files while we resolve
     * the channel. Never reopen an archive by name. A mismatched owner is isolated.
     */
    fun prepareUnverifiedYtmSession(legacyKey: String?) = synchronized(lock) {
        val owner = ytmOwnerKey() ?: return@synchronized
        if (owner == legacyKey) {
            ytmOwner()?.delete()
        } else {
            parkYtm(owner)
        }
        Unit
    }

    /**
     * Parks the active YTM account's listens/events under [key] without touching Spotify or local
     * listening history.
     */
    fun parkYtm(key: String?, extractShared: Boolean = true) = synchronized(lock) {
        pendingYtmKey = null
        val yf = ytmFile ?: return@synchronized
        val yef = ytmEventsFile
        if (extractShared) extractYtmFromSharedLocked()
        val owner = ytmOwnerKey() ?: key?.trim()?.takeIf { it.isNotBlank() } ?: "unclaimed-${java.util.UUID.randomUUID()}"
        runCatching { if (yf.exists()) moveInto(yf, parkedYtm(owner)!!) }
        runCatching { if (yef != null && yef.exists()) moveInto(yef, parkedYtmV2(owner)!!) }
        ytmOwner()?.delete()
        loadedYtm = null
        loadedYtmEvents = null
    }

    /**
     * Scopes active YTM listening history under the immutable YTM account [key], parking any prior
     * YTM account's history and restoring [key]'s parked YTM history without touching Spotify/local.
     */
    fun claimYtm(key: String) = synchronized(lock) {
        claimYtmLocked(key)
    }

    private fun claimYtmLocked(key: String) {
        val clean = key.trim()
        if (clean.isBlank()) return
        val yf = ytmFile
        if (yf == null) {
            pendingYtmKey = clean
            return
        }
        pendingYtmKey = null
        val yef = ytmEventsFile
        val owner = ytmOwnerKey()
        if (owner == clean) return
        extractYtmFromSharedLocked()
        runCatching {
            if (owner != null && yf.exists()) moveInto(yf, parkedYtm(owner)!!)
            if (owner != null && yef != null && yef.exists()) moveInto(yef, parkedYtmV2(owner)!!)
            parkedYtm(clean)?.takeIf { it.exists() }?.let { moveInto(it, yf) }
            if (yef != null) parkedYtmV2(clean)?.takeIf { it.exists() }?.let { moveInto(it, yef) }
            ytmOwner()?.parentFile?.mkdirs()
            ytmOwner()?.writeText(clean)
        }
        loadedYtm = null
        loadedYtmEvents = null
    }

    /** Clears active YTM listening history and owner stamp without touching Spotify or local history. */
    fun clearYtm() = synchronized(lock) {
        pendingYtmKey = null
        extractYtmFromSharedLocked()
        loadedYtm = null
        loadedYtmEvents = null
        ytmFile?.delete()
        ytmEventsFile?.delete()
        ytmOwner()?.delete()
        Unit
    }

    /** Deletes any parked (and active, if current) YTM history for [key]. */
    fun forgetYtm(key: String) = synchronized(lock) {
        val clean = key.trim()
        if (clean.isBlank()) return@synchronized
        if (ytmOwnerKey() == clean) {
            clearYtm()
        }
        parkedYtm(clean)?.delete()
        parkedYtmV2(clean)?.delete()
        Unit
    }

    private fun readLegacyFileLocked(f: File?): List<Listen> {
        val target = f?.takeIf { it.exists() } ?: return emptyList()
        return target.readLines().mapNotNull { line ->
            runCatching {
                val o = JSONObject(line)
                val artist = o.optString("artist")
                val artists = o.optJSONArray("artists")?.let { a -> List(a.length()) { a.getString(it) } }?.filter { it.isNotBlank() }
                Listen(
                    o.getLong("at"),
                    o.getString("key"),
                    o.getString("title"),
                    artist,
                    o.optString("album"),
                    o.optString("cover"),
                    o.getLong("ms"),
                    runCatching { Source.valueOf(o.optString("src", "SPOTIFY")) }.getOrDefault(Source.SPOTIFY),
                    artists?.ifEmpty { null } ?: listOf(artist.substringBefore(",").trim()),
                )
            }.getOrNull()
        }
    }

    private fun readLegacyLocked(): List<Listen> {
        loaded?.let { return it }
        return readLegacyFileLocked(file).also { loaded = it }
    }

    private fun readYtmLegacyLocked(): List<Listen> {
        loadedYtm?.let { return it }
        return readLegacyFileLocked(ytmFile).also { loadedYtm = it }
    }

    private fun readV2FileLocked(f: File?): List<ListeningEvent> {
        val target = f?.takeIf { it.exists() } ?: return emptyList()
        val seen = HashSet<String>()
        return target.readLines().mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            runCatching { ListeningEvent.fromJson(JSONObject(line)) }.getOrNull()
                ?.takeIf { seen.add(it.eventId) }
        }
    }

    private fun readV2Locked(): List<ListeningEvent> {
        loadedEvents?.let { return it }
        return readV2FileLocked(eventsFile).also { loadedEvents = it }
    }

    private fun readYtmV2Locked(): List<ListeningEvent> {
        loadedYtmEvents?.let { return it }
        return readV2FileLocked(ytmEventsFile).also { loadedYtmEvents = it }
    }

    private fun writeV2AtomicallyLocked(target: File, events: List<ListeningEvent>) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val content = buildString {
            events.forEach { e ->
                append(e.toJson().toString())
                append('\n')
            }
        }
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun legacyEventId(l: Listen): String = "legacy:${l.atMs}:${l.key}:${l.playedMs}"

    private fun migrateLegacyListen(l: Listen, id: String, profileId: String): ListeningEvent {
        val zone = ZoneId.systemDefault()
        val zdt = Instant.ofEpochMilli(l.atMs).atZone(zone)
        // Old LOCAL and DOWNLOAD entries with "local:..." keys were ambiguous across Spotify downloads,
        // YTM streams/downloads, extensions, and local files; never guess or reassign them.
        val (catalog, delivery, offline) = when (l.source) {
            Source.SPOTIFY -> Triple(ListeningCatalog.SPOTIFY, PlaybackDelivery.ONLINE, false)
            Source.YTM -> Triple(ListeningCatalog.YTM, PlaybackDelivery.ONLINE, false)
            Source.DOWNLOAD -> when {
                l.key.startsWith("spotify:track:") -> Triple(ListeningCatalog.SPOTIFY, PlaybackDelivery.OFFLINE, true)
                l.key.startsWith("ytmusic:track:") -> Triple(ListeningCatalog.YTM, PlaybackDelivery.OFFLINE, true)
                else -> Triple(ListeningCatalog.UNKNOWN_LEGACY, PlaybackDelivery.OFFLINE, true)
            }
            Source.LOCAL -> when {
                l.key.startsWith("spotify:track:") -> Triple(ListeningCatalog.SPOTIFY, PlaybackDelivery.UNKNOWN, false)
                l.key.startsWith("ytmusic:track:") -> Triple(ListeningCatalog.YTM, PlaybackDelivery.UNKNOWN, false)
                else -> Triple(ListeningCatalog.UNKNOWN_LEGACY, PlaybackDelivery.UNKNOWN, false)
            }
        }
        return ListeningEvent(
            eventId = id,
            profileId = profileId,
            kind = EventKind.MUSIC,
            trackKey = l.key,
            title = l.title,
            artist = l.artist,
            artists = l.artists,
            album = l.album,
            cover = l.cover,
            catalog = catalog,
            delivery = delivery,
            offline = offline,
            startedAtMs = l.atMs,
            endedAtMs = l.atMs + l.playedMs,
            localDate = zdt.toLocalDate().toString(),
            startHour = zdt.hour,
            zoneId = zone.id,
            durationMs = 0L,
            playedMs = l.playedMs,
            completed90 = null,
            visibleOfficialClipMs = 0L,
            clipVisible = false,
            clipVideoType = ClipVideoType.NONE,
            entryContext = EntryContext.UNKNOWN,
            genre = "",
            genreSource = GenreSource.LEGACY_UNVERIFIED,
            liked = false,
            likedAtMs = null,
            legacy = true,
        )
    }

    internal fun toLegacySource(catalog: ListeningCatalog, delivery: PlaybackDelivery): Source = when {
        catalog == ListeningCatalog.YTM -> Source.YTM
        delivery == PlaybackDelivery.OFFLINE -> Source.DOWNLOAD
        catalog == ListeningCatalog.SPOTIFY -> Source.SPOTIFY
        else -> Source.LOCAL
    }

    data class Ranked(val name: String, val subtitle: String, val cover: String, val count: Int, val minutes: Long)

    data class Recap(
        val listens: Int,
        val minutes: Long,
        val bySource: Map<Source, Long>,
        val topTracks: List<Ranked>,
        val topArtists: List<Ranked>,
        val topAlbums: List<Ranked>,
    )

    /** One calendar week of listening: its first day (local midnight, epoch ms) and the minutes played in it. */
    data class Week(val startMs: Long, val minutes: Long)

    /** Minutes per week over the last [weeks] calendar weeks, oldest first, the current week last. */
    fun weekly(weeks: Int = 8, nowMs: Long = System.currentTimeMillis()): List<Week> = weekly(all(), weeks, nowMs)

    /**
     * Groups [listens] by calendar week (weeks start on the locale's first day, in [zone]); the
     * current, unfinished week is last. Weeks without listens count 0.
     */
    fun weekly(
        listens: List<Listen>,
        weeks: Int,
        nowMs: Long,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
        firstDayOfWeek: Int = java.util.Calendar.getInstance().firstDayOfWeek,
    ): List<Week> {
        val cal = java.util.Calendar.getInstance(zone).apply {
            this.firstDayOfWeek = firstDayOfWeek
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            while (get(java.util.Calendar.DAY_OF_WEEK) != firstDayOfWeek) add(java.util.Calendar.DAY_OF_MONTH, -1)
        }
        val starts = (0 until weeks).map { i ->
            if (i > 0) cal.add(java.util.Calendar.WEEK_OF_YEAR, -1)
            cal.timeInMillis
        }.reversed()
        val ends = starts.drop(1) + Long.MAX_VALUE
        return starts.indices.map { i ->
            val ms = listens.filter { it.atMs >= starts[i] && it.atMs < ends[i] && it.atMs <= nowMs }.sumOf { it.playedMs }
            Week(starts[i], ms / 60_000)
        }
    }

    /** Every credited artist of a listen counts it, not only the first one on the line. */
    internal fun rankArtists(list: List<Listen>): List<Ranked> = list
        .flatMap { l -> l.artists.filter { it.isNotBlank() }.map { it to l } }
        .groupBy({ it.first }, { it.second })
        .map { (name, l) -> Ranked(name, "", l.first().cover, l.size, l.sumOf { it.playedMs } / 60_000) }
        .sortedWith(compareByDescending<Ranked> { it.count }.thenByDescending { it.minutes })
        .take(10)

    /** Totals and top lists for listens since [sinceMs]. */
    fun recap(sinceMs: Long): Recap {
        val list = all().filter { it.atMs >= sinceMs }
        fun rank(group: (Listen) -> String, subtitle: (Listen) -> String) = list.groupBy(group)
            .filterKeys { it.isNotBlank() }
            .map { (name, l) -> Ranked(name, subtitle(l.first()), l.first().cover, l.size, l.sumOf { it.playedMs } / 60_000) }
            .sortedWith(compareByDescending<Ranked> { it.count }.thenByDescending { it.minutes })
            .take(10)
        return Recap(
            listens = list.size,
            minutes = list.sumOf { it.playedMs } / 60_000,
            bySource = list.groupBy { it.source }.mapValues { (_, l) -> l.sumOf { it.playedMs } / 60_000 },
            topTracks = rank({ it.title + "\u0000" + it.artist }, { it.artist }).map { it.copy(name = it.name.substringBefore('\u0000')) },
            topArtists = rankArtists(list),
            topAlbums = rank({ it.album }, { it.artist }),
        )
    }
}
