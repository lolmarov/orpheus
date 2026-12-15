package com.music.spotui.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.ln

/**
 * Non-blocking, bounded, client-scoped ListenBrainz popularity enrichment.
 *
 * [enrich] never awaits the network: it returns immediately with cached signals only and schedules
 * at most one background enrichment pass on the provided [CoroutineScope]. Results become visible on
 * later calls. Network failures and timeouts are swallowed silently (no logs, no exceptions).
 */
internal class DjPopularity(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val currentClient: () -> ListenBrainzGatewayClient?,
) {
    private data class Key(val artist: String, val title: String, val album: String, val version: TrackVersionKind, val mbid: String?)
    private data class Entry(val signal: Double?, val expiresAtMs: Long)

    private val cache = LinkedHashMap<Key, Entry>(CACHE_MAX_ENTRIES, 0.75f, true)
    private var activeClient: ListenBrainzGatewayClient? = null
    private var pass: Job? = null

    @Synchronized
    fun enrich(candidates: List<CandidateTrack>, client: ListenBrainzGatewayClient): List<CandidateTrack> {
        if (activeClient !== client) {
            pass?.cancel()
            cache.clear()
            activeClient = client
        }
        val now = clock()
        val pending = linkedSetOf<Key>()
        val result = candidates.map { cand ->
            val key = Key(cand.artist.trim(), cand.title.trim(), cand.album.trim(), cand.versionKind, validMbid(cand.recordingMbid))
            val entry = cache[key]?.takeIf { now < it.expiresAtMs }
            if (entry == null) pending += key
            val signal = entry?.signal
            if (signal == null) cand else cand.copy(
                popularitySignal = signal,
                popularityScore = signal,
                popularitySource = PopularitySource.LISTENBRAINZ,
            )
        }
        if (pending.isNotEmpty() && pass?.isActive != true && scope.isActive) {
            pass = scope.launch {
                try {
                    withTimeoutOrNull(PASS_TIMEOUT_MS) { runPass(client, pending) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Optional enrichment must not interrupt the DJ queue.
                }
            }
        }
        return result
    }

    private suspend fun runPass(client: ListenBrainzGatewayClient, candidates: Set<Key>) {
        val batch = linkedMapOf<Key, String>()
        var lookups = 0
        for (key in candidates) {
            if (batch.size == MAX_BATCH) break
            if (key.mbid != null) {
                batch[key] = key.mbid
                continue
            }
            if (lookups >= MAX_LOOKUPS || key.artist.isEmpty() || key.title.isEmpty() || key.album.isEmpty()) continue
            if (currentClient() !== client) return
            lookups++
            when (val outcome = client.lookupRecordingOutcome(key.artist, key.title, key.album)) {
                is ListenBrainzGatewayClient.LookupOutcome.Hit -> {
                    val mbid = validMbid(outcome.match.takeIf { isAcceptedLookup(key, it) }?.recordingMbid)
                    if (mbid == null) put(client, key, null) else batch[key] = mbid
                }
                ListenBrainzGatewayClient.LookupOutcome.NotFound -> put(client, key, null)
                ListenBrainzGatewayClient.LookupOutcome.TransientError -> Unit
            }
        }
        if (batch.isEmpty() || currentClient() !== client) return
        val statsRaw = client.fetchPopularityOrNull(batch.values.distinct()) ?: return
        val stats = statsRaw.mapKeys { it.key.lowercase(Locale.ROOT) }
        for ((key, mbid) in batch) put(client, key, signalFor(stats[mbid]?.totalUserCount))
    }

    @Synchronized
    private fun put(client: ListenBrainzGatewayClient, key: Key, signal: Double?) {
        if (activeClient !== client || currentClient() !== client) return
        cache[key] = Entry(signal, clock() + if (signal == null) NEGATIVE_TTL_MS else POSITIVE_TTL_MS)
        if (cache.size > CACHE_MAX_ENTRIES) cache.remove(cache.keys.first())
    }

    private fun isAcceptedLookup(key: Key, match: RecordingLookupMatch): Boolean {
        if (!match.artistCreditName.trim().equals(key.artist, ignoreCase = true)) return false
        if (!match.recordingName.trim().equals(key.title, ignoreCase = true)) return false
        if (!match.releaseName.trim().equals(key.album, ignoreCase = true)) return false
        return DefaultCatalogGateway.inferVersionKind(match.recordingName, match.releaseName) == key.version
    }

    private fun validMbid(raw: String?): String? =
        raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { UUID_RE.matches(it) }

    private fun signalFor(users: Int?): Double? {
        if (users == null || users < MIN_USERS_FOR_SIGNAL) return null
        return (ln(1.0 + users.toDouble()) / ln(1.0 + 150.0)).coerceIn(0.25, 0.98)
    }

    companion object {
        private const val MAX_BATCH = 50
        private const val MAX_LOOKUPS = 3
        private const val CACHE_MAX_ENTRIES = 256
        private const val POSITIVE_TTL_MS = 6 * 60 * 60 * 1000L
        private const val NEGATIVE_TTL_MS = 10 * 60 * 1000L
        internal const val PASS_TIMEOUT_MS = 6_000L
        private const val MIN_USERS_FOR_SIGNAL = 5
        private val UUID_RE = Regex("^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$", RegexOption.IGNORE_CASE)
    }
}
