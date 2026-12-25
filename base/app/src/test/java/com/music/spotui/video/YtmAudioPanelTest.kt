package com.music.spotui.video

import app.myspoti.ytmusic.YtmParse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An audio-only (ATV) YTM row never falls back to a title search: only the provider's linked clip
 * may become a video, and a missing panel is a transient failure, not a permanent "no video".
 */
class YtmAudioPanelTest {

    private val durationMs = 240_000L

    private fun answer(json: String) = Json.parseToJsonElement(json)

    @Test fun audioRowWithoutPairIsUnavailable() {
        // A real panel that mentions the row but links no counterpart clip.
        val panel = answer("""{"rows":[{"playlistPanelVideoRenderer":{"videoId":"vidAtv00001"}}]}""")
        assertNull(YtmParse.linkedClip("vidAtv00001", panel, durationMs))
        assertEquals(ClipState.Unavailable, ytmMissingPairResult("vidAtv00001", panel))
    }

    @Test fun emptyOrWrongRowPanelIsATransientFailure() {
        assertNull(ytmMissingPairResult("vidAtv00001", null))
        assertNull(ytmMissingPairResult("vidAtv00001", answer("{}")))
        assertNull(ytmMissingPairResult("vidAtv00001", answer("""{"contents":{}}""")))
        assertNull(ytmMissingPairResult("vidAtv00001", answer("""{"rows":[{"playlistPanelVideoRenderer":{"videoId":"other000002"}}]}""")))
    }

    @Test fun errorPanelIsATransientFailure() {
        assertNull(ytmMissingPairResult("vidAtv00001", answer("""{"error":{"code":500}}""")))
    }

    @Test fun reverseWrapperFindsPrimaryMusicVideo() {
        val panel = answer(
            """
            {"rows":[{"playlistPanelVideoWrapperRenderer":{
              "primaryRenderer":{"playlistPanelVideoRenderer":{
                "videoId":"clip0000001",
                "navigationEndpoint":{"watchEndpoint":{"videoId":"clip0000001","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}}}},
              "counterpart":[{"counterpartRenderer":{"playlistPanelVideoRenderer":{"videoId":"vidAtv00001"}}}]
            }}]}
            """,
        )
        val clip = YtmParse.linkedClip("vidAtv00001", panel, durationMs) ?: error("expected reverse linked clip")
        assertEquals("clip0000001", clip.videoId)
        assertTrue(clip.segments.isEmpty())
    }

    @Test fun officialLinkedClipIsKept() {
        val panel = answer(
            """
            {"rows":[{"playlistPanelVideoWrapperRenderer":{
              "primaryRenderer":{"playlistPanelVideoRenderer":{"videoId":"vidAtv00001"}},
              "counterpart":[{"counterpartRenderer":{"playlistPanelVideoRenderer":{
                "videoId":"clip0000001"}},
                "segmentMap":{"segment":[
                  {"primaryVideoStartTimeMilliseconds":"0","counterpartVideoStartTimeMilliseconds":"15000","durationMilliseconds":"50000"},
                  {"primaryVideoStartTimeMilliseconds":"50000","counterpartVideoStartTimeMilliseconds":"65000","durationMilliseconds":"190000"}
                ]}
              }]
            }}]}
            """,
        )
        val clip = YtmParse.linkedClip("vidAtv00001", panel, durationMs) ?: error("expected the linked clip")
        assertEquals("clip0000001", clip.videoId)
        val ready = ytmProviderReady("ytm:vidAtv00001", "https://www.youtube.com/watch?v=${clip.videoId}", clip.segments)
            ?: error("expected the provider map")
        assertEquals("https://www.youtube.com/watch?v=clip0000001", ready.videoUrl)
        assertTrue(ready.mapComplete)
        assertEquals(15_000L, ready.map.toVideo(0))
    }

    @Test fun linkedClipWithAnUnsafeMapIsNotUnavailable() {
        val panel = answer(
            """
            {"rows":[{"playlistPanelVideoWrapperRenderer":{
              "primaryRenderer":{"playlistPanelVideoRenderer":{"videoId":"vidAtv00001"}},
              "counterpart":[{"counterpartRenderer":{"playlistPanelVideoRenderer":{"videoId":"clip0000001"}}}]
            }}]}
            """,
        )
        val clip = YtmParse.linkedClip("vidAtv00001", panel, durationMs) ?: error("expected the linked clip")
        assertEquals("clip0000001", clip.videoId)
        assertNull(ytmProviderReady("ytm:vidAtv00001", "https://www.youtube.com/watch?v=${clip.videoId}", clip.segments))
    }
}
