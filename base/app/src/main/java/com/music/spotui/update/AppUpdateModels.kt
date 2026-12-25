package com.music.spotui.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale

@Serializable
data class UpdateApkInfo(
    val abi: String = "arm64-v8a",
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    val sha256: String = "",
    val url: String = "",
)

@Serializable
data class UpdateRelease(
    @SerialName("version_code") val versionCode: Int = 0,
    @SerialName("version_name") val versionName: String = "",
    val channel: String = "stable",
    @SerialName("published_at") val publishedAt: String = "",
    val summary: String = "",
    val highlights: List<String> = emptyList(),
    @SerialName("changelog_md") val changelogMd: String = "",
    @SerialName("min_supported_version_code") val minSupportedVersionCode: Int = 0,
    val mandatory: Boolean = false,
    val apk: UpdateApkInfo = UpdateApkInfo(),
)

@Serializable
data class UpdateManifestResponse(
    @SerialName("update_available") val updateAvailable: Boolean = false,
    val latest: UpdateRelease? = null,
)

enum class ChangelogTag { NEW, IMPROVED, FIXED }

data class ChangelogGroup(
    val tag: ChangelogTag,
    val items: List<String>,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val currentRelease: UpdateRelease? = null) : UpdateState
    data class Available(val release: UpdateRelease) : UpdateState
    data class Downloading(
        val release: UpdateRelease,
        val bytesRead: Long,
        val totalBytes: Long,
    ) : UpdateState {
        val progress: Float
            get() = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
        val percent: Int
            get() = (progress * 100f).toInt().coerceIn(0, 100)
    }
    data class Verifying(val release: UpdateRelease) : UpdateState
    data class ReadyToInstall(val release: UpdateRelease, val apkFile: File) : UpdateState
    data class NeedsInstallPermission(val release: UpdateRelease, val apkFile: File) : UpdateState
    data class Error(
        val message: String,
        val release: UpdateRelease? = null,
        val recoverable: Boolean = true,
    ) : UpdateState
}

/** Parses Markdown headings/bullets into tagged groups for the What's New UI. */
fun parseChangelogGroups(changelogMd: String, fallbackHighlights: List<String> = emptyList()): List<ChangelogGroup> {
    val buckets = linkedMapOf<ChangelogTag, MutableList<String>>()
    var currentTag = ChangelogTag.NEW

    fun addItem(tag: ChangelogTag, raw: String) {
        val cleaned = raw.trim()
        if (cleaned.isNotEmpty()) {
            buckets.getOrPut(tag) { mutableListOf() }.add(cleaned)
        }
    }

    changelogMd.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty()) return@forEach
        if (line.startsWith("#")) {
            val heading = line.trimStart('#').trim().lowercase(Locale.ROOT)
            currentTag = when {
                heading.contains("исправ") || heading.contains("fix") || heading.contains("bug") -> ChangelogTag.FIXED
                heading.contains("улучш") || heading.contains("improv") || heading.contains("perf") || heading.contains("измен") -> ChangelogTag.IMPROVED
                else -> ChangelogTag.NEW
            }
            return@forEach
        }
        val bullet = when {
            line.startsWith("- ") -> line.removePrefix("- ")
            line.startsWith("* ") -> line.removePrefix("* ")
            line.startsWith("• ") -> line.removePrefix("• ")
            else -> null
        }
        if (bullet != null) {
            addItem(currentTag, bullet)
        } else {
            addItem(currentTag, line)
        }
    }

    if (buckets.isEmpty() && fallbackHighlights.isNotEmpty()) {
        fallbackHighlights.forEach { addItem(ChangelogTag.NEW, it) }
    }
    return buckets.entries.map { (tag, items) -> ChangelogGroup(tag, items) }
}

/** Formats bytes into a compact Russian-friendly MB string (e.g., `43,1 МБ`). */
fun formatMb(bytes: Long, ruLocale: Boolean = true): String {
    val mb = bytes.coerceAtLeast(0L).toDouble() / (1024.0 * 1024.0)
    val text = String.format(Locale.US, "%.1f", mb)
    return if (ruLocale) "${text.replace('.', ',')} МБ" else "$text MB"
}

/** Formats an ISO-8601 date (`2026-12-24T...`) into a compact label (`24 дек 2026` / `2026-12-24`). */
fun formatReleaseDate(iso: String, ruLocale: Boolean = true): String {
    val m = Regex("""^(\d{4})-(\d{2})-(\d{2})""").find(iso.trim()) ?: return ""
    val year = m.groupValues[1]
    val month = m.groupValues[2].toIntOrNull() ?: return "$year-${m.groupValues[2]}-${m.groupValues[3]}"
    val day = m.groupValues[3].toIntOrNull() ?: return "$year-${m.groupValues[2]}-${m.groupValues[3]}"
    if (!ruLocale) return "$year-${m.groupValues[2]}-${m.groupValues[3]}"
    val ruMonths = arrayOf("", "янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
    val mLabel = ruMonths.getOrNull(month) ?: return "$day.$month.$year"
    return "$day $mLabel $year"
}
