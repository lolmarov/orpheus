package com.music.spotui.ui.screens

import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import app.myspoti.api.best
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.local.ArtistDiscovery
import com.music.spotui.data.local.ClipRankItem
import com.music.spotui.data.local.DjDiscoveryStats
import com.music.spotui.data.local.EntryStat
import com.music.spotui.data.local.ForgottenFavorite
import com.music.spotui.data.local.GenreItem
import com.music.spotui.data.local.GenreShift
import com.music.spotui.data.local.HourStat
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningAnalytics
import com.music.spotui.data.local.ListeningHabits
import com.music.spotui.data.local.ListeningReport
import com.music.spotui.data.local.PeriodBar
import com.music.spotui.data.local.PeriodBounds
import com.music.spotui.data.local.RankedItem
import com.music.spotui.data.local.ServiceStat
import com.music.spotui.data.local.StatsPeriod
import com.music.spotui.data.local.TrackReturn
import com.music.spotui.data.local.YearTotal
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.episodeRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppSans
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

private val Background: Color get() = com.music.spotui.ui.theme.AppBackground
private val Subtle: androidx.compose.ui.graphics.Color get() = AppMuted

@Composable
private fun ScreenHeader(title: String, navController: NavController) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(8.dp, 12.dp, 16.dp, 8.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.accessibility_navigate_back),
            tint = AppText,
            modifier = Modifier.wideClickable(horizontal = 8.dp, vertical = 10.dp) { navController.popBackStack() }.size(40.dp).padding(8.dp),
        )
        Text(title, fontWeight = FontWeight.Bold, color = AppText, fontSize = 22.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun Loading() = com.music.spotui.ui.components.SkeletonList(count = 7)

@Composable
private fun SectionTitle(text: String) =
    Text(text, color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 8.dp))

/** [kind] is the Spotify uri type ("album", "show" or "episode"): the what's-new feed also carries followed podcasts. */
internal data class ReleaseTile(val id: String, val name: String, val artists: String, val cover: String, val detail: String, val kind: String = "album")

/** The page a tile opens: a show and an episode have their own pages, an album tile opens the album. */
internal fun ReleaseTile.route(): String = when (kind) {
    "show" -> showRoute(id, name)
    "episode" -> episodeRoute(id, name)
    else -> albumRoute(name, artists, id)
}

/** "New releases": what the followed artists just released, then the latest albums Spotify features. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun NewReleasesScreen(navController: NavController) {
    val followed by produceState<List<ReleaseTile>?>(null) {
        value = runCatching {
            MyspotiRuntime.api.home.whatsNew(0, 50).items.map { a ->
                ReleaseTile(a.uri.substringAfterLast(':'), a.name, a.artists.joinToString(", ") { it.name },
                    a.images.best(300)?.url.orEmpty(), listOfNotNull(a.type.lowercase().replaceFirstChar { it.uppercase() }, a.releaseDate?.take(10)).joinToString(" • "),
                    a.uri.split(':').getOrElse(1) { "album" })
            }
        }.getOrDefault(emptyList())
    }
    val latest by produceState<List<ReleaseTile>?>(null) {
        value = runCatching {
            Graph.api.newReleases().map { ReleaseTile(it.spotifyId, it.name, it.artists, it.coverUri, it.artists) }
        }.getOrDefault(emptyList())
    }
    Column(Modifier.fillMaxSize().background(Background).statusBarsPadding()) {
        ScreenHeader(stringResource(R.string.browse_new_releases), navController)
        LazyVerticalGrid(
            columns = GridCells.Fixed(com.music.spotui.ui.components.windowSize().columns(2, 200.dp)),
            contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, com.music.spotui.ui.components.bottomBarsSpace()),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            fun section(title: Int, list: List<ReleaseTile>?) {
                item(span = { GridItemSpan(2) }) { SectionTitle(stringResource(title)) }
                when {
                    list == null -> item(span = { GridItemSpan(2) }) { Loading() }
                    list.isEmpty() -> item(span = { GridItemSpan(2) }) {
                        Text(stringResource(R.string.nothing_here), color = Subtle, fontSize = 14.sp, modifier = Modifier.padding(16.dp, 4.dp))
                    }
                    else -> items(list, key = { "$title:${it.id}" }) { t ->
                        Column(Modifier.clickable { navController.navigate(t.route()) }) {
                            GlideImage(transition = CrossFade, model = t.cover, contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(6.dp)))
                            Text(t.name, color = AppText, fontSize = 13.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp, minLines = 2, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            Text(t.detail.ifBlank { t.artists }, color = AppMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            section(R.string.new_releases_followed, followed)
            section(R.string.new_releases_latest, latest)
        }
    }
}

/** "Your Episodes": saved podcast episodes, newest first, playable in place. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun EpisodesScreen(navController: NavController) {
    val episodes by produceState<List<com.music.spotui.data.entity.SongsModel>?>(null) { value = Graph.api.getSavedEpisodes() }
    var filter by remember { mutableStateOf(com.music.spotui.data.preferences.PodcastPrefs.libraryFilter()) }
    Column(Modifier.fillMaxSize().background(Background).statusBarsPadding()) {
        ScreenHeader(stringResource(R.string.your_episodes_title), navController)
        when (val list = episodes) {
            null -> Loading()
            else -> if (list.isEmpty()) Text(stringResource(R.string.your_episodes_empty), color = Subtle, fontSize = 14.sp, modifier = Modifier.padding(20.dp))
            else LazyColumn(contentPadding = PaddingValues(bottom = com.music.spotui.ui.components.bottomBarsSpace())) {
                item(key = "filter") {
                    Text(
                        text = stringResource(com.music.spotui.ui.components.episodeFilterLabel(filter)),
                        color = if (filter == com.music.spotui.data.preferences.EpisodeFilter.ALL) AppText.copy(alpha = 0.8f) else AppAccent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable {
                                filter = filter.next()
                                com.music.spotui.data.preferences.PodcastPrefs.setLibraryFilter(filter)
                            }
                            .padding(16.dp, 12.dp),
                    )
                }
                val shown = filter.apply(list) { it.played }
                if (shown.isEmpty()) item(key = "all-played") {
                    Text(stringResource(R.string.show_filter_all_played), color = Subtle, fontSize = 14.sp, modifier = Modifier.padding(20.dp))
                }
                items(shown, key = { it.url }) { e ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable {
                            SongPlayer.registerContext(list.map { it.url }, "spotify:collection:your-episodes")
                            SongPlayer.playSong(e.url)
                        }.padding(16.dp, 8.dp),
                    ) {
                        GlideImage(transition = CrossFade, model = e.coverUri, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)))
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(e.title, color = AppText, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(e.singer + " • " + formatMinutes(e.durationMs / 60_000L), color = Subtle, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            if (!e.played) {
                                Spacer(Modifier.height(4.dp))
                                com.music.spotui.ui.components.EpisodeProgressBar(e.playedPositionMs, e.durationMs, AppAccent, AppText.copy(alpha = 0.15f))
                            }
                        }
                        if (e.played) Icon(Icons.Default.Check, contentDescription = stringResource(R.string.episode_marked_played), tint = AppAccent, modifier = Modifier.padding(start = 8.dp).size(18.dp))
                    }
                }
            }
        }
    }
}

/** "New episodes": the episodes not played yet of the followed shows, newest first; a tap opens the episode. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun NewEpisodesScreen(navController: NavController) {
    val episodes by produceState<List<com.music.spotui.data.entity.SongsModel>?>(null) { value = Graph.api.getNewEpisodes() }
    Column(Modifier.fillMaxSize().background(Background).statusBarsPadding()) {
        ScreenHeader(stringResource(R.string.new_episodes_title), navController)
        when (val list = episodes) {
            null -> Loading()
            else -> if (list.isEmpty()) Text(stringResource(R.string.new_episodes_empty), color = Subtle, fontSize = 14.sp, modifier = Modifier.padding(20.dp))
            else LazyColumn(contentPadding = PaddingValues(bottom = com.music.spotui.ui.components.bottomBarsSpace())) {
                items(list, key = { it.url }) { e ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable {
                            navController.navigate(com.music.spotui.ui.navigation.episodeRoute(e.url.removePrefix("episode:"), e.title))
                        }.padding(16.dp, 8.dp),
                    ) {
                        GlideImage(transition = CrossFade, model = e.coverUri, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)))
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(e.title, color = AppText, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(e.singer + " • " + e.releaseDate.take(10), color = Subtle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun formatMinutes(min: Long) = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"

// -----------------------------------------------------------------------------
// Single-Feed Orpheus Stats (rebuilt RecapScreen — PLAN.MD §6, §7, demo.html#8)
// -----------------------------------------------------------------------------

private val StatsBg = Color(0xFF0A090E)
private val StatsSurface = Color(0xFF14121B)
private val StatsSurfaceRaised = Color(0xFF211E28)
private val StatsChipInactive = Color(0xFF1C1924)
private val StatsChipActive = Color(0xFFFBE2E8)
private val StatsChipActiveInk = Color(0xFF300D18)
private val StatsDropdownBg = Color(0xFF22202B)
private val StatsDropdownBorder = Color(0xFF3D3947)
private val StatsDividerColor = Color(0xFF302B39)
private val StatsTextPrimary = Color(0xFFFAF8FF)
private val StatsTextSecondary = Color(0xFFB6B0C1)
private val StatsTextMuted = Color(0xFF8E879E)
private val StatsCoral = Color(0xFFFF657E)
private val StatsPeach = Color(0xFFFF9B79)
private val StatsCaptionTint = Color(0xFFFFC2CB)
private val StatsBarTrack = Color(0xFF282431)
private val StatsBarFill = Color(0xFFEF7995)
private val StatsHourInactive = Color(0xFF6C607F)
private val StatsHourActive = Color(0xFFFF7992)
private val StatsCalEmpty = Color(0xFF272330)

private val StatsGenrePalette = listOf(
    Color(0xFFFF778E),
    Color(0xFFFFAD85),
    Color(0xFFBDA2FF),
    Color(0xFF68C9CE),
    Color(0xFF8EA8FF),
    Color(0xFFD795BA),
    Color(0xFFCFAF8E),
    Color(0xFF9792A4),
)

private val StatsTnumStyle = TextStyle(
    fontFamily = AppSans,
    fontFeatureSettings = "tnum",
)

internal object StatsFormatters {
    private val MONTH_GENITIVE = listOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря",
    )
    private val MONTH_SHORT = listOf(
        "янв", "фев", "мар", "апр", "мая", "июн",
        "июл", "авг", "сен", "окт", "ноя", "дек",
    )
    private val MONTH_FULL = listOf(
        "Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
        "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь",
    )
    private val MONTH_INITIAL = listOf("Я", "Ф", "М", "А", "М", "И", "И", "А", "С", "О", "Н", "Д")

    fun formatDurationRu(minutes: Long): String {
        val m = minutes.coerceAtLeast(0L)
        val hours = m / 60L
        val rem = m % 60L
        return when {
            hours > 0L && rem > 0L -> "$hours ч $rem мин"
            hours > 0L -> "$hours ч"
            else -> "$rem мин"
        }
    }

    fun formatShortDateRu(isoDate: String): String {
        val d = runCatching { LocalDate.parse(isoDate) }.getOrNull() ?: return isoDate
        return "${d.dayOfMonth} ${MONTH_SHORT[d.monthValue - 1]}"
    }

    fun weekdayShortRu(date: LocalDate): String = when (date.dayOfWeek) {
        DayOfWeek.MONDAY -> "Пн"
        DayOfWeek.TUESDAY -> "Вт"
        DayOfWeek.WEDNESDAY -> "Ср"
        DayOfWeek.THURSDAY -> "Чт"
        DayOfWeek.FRIDAY -> "Пт"
        DayOfWeek.SATURDAY -> "Сб"
        DayOfWeek.SUNDAY -> "Вс"
    }

    fun monthFullRu(month: Int): String = MONTH_FULL[(month - 1).coerceIn(0, 11)]

    /** Lowercase month name for compact actions such as "Показать за декабрь". */
    fun monthForDrillDownRu(month: Int): String = monthFullRu(month).lowercase()

    fun monthInitialRu(month: Int): String = MONTH_INITIAL[(month - 1).coerceIn(0, 11)]

    fun formatDateRangeRu(bounds: PeriodBounds, period: StatsPeriod, today: LocalDate): String = when (period) {
        is StatsPeriod.PastYear -> "Январь — декабрь ${period.year}"
        StatsPeriod.YearToDate -> "1 января — ${bounds.to.dayOfMonth} ${MONTH_GENITIVE[bounds.to.monthValue - 1]} ${bounds.to.year}"
        else -> {
            val f = bounds.from
            val t = bounds.to
            when {
                f.year != t.year -> "${f.dayOfMonth} ${MONTH_GENITIVE[f.monthValue - 1]} ${f.year} — ${t.dayOfMonth} ${MONTH_GENITIVE[t.monthValue - 1]} ${t.year}"
                f.monthValue == t.monthValue -> "${f.dayOfMonth} — ${t.dayOfMonth} ${MONTH_GENITIVE[t.monthValue - 1]}"
                else -> "${f.dayOfMonth} ${MONTH_GENITIVE[f.monthValue - 1]} — ${t.dayOfMonth} ${MONTH_GENITIVE[t.monthValue - 1]}"
            }
        }
    }

    fun formatDeltaCaptionRu(deltaPercent: Int, period: StatsPeriod, bounds: PeriodBounds): String {
        val arrow = when {
            deltaPercent > 0 -> "↑ "
            deltaPercent < 0 -> "↓ "
            else -> ""
        }
        val target = when (period) {
            StatsPeriod.Last7Days -> "прошлой неделе"
            StatsPeriod.Last28Days -> "прошлым 28 дням"
            StatsPeriod.YearToDate, is StatsPeriod.PastYear -> "тому же периоду ${bounds.previousFrom.year}"
            is StatsPeriod.CustomRange -> "прошлому периоду"
        }
        return "$arrow${abs(deltaPercent)}% к $target"
    }

    fun formatBarTick(bar: PeriodBar, period: StatsPeriod): String = when (period) {
        StatsPeriod.Last7Days -> weekdayShortRu(bar.from)
        StatsPeriod.Last28Days -> {
            val f = bar.from
            val t = bar.to
            if (f.monthValue == t.monthValue) {
                "${f.dayOfMonth}–${t.dayOfMonth} ${MONTH_SHORT[t.monthValue - 1]}"
            } else {
                "${f.dayOfMonth} ${MONTH_SHORT[f.monthValue - 1]}–${t.dayOfMonth} ${MONTH_SHORT[t.monthValue - 1]}"
            }
        }
        StatsPeriod.YearToDate, is StatsPeriod.PastYear -> monthInitialRu(bar.from.monthValue)
        is StatsPeriod.CustomRange -> "${bar.from.dayOfMonth}"
    }

    fun formatBarCaption(bar: PeriodBar, period: StatsPeriod): String {
        val prefix = when (period) {
            StatsPeriod.Last7Days -> weekdayShortRu(bar.from)
            StatsPeriod.Last28Days -> formatBarTick(bar, period)
            StatsPeriod.YearToDate, is StatsPeriod.PastYear -> monthFullRu(bar.from.monthValue)
            is StatsPeriod.CustomRange -> formatShortDateRu(bar.from.toString())
        }
        return "$prefix · ${formatDurationRu(bar.minutes)}"
    }

    fun formatHourRange(hour: Int): String {
        val h = hour.coerceIn(0, 23)
        val next = h + 1
        return "%02d:00 – %02d:00".format(h, next)
    }

    fun formatTrendComparisonLabel(period: StatsPeriod): String = when (period) {
        StatsPeriod.Last7Days -> "прошлая неделя → сейчас"
        StatsPeriod.Last28Days -> "прошлые 28 дней → сейчас"
        StatsPeriod.YearToDate, is StatsPeriod.PastYear -> "тот же период год назад → сейчас"
        is StatsPeriod.CustomRange -> "прошлый период → сейчас"
    }
}

/**
 * Single-feed Orpheus Statistics screen backed by Wave 1 [ListeningAnalytics] and [ListenHistory] v2.
 * One period controls the entire feed (7d default, 28d, YearToDate, optional PastYears archive).
 */
@Composable
fun RecapScreen(navController: NavController) {
    var selectedPeriod by remember { mutableStateOf<StatsPeriod>(StatsPeriod.Last7Days) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var resumeRevision by remember { mutableIntStateOf(0) }

    // Re-resolve the day and re-read the profile-scoped history on every resume so the feed never
    // keeps a report computed before a profile switch or a day boundary.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = LocalDate.now()
        if (now != today) today = now
        resumeRevision++
    }

    val report by produceState<ListeningReport?>(null, selectedPeriod, today, resumeRevision) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val events = ListenHistory.allEvents(includeMigratedLegacy = true)
            val profileId = ListenHistory.currentProfileId()
            ListeningAnalytics.buildReport(
                events = events,
                period = selectedPeriod,
                today = today,
                profileId = profileId,
            )
        }
    }

    val currentReport = report
    if (currentReport == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(StatsBg)
                .statusBarsPadding(),
        ) {
            StatsTopBar(onBack = { navController.popBackStack() })
            Loading()
        }
    } else {
        StatsFeedContent(
            report = currentReport,
            selectedPeriod = selectedPeriod,
            today = today,
            onSelectPeriod = { selectedPeriod = it },
            onBack = { navController.popBackStack() },
        )
    }
}

@Composable
private fun StatsTopBar(onBack: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.accessibility_navigate_back),
            tint = StatsTextPrimary,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(onClick = onBack)
                .padding(12.dp),
        )
        Text(
            text = "Профиль / Статистика",
            color = StatsTextSecondary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun StatsFeedContent(
    report: ListeningReport,
    selectedPeriod: StatsPeriod,
    today: LocalDate,
    onSelectPeriod: (StatsPeriod) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedBarIndex by remember(selectedPeriod, report.bars.size) {
        val lastActive = report.bars.indexOfLast { it.playedMs > 0L }
        mutableIntStateOf(if (lastActive >= 0) lastActive else (report.bars.lastIndex).coerceAtLeast(0))
    }
    var expandedGenres by remember(selectedPeriod) { mutableStateOf(false) }
    var openGenreName by remember(selectedPeriod) { mutableStateOf<String?>(null) }
    var topCategoryTab by remember(selectedPeriod) { mutableIntStateOf(0) }
    var expandedTopList by remember(selectedPeriod, topCategoryTab) { mutableStateOf(false) }
    var expandedClips by remember(selectedPeriod) { mutableStateOf(false) }
    var expandedDiscoveries by remember(selectedPeriod) { mutableStateOf(false) }

    val peakHourDefault = remember(report.hours) {
        report.hours.maxByOrNull { it.playedMs }?.hour ?: 21
    }
    var selectedHour by remember(selectedPeriod, peakHourDefault) { mutableIntStateOf(peakHourDefault) }

    val calendarDays = remember(report.period.from, report.period.to) {
        val count = (ChronoUnit.DAYS.between(report.period.from, report.period.to) + 1L)
            .coerceIn(1L, 366L)
            .toInt()
        List(count) { idx -> report.period.from.plusDays(idx.toLong()) }
    }
    var selectedCalendarIdx by remember(selectedPeriod, calendarDays.size) {
        mutableIntStateOf((calendarDays.lastIndex).coerceAtLeast(0))
    }

    val isEmptyPeriod = report.totalPlayedMs <= 0L && report.playCount == 0
    val visibleTrends = remember(report.genreTrends) {
        report.genreTrends.filter { it.nowPercent.roundToInt() != it.prevPercent.roundToInt() }.take(3)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(StatsBg)
            .statusBarsPadding(),
    ) {
        StatsTopBar(onBack = onBack)

        LazyColumn(
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 4.dp,
                bottom = com.music.spotui.ui.components.bottomBarsSpace() + 28.dp,
            ),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "header_and_periods") {
                Text(
                    text = "Статистика",
                    color = StatsTextPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.6).sp,
                )
                Spacer(Modifier.height(12.dp))
                StatsPeriodSelector(
                    selectedPeriod = selectedPeriod,
                    availablePastYears = report.availablePastYears,
                    onSelectPeriod = onSelectPeriod,
                )
            }

            if (isEmptyPeriod) {
                item(key = "empty_period") {
                    Spacer(Modifier.height(18.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(StatsSurface)
                            .padding(18.dp),
                    ) {
                        Text(
                            text = "За этот период данных нет.",
                            color = StatsTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Слушайте музыку в Orpheus от 30 секунд — статистика появится здесь автоматически.",
                            color = StatsTextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                        if (selectedPeriod is StatsPeriod.CustomRange) {
                            Spacer(Modifier.height(14.dp))
                            StatsDrillDownAction(
                                label = "Назад к году",
                                tag = "stats_back_to_year_action",
                                onClick = { onSelectPeriod(yearPeriodFor(report.period.from.year, today)) },
                            )
                        }
                    }
                }
                return@LazyColumn
            }

            // 1. Summary Hero (music-top.png)
            item(key = "summary_hero") {
                Spacer(Modifier.height(16.dp))
                StatsSummaryHero(
                    report = report,
                    selectedPeriod = selectedPeriod,
                    today = today,
                    selectedBarIndex = selectedBarIndex.coerceIn(0, (report.bars.lastIndex).coerceAtLeast(0)),
                    onSelectBar = { selectedBarIndex = it },
                    onSelectPeriod = onSelectPeriod,
                )
            }

            // 2. Genres (genre-detail.png) — hidden if zero verified genres exist
            if (report.hasVerifiedGenres && report.genres.isNotEmpty()) {
                item(key = "genres") {
                    StatsSectionDivider()
                    StatsGenresSection(
                        genres = report.genres,
                        totalPlayedMs = report.totalPlayedMs,
                        expandedAll = expandedGenres,
                        openGenreName = openGenreName,
                        onToggleGenre = { name ->
                            openGenreName = if (openGenreName == name) null else name
                        },
                        onToggleExpandAll = {
                            expandedGenres = !expandedGenres
                            openGenreName = null
                        },
                    )
                }
            }

            // 3. Most Played (Больше всего времени)
            item(key = "most_played") {
                StatsSectionDivider()
                StatsMostPlayedSection(
                    report = report,
                    selectedTab = topCategoryTab,
                    expanded = expandedTopList,
                    onSelectTab = {
                        topCategoryTab = it
                        expandedTopList = false
                    },
                    onToggleExpand = { expandedTopList = !expandedTopList },
                )
            }

            // 4. Most Watched Clips (Чаще всего смотрели, clips.png) — right after music tops
            if (report.topClips.isNotEmpty()) {
                item(key = "most_watched_clips") {
                    StatsSectionDivider()
                    StatsClipsSection(
                        clips = report.topClips,
                        totalClipMinutes = report.totalClipMinutes,
                        expanded = expandedClips,
                        onToggleExpand = { expandedClips = !expandedClips },
                    )
                }
            }

            // 5. Dynamic Insights: Taste Evolution (Как менялся вкус)
            if (visibleTrends.isNotEmpty()) {
                item(key = "taste_evolution") {
                    StatsSectionDivider()
                    StatsTasteEvolutionSection(
                        trends = visibleTrends,
                        period = selectedPeriod,
                    )
                }
            }

            // 6. New Artists (Новые для вас артисты, stats-new.png)
            if (report.discoveries.isNotEmpty()) {
                item(key = "discoveries") {
                    StatsSectionDivider()
                    StatsDiscoveriesSection(
                        discoveries = report.discoveries,
                        expanded = expandedDiscoveries,
                        onToggleExpand = { expandedDiscoveries = !expandedDiscoveries },
                    )
                }
            }

            // 7. AI DJ Discoveries (Находки ИИ DJ, stats-new.png)
            if (report.djDiscoveries.newTracks > 0) {
                item(key = "dj_discoveries") {
                    StatsSectionDivider()
                    StatsDjDiscoveriesSection(report.djDiscoveries)
                }
            }

            // 8. Frequent Returns (Снова часто слушаете, stats-new.png)
            if (report.returns.isNotEmpty()) {
                item(key = "returns") {
                    StatsSectionDivider()
                    StatsReturnsSection(report.returns)
                }
            }

            // 9. Forgotten Favorites (Забытые любимые)
            if (report.forgottenFavorites.isNotEmpty()) {
                item(key = "forgotten_favorites") {
                    StatsSectionDivider()
                    StatsForgottenFavoritesSection(report.forgottenFavorites)
                }
            }

            // 10. Calendar Heatmap + Scrubber (Календарь)
            item(key = "calendar") {
                StatsSectionDivider()
                StatsCalendarSection(
                    days = calendarDays,
                    dailyMinutes = report.dailyMinutes,
                    isAnnual = report.period.isAnnual,
                    selectedIndex = selectedCalendarIdx.coerceIn(0, (calendarDays.lastIndex).coerceAtLeast(0)),
                    onSelectIndex = { selectedCalendarIdx = it },
                )
            }

            // 11. Time of Day (Когда слушаете, stats-plays.png)
            item(key = "time_of_day") {
                StatsSectionDivider()
                StatsHoursSection(
                    hours = report.hours,
                    selectedHour = selectedHour.coerceIn(0, 23),
                    onSelectHour = { selectedHour = it },
                )
            }

            // 12. Habits (Привычки, stats-plays.png)
            item(key = "habits") {
                Spacer(Modifier.height(10.dp))
                StatsHabitsSection(report.habits)
            }

            // 13. Launch Sources + Services + Offline (Откуда запускали музыку + Сервисы)
            if (report.entries.isNotEmpty() || report.services.isNotEmpty()) {
                item(key = "sources_and_services") {
                    StatsSectionDivider()
                    StatsSourcesAndServicesSection(
                        entries = report.entries,
                        services = report.services,
                        totalPlayedMs = report.totalPlayedMs,
                        offlineMinutes = report.offlineMinutes,
                    )
                }
            }

            // Footer honesty note
            item(key = "footer_note") {
                Spacer(Modifier.height(20.dp))
                Text(
                    text = "Время музыки включает клипы. Просмотры считаем только при видимом видео.",
                    color = StatsTextMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}

@Composable
private fun StatsSectionDivider() {
    Spacer(Modifier.height(20.dp))
    HorizontalDivider(color = StatsDividerColor, thickness = 1.dp)
    Spacer(Modifier.height(18.dp))
}

@Composable
private fun StatsSectionHeading(title: String, subtitle: String? = null) {
    Text(
        text = title,
        color = StatsTextPrimary,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    )
    if (!subtitle.isNullOrBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            color = StatsTextSecondary,
            fontSize = 12.5.sp,
            style = StatsTnumStyle,
        )
    }
}

@Composable
private fun StatsPeriodSelector(
    selectedPeriod: StatsPeriod,
    availablePastYears: List<YearTotal>,
    onSelectPeriod: (StatsPeriod) -> Unit,
) {
    var archiveMenuOpen by remember { mutableStateOf(false) }
    val hasPastYears = availablePastYears.isNotEmpty()
    val archiveLabel = if (selectedPeriod is StatsPeriod.PastYear) "${selectedPeriod.year} ⌄" else "Прошлые годы"

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val narrowGrid = hasPastYears && (maxWidth < 310.dp || fontScale >= 1.2f)
        val compactRow = !narrowGrid && hasPastYears && maxWidth < 355.dp
        val pillHorizontalPad = when {
            narrowGrid -> 10.dp
            compactRow -> 4.dp
            else -> 8.dp
        }
        val pillFontSize = when {
            narrowGrid -> 12.5.sp
            compactRow -> 11.5.sp
            else -> 12.sp
        }

        @Composable
        fun PeriodPill(
            label: String,
            selected: Boolean,
            modifier: Modifier = Modifier,
            onClick: () -> Unit,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(if (selected) StatsChipActive else StatsChipInactive)
                    .selectable(selected = selected, role = Role.Tab, onClick = onClick)
                    .padding(horizontal = pillHorizontalPad, vertical = 10.dp),
            ) {
                Text(
                    text = label,
                    color = if (selected) StatsChipActiveInk else StatsTextPrimary,
                    fontSize = pillFontSize,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = StatsTnumStyle,
                )
            }
        }

        @Composable
        fun ArchiveButton(modifier: Modifier = Modifier) {
            Box(modifier = modifier) {
                PeriodPill(
                    label = archiveLabel,
                    selected = selectedPeriod is StatsPeriod.PastYear,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { archiveMenuOpen = !archiveMenuOpen },
                )
                DropdownMenu(
                    expanded = archiveMenuOpen,
                    onDismissRequest = { archiveMenuOpen = false },
                    containerColor = StatsDropdownBg,
                    shape = RoundedCornerShape(17.dp),
                    border = BorderStroke(1.dp, StatsDropdownBorder),
                    modifier = Modifier.widthIn(min = 216.dp),
                ) {
                    availablePastYears.forEachIndexed { idx, yearItem ->
                        val isYearSelected = selectedPeriod is StatsPeriod.PastYear && selectedPeriod.year == yearItem.year
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = yearItem.year.toString(),
                                        color = if (isYearSelected) StatsCoral else StatsTextPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = StatsTnumStyle,
                                    )
                                    Spacer(Modifier.width(16.dp))
                                    Text(
                                        text = StatsFormatters.formatDurationRu(yearItem.minutes),
                                        color = StatsTextSecondary,
                                        fontSize = 13.sp,
                                        style = StatsTnumStyle,
                                    )
                                }
                            },
                            onClick = {
                                archiveMenuOpen = false
                                onSelectPeriod(StatsPeriod.PastYear(yearItem.year))
                            },
                        )
                        if (idx < availablePastYears.lastIndex) {
                            HorizontalDivider(
                                color = StatsDividerColor,
                                thickness = 0.8.dp,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    }
                }
            }
        }

        if (narrowGrid) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    PeriodPill(
                        label = "7 дней",
                        selected = selectedPeriod == StatsPeriod.Last7Days,
                        modifier = Modifier.weight(1f),
                        onClick = { archiveMenuOpen = false; onSelectPeriod(StatsPeriod.Last7Days) },
                    )
                    PeriodPill(
                        label = "28 дней",
                        selected = selectedPeriod == StatsPeriod.Last28Days,
                        modifier = Modifier.weight(1f),
                        onClick = { archiveMenuOpen = false; onSelectPeriod(StatsPeriod.Last28Days) },
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    PeriodPill(
                        label = "За этот год",
                        selected = selectedPeriod == StatsPeriod.YearToDate,
                        modifier = Modifier.weight(1f),
                        onClick = { archiveMenuOpen = false; onSelectPeriod(StatsPeriod.YearToDate) },
                    )
                    ArchiveButton(modifier = Modifier.weight(1f))
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compactRow) 4.dp else 5.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                PeriodPill(
                    label = "7 дней",
                    selected = selectedPeriod == StatsPeriod.Last7Days,
                    modifier = Modifier.weight(if (hasPastYears) 0.74f else 0.9f),
                    onClick = { archiveMenuOpen = false; onSelectPeriod(StatsPeriod.Last7Days) },
                )
                PeriodPill(
                    label = "28 дней",
                    selected = selectedPeriod == StatsPeriod.Last28Days,
                    modifier = Modifier.weight(if (hasPastYears) 0.84f else 1.0f),
                    onClick = { archiveMenuOpen = false; onSelectPeriod(StatsPeriod.Last28Days) },
                )
                PeriodPill(
                    label = "За этот год",
                    selected = selectedPeriod == StatsPeriod.YearToDate,
                    modifier = Modifier.weight(if (hasPastYears) 1.12f else 1.25f),
                    onClick = { archiveMenuOpen = false; onSelectPeriod(StatsPeriod.YearToDate) },
                )
                if (hasPastYears) {
                    ArchiveButton(modifier = Modifier.weight(1.36f))
                }
            }
        }
    }
}

/** The annual period a drilled month belongs to: the live year or its archive entry. */
private fun yearPeriodFor(year: Int, today: LocalDate): StatsPeriod =
    if (year == today.year) StatsPeriod.YearToDate else StatsPeriod.PastYear(year)

@Composable
private fun StatsSummaryHero(    report: ListeningReport,
    selectedPeriod: StatsPeriod,
    today: LocalDate,
    selectedBarIndex: Int,
    onSelectBar: (Int) -> Unit,
    onSelectPeriod: (StatsPeriod) -> Unit = {},
) {
    Text(
        text = "Музыка · ${StatsFormatters.formatDateRangeRu(report.period, selectedPeriod, today)}",
        color = StatsTextSecondary,
        fontSize = 13.sp,
        style = StatsTnumStyle,
    )
    Spacer(Modifier.height(2.dp))
    Text(
        text = StatsFormatters.formatDurationRu(report.totalMinutes),
        color = StatsTextPrimary,
        fontSize = 35.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-1.2).sp,
        lineHeight = 42.sp,
        style = StatsTnumStyle,
    )

    val delta = report.deltaPercent
    if (delta != null && report.previousPeriodPlayedMs > 0L) {
        Spacer(Modifier.height(2.dp))
        Text(
            text = StatsFormatters.formatDeltaCaptionRu(delta, selectedPeriod, report.period),
            color = StatsTextSecondary,
            fontSize = 12.5.sp,
            style = StatsTnumStyle,
        )
    }

    if (report.bars.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        val maxBarMs = report.bars.maxOf { it.playedMs }.coerceAtLeast(1L)
        val isAnnual = selectedPeriod is StatsPeriod.YearToDate || selectedPeriod is StatsPeriod.PastYear
        val activeBrush = Brush.verticalGradient(listOf(StatsPeach, StatsCoral))
        val inactiveBrush = Brush.verticalGradient(
            listOf(Color(0x8CFF8699), Color(0x8CBC395F)),
        )

        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(if (isAnnual) 3.dp else 6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(142.dp)
                .testTag("stats_column_plot")
                .pointerInput(report.bars.size) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val count = report.bars.size
                        if (count > 0 && size.width > 0) {
                            val idx = ((change.position.x / size.width.toFloat()) * count)
                                .toInt()
                                .coerceIn(0, count - 1)
                            onSelectBar(idx)
                        }
                    }
                },
        ) {
            report.bars.forEachIndexed { idx, bar ->
                val isSelected = idx == selectedBarIndex
                val frac = (bar.playedMs.toFloat() / maxBarMs.toFloat()).coerceIn(0f, 1f)
                val barHeight = (frac * 102f).coerceAtLeast(if (bar.playedMs > 0L) 6f else 2f).dp
                val tick = StatsFormatters.formatBarTick(bar, selectedPeriod)
                val a11yCaption = StatsFormatters.formatBarCaption(bar, selectedPeriod)

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = { onSelectBar(idx) },
                        )
                        .semantics { contentDescription = a11yCaption },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (isAnnual) 0.68f else 0.76f)
                            .height(barHeight)
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (isSelected) activeBrush else inactiveBrush),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = tick,
                        color = if (isSelected) StatsTextPrimary else StatsTextSecondary,
                        fontSize = if (selectedPeriod == StatsPeriod.Last28Days) 11.sp else 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = StatsTnumStyle,
                    )
                }
            }
        }

        val activeBar = report.bars.getOrNull(selectedBarIndex)
        if (activeBar != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = StatsFormatters.formatBarCaption(activeBar, selectedPeriod),
                color = StatsCaptionTint,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                style = StatsTnumStyle,
                modifier = Modifier.testTag("stats_active_bar_caption"),
            )

            // Annual months drill into the exact month; a drilled range can climb back to its year.
            // Months without data stay non-clickable so the drill-down never lands on an empty feed.
            if (isAnnual && activeBar.playedMs > 0L) {
                Spacer(Modifier.height(8.dp))
                StatsDrillDownAction(
                    label = "Показать за ${StatsFormatters.monthForDrillDownRu(activeBar.from.monthValue)}",
                    tag = "stats_drill_month_action",
                    onClick = { onSelectPeriod(StatsPeriod.CustomRange(activeBar.from, activeBar.to)) },
                )
            } else if (selectedPeriod is StatsPeriod.CustomRange) {
                Spacer(Modifier.height(8.dp))
                StatsDrillDownAction(
                    label = "Назад к году",
                    tag = "stats_back_to_year_action",
                    onClick = {
                        onSelectPeriod(yearPeriodFor(report.period.from.year, today))
                    },
                )
            }

            // For 28-day weekly bars, also show a clean 7-day breakdown for the selected week.
            if (selectedPeriod == StatsPeriod.Last28Days) {
                Spacer(Modifier.height(8.dp))
                val weekDays = remember(activeBar.from, activeBar.to) {
                    val out = ArrayList<LocalDate>(7)
                    var cur = activeBar.from
                    while (!cur.isAfter(activeBar.to)) {
                        out += cur
                        cur = cur.plusDays(1)
                    }
                    out
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(StatsSurface)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    weekDays.forEach { d ->
                        val mins = report.dailyMinutes[d.toString()] ?: 0L
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = StatsFormatters.weekdayShortRu(d),
                                color = StatsTextMuted,
                                fontSize = 10.5.sp,
                            )
                            Text(
                                text = if (mins > 0L) "${mins}м" else "—",
                                color = if (mins > 0L) StatsTextPrimary else StatsTextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = StatsTnumStyle,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        StatsSummaryNumber(value = report.playCount.toString(), label = "прослушиваний")
        StatsSummaryNumber(value = report.uniqueArtists.toString(), label = "артистов")
        StatsSummaryNumber(value = report.uniqueTracks.toString(), label = "треков")
    }
}

@Composable
private fun StatsDrillDownAction(
    label: String,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(StatsChipInactive)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag(tag),
    ) {
        Text(
            text = label,
            color = StatsCoral,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = StatsTnumStyle,
        )
    }
}

@Composable
private fun StatsSummaryNumber(value: String, label: String) {
    Column {
        Text(
            text = value,
            color = StatsTextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            style = StatsTnumStyle,
        )
        Text(
            text = label,
            color = StatsTextSecondary,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun StatsGenresSection(
    genres: List<GenreItem>,
    totalPlayedMs: Long,
    expandedAll: Boolean,
    openGenreName: String?,
    onToggleGenre: (String) -> Unit,
    onToggleExpandAll: () -> Unit,
) {
    StatsSectionHeading("Жанры")
    Spacer(Modifier.height(12.dp))

    // Horizontal proportional spectrum bar
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(4.dp)),
    ) {
        genres.forEachIndexed { idx, g ->
            val weight = g.playedMs.coerceAtLeast(1L).toFloat()
            Box(
                modifier = Modifier
                    .weight(weight)
                    .fillMaxHeight()
                    .background(StatsGenrePalette[idx % StatsGenrePalette.size]),
            )
        }
    }

    Spacer(Modifier.height(10.dp))
    val visibleGenres = if (expandedAll) genres else genres.take(3)
    visibleGenres.forEachIndexed { idx, genre ->
        val color = StatsGenrePalette[idx % StatsGenrePalette.size]
        val isOpen = openGenreName == genre.name
        val pct = if (totalPlayedMs > 0L) ((genre.playedMs * 100.0) / totalPlayedMs).roundToInt() else 0

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onToggleGenre(genre.name) }
                .padding(vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = genre.name,
                color = StatsTextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = StatsFormatters.formatDurationRu(genre.minutes),
                color = StatsTextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false,
                style = StatsTnumStyle,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "$pct%",
                color = StatsTextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                style = StatsTnumStyle,
                modifier = Modifier.widthIn(min = 38.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (isOpen) "−" else "+",
                color = StatsCoral,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.widthIn(min = 18.dp),
            )
        }

        if (isOpen && genre.tracks.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, bottom = 8.dp)
                    .testTag("stats_genre_tracks_${genre.name}"),
            ) {
                HorizontalDivider(color = Color(0xFF282531), thickness = 1.dp)
                genre.tracks.take(10).forEach { track ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = track.name,
                                color = StatsTextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (track.subtitle.isNotBlank()) {
                                Text(
                                    text = track.subtitle,
                                    color = StatsTextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Text(
                            text = StatsFormatters.formatDurationRu(track.minutes),
                            color = StatsTextSecondary,
                            fontSize = 12.sp,
                            style = StatsTnumStyle,
                        )
                    }
                }
                HorizontalDivider(color = Color(0xFF282531), thickness = 1.dp)
            }
        }
    }

    if (genres.size > 3) {
        StatsMoreButton(
            label = if (expandedAll) "Свернуть" else "Все жанры · ${genres.size}",
            onClick = onToggleExpandAll,
        )
    }
}

@Composable
private fun StatsMostPlayedSection(
    report: ListeningReport,
    selectedTab: Int,
    expanded: Boolean,
    onSelectTab: (Int) -> Unit,
    onToggleExpand: () -> Unit,
) {
    StatsSectionHeading("Больше всего времени")
    Spacer(Modifier.height(10.dp))

    val tabs = listOf("Треки", "Артисты", "Альбомы")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tabs.forEachIndexed { idx, label ->
            val selected = idx == selectedTab
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(if (selected) StatsChipActive else StatsChipInactive)
                    .selectable(selected = selected, role = Role.Tab, onClick = { onSelectTab(idx) })
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = label,
                    color = if (selected) StatsChipActiveInk else StatsTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                )
            }
        }
    }

    val list: List<RankedItem> = when (selectedTab) {
        1 -> report.topArtists
        2 -> report.topAlbums
        else -> report.topTracks
    }

    Spacer(Modifier.height(8.dp))
    val limit = if (expanded) 10 else 3
    list.take(limit).forEachIndexed { idx, item ->
        val subtitle = if (selectedTab == 1) {
            "Прослушиваний · ${item.count}"
        } else {
            item.subtitle
        }
        StatsRankedRow(
            rank = idx + 1,
            cover = item.cover,
            title = item.name,
            subtitle = subtitle,
            trailingTop = StatsFormatters.formatDurationRu(item.minutes),
            trailingBottom = if (selectedTab == 1) null else "${item.count} ×",
        )
    }

    if (list.size > 3) {
        val topN = list.size.coerceAtMost(10)
        StatsMoreButton(
            label = if (expanded) "Свернуть" else "Показать топ-$topN",
            onClick = onToggleExpand,
        )
    }
}

@Composable
private fun StatsClipsSection(
    clips: List<ClipRankItem>,
    totalClipMinutes: Long,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    StatsSectionHeading(
        title = "Чаще всего смотрели",
        subtitle = "Клипы · ${StatsFormatters.formatDurationRu(totalClipMinutes)} из общего времени музыки.",
    )
    Spacer(Modifier.height(8.dp))

    val limit = if (expanded) 10 else 3
    clips.take(limit).forEachIndexed { idx, clip ->
        StatsRankedRow(
            rank = idx + 1,
            cover = clip.cover,
            title = clip.title,
            subtitle = clip.artist,
            trailingTop = "${clip.count} ×",
            trailingBottom = StatsFormatters.formatDurationRu(clip.minutes),
        )
    }

    if (clips.size > 3) {
        StatsMoreButton(
            label = if (expanded) "Свернуть" else "Все клипы · ${clips.size}",
            onClick = onToggleExpand,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun StatsRankedRow(
    rank: Int?,
    cover: String,
    title: String,
    subtitle: String,
    trailingTop: String,
    trailingBottom: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(vertical = 6.dp),
    ) {
        if (rank != null) {
            Text(
                text = rank.toString(),
                color = StatsTextSecondary,
                fontSize = 12.5.sp,
                style = StatsTnumStyle,
                modifier = Modifier.width(20.dp),
            )
        }
        if (cover.isNotBlank()) {
            GlideImage(
                transition = CrossFade,
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(StatsSurfaceRaised),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(StatsSurfaceRaised, Color(0xFF332238)),
                        ),
                    ),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = title,
                color = StatsTextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = StatsTextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = StatsTnumStyle,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = trailingTop,
                color = StatsTextSecondary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                style = StatsTnumStyle,
            )
            if (!trailingBottom.isNullOrBlank()) {
                Text(
                    text = trailingBottom,
                    color = StatsTextMuted,
                    fontSize = 11.5.sp,
                    style = StatsTnumStyle,
                )
            }
        }
    }
}

@Composable
private fun StatsTasteEvolutionSection(
    trends: List<GenreShift>,
    period: StatsPeriod,
) {
    StatsSectionHeading(
        title = "Как менялся вкус",
        subtitle = "Доля времени · ${StatsFormatters.formatTrendComparisonLabel(period)}",
    )
    Spacer(Modifier.height(8.dp))
    trends.forEach { shift ->
        StatsHabitRow(
            label = shift.genre,
            value = "${shift.prevPercent.roundToInt()}% → ${shift.nowPercent.roundToInt()}%",
        )
    }
}

@Composable
private fun StatsDiscoveriesSection(
    discoveries: List<ArtistDiscovery>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    StatsSectionHeading(
        title = "Новые для вас артисты",
        subtitle = "Первое прослушивание за всю историю Orpheus",
    )
    Spacer(Modifier.height(8.dp))
    val visible = if (expanded) discoveries else discoveries.take(3)
    visible.forEach { d ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = d.artist,
                    color = StatsTextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text(
                    text = StatsFormatters.formatShortDateRu(d.firstDay),
                    color = StatsTextSecondary,
                    fontSize = 12.sp,
                    style = StatsTnumStyle,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = "Первый трек · ${d.firstTrackTitle} · ${d.entryContext.label}",
                color = StatsTextSecondary,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (discoveries.size > 3) {
        StatsMoreButton(
            label = if (expanded) "Свернуть" else "Все артисты · ${discoveries.size}",
            onClick = onToggleExpand,
        )
    }
}

@Composable
private fun StatsDjDiscoveriesSection(dj: DjDiscoveryStats) {
    StatsSectionHeading("Находки ИИ DJ")
    Spacer(Modifier.height(6.dp))
    StatsHabitRow("Впервые услышали через DJ", dj.newTracks.toString())
    StatsHabitRow("Добавили в любимые", dj.liked.toString())
    StatsHabitRow("Слушали в разные дни", dj.backOnAnotherDay.toString())
}

@Composable
private fun StatsReturnsSection(returns: List<TrackReturn>) {
    StatsSectionHeading(
        title = "Снова часто слушаете",
        subtitle = "От трёх прослушиваний за неделю после долгой паузы",
    )
    Spacer(Modifier.height(8.dp))
    returns.take(3).forEach { r ->
        StatsRankedRow(
            rank = null,
            cover = "",
            title = r.title,
            subtitle = "${r.artist} · Пауза ${r.gapDays} дн.",
            trailingTop = "${r.count} ×",
            trailingBottom = "за ${r.distinctDays} дн.",
        )
    }
}

@Composable
private fun StatsForgottenFavoritesSection(forgotten: List<ForgottenFavorite>) {
    StatsSectionHeading("Забытые любимые")
    Spacer(Modifier.height(8.dp))
    forgotten.take(3).forEach { f ->
        StatsRankedRow(
            rank = null,
            cover = "",
            title = f.title,
            subtitle = "${f.artist} · Последний раз ${StatsFormatters.formatShortDateRu(f.lastPlayedDate)}",
            trailingTop = "",
        )
    }
}

@Composable
private fun StatsCalendarSection(
    days: List<LocalDate>,
    dailyMinutes: Map<String, Long>,
    isAnnual: Boolean,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
) {
    StatsSectionHeading("Календарь")
    Spacer(Modifier.height(12.dp))

    if (days.isEmpty()) return
    val maxDayMin = days.maxOf { dailyMinutes[it.toString()] ?: 0L }.coerceAtLeast(1L)
    val startOffset = (days.first().dayOfWeek.value - 1).coerceIn(0, 6) // Mon = 0..Sun = 6

    if (isAnnual) {
        // Compact week-column heatmap (7 rows x N weeks), matching stats-year.png
        val totalSlots = startOffset + days.size
        val weekCols = ((totalSlots + 6) / 7).coerceAtLeast(1)
        Row(
            horizontalArrangement = Arrangement.spacedBy(1.5.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            for (col in 0 until weekCols) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(1.5.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    for (row in 0 until 7) {
                        val slot = col * 7 + row
                        val dayIdx = slot - startOffset
                        if (dayIdx !in days.indices) {
                            Box(modifier = Modifier.fillMaxWidth().height(9.dp))
                        } else {
                            val d = days[dayIdx]
                            val mins = dailyMinutes[d.toString()] ?: 0L
                            val isSel = dayIdx == selectedIndex
                            val bg = if (mins > 0L) {
                                Color(0xFFFF7591).copy(alpha = (0.22f + 0.78f * (mins.toFloat() / maxDayMin.toFloat())).coerceIn(0.22f, 1f))
                            } else {
                                StatsCalEmpty
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(9.dp)
                                    .clip(RoundedCornerShape(1.5.dp))
                                    .background(bg)
                                    .then(
                                        if (isSel) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(1.5.dp))
                                        else Modifier,
                                    )
                                    .clickable { onSelectIndex(dayIdx) },
                            )
                        }
                    }
                }
            }
        }
    } else {
        // 7-column weekly rows for 7d and 28d periods, matching stats.png
        val totalSlots = startOffset + days.size
        val rows = ((totalSlots + 6) / 7).coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in 0 until rows) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    for (col in 0 until 7) {
                        val slot = row * 7 + col
                        val dayIdx = slot - startOffset
                        if (dayIdx !in days.indices) {
                            Box(modifier = Modifier.weight(1f).height(20.dp))
                        } else {
                            val d = days[dayIdx]
                            val mins = dailyMinutes[d.toString()] ?: 0L
                            val isSel = dayIdx == selectedIndex
                            val bg = if (mins > 0L) {
                                Color(0xFFFF7591).copy(alpha = (0.22f + 0.78f * (mins.toFloat() / maxDayMin.toFloat())).coerceIn(0.22f, 1f))
                            } else {
                                StatsCalEmpty
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(20.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(bg)
                                    .then(
                                        if (isSel) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(4.dp))
                                        else Modifier,
                                    )
                                    .clickable { onSelectIndex(dayIdx) },
                            )
                        }
                    }
                }
            }
        }
    }

    val selectedDay = days[selectedIndex.coerceIn(0, days.lastIndex)]
    val selectedMins = dailyMinutes[selectedDay.toString()] ?: 0L
    val caption = "${StatsFormatters.formatShortDateRu(selectedDay.toString())} · ${StatsFormatters.formatDurationRu(selectedMins)}"

    if (days.size > 1) {
        Spacer(Modifier.height(6.dp))
        StatsDayScrubber(
            valueIndex = selectedIndex,
            maxIndex = days.lastIndex,
            a11yLabel = "День прослушивания",
            a11yValue = caption,
            onSelectIndex = onSelectIndex,
        )
        Spacer(Modifier.height(2.dp))
    } else {
        Spacer(Modifier.height(8.dp))
    }

    Text(
        text = caption,
        color = StatsCaptionTint,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        style = StatsTnumStyle,
    )
}

/** Sleek 4dp rounded track + 14dp circular coral thumb scrubber matching `docs/orpheus-plan/stats.png`. */
@Composable
private fun StatsDayScrubber(
    valueIndex: Int,
    maxIndex: Int,
    a11yLabel: String,
    a11yValue: String,
    onSelectIndex: (Int) -> Unit,
) {
    val safeMax = maxIndex.coerceAtLeast(1)
    val fraction = (valueIndex.toFloat() / safeMax.toFloat()).coerceIn(0f, 1f)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .testTag("stats_calendar_scrubber")
            .pointerInput(safeMax) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        val idx = ((offset.x / size.width.toFloat()) * safeMax).roundToInt().coerceIn(0, safeMax)
                        onSelectIndex(idx)
                    }
                }
            }
            .pointerInput(safeMax) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    if (size.width > 0) {
                        val idx = ((change.position.x / size.width.toFloat()) * safeMax).roundToInt().coerceIn(0, safeMax)
                        onSelectIndex(idx)
                    }
                }
            }
            .semantics {
                contentDescription = a11yLabel
                stateDescription = a11yValue
                setProgress { target ->
                    val idx = (target.coerceIn(0f, 1f) * safeMax).roundToInt().coerceIn(0, safeMax)
                    onSelectIndex(idx)
                    true
                }
            },
    ) {
        val thumbRadius = 7.dp.toPx()
        val trackHeight = 4.dp.toPx()
        val cy = size.height / 2f
        val trackStart = thumbRadius
        val trackWidth = (size.width - thumbRadius * 2f).coerceAtLeast(1f)
        val thumbX = trackStart + trackWidth * fraction

        drawRoundRect(
            color = StatsBarTrack,
            topLeft = Offset(trackStart, cy - trackHeight / 2f),
            size = Size(trackWidth, trackHeight),
            cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
        )
        drawRoundRect(
            color = StatsCoral,
            topLeft = Offset(trackStart, cy - trackHeight / 2f),
            size = Size((thumbX - trackStart).coerceAtLeast(0f), trackHeight),
            cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
        )
        drawCircle(
            color = Color(0xFFFF8297),
            radius = thumbRadius,
            center = Offset(thumbX, cy),
        )
    }
}

@Composable
private fun StatsHoursSection(
    hours: List<HourStat>,
    selectedHour: Int,
    onSelectHour: (Int) -> Unit,
) {
    StatsSectionHeading("Когда слушаете")
    Spacer(Modifier.height(12.dp))

    val byHour = remember(hours) {
        val map = hours.associateBy { it.hour }
        (0..23).map { h -> map[h] ?: HourStat(h, 0L, 0) }
    }
    val maxHourMs = byHour.maxOf { it.playedMs }.coerceAtLeast(1L)
    val selectedStat = byHour[selectedHour.coerceIn(0, 23)]
    val hourReadout = "${StatsFormatters.formatHourRange(selectedHour)} · ${StatsFormatters.formatDurationRu(selectedStat.minutes)}"

    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(82.dp)
            .testTag("stats_hours_chart")
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    if (size.width > 0) {
                        val h = ((change.position.x / size.width.toFloat()) * 24f)
                            .toInt()
                            .coerceIn(0, 23)
                        onSelectHour(h)
                    }
                }
            }
            .semantics {
                contentDescription = "Час суток"
                stateDescription = hourReadout
                setProgress { target ->
                    val h = (target.coerceIn(0f, 1f) * 23f).roundToInt().coerceIn(0, 23)
                    onSelectHour(h)
                    true
                }
            },
    ) {
        byHour.forEach { stat ->
            val isPicked = stat.hour == selectedHour
            val heightDp = (68f * stat.playedMs.toFloat() / maxHourMs.toFloat()).coerceAtLeast(3f).dp
            Box(
                contentAlignment = Alignment.BottomCenter,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable { onSelectHour(stat.hour) }
                    .semantics {
                        contentDescription = "${StatsFormatters.formatHourRange(stat.hour)}: ${StatsFormatters.formatDurationRu(stat.minutes)}"
                    },
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heightDp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (isPicked) StatsHourActive else StatsHourInactive),
                )
            }
        }
    }

    Spacer(Modifier.height(6.dp))
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        listOf("00", "06", "12", "18", "24").forEach { tick ->
            Text(
                text = tick,
                color = StatsTextSecondary,
                fontSize = 11.5.sp,
                style = StatsTnumStyle,
            )
        }
    }

    Spacer(Modifier.height(8.dp))
    Text(
        text = hourReadout,
        color = StatsCaptionTint,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        style = StatsTnumStyle,
        modifier = Modifier.testTag("stats_hour_readout"),
    )
}

@Composable
private fun StatsHabitsSection(habits: ListeningHabits) {
    StatsHabitRow("Активных дней", habits.activeDays.toString())
    habits.peakDay?.let { peak ->
        StatsHabitRow(
            label = "Самый активный день",
            value = "${StatsFormatters.formatShortDateRu(peak.date)} · ${StatsFormatters.formatDurationRu(peak.minutes)}",
        )
    }
    if (habits.completed90MeasuredCount > 0) {
        StatsHabitRow(
            label = "Прослушали хотя бы 90% трека",
            value = "${habits.completed90Count} из ${habits.completed90MeasuredCount}",
        )
    }
    StatsHabitRow("Повторные прослушивания", habits.repeatPlays.toString())
    Text(
        text = "Считаем со второго запуска каждой песни за выбранный период.",
        color = StatsTextSecondary,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun StatsHabitRow(label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = Color(0xFFC1BCCA),
            fontSize = 13.5.sp,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Text(
            text = value,
            color = StatsTextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            style = StatsTnumStyle,
        )
    }
}

@Composable
private fun StatsSourcesAndServicesSection(
    entries: List<EntryStat>,
    services: List<ServiceStat>,
    totalPlayedMs: Long,
    offlineMinutes: Long,
) {
    if (entries.isNotEmpty()) {
        StatsSectionHeading("Откуда запускали музыку")
        Spacer(Modifier.height(6.dp))
        entries.forEach { entry ->
            StatsProgressBarRow(
                label = entry.name,
                minutes = entry.minutes,
                fraction = if (totalPlayedMs > 0L) (entry.playedMs.toFloat() / totalPlayedMs.toFloat()) else 0f,
            )
        }
    }

    if (services.isNotEmpty()) {
        Spacer(Modifier.height(18.dp))
        StatsSectionHeading("Сервисы")
        Spacer(Modifier.height(6.dp))
        services.forEach { svc ->
            StatsProgressBarRow(
                label = svc.name,
                minutes = svc.minutes,
                fraction = if (totalPlayedMs > 0L) (svc.playedMs.toFloat() / totalPlayedMs.toFloat()) else 0f,
            )
        }
        Spacer(Modifier.height(4.dp))
        StatsHabitRow("Из них офлайн", StatsFormatters.formatDurationRu(offlineMinutes))
    }
}

@Composable
private fun StatsProgressBarRow(
    label: String,
    minutes: Long,
    fraction: Float,
) {
    val pct = (fraction * 100f).roundToInt().coerceIn(0, 100)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = label,
                color = StatsTextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Text(
                text = "${StatsFormatters.formatDurationRu(minutes)} · $pct%",
                color = StatsTextSecondary,
                fontSize = 12.sp,
                style = StatsTnumStyle,
            )
        }
        Spacer(Modifier.height(7.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(StatsBarTrack),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(StatsBarFill),
            )
        }
    }
}

@Composable
private fun StatsMoreButton(label: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = Color(0xFFFFA0AE),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            style = StatsTnumStyle,
        )
    }
}
