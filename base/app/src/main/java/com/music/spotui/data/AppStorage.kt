package com.music.spotui.data

import android.content.Context
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.di.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Single owner of the app's disk cache budget and usage snapshot:
 * - Media3 streaming cache (`cacheDir/media`): audio, video clips, Canvas
 * - Glide cover cache (`cacheDir/image_manager_disk_cache`)
 * - AutoMix analysis cache (`cacheDir/automix4`)
 * Offline downloads (`filesDir/offline`) are strictly OUTSIDE this budget and never cleared here.
 */
object AppStorage {
    private const val PREFS = "myspoti_prefs"
    private const val KEY_MEDIA_MB = "media_cache_mb"
    private const val KEY_BUDGET_MODE = "cache_budget_mode"
    private const val KEY_BUDGET_BYTES = "cache_budget_bytes"
    private const val KEY_BUDGET_UNIT = "cache_budget_unit"

    const val MB_BYTES = 1_048_576L
    const val GB_BYTES = 1_073_741_824L
    const val DEFAULT_UNIFIED_MB = 256L
    const val LEGACY_GLIDE_BYTES = 150L * MB_BYTES
    const val MIN_CUSTOM_MB = 16L
    const val MAX_CUSTOM_MB = 65_536L // 64 GiB sanity cap preventing Long overflow

    /** Exactly 4 quick preset buttons (256 MB, 512 MB, 1 GB, Unlimited). */
    val UNIFIED_PRESET_MB = listOf(256, 512, 1024)
    val MEDIA_CACHE_CHOICES = listOf(64, 256, 512, 1024)

    enum class CacheBudgetMode { LEGACY_SPLIT, UNIFIED_FIXED, UNIFIED_UNLIMITED }
    enum class BudgetUnit { MB, GB }

    data class Quotas(val mediaBytes: Long, val glideBytes: Long, val automixBytes: Long) {
        val totalBytes: Long
            get() = if (mediaBytes == Long.MAX_VALUE || glideBytes == Long.MAX_VALUE || automixBytes == Long.MAX_VALUE) {
                Long.MAX_VALUE
            } else {
                mediaBytes + glideBytes + automixBytes
            }
    }

    data class UsageSnapshot(
        val mediaBytes: Long? = null,
        val imagesBytes: Long? = null,
        val automixBytes: Long? = null,
        val offlineBytes: Long? = null,
        val readError: Boolean = false,
        val activeMode: CacheBudgetMode = CacheBudgetMode.UNIFIED_FIXED,
        val activeTotalLimitBytes: Long? = DEFAULT_UNIFIED_MB * MB_BYTES,
        val pendingLimitBytes: Long? = null,
        val updatedAtMs: Long = 0L,
    ) {
        val totalCachesBytes: Long?
            get() = if (mediaBytes == null || imagesBytes == null || automixBytes == null) null
            else mediaBytes + imagesBytes + automixBytes
    }

    data class ClearResult(val fullSuccess: Boolean, val failedBuckets: Set<String> = emptySet())

    sealed class ParsedBudget {
        data class Valid(val mb: Long, val bytes: Long, val roundedFromInput: Boolean) : ParsedBudget()
        data class Invalid(val reason: String) : ParsedBudget()
    }

    private fun prefs(context: Context = Graph.app) = context.getSharedPreferences(PREFS, 0)

    @Volatile var budgetMode: CacheBudgetMode = readInitialMode()
        private set
    @Volatile var budgetBytes: Long = readInitialBytes()
        private set
    @Volatile var budgetUnit: BudgetUnit = readInitialUnit()
        private set

    // Legacy Compose state retained for backward compatibility with existing callers/tests.
    var mediaCacheMb by mutableStateOf(readLegacyMediaMb())
        private set
    var mediaCacheMbOpen by mutableStateOf<Int?>(null)
        private set

    private val _usageFlow = MutableStateFlow(UsageSnapshot())
    val usageFlow: StateFlow<UsageSnapshot> = _usageFlow.asStateFlow()

    @Volatile internal var glideDiskCache: ResizableGlideDiskCache? = null
    @Volatile internal var mediaEvictor: DynamicLruCacheEvictor? = null

    private fun readInitialMode(): CacheBudgetMode = runCatching {
        val p = prefs()
        val raw = p.getString(KEY_BUDGET_MODE, null)
        when {
            raw != null -> CacheBudgetMode.valueOf(raw)
            p.contains(KEY_MEDIA_MB) -> CacheBudgetMode.LEGACY_SPLIT
            else -> CacheBudgetMode.UNIFIED_FIXED
        }
    }.getOrDefault(CacheBudgetMode.UNIFIED_FIXED)

    private fun readLegacyMediaMb(): Int = runCatching {
        val raw = prefs().getInt(KEY_MEDIA_MB, DEFAULT_UNIFIED_MB.toInt())
        if (raw > 0) raw else DEFAULT_UNIFIED_MB.toInt()
    }.getOrDefault(DEFAULT_UNIFIED_MB.toInt())

    private fun readInitialBytes(): Long = runCatching {
        val p = prefs()
        if (p.contains(KEY_BUDGET_BYTES)) {
            p.getLong(KEY_BUDGET_BYTES, DEFAULT_UNIFIED_MB * MB_BYTES).coerceAtLeast(MIN_CUSTOM_MB * MB_BYTES)
        } else if (p.contains(KEY_MEDIA_MB)) {
            readLegacyMediaMb().toLong() * MB_BYTES
        } else {
            DEFAULT_UNIFIED_MB * MB_BYTES
        }
    }.getOrDefault(DEFAULT_UNIFIED_MB * MB_BYTES)

    private fun readInitialUnit(): BudgetUnit = runCatching {
        prefs().getString(KEY_BUDGET_UNIT, null)?.let { BudgetUnit.valueOf(it) } ?: BudgetUnit.MB
    }.getOrDefault(BudgetUnit.MB)

    /** Pure migration helper for tests. */
    internal fun resolveMigration(hasUnifiedKey: Boolean, storedMode: String?, legacyMediaMb: Int?): Pair<CacheBudgetMode, Long> {
        if (hasUnifiedKey && storedMode != null) {
            val mode = runCatching { CacheBudgetMode.valueOf(storedMode) }.getOrDefault(CacheBudgetMode.UNIFIED_FIXED)
            val mb = (legacyMediaMb?.takeIf { it > 0 } ?: DEFAULT_UNIFIED_MB.toInt()).toLong()
            return mode to (mb * MB_BYTES)
        }
        if (legacyMediaMb != null && legacyMediaMb > 0) {
            return CacheBudgetMode.LEGACY_SPLIT to (legacyMediaMb.toLong() * MB_BYTES)
        }
        return CacheBudgetMode.UNIFIED_FIXED to (DEFAULT_UNIFIED_MB * MB_BYTES)
    }

    /**
     * Pure non-overlapping quota split (70% Media3 / 25% Glide / 5% AutoMix).
     * Guarantees `mediaBytes + glideBytes + automixBytes <= totalBytes` for all positive finite budgets.
     */
    internal fun splitUnifiedQuotas(totalBytes: Long): Quotas {
        if (totalBytes <= 0L) return Quotas(0L, 0L, 0L)
        if (totalBytes == Long.MAX_VALUE) return Quotas(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)
        val media = (totalBytes * 70L) / 100L
        val glide = (totalBytes * 25L) / 100L
        val automix = (totalBytes - media - glide).coerceAtLeast(0L)
        return Quotas(media, glide, automix)
    }

    fun activeQuotas(context: Context = Graph.app): Quotas = when (budgetMode) {
        CacheBudgetMode.UNIFIED_UNLIMITED -> Quotas(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE)
        CacheBudgetMode.UNIFIED_FIXED -> splitUnifiedQuotas(budgetBytes)
        CacheBudgetMode.LEGACY_SPLIT -> Quotas(
            mediaBytes = readLegacyMediaMb().toLong() * MB_BYTES,
            glideBytes = LEGACY_GLIDE_BYTES,
            automixBytes = Long.MAX_VALUE,
        )
    }

    fun mediaCacheLimit(): Long {
        val q = activeQuotas()
        mediaCacheMbOpen = if (q.mediaBytes == Long.MAX_VALUE) Int.MAX_VALUE else (q.mediaBytes / MB_BYTES).toInt().coerceAtLeast(1)
        return q.mediaBytes
    }

    fun glideQuotaBytes(context: Context = Graph.app): Long = activeQuotas(context).glideBytes
    fun automixQuotaBytes(context: Context = Graph.app): Long = activeQuotas(context).automixBytes

    /** Free-space guard for Unlimited mode (and low-disk safety): pauses background writes without breaking streaming. */
    fun canWriteBackgroundCache(context: Context): Boolean = runCatching {
        val stat = StatFs(context.cacheDir.path)
        val avail = stat.availableBytes
        val total = stat.totalBytes
        val reserve = computeFreeSpaceReserve(total)
        avail > reserve
    }.getOrDefault(true)

    internal fun computeFreeSpaceReserve(totalStorageBytes: Long): Long {
        val fivePct = (totalStorageBytes.coerceAtLeast(0L) / 20L)
        return fivePct.coerceIn(256L * MB_BYTES, GB_BYTES)
    }

    /** Parses integer MB or decimal GB (`.` or `,`) into exact binary MiB (`1 MB = 1024^2`). */
    fun parseCustomBudget(rawInput: String, unit: BudgetUnit): ParsedBudget {
        val clean = rawInput.trim().replace(',', '.')
        if (clean.isEmpty()) return ParsedBudget.Invalid("empty")
        val bd = runCatching { BigDecimal(clean) }.getOrNull() ?: return ParsedBudget.Invalid("nan")
        if (bd <= BigDecimal.ZERO) return ParsedBudget.Invalid("non_positive")
        val exactMb = when (unit) {
            BudgetUnit.MB -> {
                if (bd.stripTrailingZeros().scale() > 0) return ParsedBudget.Invalid("fractional_mb")
                bd
            }
            BudgetUnit.GB -> bd.multiply(BigDecimal(1024))
        }
        val rounded = exactMb.setScale(0, RoundingMode.HALF_UP)
        val mb = runCatching { rounded.longValueExact() }.getOrNull() ?: return ParsedBudget.Invalid("overflow")
        if (mb < MIN_CUSTOM_MB || mb > MAX_CUSTOM_MB) return ParsedBudget.Invalid("range")
        val wasRounded = rounded.compareTo(exactMb) != 0
        return ParsedBudget.Valid(mb = mb, bytes = mb * MB_BYTES, roundedFromInput = wasRounded)
    }

    /** Converts current MB value cleanly to text for unit switching without losing size. */
    fun formatBudgetInputForUnit(mb: Long, unit: BudgetUnit): String = when (unit) {
        BudgetUnit.MB -> mb.toString()
        BudgetUnit.GB -> BigDecimal(mb).divide(BigDecimal(1024), 2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }

    /** Consistent binary formatter (`1 MB = 1024^2`, `1 GB = 1024^3`); never truncates 1536 MB to 1 GB. */
    fun formatBinaryBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= GB_BYTES -> {
                val gb = b.toDouble() / GB_BYTES.toDouble()
                if (b % GB_BYTES == 0L) "${b / GB_BYTES} ГБ" else String.format(java.util.Locale.US, "%.1f ГБ", gb).replace('.', ',')
            }
            b >= MB_BYTES -> "${(b + MB_BYTES / 2) / MB_BYTES} МБ"
            b >= 1024L -> "${b / 1024L} КБ"
            else -> "$b Б"
        }
    }

    fun formatBudgetMb(mb: Long): String = formatBinaryBytes(mb.coerceAtLeast(0L) * MB_BYTES)

    fun chooseMediaCacheMb(mb: Int) {
        chooseUnifiedFixedMb(mb.toLong(), BudgetUnit.MB)
    }

    fun chooseUnifiedFixedMb(mb: Long, unit: BudgetUnit = BudgetUnit.MB, context: Context = Graph.app) {
        val clampedMb = mb.coerceIn(MIN_CUSTOM_MB, MAX_CUSTOM_MB)
        val bytes = clampedMb * MB_BYTES
        budgetMode = CacheBudgetMode.UNIFIED_FIXED
        budgetBytes = bytes
        budgetUnit = unit
        mediaCacheMb = clampedMb.toInt()
        prefs(context).edit()
            .putString(KEY_BUDGET_MODE, CacheBudgetMode.UNIFIED_FIXED.name)
            .putLong(KEY_BUDGET_BYTES, bytes)
            .putString(KEY_BUDGET_UNIT, unit.name)
            .putInt(KEY_MEDIA_MB, clampedMb.toInt())
            .apply()
        applyRuntimeQuotas(context)
    }

    fun chooseUnifiedUnlimited(context: Context = Graph.app) {
        budgetMode = CacheBudgetMode.UNIFIED_UNLIMITED
        prefs(context).edit()
            .putString(KEY_BUDGET_MODE, CacheBudgetMode.UNIFIED_UNLIMITED.name)
            .apply()
        applyRuntimeQuotas(context)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun applyRuntimeQuotas(context: Context) {
        val q = activeQuotas(context)
        mediaCacheMbOpen = if (q.mediaBytes == Long.MAX_VALUE) Int.MAX_VALUE else (q.mediaBytes / MB_BYTES).toInt().coerceAtLeast(1)
        glideDiskCache?.resize(if (q.glideBytes == Long.MAX_VALUE) Long.MAX_VALUE / 2 else q.glideBytes)
        val ev = mediaEvictor
        val openMedia = com.music.spotui.di.SongPlayer.existingMediaCacheOrNull()
        if (ev != null && openMedia != null) {
            runCatching { ev.updateMaxBytes(openMedia, q.mediaBytes) }
        }
        runCatching { com.music.spotui.automix.AutoMix.pruneToLimit(q.automixBytes) }
    }

    /** Legacy `Usage` wrapper kept for existing UI call sites. */
    class Usage(val media: Long, val automix: Long, val images: Long) {
        val caches get() = media + automix + images
    }

    suspend fun usage(context: Context): Usage {
        val snap = refreshUsage(context)
        return Usage(
            media = snap.mediaBytes ?: 0L,
            automix = snap.automixBytes ?: 0L,
            images = snap.imagesBytes ?: 0L,
        )
    }

    /** Reads physical cache buckets off the main thread without faking IO errors as zero. */
    suspend fun refreshUsage(context: Context): UsageSnapshot = withContext(Dispatchers.IO) {
        val media = measureDir(File(context.cacheDir, "media"))
        val images = measureDir(File(context.cacheDir, com.bumptech.glide.load.engine.cache.DiskCache.Factory.DEFAULT_DISK_CACHE_DIR))
        val automix = runCatching { com.music.spotui.automix.AutoMix.cacheBytes() }.getOrNull()
        val offline = runCatching { com.music.spotui.data.offline.OfflineStore.totalBytes() }.getOrNull()
        val activeLimit = when (budgetMode) {
            CacheBudgetMode.UNIFIED_UNLIMITED -> null
            CacheBudgetMode.UNIFIED_FIXED -> budgetBytes
            CacheBudgetMode.LEGACY_SPLIT -> readLegacyMediaMb().toLong() * MB_BYTES + LEGACY_GLIDE_BYTES
        }
        UsageSnapshot(
            mediaBytes = media,
            imagesBytes = images,
            automixBytes = automix,
            offlineBytes = offline,
            readError = media == null || images == null || automix == null,
            activeMode = budgetMode,
            activeTotalLimitBytes = activeLimit,
            updatedAtMs = System.currentTimeMillis(),
        ).also { _usageFlow.value = it }
    }

    /** Empties the three player caches (never downloads) and honestly reports partial failures. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun clearCaches(context: Context): ClearResult {
        val failed = mutableSetOf<String>()
        withContext(Dispatchers.IO) {
            runCatching {
                val media = com.music.spotui.di.SongPlayer.mediaCache(context.applicationContext)
                media.keys.toList().forEach { key ->
                    runCatching { media.removeResource(key) }.onFailure { failed += "media" }
                }
            }.onFailure { failed += "media" }
            runCatching { com.music.spotui.automix.AutoMix.clearCache() }.onFailure { failed += "automix" }
            runCatching { com.bumptech.glide.Glide.get(context).clearDiskCache() }.onFailure { failed += "images" }
        }
        withContext(Dispatchers.Main) {
            runCatching { com.bumptech.glide.Glide.get(context).clearMemory() }.onFailure { failed += "memory" }
        }
        refreshUsage(context)
        return ClearResult(fullSuccess = failed.isEmpty(), failedBuckets = failed)
    }

    private fun measureDir(dir: File): Long? {
        if (!dir.exists()) return 0L
        if (!dir.isDirectory) return null
        return runCatching {
            dir.walk().filter { it.isFile }.sumOf { it.length() }
        }.getOrNull()
    }
}
