package com.music.spotui.extensions

import android.net.Uri
import app.myspoti.extensions.AudioStream
import app.myspoti.extensions.TrackInfo
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The `audio-source` hook: a list's songs play in Orpheus's own player, like downloads, from
 * where an extension says their audio is (docs/extensions/API.md §3). Each song is a
 * `myspoti-ext://track/<id>?…` item; the player's data source ([resolve]) asks the extensions
 * when it opens it, on its loading thread. A song no extension has audio for is played by Spotify.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object ExtensionAudio {
    const val SCHEME = "myspoti-ext"
    /**
     * An answer is reused for seeks and replays a while, then asked again (addresses expire): at
     * most this long, less when the extension says when it expires ([AudioStream.expiresInMs]).
     */
    private const val KEEP_MS = 10 * 60_000L

    private class Known(val stream: AudioStream, val at: Long = System.currentTimeMillis()) {
        val fresh get() = System.currentTimeMillis() - at < stream.keepMs(KEEP_MS)
    }
    private val known = ConcurrentHashMap<String, Known>()

    /** Drops every remembered answer (an extension was removed: none of them may keep playing from it). */
    fun forgetAll() {
        known.clear()
        com.music.spotui.di.YtmAudioResolver.forgetAll()
        com.music.spotui.data.offline.ExtStreamCache.evictAllExcept(emptySet())
    }

    /**
     * Drops the answers kept for every song but [playing] (the audio sources changed: the songs
     * after it are asked again, in the new order; the one playing keeps its stream for seeks).
     */
    fun forgetAllBut(playing: String?) {
        known.keys.removeIf { it != playing }
        val ytmId = playing?.removePrefix("ytm:")?.takeIf { playing.startsWith("ytm:") }
        com.music.spotui.di.YtmAudioResolver.forgetAllBut(ytmId)
        val keepKey = when {
            playing.isNullOrBlank() -> emptySet()
            ytmId != null -> setOf(com.music.spotui.data.offline.ExtStreamCache.youtubeKey(ytmId))
            else -> setOf("ext:$playing")
        }
        com.music.spotui.data.offline.ExtStreamCache.evictAllExcept(keepKey)
    }

    fun uri(s: SongsModel): Uri = Uri.Builder().scheme(SCHEME).authority("track").appendPath(s.spotifyTrackId)
        .appendQueryParameter("title", s.title).appendQueryParameter("artist", s.singer)
        .appendQueryParameter("album", s.album).appendQueryParameter("duration", s.durationMs.toString())
        .appendQueryParameter("cover", s.coverUri).build()

    private fun track(u: Uri): TrackInfo = Extensions.trackInfo(
        u.lastPathSegment.orEmpty(), u.getQueryParameter("title").orEmpty(), u.getQueryParameter("artist").orEmpty(),
        u.getQueryParameter("album").orEmpty(), u.getQueryParameter("duration")?.toLongOrNull() ?: 0, u.getQueryParameter("cover"),
    )

    /**
     * Where the sound of [t] comes from, for the player: "<extension> · FLAC · 24-bit · 96 kHz" for
     * a stream (the name in its manifest, then the quality it announced, nothing it did not say),
     * "Downloaded · <FLAC, MP3…> · <source> · <extension>" for a download; "" for the phone's own files and while
     * the stream's answer is not known yet.
     */
    /**
     * Compact quality & source label shown under the active output device in the player:
     * - Downloaded FLAC: `MC · FLAC 24/44.1` / `MC · FLAC 16/44.1`
     * - Downloaded lossy: `YM · 131 kbit/s`
     * - Extension stream: `MC · FLAC 24/44.1` / `YM · 128 kbit/s`
     */
    @Suppress("UNUSED_PARAMETER")
    fun sourceLabel(t: LocalTrack, downloaded: String): String {
        val fmt = LocalPlayer.audioFormat()
        val exoRate = fmt?.sampleRate?.takeIf { it > 0 }
        val exoBitrateKbps = fmt?.let { f ->
            (f.averageBitrate.takeIf { it > 0 } ?: f.bitrate.takeIf { it > 0 })?.div(1000)
        }
        val exoDepth = fmt?.pcmEncoding?.let { enc ->
            when (enc) {
                androidx.media3.common.C.ENCODING_PCM_16BIT -> 16
                androidx.media3.common.C.ENCODING_PCM_24BIT, androidx.media3.common.C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
                androidx.media3.common.C.ENCODING_PCM_32BIT, androidx.media3.common.C.ENCODING_PCM_FLOAT -> 32
                else -> null
            }
        }
        OfflineStore.byLocalId(t.id)?.takeIf { t.uri.scheme == "file" }?.let { o ->
            return compactDownloadedLabel(
                file = o.file,
                source = o.source,
                extName = extensionName(o.providerId) ?: o.providerId,
                bitDepth = o.bitDepth ?: exoDepth,
                sampleRateHz = o.sampleRate ?: exoRate,
                bitrateKbps = o.bitrateKbps ?: exoBitrateKbps,
                bytes = o.bytes,
                durationMs = o.durationMs,
                downloaded = downloaded,
            )
        }
        val s = when (t.uri.scheme) {
            SCHEME -> known[t.uri.lastPathSegment.orEmpty()]?.stream
            com.music.spotui.di.YtmAudioResolver.SCHEME -> com.music.spotui.di.YtmAudioResolver.streamOf(
                com.music.spotui.di.YtmAudioResolver.videoIdFromUri(t.uri),
            )
            else -> null
        } ?: return ""
        val safeSource = s.source?.takeUnless { isDisallowedOnlineSourceTag(it) }
        val providerName = safeSource?.takeIf { providerAbbr(it) != null }
            ?: extensionName(s.providerId)?.takeUnless { isDisallowedOnlineSourceTag(it) }
            ?: if (s.providerId == "ytmusic") "YouTube Music" else s.providerId?.takeUnless { isDisallowedOnlineSourceTag(it) }
        val combinedQuality = listOfNotNull(
            s.qualityLabel()?.takeIf { it.isNotBlank() },
            safeSource?.takeIf { it.isNotBlank() && it != s.qualityLabel() },
        ).joinToString(" · ")
        return compactStreamLabel(
            providerName = providerName,
            qualityLabel = combinedQuality,
            exoBitDepth = exoDepth,
            exoSampleRateHz = exoRate,
            exoBitrateKbps = exoBitrateKbps,
        )
    }

    private fun isDisallowedOnlineSourceTag(raw: String?): Boolean {
        val lower = raw?.trim()?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return "qobuz" in lower || Regex("\\bqb\\b").containsMatchIn(lower)
    }

    internal fun providerAbbr(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isBlank()) return null
        val lower = s.lowercase()
        if (isDisallowedOnlineSourceTag(lower)) return null
        return when {
            "monochrome" in lower -> "MC"
            "youtube" in lower || lower.startsWith("yt") -> "YT Music"
            "spotify" in lower -> "Spotify"
            "soundcloud" in lower -> "SC"
            "deezer" in lower -> "DZ"
            "tidal" in lower -> "TD"
            "podcast" in lower -> "POD"
            else -> {
                val words = s.split(Regex("[\\s._-]+")).filter { it.isNotBlank() && it[0].isLetter() }
                when {
                    words.size >= 2 -> words.take(3).joinToString("") { it.first().uppercaseChar().toString() }
                    else -> s.filter { it.isLetterOrDigit() }.take(3).uppercase().ifBlank { null }
                }
            }
        }
    }

    internal fun formatSampleRateKhz(sampleRateHz: Int): String =
        if (sampleRateHz % 1000 == 0) (sampleRateHz / 1000).toString()
        else "%.1f".format(java.util.Locale.ROOT, sampleRateHz / 1000.0)

    internal fun compactDownloadedLabel(
        file: String,
        source: String,
        extName: String? = null,
        bitDepth: Int? = null,
        sampleRateHz: Int? = null,
        bitrateKbps: Int? = null,
        bytes: Long = 0L,
        durationMs: Long = 0L,
        downloaded: String = "Downloaded",
    ): String {
        val ext = file.substringAfterLast('.', "").uppercase()
        val parsedDepth = bitDepth ?: Regex("(\\d{1,2})\\s*-?\\s*bit", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)?.toIntOrNull()
        val parsedRateText = sampleRateHz?.takeIf { it > 0 }?.let(::formatSampleRateKhz)
            ?: Regex("(\\d+(?:\\.\\d+)?)\\s*kHz", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)
        val parsedKbps = bitrateKbps?.takeIf { it > 0 }
            ?: Regex("(\\d{2,4})\\s*(?:kbit/s|kbps)", RegexOption.IGNORE_CASE).find(source)?.groupValues?.get(1)?.toIntOrNull()
            ?: if (ext != "FLAC" && bytes > 10_000L && durationMs > 1_000L) ((bytes * 8L) / durationMs).toInt().takeIf { it in 32..640 } else null

        val codec = when (ext) {
            "OPUS" -> "Opus"
            "MP3" -> "MP3"
            "WAV" -> "WAV"
            "M4A", "AAC" -> "AAC"
            "OGG", "VORBIS" -> "Ogg"
            else -> null
        }
        val quality = when {
            ext == "FLAC" -> when {
                parsedDepth != null && parsedRateText != null -> "FLAC $parsedDepth/$parsedRateText"
                parsedDepth != null -> "FLAC ${parsedDepth}-bit"
                parsedRateText != null -> "FLAC $parsedRateText"
                else -> "FLAC"
            }
            codec != null && parsedKbps != null -> "$codec $parsedKbps kbit/s"
            parsedKbps != null -> "$parsedKbps kbit/s"
            codec != null -> codec
            ext.isNotBlank() -> ext
            else -> ""
        }
        return listOfNotNull(downloaded.trim().ifBlank { null }, quality.ifBlank { null }).joinToString(" · ")
    }

    internal fun compactStreamLabel(
        providerName: String?,
        qualityLabel: String?,
        exoBitDepth: Int? = null,
        exoSampleRateHz: Int? = null,
        exoBitrateKbps: Int? = null,
    ): String {
        val abbr = providerAbbr(providerName)
        val raw = qualityLabel.orEmpty()
        val isFlac = raw.contains("FLAC", ignoreCase = true)
        val depth = exoDepthFromText(raw) ?: exoBitDepth
        val rateText = exoRateFromText(raw) ?: exoSampleRateHz?.takeIf { it > 0 }?.let(::formatSampleRateKhz)
        val kbps = Regex("(\\d{2,4})\\s*(?:kbit/s|kbps)", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.toIntOrNull()
            ?: exoBitrateKbps?.takeIf { it > 0 }
        val codec = Regex("\\b(OPUS|AAC|OGG|VORBIS|MP3|ALAC|WEBM)\\b", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.uppercase()
            ?.let { if (it == "WEBM") "OPUS" else it }
        val quality = when {
            isFlac -> when {
                depth != null && rateText != null -> "FLAC $depth/$rateText"
                depth != null -> "FLAC ${depth}-bit"
                else -> "FLAC"
            }
            codec != null && kbps != null -> "$codec $kbps kbit/s"
            kbps != null -> "$kbps kbit/s"
            codec != null -> codec
            raw.isNotBlank() && !isDisallowedOnlineSourceTag(raw) -> raw
            else -> ""
        }
        return listOfNotNull(abbr, quality.ifBlank { null }).joinToString(" · ")
    }

    private fun exoDepthFromText(raw: String): Int? =
        Regex("(\\d{1,2})\\s*-?\\s*bit", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.toIntOrNull()

    private fun exoRateFromText(raw: String): String? =
        Regex("(\\d+(?:\\.\\d+)?)\\s*kHz", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)

    /** The name (from its manifest) of the extension streaming [t], or null (a file, not answered yet). */
    fun streamedBy(t: LocalTrack): String? = when (t.uri.scheme) {
        SCHEME -> known[t.uri.lastPathSegment.orEmpty()]?.stream?.providerId?.let(::extensionName)
        com.music.spotui.di.YtmAudioResolver.SCHEME ->
            com.music.spotui.di.YtmAudioResolver.streamOf(com.music.spotui.di.YtmAudioResolver.videoIdFromUri(t.uri))
                ?.providerId
                ?.let(::extensionName)
        else -> null
    }

    private fun extensionName(id: String?): String? = id?.let { Extensions.registry.value.find(it)?.name }

    /** Bumped with each answer kept: the player's source line reads it to show an answer that came after the song changed. */
    val answers = androidx.compose.runtime.mutableIntStateOf(0)

    private fun keep(trackId: String, stream: AudioStream) {
        known[trackId] = Known(stream)
        answers.intValue++
        Saved.put(trackId, stream)
    }

    /**
     * The last few answers, kept on disk with when they came: an app relaunched within their life
     * ([AudioStream.keepMs]) plays the song where it was at once, without waiting for the extension
     * to start and answer again (reported: the resume after a relaunch fell back to Spotify). An
     * address refused by then is asked again ([AudioRoute.openStream]), as any expired one.
     */
    private object Saved {
        private const val PREFS = "extension_answers"
        private const val MAX = 4
        private val prefs get() = com.music.spotui.di.Graph.app.getSharedPreferences(PREFS, 0)
        @Volatile private var loaded = false

        fun put(trackId: String, s: AudioStream) {
            // A transformed file (decrypted, remuxed) is not replayed from a bare address.
            if (s.transform != null || trackId.isBlank()) return
            val json = kotlinx.serialization.json.buildJsonObject {
                put("at", kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis()))
                put("url", kotlinx.serialization.json.JsonPrimitive(s.url))
                put("headers", kotlinx.serialization.json.JsonObject(s.headers.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
                s.mimeType?.let { put("mime", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.durationMs?.let { put("duration", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.providerId?.let { put("provider", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.manifest?.let { put("manifest", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.expiresInMs?.let { put("expires", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.bitDepth?.let { put("bits", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.sampleRate?.let { put("rate", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.codec?.let { put("codec", kotlinx.serialization.json.JsonPrimitive(it)) }
                s.source?.let { put("source", kotlinx.serialization.json.JsonPrimitive(it)) }
            }.toString()
            runCatching {
                val p = prefs
                val order = p.getString("order", "").orEmpty().split(',').filter { it.isNotBlank() && it != trackId } + trackId
                val keep = order.takeLast(MAX)
                p.edit().apply {
                    order.dropLast(MAX).forEach { remove("a:$it") }
                    putString("a:$trackId", json); putString("order", keep.joinToString(","))
                }.apply()
            }
        }

        /** Puts the answers still good back in [known], once, before the first use of an answer. */
        fun load() {
            if (loaded) return
            loaded = true
            runCatching {
                val p = prefs
                for (id in p.getString("order", "").orEmpty().split(',').filter { it.isNotBlank() }) {
                    val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(p.getString("a:$id", null) ?: continue) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: continue
                    fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                    fun num(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
                    val headers = (o["headers"] as? kotlinx.serialization.json.JsonObject)?.mapValues { (it.value as kotlinx.serialization.json.JsonPrimitive).content }.orEmpty()
                    val s = AudioStream(str("url").orEmpty(), headers, str("mime"), num("duration"), str("provider"), str("manifest"),
                        num("expires"), num("bits")?.toInt(), num("rate")?.toInt(), str("codec"), str("source"))
                    val k = Known(s, num("at") ?: 0L)
                    if (k.fresh && known[id] == null) known[id] = k
                }
            }
        }
    }

    /** [stream], from the source picked for it in the player (SongPlayer.switchSource), is the song [trackId]'s audio from now on. */
    fun use(trackId: String, stream: AudioStream) = keep(trackId, stream)

    private val warming = ConcurrentHashMap.newKeySet<String>()

    /** The songs whose extension answer is still awaited after Spotify started them ([playList]). */
    private val awaited = ConcurrentHashMap.newKeySet<String>()

    /** Whether the answer for [trackId] is still awaited: Spotify plays it for now, not for want of the extensions. */
    fun awaiting(trackId: String): Boolean = trackId in awaited

    /** How long a song asked right after launch waits for the extensions to finish starting. */
    private const val START_WAIT_MS = 20_000L

    /** Asks that outlive a tap's wait (see [playList]). */
    private val late = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Taps being answered ([playList]): asking ahead waits, the extension's one thread is theirs. */
    private val picking = java.util.concurrent.atomic.AtomicInteger()

    /**
     * A page just opened: the first of its [songs] are asked ahead, and a DASH answer's index and
     * first segment fetched, so a tap starts at once. 3 songs on Wi-Fi, 1 on mobile data; none
     * offline or with the data saver on. A song asked a moment ago is not asked again.
     */
    suspend fun warm(songs: List<SongsModel>) {
        if (!Extensions.hasAudioSource() || com.music.spotui.data.DataSaver.active || !OfflineStore.isOnline(com.music.spotui.di.Graph.app)) return
        if (com.music.spotui.di.SongPlayer.activeDevice.value != null) return
        val count = if (com.music.spotui.data.DataSaver.metered) 1 else 3
        songs.asSequence()
            .filter {
                val k = com.music.spotui.data.offline.downloadKeyOf(it)
                k.isNotBlank() && !com.music.spotui.data.offline.isEpisodeKey(k) &&
                    it.playable && !OfflineStore.isDownloaded(it)
            }
            .filter { s ->
                val key = com.music.spotui.data.offline.downloadKeyOf(s)
                if (com.music.spotui.data.offline.isYtmKey(key)) {
                    com.music.spotui.di.YtmAudioResolver.streamOf(key.removePrefix(com.music.spotui.data.offline.YTM_PREFIX)) == null
                } else {
                    known[key]?.fresh != true
                }
            }
            .take(count).toList()
            .forEach { s ->
                // A tap came meanwhile: its song is asked, not these (a slow source held the tap
                // behind three asks ahead of up to 15 s each, seen with a large Liked Songs).
                if (picking.get() > 0) return
                val key = com.music.spotui.data.offline.downloadKeyOf(s)
                if (!warming.add(key)) return@forEach
                try {
                    if (com.music.spotui.data.offline.isYtmKey(key)) {
                        val vid = key.removePrefix(com.music.spotui.data.offline.YTM_PREFIX)
                        val ytmUri = com.music.spotui.di.YtmAudioResolver.uri(vid, s.title, s.singer, s.album, s.durationMs.toLong(), s.coverUri)
                        val a = withContext(Dispatchers.IO) {
                            com.music.spotui.di.YtmAudioResolver.resolveStream(ytmUri, ahead = true)
                        } ?: return@forEach
                        a.manifest?.let { m ->
                            withContext(Dispatchers.IO) {
                                runCatching { com.music.spotui.data.offline.DashLive.open(m, a.headers, com.music.spotui.data.offline.OfflineDownloader.DownloadUa).warm() }
                            }
                        }
                        return@forEach
                    }
                    val a = withContext(Dispatchers.IO) {
                        Extensions.audio(Extensions.trackInfo(key, s.title, s.singer, s.album, s.durationMs.toLong(), s.coverUri), timeoutMs = Extensions.PICK_AUDIO_MS)
                    } ?: return@forEach
                    keep(key, a)
                    a.manifest?.let { m ->
                        withContext(Dispatchers.IO) {
                            runCatching { com.music.spotui.data.offline.DashLive.open(m, a.headers, com.music.spotui.data.offline.OfflineDownloader.DownloadUa).warm() }
                        }
                    }
                } finally {
                    warming.remove(key)
                }
            }
    }

    /** The extension that gave the audio of the song with Spotify id [trackId] last, or null. */
    fun providerOf(trackId: String): String? = known[trackId]?.stream?.providerId

    /** The answer kept for the song [trackId] (what the extension announced about its audio), or null. */
    fun streamOf(trackId: String): AudioStream? = known[trackId]?.stream

    /** The quality the extension announced for the song [trackId] ("FLAC · 24-bit · 96 kHz"), or null. */
    fun qualityOf(trackId: String): String? = known[trackId]?.stream?.qualityLabel()

    /** The length the extension announced for the song [trackId]'s audio, ms, or null (none said, not answered). */
    fun announcedLengthOf(trackId: String): Long? = known[trackId]?.stream?.durationMs

    /** How the audio of the song [trackId] comes, for the diagnostic ("dash", "url audio/flac"), or null. */
    fun deliveryOf(trackId: String): String? =
        known[trackId]?.stream?.let { if (it.manifest != null) "dash" else "url ${it.mimeType ?: "untyped"}" }

    /**
     * For the player's data source: the audio of a `myspoti-ext:` item, or null. Blocks.
     * [again]: the answer kept is dropped and the extensions are asked anew (its address was refused).
     * [ahead]: asked before the song plays (the extension is told so).
     */
    fun resolve(u: Uri, again: Boolean = false, ahead: Boolean = false): AudioStream? {
        // Never revive an expiring provider URL saved by a pre-native build.
        if (!Extensions.hasAudioSource()) return null
        Saved.load()
        val key = u.lastPathSegment.orEmpty()
        if (again) {
            known.remove(key)
            // Its address was refused: the attempt says so, the new ask is an attempt of its own.
            Extensions.noteAttempt(key) { it.copy(fallback = "asked the extensions again: its address was refused (expired or gone)") }
        }
        known[key]?.takeIf { it.fresh }?.let { return it.stream }
        // The song skipped to while its ask ahead is still out: that answer is waited for rather
        // than a second ask (which cost the source a request and the song seconds); only a miss
        // ahead is asked again, as the song now plays.
        if (!again) asking[key]?.let { pending ->
            runCatching { pending.get(Extensions.AUDIO_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()?.let { return it }
        }
        val mine = java.util.concurrent.CompletableFuture<AudioStream?>()
        asking[key] = mine
        return try {
            Extensions.audioBlocking(track(u), ahead)?.also { keep(key, it) }.also { mine.complete(it) }
        } catch (t: Throwable) {
            mine.complete(null); throw t
        } finally {
            asking.remove(key, mine)
        }
    }

    /** The asks out now, by song: a second ask of the same song waits for the first. */
    private val asking = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<AudioStream?>>()

    /**
     * Plays [songs] from [picked] in the local player when an extension has the picked song's
     * audio (asked first, so a miss falls back to Spotify at once); the rest of [songs] is the
     * queue (see [AudioRoute.queue]). Downloaded songs play from their file, the picked one without
     * the extensions being asked. False: no extension
     * had it, the caller plays through Spotify. [isLatest] false once the answer came: a newer
     * song was asked for meanwhile, nothing plays (see SongPlayer.playThroughExtensions).
     * [startMs]: where in the picked song it starts (a resume).
     */
    suspend fun playList(
        songs: List<SongsModel>, picked: SongsModel, context: String, shuffle: Boolean, contextUri: String = "",
        isLatest: () -> Boolean = { true }, startMs: Long = 0L,
    ): Boolean {
        val pickedKey = com.music.spotui.data.offline.downloadKeyOf(picked)
        if (pickedKey.isBlank() || !Extensions.hasAudioSource()) return false
        // Another Spotify Connect device plays: the song goes there, played by Spotify.
        if (com.music.spotui.di.SongPlayer.activeDevice.value != null) return false
        // A song asked ahead (the next one of the queue) is not asked again: the extension would
        // take a second ask for a refused address and resolve it anew.
        // A downloaded song plays from its file whatever the extensions have: asked first, a miss (after
        // up to 13 s) sent a song marked downloaded to Spotify's stream.
        Saved.load()
        if (!OfflineStore.isDownloaded(picked)) {
            // A tap waits [Extensions.PICK_AUDIO_MS] for the extensions, then Spotify plays the song.
            // The outer bound also covers a wait in the extension's queue or for extensions still loading.
            // The ask itself goes on longer: an answer that comes after Spotify started the song is
            // kept cached for the next play or resume ([late]) instead of switching mid-song.
            picking.incrementAndGet()
            val cached = known[pickedKey]?.takeIf { it.fresh }?.stream
            // Right after a launch the extension may still be starting: its "none" then only means it
            // was not asked. It is asked again once started (reported: a resume after a relaunch went to
            // Spotify, and the song was then held there for the whole session).
            val wasStarting = Extensions.starting()
            val info = Extensions.trackInfo(pickedKey, picked.title, picked.singer, picked.album, picked.durationMs.toLong(), picked.coverUri)
            val ask = if (cached != null) null else late.async {
                Extensions.audio(info, timeoutMs = Extensions.AUDIO_MS)
                    ?: if (wasStarting && Extensions.awaitStarted(START_WAIT_MS)) Extensions.audio(info, timeoutMs = Extensions.AUDIO_MS) else null
            }
            val pickBudget = Extensions.PICK_AUDIO_MS + 1_000L
            val first = try {
                cached ?: withTimeoutOrNull(pickBudget) { ask!!.await() }
            } finally { picking.decrementAndGet() } ?: run {
                if (ask != null) {
                    app.myspoti.host.android.Logbook.log("audio: no extension audio within $pickBudget ms: Spotify plays it, the extension's answer is still awaited")
                    awaited.add(pickedKey)
                    late.launch {
                        val s = try { runCatching { ask.await() }.getOrNull() } finally { awaited.remove(pickedKey) } ?: return@launch
                        keep(pickedKey, s)
                        withContext(Dispatchers.Main) { com.music.spotui.di.SongPlayer.extensionAnsweredLate(pickedKey) }
                    }
                } else app.myspoti.host.android.Logbook.log("audio: no extension had ${picked.title}: Spotify plays it")
                return false
            }
            keep(pickedKey, first)
        }
        // A newer tap answered meanwhile: nothing to build. The queue of a list of thousands (Liked
        // Songs) is built off the main thread: built on it, it held the screen until an ANR (#.money0).
        if (!withContext(Dispatchers.Main) { isLatest() }) {
            app.myspoti.host.android.Logbook.log("audio: ${picked.title} answered after a newer pick, not played")
            return true
        }
        val (list, at) = withContext(Dispatchers.Default) { AudioRoute.queue(songs, picked) }
        val tracks = withContext(Dispatchers.Default) { list.map(::localTrack) }
        return withContext(Dispatchers.Main) {
            isLatest().also {
                if (it) LocalPlayer.play(tracks, at, shuffle = shuffle, context = context, contextUri = contextUri, startMs = startMs, continues = true)
                else app.myspoti.host.android.Logbook.log("audio: ${picked.title} answered after a newer pick, not played")
            }
        }
    }

    /** The local player's item for [s]: its file when downloaded, else asked to the extensions when it plays. */
    fun localTrack(s: SongsModel): LocalTrack {
        OfflineStore.forPlayback(s)?.let { return OfflineStore.toLocalTrack(it) }
        val ytmId = com.music.spotui.data.offline.ytmKeyOf(s)?.removePrefix(com.music.spotui.data.offline.YTM_PREFIX)
        if (!ytmId.isNullOrBlank()) {
            return LocalTrack(
                id = OfflineStore.localIdOf(com.music.spotui.data.offline.YTM_PREFIX + ytmId),
                uri = com.music.spotui.di.YtmAudioResolver.uri(ytmId, s.title, s.singer, s.album, s.durationMs.toLong(), s.coverUri),
                title = s.title,
                artist = s.singer,
                album = s.album,
                durationMs = s.durationMs.toLong(),
                artUri = Uri.parse(s.coverUri),
                speech = false,
            )
        }
        return LocalTrack(
            id = OfflineStore.localIdOf(s.spotifyTrackId), uri = uri(s), title = s.title, artist = s.singer,
            album = s.album, durationMs = s.durationMs.toLong(), artUri = Uri.parse(s.coverUri),
            speech = com.music.spotui.data.offline.episodeKeyOf(s) != null || s.url.startsWith("spotify:episode:"),
        )
    }

    /**
     * Any play of the song [trackId] (SongPlayer.playSong): [songs] when the caller has the list
     * or the song, else the song as Spotify describes it ([shown] once known), then [playList].
     * False: Spotify plays.
     */
    suspend fun route(
        trackId: String, songs: List<SongsModel>?, context: String, shuffle: Boolean, contextUri: String,
        isLatest: () -> Boolean = { true }, shown: (SongsModel) -> Unit = {}, startMs: Long = 0L,
    ): Boolean {
        val list = AudioRoute.songsFor(trackId, songs) { lookup(trackId) }
            ?: run { app.myspoti.host.android.Logbook.log("audio: $trackId not found on Spotify, the extensions are not asked"); return false }
        val picked = list.first { it.spotifyTrackId == trackId }
        if (songs?.any { it.spotifyTrackId == trackId } != true) shown(picked)
        return playList(list, picked, context, shuffle, contextUri, isLatest, startMs)
    }

    /**
     * "Play next" / "Add to queue" while the local player plays: the song joins its queue (its
     * download, else the extension's stream). False: neither has it, Spotify's queue takes it.
     */
    suspend fun enqueue(trackId: String, next: Boolean): Boolean {
        val normKey = when {
            trackId.startsWith("ytmusic:track:") -> com.music.spotui.data.offline.YTM_PREFIX + trackId.removePrefix("ytmusic:track:").substringBefore('|')
            else -> trackId
        }
        val downloaded = OfflineStore.tracks[normKey]?.takeIf { OfflineStore.isDownloaded(normKey) }?.let(OfflineStore::toLocalTrack)
        val track = downloaded ?: when {
            com.music.spotui.data.offline.isYtmKey(normKey) -> {
                val vid = normKey.removePrefix(com.music.spotui.data.offline.YTM_PREFIX)
                val info = runCatching {
                    withContext(Dispatchers.IO) { com.music.spotui.di.YtmSessionManager.metadata.track("ytmusic:track:$vid") }
                }.getOrNull()
                if (info != null) {
                    val artist = info.artists.joinToString(", ") { it.name }
                    val cover = info.album?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty()
                    val song = SongsModel(
                        id = normKey.hashCode() and 0x7fffffff,
                        title = info.name,
                        album = info.album?.name.orEmpty(),
                        singer = artist,
                        coverUri = cover,
                        url = "ytmusic:track:$vid",
                        spotifyTrackId = "",
                        durationMs = info.durationMs.toInt(),
                    )
                    localTrack(song)
                } else {
                    LocalTrack(
                        id = OfflineStore.localIdOf(normKey),
                        uri = com.music.spotui.di.YtmAudioResolver.uri(vid),
                        title = "",
                        artist = "",
                        album = "",
                        durationMs = 0L,
                        artUri = Uri.EMPTY,
                    )
                }
            }
            Extensions.hasAudioSource() -> lookup(trackId)?.let(::localTrack)
            else -> null
        }
        track ?: return false
        withContext(Dispatchers.Main) { LocalPlayer.enqueue(track, next) }
        return true
    }

    /**
     * [enqueue] for a song the caller already has (a list being queued): no look-up. Its download,
     * else the extension's stream; null when neither has it, Spotify's queue takes it then.
     */
    fun queueTrack(s: SongsModel): LocalTrack? =
        OfflineStore.forPlayback(s)?.let(OfflineStore::toLocalTrack)
            ?: if (com.music.spotui.data.offline.ytmKeyOf(s) != null || Extensions.hasAudioSource()) localTrack(s) else null

    /** The song's title, artists, album and length from Spotify, for a play that knows only its uri. */
    private suspend fun lookup(trackId: String): SongsModel? = runCatching {
        kotlinx.coroutines.withTimeout(LOOKUP_MS) {
            val api = app.myspoti.host.android.MyspotiRuntime.api
            api.ready.first { it }
            com.music.spotui.di.Graph.api.songOf(api.catalog.track("spotify:track:$trackId"))
        }
    }.getOrNull()

    private const val LOOKUP_MS = 10_000L
}
