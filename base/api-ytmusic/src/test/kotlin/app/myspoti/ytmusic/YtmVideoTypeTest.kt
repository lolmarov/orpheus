/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Clip classification learned from a parsed answer: only from the very watchEndpoint that carries
 * the videoId, only the OMV / ATV / UGC marks, bounded to 512, and never invented for a foreign id.
 */
class YtmVideoTypeTest {

    /** The inner row object the reader takes: the title run's watchEndpoint holds id and mark. */
    private fun row(
        videoId: String?,
        type: String?,
        playlistVideoId: String? = null,
        title: String = "Song",
    ): JsonObject {
        val watch = listOfNotNull(
            videoId?.let { "\"videoId\":\"$it\"" },
            type?.let {
                "\"watchEndpointMusicSupportedConfigs\":{\"watchEndpointMusicConfig\":{\"musicVideoType\":\"$it\"}}"
            },
        ).joinToString(",")
        val flexColumns =
            "\"flexColumns\":[{\"musicResponsiveListItemFlexColumnRenderer\":{\"text\":{\"runs\":[" +
                "{\"text\":\"$title\",\"navigationEndpoint\":{\"watchEndpoint\":{$watch}}}]}}}]"
        val fields = listOfNotNull(
            playlistVideoId?.let { "\"playlistItemData\":{\"videoId\":\"$it\"}" },
            flexColumns,
        ).joinToString(",")
        return Json.parseToJsonElement("{$fields}") as JsonObject
    }

    /** A shelf answer, the only place rows are wrapped for the public parser. */
    private fun answer(vararg rows: JsonObject): JsonObject =
        Json.parseToJsonElement(
            """{"musicShelfRenderer":{"contents":[${rows.joinToString(",") { """{"musicResponsiveListItemRenderer":$it}""" }}]}}""",
        ) as JsonObject

    @Test fun `a real OMV track row is remembered for its own videoId`() {
        val item = YtmParse.row(row("vidOMV000001", "MUSIC_VIDEO_TYPE_OMV"))
        assertNotNull(item)
        assertEquals("MUSIC_VIDEO_TYPE_OMV", YtmParse.knownVideoType("vidOMV000001"))
    }

    @Test fun `each row keeps its own type and an unknown id stays unknown`() {
        YtmParse.rows(
            answer(
                row("vidATV000001", "MUSIC_VIDEO_TYPE_ATV"),
                row("vidUGC000001", "MUSIC_VIDEO_TYPE_UGC"),
            ),
        )
        assertEquals("MUSIC_VIDEO_TYPE_ATV", YtmParse.knownVideoType("vidATV000001"))
        assertEquals("MUSIC_VIDEO_TYPE_UGC", YtmParse.knownVideoType("vidUGC000001"))
        assertNull(YtmParse.knownVideoType("vidATV000002"))
        assertNull(YtmParse.knownVideoType(""))
    }

    @Test fun `a type that is not a clip mark is not recorded`() {
        YtmParse.row(row("vidPodcast001", "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"))
        assertNull(YtmParse.knownVideoType("vidPodcast001"))
    }

    @Test fun `the mark belongs to the watch videoId, not to the playlist one`() {
        YtmParse.row(
            row("vidWatch00001", "MUSIC_VIDEO_TYPE_OMV", playlistVideoId = "vidPlaylist01"),
        )
        assertEquals("MUSIC_VIDEO_TYPE_OMV", YtmParse.knownVideoType("vidWatch00001"))
        assertNull(YtmParse.knownVideoType("vidPlaylist01"))
    }

    @Test fun `a mark from a watchEndpoint without its own videoId is not attached to the row's id`() {
        YtmParse.row(row(null, "MUSIC_VIDEO_TYPE_OMV", playlistVideoId = "vidTail000001"))
        assertNull(YtmParse.knownVideoType("vidTail000001"))
    }

    @Test fun `the learned map is bounded to 512`() {
        repeat(520) { i ->
            YtmParse.row(row("vidBound%04d".format(i), "MUSIC_VIDEO_TYPE_OMV"))
        }
        assertNull(YtmParse.knownVideoType("vidBound0000"))
        assertNull(YtmParse.knownVideoType("vidBound0007"))
        assertEquals("MUSIC_VIDEO_TYPE_OMV", YtmParse.knownVideoType("vidBound0519"))
        assertTrue(YtmParse.knownVideoType("vidBound0400") != null)
    }
    @Test fun counterpartMustBelongToRequestedSong() {
        val panel = Json.parseToJsonElement("""
            {"rows":[{"playlistPanelVideoWrapperRenderer":{
              "primaryRenderer":{"playlistPanelVideoRenderer":{"videoId":"track000001"}},
              "counterpart":[{"counterpartRenderer":{"playlistPanelVideoRenderer":{"videoId":"clip0000001"}}}]
            }}]}
        """)
        assertEquals("clip0000001", YtmParse.linkedClipId("track000001", panel))
        assertNull(YtmParse.linkedClipId("track000002", panel))
        assertNull(YtmParse.linkedClipId("clip0000001", panel))
        assertNull(YtmParse.linkedClip("track000002", panel, 200_000))
        for (invalid in listOf("track000001", "invalid?url", "")) {
            assertNull(YtmParse.linkedClipId("track000001",
                Json.parseToJsonElement(panel.toString().replace("clip0000001", invalid))))
        }
    }

    @Test fun counterpartSegmentMapIsReadFromTheSameEntry() {
        val panel = counterpartPanel(
            segments = "[${seg("0", 15_000, 50_000)},${seg(50_000, 65_000, 150_000)}]",
        )
        val clip = YtmParse.linkedClip("track000001", panel, 200_000)
        assertEquals("clip0000001", clip?.videoId)
        assertEquals(
            listOf(
                YtmParse.CounterpartSegment(0, 15_000, 50_000),
                YtmParse.CounterpartSegment(50_000, 65_000, 150_000),
            ),
            clip?.segments,
        )
        assertEquals("clip0000001", YtmParse.linkedClipId("track000001", panel))
    }

    @Test fun counterpartWithoutMapKeepsTheIdButNoFastMap() {
        val clip = YtmParse.linkedClip("track000001", counterpartPanel(), 200_000)
        assertEquals("clip0000001", clip?.videoId)
        assertTrue(clip?.segments.orEmpty().isEmpty())
        assertEquals("clip0000001", YtmParse.linkedClipId("track000001", counterpartPanel()))
    }

    @Test fun malformedCounterpartMapsAreRejectedAsAWhole() {
        val cases = listOf(
            "[${seg("0", 0, 50_000)},${seg(-1, 60_000, 50_000)}]",
            "[${seg("0", 0, 0)}]",
            "[${seg("0", 0, null)}]",
            "[${seg("0", 0, 50_000)},${seg(40_000, 60_000, 60_000)}]",
            "[${seg("0", 70_000, 50_000)},${seg(50_000, 60_000, 60_000)}]",
            "[${seg("0", 15_000, "50_000")},${seg(50_000, "65_000", 150_000)}]",
        )
        for (map in cases) {
            val clip = YtmParse.linkedClip("track000001", counterpartPanel(segments = map), 110_000)
            assertEquals("clip0000001", clip?.videoId)
            assertTrue(clip?.segments.orEmpty().isEmpty(), "accepted malformed map: $map")
        }
    }

    @Test fun inadequateCoverageOrEarlyEndingIsRejected() {
        // A 5 minute song mapped only through its first 3:20.
        val short = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg("0", 0, 200_000)}]"),
            300_000,
        )
        assertEquals("clip0000001", short?.videoId)
        assertTrue(short?.segments.orEmpty().isEmpty())

        // Missing the last 4 s of a 5 minute song is not rounding.
        val earlyEnd = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg("0", 0, 296_000)}]"),
            300_000,
        )
        assertTrue(earlyEnd?.segments.orEmpty().isEmpty())

        // Rounding differences of at most 1.5 s on a 200 s track are accepted.
        val rounded = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg("0", 2_000, 199_000)}]"),
            200_000,
        )
        assertEquals(1, rounded?.segments?.size ?: 0)
    }

    @Test fun counterpartSegmentCountIsCapped() {
        val many = (0 until 520).joinToString(",") { i -> seg(i * 1_000L, i * 1_000L, 1_000) }
        val clip = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[$many]"),
            520_000,
        )
        assertEquals("clip0000001", clip?.videoId)
        assertTrue(clip?.segments.orEmpty().isEmpty())
    }

    @Test fun overflowAndHugeTimestampsAreRejected() {
        val huge = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg("9223372036854775800", 0, "1000")}]"),
            300_000,
        )
        assertEquals("clip0000001", huge?.videoId)
        assertTrue(huge?.segments.orEmpty().isEmpty())
    }

    @Test fun zeroCoverageOnAShortClipIsRejected() {
        // A 1 s clip: one percent is 10 ms, so a segment covering none of it is not rounding.
        val none = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg(500, 0, 100)}]"),
            1_000,
        )
        assertEquals("clip0000001", none?.videoId)
        assertTrue(none?.segments.orEmpty().isEmpty())

        // A segment starting at the very end of the track is out of range, not coverage.
        val atEnd = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg(1_000, 0, 100)}]"),
            1_000,
        )
        assertTrue(atEnd?.segments.orEmpty().isEmpty())
    }

    @Test fun hugeOffsetsAndOutOfTrackStartsAreRejected() {
        // Seven days is the practical cap for a real video timestamp, even beside valid coverage.
        val beyondCap = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg(0, 0, 199_000)},${seg(199_000, 604_800_001, 1_000)}]"),
            200_000,
        )
        assertTrue(beyondCap?.segments.orEmpty().isEmpty())

        // Long.MAX_VALUE minus the duration is not a timestamp either.
        val nearMax = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg(0, "9223372036854774807", 1_000)}]"),
            200_000,
        )
        assertTrue(nearMax?.segments.orEmpty().isEmpty())

        // One segment starting after the track end rejects the whole map.
        val outOfTrack = YtmParse.linkedClip(
            "track000001",
            counterpartPanel(segments = "[${seg(0, 0, 199_000)},${seg(200_000, 200_000, 1_000)}]"),
            200_000,
        )
        assertTrue(outOfTrack?.segments.orEmpty().isEmpty())
    }

    @Test fun mapFromAnotherCounterpartEntryIsNotBorrowed() {
        val panel = Json.parseToJsonElement("""
            {"playlistPanelVideoWrapperRenderer":{
              "primaryRenderer":{"playlistPanelVideoRenderer":{"videoId":"track000001"}},
              "counterpart":[
                {"counterpartRenderer":{"playlistPanelVideoRenderer":{"videoId":"clip0000001",
                  "navigationEndpoint":{"watchEndpoint":{"videoId":"clip0000001",
                    "watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}}}}},
                {"segmentMap":{"segment":[{"primaryVideoStartTimeMilliseconds":0,
                    "counterpartVideoStartTimeMilliseconds":0,"durationMilliseconds":200000}]},
                  "counterpartRenderer":{"playlistPanelVideoRenderer":{"videoId":"clip0000002",
                    "navigationEndpoint":{"watchEndpoint":{"videoId":"clip0000002",
                      "watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}}}}}
              ]
            }}
        """) as JsonObject
        val clip = YtmParse.linkedClip("track000001", panel, 200_000)
        assertEquals("clip0000001", clip?.videoId)
        assertTrue(clip?.segments.orEmpty().isEmpty())
    }

    @Test fun atvCounterpartOrForeignWatchIdIsStillSkipped() {
        val segments = "[${seg("0", 0, 200_000)}]"
        assertNull(YtmParse.linkedClip("track000001", counterpartPanel(type = "MUSIC_VIDEO_TYPE_ATV", segments = segments), 200_000))
        assertNull(YtmParse.linkedClip("track000001", counterpartPanel(watchId = "clip9999999", segments = segments), 200_000))
    }

    private fun counterpartPanel(
        primaryId: String = "track000001",
        counterpartId: String = "clip0000001",
        type: String? = "MUSIC_VIDEO_TYPE_OMV",
        watchId: String = counterpartId,
        segments: String? = null,
    ): JsonObject {
        val map = segments?.let { "\"segmentMap\":{\"segment\":$it}," }.orEmpty()
        val musicConfig = type?.let {
            ",\"watchEndpointMusicSupportedConfigs\":{\"watchEndpointMusicConfig\":{\"musicVideoType\":\"$it\"}}"
        }.orEmpty()
        return Json.parseToJsonElement(
            """{"playlistPanelVideoWrapperRenderer":{
                "primaryRenderer":{"playlistPanelVideoRenderer":{"videoId":"$primaryId"}},
                "counterpart":[{${map}
                    "counterpartRenderer":{"playlistPanelVideoRenderer":{
                        "videoId":"$counterpartId",
                        "navigationEndpoint":{"watchEndpoint":{"videoId":"$watchId"$musicConfig}}
                    }}
                }]
            }}""",
        ) as JsonObject
    }

    private fun seg(primary: Any?, counterpart: Any?, duration: Any?): String =
        """{"primaryVideoStartTimeMilliseconds":${json(primary)},""" +
            """"counterpartVideoStartTimeMilliseconds":${json(counterpart)},""" +
            """"durationMilliseconds":${json(duration)}}"""

    private fun json(value: Any?): String = when (value) {
        null -> "null"
        is String -> "\"$value\""
        else -> value.toString()
    }
}
