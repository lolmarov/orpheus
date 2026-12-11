package com.music.spotui.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.data.api.LyricTranslate
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.isLyricsAiTranslate
import com.music.spotui.data.preferences.isLyricsHumanTranslate
import com.music.spotui.di.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LyricsViewModel constructor() : ViewModel() {

    enum class TranslationError {
        FAILED,
        SAME_LANGUAGE,
        DATA_SAVER,
    }

    sealed class State {
        object Loading : State()
        data class Loaded(
            val lyrics: Lyrics,
            val showTranslation: Boolean = false,
            val translations: List<String>? = null,
            val translationLanguage: String? = null,
            val sourceLanguage: String? = null,
            val translating: Boolean = false,
            val translationChecked: Boolean = false,
            val translationRequested: Boolean = false,
            /** [translations] are the source's own (human, from the lyrics), not a machine translation. */
            val translationBySource: Boolean = false,
            val translationProvider: String? = null,
            val translationTier: LyricTranslate.TranslationTier = LyricTranslate.TranslationTier.MACHINE,
            val translationConfigKey: String? = null,
            val translationError: TranslationError? = null,
            val translationErrorSeq: Int = 0,
        ) : State()
        object NotFound : State()
    }

    companion object {
        /** How many consecutive lines one share takes (Spotify's own card takes five). */
        const val MAX_SHARED_LINES = 6

        /** Whether [source] is [target]'s language, regions apart: nothing to translate then. */
        fun sameLanguage(source: String?, target: String): Boolean =
            source?.substringBefore('-')
                ?.equals(target.substringBefore('-'), ignoreCase = true) == true
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state

    private var loadedKey: String? = null
    private var loadedTrack: LyricsApi.Track? = null
    private var earlyJob: Job? = null
    private var fetchJob: Job? = null

    init {
        // Romanizations an extension gave after the lyrics showed join the lines still shown.
        viewModelScope.launch {
            LyricsApi.romanized.collect { r ->
                val cur = _state.value as? State.Loaded ?: return@collect
                if (r != null && r.key == loadedKey && cur.lyrics == r.before) _state.value = cur.copy(lyrics = r.after)
            }
        }
    }

    // Lines picked to share (both looks): a run of consecutive lines, by index in the lyrics' lines.
    // Kept here so the song options sheet can open the same mode as a long press.
    private val _selecting = MutableStateFlow(false)
    val selecting: StateFlow<Boolean> = _selecting
    private val _picked = MutableStateFlow<IntRange?>(null)
    val picked: StateFlow<IntRange?> = _picked

    /** Enters the selection mode, on [line] when it came from a long press on one. */
    fun startSelecting(line: Int? = null) {
        _picked.value = line?.let { it..it }
        _selecting.value = true
    }

    fun stopSelecting() {
        _selecting.value = false
        _picked.value = null
    }

    /**
     * A tap on [line] while selecting: outside the run it extends it to there, on its first line
     * it drops that one, on any other it cuts the run just before it. False when the run would
     * go past [MAX_SHARED_LINES].
     */
    fun pick(line: Int): Boolean {
        val run = _picked.value
        when {
            run == null -> _picked.value = line..line
            line in run -> _picked.value = when {
                line == run.first -> if (run.first == run.last) null else (run.first + 1)..run.last
                else -> run.first..(line - 1)
            }
            else -> {
                val wider = minOf(run.first, line)..maxOf(run.last, line)
                if (wider.last - wider.first + 1 > MAX_SHARED_LINES) return false
                _picked.value = wider
            }
        }
        return true
    }

    // "Try another source": the provider being asked, and the one that had nothing (until the next try).
    private val _trying = MutableStateFlow<String?>(null)
    val trying: StateFlow<String?> = _trying
    private val _triedNothing = MutableStateFlow<String?>(null)
    val triedNothing: StateFlow<String?> = _triedNothing

    /** The providers that can be asked for [track] by hand ([loadFrom]); [LyricsApi.sourceOf] names the one shown. */
    fun sources(track: LyricsApi.Track): List<LyricsApi.Source> = LyricsApi.sources(track)

    /**
     * Shows the lyrics of [track] from the provider [sourceId] ([LyricsApi.Source.id]). The lyrics
     * shown stay until the new ones arrive; when the provider has none they stay ([triedNothing]).
     */
    fun loadFrom(track: LyricsApi.Track, sourceId: String) {
        if (_trying.value != null) return
        _trying.value = sourceId
        _triedNothing.value = null
        val key = track.key
        loadedTrack = track
        viewModelScope.launch {
            val lyrics = runCatching { LyricsApi.fetchFrom(track, sourceId) }.getOrNull()
            // A skip meanwhile: the answer is for the previous song.
            if (loadedKey == key) {
                if (lyrics == null) _triedNothing.value = sourceId
                // The cache holds the latest: romanizations that came while this answer was on its way.
                else _state.value = loadedState(LyricsApi.cached(track) ?: lyrics)
            }
            _trying.value = null
        }
    }

    fun load(track: LyricsApi.Track, force: Boolean = false) {
        val key = track.key
        if (!force && loadedKey == key && _state.value !is State.NotFound) return
        loadedKey = key
        loadedTrack = track
        earlyJob?.cancel()
        earlyJob = null
        fetchJob?.cancel()
        fetchJob = null
        stopSelecting()
        _triedNothing.value = null
        if (force) LyricsApi.forget(track)
        // Already resolved (prefetched while the track started): no loading flash. Found while an
        // extension had not answered: shown, and asked again (its answer replaces them).
        val cached = LyricsApi.cached(track)
        if (cached != null) {
            _state.value = loadedState(cached)
            if (LyricsApi.settled(track)) return
        } else if (!(force && _state.value is State.Loaded)) {
            // Read again (the setting changed): the lyrics shown stay until the new ones replace them.
            _state.value = State.Loading
        }
        // The app's own lines shown as soon as they are there (another, better early answer replaces
        // them too); the final ones replace them. Read by song: the next song's prefetch publishes in between.
        val currentEarlyJob = viewModelScope.launch {
            var shownEarly: Lyrics? = null
            LyricsApi.early.collect {
                val e = LyricsApi.earlyFor(track) ?: return@collect
                val shown = (_state.value as? State.Loaded)?.lyrics
                if (loadedKey == key && e != shown && (_state.value is State.Loading || (shown != null && shown === shownEarly))) {
                    shownEarly = e
                    _state.value = loadedState(e)
                }
            }
        }
        earlyJob = currentEarlyJob
        fetchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                // The cache holds the latest: romanizations that came while this answer was on its way.
                val lyrics = LyricsApi.fetch(track)?.let { LyricsApi.cached(track) ?: it }
                currentEarlyJob.cancel()
                withContext(Dispatchers.Main) {
                    // A skip during the fetch: don't show the previous song's lyrics.
                    if (loadedKey != key) return@withContext
                    val shown = (_state.value as? State.Loaded)?.lyrics
                    _state.value = when {
                        lyrics == null || lyrics.isEmpty -> if (shown != null) _state.value else State.NotFound
                        shown == lyrics -> _state.value
                        else -> loadedState(lyrics)
                    }
                }
            } finally {
                currentEarlyJob.cancel()
            }
        }
    }

    private fun loadedState(lyrics: com.music.spotui.data.entity.Lyrics) = State.Loaded(
        lyrics = lyrics,
        sourceLanguage = lyrics.language,
        translationChecked = lyrics.language != null,
    )

    fun toggleTranslation(
        targetLang: String,
        humanEnabled: Boolean = defaultHumanEnabled(),
        aiEnabled: Boolean = defaultAiEnabled(),
    ) {
        val cur = _state.value as? State.Loaded ?: return
        if (cur.showTranslation) {
            _state.value = cur.copy(showTranslation = false, translationError = null)
            return
        }
        val configKey = configKey(humanEnabled, aiEnabled)
        if (cur.translations != null && cur.translationLanguage == targetLang && cur.translationConfigKey == configKey) {
            _state.value = cur.copy(showTranslation = true, translationError = null)
            return
        }
        if (cur.translating) {
            _state.value = cur.copy(translationRequested = true, translationError = null)
            return
        }
        translate(cur, targetLang, showWhenDone = true, humanEnabled = humanEnabled, aiEnabled = aiEnabled)
    }

    private fun defaultHumanEnabled(): Boolean =
        if (Graph.isInitialized) isLyricsHumanTranslate(Graph.app) else true

    private fun defaultAiEnabled(): Boolean =
        if (Graph.isInitialized) isLyricsAiTranslate(Graph.app) else true

    internal fun configKey(
        humanEnabled: Boolean,
        aiEnabled: Boolean,
        aiIdentity: String? = defaultAiIdentity(aiEnabled),
    ): String = "${if (humanEnabled) 1 else 0}|${if (aiEnabled) aiIdentity.orEmpty().ifBlank { "on" } else "off"}"

    private fun defaultAiIdentity(aiEnabled: Boolean): String? {
        if (!aiEnabled || !Graph.isInitialized) return null
        return runCatching { AiConfigStore.current() }.getOrNull()
            ?.let { "${it.provider.id}:${it.modelId.trim()}" }
    }

    private fun translate(
        cur: State.Loaded,
        targetLang: String,
        showWhenDone: Boolean,
        humanEnabled: Boolean,
        aiEnabled: Boolean,
    ) {
        val track = loadedTrack
        val lines = cur.lyrics.lines.map { it.text }
        val configKey = configKey(humanEnabled, aiEnabled)
        val own = cur.lyrics.translationsFor(targetLang)
        if (own != null) {
            val missing = lines.indices.filter { own[it] == null && lines[it].isNotBlank() && lines[it].trim() != "♪" }
            if (missing.isEmpty() || com.music.spotui.data.DataSaver.active) {
                _state.value = cur.copy(
                    translating = false,
                    translationChecked = true,
                    showTranslation = showWhenDone,
                    translationRequested = false,
                    translations = lines.indices.map { own[it].orEmpty() },
                    translationLanguage = targetLang,
                    translationBySource = true,
                    translationProvider = cur.lyrics.provider,
                    translationTier = LyricTranslate.TranslationTier.SOURCE,
                    translationConfigKey = configKey,
                    translationError = null,
                )
                return
            }
        }
        _state.value = cur.copy(
            translating = true,
            translationRequested = showWhenDone,
            translationError = null,
        )
        viewModelScope.launch(Dispatchers.IO) {
            val title = track?.title.orEmpty()
            val artist = track?.artist.orEmpty()
            // The lyrics' own translation (from the source, in this language) first; fallback translators fill what it lacks.
            if (own != null) {
                val missing = lines.indices.filter { own[it] == null && lines[it].isNotBlank() && lines[it].trim() != "♪" }
                val filledRes = if (missing.isEmpty() || com.music.spotui.data.DataSaver.active) null else LyricTranslate.translateTrackLyrics(
                    lines = missing.map { lines[it] },
                    targetLang = targetLang,
                    title = title,
                    artist = artist,
                    humanEnabled = false,
                    aiEnabled = aiEnabled,
                )
                val filled: Map<Int, String> = filledRes?.lines?.let { missing.zip(it).toMap() } ?: emptyMap()
                withContext(Dispatchers.Main) {
                    val latest = _state.value as? State.Loaded ?: return@withContext
                    if (latest.lyrics != cur.lyrics) return@withContext
                    _state.value = latest.copy(
                        translating = false,
                        translationChecked = true,
                        showTranslation = latest.translationRequested,
                        translationRequested = false,
                        translations = lines.indices.map { own[it] ?: filled[it].orEmpty() },
                        translationLanguage = targetLang,
                        translationBySource = true,
                        translationProvider = cur.lyrics.provider ?: filledRes?.provider,
                        translationTier = LyricTranslate.TranslationTier.SOURCE,
                        translationConfigKey = configKey,
                        translationError = null,
                    )
                }
                return@launch
            }
            val cachedDisk = LyricTranslate.readCachedTrackTranslation(
                lines = lines,
                targetLang = targetLang,
                title = title,
                artist = artist,
                humanEnabled = humanEnabled,
                aiEnabled = aiEnabled,
            )
            if (cachedDisk != null) {
                withContext(Dispatchers.Main) {
                    val latest = _state.value as? State.Loaded ?: return@withContext
                    if (latest.lyrics != cur.lyrics) return@withContext
                    applyTranslationResult(latest, cachedDisk, targetLang, latest.translationRequested, configKey)
                }
                return@launch
            }
            if (com.music.spotui.data.DataSaver.active) {
                withContext(Dispatchers.Main) {
                    val latest = _state.value as? State.Loaded ?: return@withContext
                    if (latest.lyrics != cur.lyrics) return@withContext
                    _state.value = latest.copy(
                        translating = false,
                        translationRequested = false,
                        translationError = TranslationError.DATA_SAVER,
                        translationErrorSeq = latest.translationErrorSeq + 1,
                    )
                }
                return@launch
            }
            val result = LyricTranslate.translateTrackLyrics(
                lines = lines,
                targetLang = targetLang,
                title = title,
                artist = artist,
                humanEnabled = humanEnabled,
                aiEnabled = aiEnabled,
            )
            withContext(Dispatchers.Main) {
                val latest = _state.value as? State.Loaded ?: return@withContext
                if (latest.lyrics != cur.lyrics) return@withContext
                applyTranslationResult(latest, result, targetLang, latest.translationRequested, configKey)
            }
        }
    }

    private fun applyTranslationResult(
        latest: State.Loaded,
        result: LyricTranslate.Result?,
        targetLang: String,
        showWhenDone: Boolean,
        configKey: String,
    ) {
        if (result == null) {
            _state.value = latest.copy(
                translating = false,
                translationChecked = true,
                showTranslation = false,
                translationRequested = false,
                translationError = TranslationError.FAILED,
                translationErrorSeq = latest.translationErrorSeq + 1,
            )
            return
        }
        val lines = latest.lyrics.lines.map { it.text }
        val actuallyChanged = lines.indices.any { i ->
            val orig = lines[i].trim()
            val tr = result.lines.getOrElse(i) { "" }.trim()
            orig.isNotEmpty() && orig != "♪" && tr.isNotEmpty() && !tr.equals(orig, ignoreCase = true)
        }
        if (!actuallyChanged && sameLanguage(result.sourceLanguage, targetLang)) {
            _state.value = latest.copy(
                translating = false,
                translationChecked = true,
                showTranslation = false,
                translationRequested = false,
                sourceLanguage = result.sourceLanguage,
                translationError = TranslationError.SAME_LANGUAGE,
                translationErrorSeq = latest.translationErrorSeq + 1,
            )
            return
        }
        _state.value = latest.copy(
            translating = false,
            translationChecked = true,
            showTranslation = showWhenDone,
            translationRequested = false,
            translations = result.lines,
            translationLanguage = targetLang,
            translationBySource = false,
            sourceLanguage = result.sourceLanguage,
            translationProvider = result.provider,
            translationTier = result.tier,
            translationConfigKey = configKey,
            translationError = null,
        )
    }
}
