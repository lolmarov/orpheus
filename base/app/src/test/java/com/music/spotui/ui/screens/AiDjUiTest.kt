package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.music.spotui.ai.AiDjQueueEntry
import com.music.spotui.ai.AiDjSessionState
import com.music.spotui.ai.DjCharacterMode
import com.music.spotui.ai.DjIdea
import com.music.spotui.ai.DjSessionPhase
import com.music.spotui.ai.OrbitalAlbumArt
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.theme.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class AiDjUiTest {

    @get:Rule
    val rule = createComposeRule()

    @Before
    fun setUp() {
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, RuntimeEnvironment.getApplication())
    }

    private fun sampleCovers(count: Int): List<AiDjCoverItem> = (0 until count).map { idx ->
        AiDjCoverItem(
            key = "album-$idx",
            title = "Album $idx",
            artist = "Artist $idx",
            coverUri = "https://example.com/cover-$idx.jpg",
        )
    }

    private fun sampleIdeas(): List<AiDjIdeaItem> = listOf(
        AiDjIdeaItem(
            id = "idea-1",
            title = "ОСТ «Гачиакуты»",
            subtitle = "Из любимых саундтреков",
            queryPrompt = "ОСТ Гачиакуты",
            coverUri = "https://example.com/ost.jpg",
            isDiscovery = false,
        ),
        AiDjIdeaItem(
            id = "idea-2",
            title = "Французская электроника",
            subtitle = "Попробуйте новое",
            queryPrompt = "Французская электроника",
            coverUri = "https://example.com/elec.jpg",
            isDiscovery = true,
        ),
    )

    // -------------------------------------------------------------------------
    // 1. Orbital math & occluded swap invariants (ported from dj-ui.test.cjs)
    // -------------------------------------------------------------------------

    private fun stepFraction(motion: Double): Double =
        (AiDjOrbitMath.HOLD_MS + motion * AiDjOrbitMath.TURN_MS) / AiDjOrbitMath.STEP_MS

    private fun framesPerPeriod(fps: Int) = AiDjOrbitMath.PERIOD_MS * fps / 1000.0

    @Test
    fun newCoverComesOutFromBehindTheRightLeaderBeforeTheLeftTakesOver() {
        for (count in 3..9) {
            repeat(count) { turn ->
                fun at(f: Double) = AiDjOrbitMath.evaluate((turn + stepFraction(f)) * 2 * PI / 3, count, false)
                val before = at(0.29).single { it.slot == 1 }
                val under = at(1.0 / 3).single { it.slot == 1 }
                assertEquals((turn + count - 1) % count, before.coverIndex)
                assertTrue(under.isOccludedForSwap)
                assertEquals((turn + 2) % count, under.coverIndex)
                val emerging = at(0.43)
                val rear = emerging[under.sleeveIndex]
                val leader = emerging.maxBy { it.zIndex }
                assertEquals(0, leader.slot)
                assertTrue(rear.xFraction > 0 && rear.xFraction < leader.xFraction)
                assertTrue(rear.xFraction - rear.scale / 2 < leader.xFraction - leader.scale / 2)
                for (frames in listOf(emerging, at(0.5), at(0.57))) {
                    val back = frames.minBy { it.zIndex }
                    assertEquals(under.sleeveIndex, back.sleeveIndex)
                    assertEquals(under.coverIndex, back.coverIndex)
                    assertTrue(back.visible && !back.isOccludedForSwap)
                    assertEquals(1f, back.alpha, 0f)
                }
            }
        }
    }

    @Test
    fun orbitChangesDepthOnlyWithSeparatedFrontCoversAndHidesSwaps() {
        fun halfWidth(frame: AiDjSleeveFrame, rotation: Double = 0.0): Double {
            val angle = Math.toRadians(frame.rotationDeg - rotation)
            return frame.scale * (kotlin.math.abs(kotlin.math.cos(angle)) + kotlin.math.abs(sin(angle))) / 2
        }
        var changes = 0
        var swaps = 0
        var previous = AiDjOrbitMath.evaluate(0.0, 9, false)
        for (tick in 1..(3 * framesPerPeriod(120)).roundToInt()) {
            val frames = AiDjOrbitMath.evaluate(tick * 2.0 * PI / framesPerPeriod(120), 9, false)
            val front = frames.maxBy { it.zIndex }
            val old = previous.maxBy { it.zIndex }
            if (old.sleeveIndex != front.sleeveIndex) {
                changes++
                for (pair in listOf(previous, frames)) {
                    val left = pair[front.sleeveIndex]
                    val right = pair[old.sleeveIndex]
                    assertTrue(left.xFraction + halfWidth(left) < right.xFraction - halfWidth(right))
                }
            }
            frames.filter { it.isOccludedForSwap }.forEach { rear ->
                swaps++
                val angle = Math.toRadians(front.rotationDeg)
                val dx = rear.xFraction - front.xFraction
                for (size in listOf(128.0, 164.0)) {
                    val dy = (rear.yDp - front.yDp) / size
                    val limit = front.scale / 2 - halfWidth(rear, front.rotationDeg)
                    assertTrue(kotlin.math.abs(dx * kotlin.math.cos(angle) + dy * sin(angle)) < limit)
                    assertTrue(kotlin.math.abs(dy * kotlin.math.cos(angle) - dx * sin(angle)) < limit)
                }
            }
            previous = frames
        }
        assertEquals(9, changes)
        assertTrue(swaps >= 9)
    }

    @Test
    fun orbitCyclesAllNineUniqueCoversContinuouslyAndRepeatsAtStepNine() {
        val coverCount = 9
        val frontSequence = mutableListOf<Int>()
        val swapFrac = stepFraction(0.5 - sin(PI / 18.0))

        for (n in 0 until coverCount) {
            val atStep = AiDjOrbitMath.evaluate(
                phaseRad = n * 2.0 * PI / 3.0,
                coverCount = coverCount,
                still = false,
            )
            val front = atStep.maxBy { it.zIndex }
            frontSequence += front.coverIndex

            // Sample at least 30 frames per second, including both ends of a step.
            val samples = kotlin.math.ceil(framesPerPeriod(30) / 3).toInt()
            var prev = AiDjOrbitMath.evaluate(
                phaseRad = n * 2.0 * PI / 3.0,
                coverCount = coverCount,
                still = false,
            )
            for (sub in 1..samples) {
                val cur = AiDjOrbitMath.evaluate(
                    phaseRad = (n + sub.toDouble() / samples) * 2.0 * PI / 3.0,
                    coverCount = coverCount,
                    still = false,
                )
                for (j in 0 until 3) {
                    val dx = (cur[j].xFraction - prev[j].xFraction) * 164.0
                    val dy = cur[j].yDp - prev[j].yDp
                    assertTrue(
                        "Discontinuity in sleeve $j at turn $n sub $sub: dx=$dx dy=$dy",
                        hypot(dx, dy) < 6.0,
                    )
                    assertEquals("Sleeve opacity stays opaque (no fade-out gap)", 1f, cur[j].alpha, 0.0001f)
                }
                prev = cur
            }

            // Verify rear texture swap happens exactly at p = 0.25 while 100% occluded behind front cover.
            val beforeSwap = AiDjOrbitMath.evaluate(
                phaseRad = (n + swapFrac - 1e-7) * 2.0 * PI / 3.0,
                coverCount = coverCount,
                still = false,
            )
            val afterSwap = AiDjOrbitMath.evaluate(
                phaseRad = (n + swapFrac + 1e-7) * 2.0 * PI / 3.0,
                coverCount = coverCount,
                still = false,
            )
            assertNotEquals(
                "Rear cover index must swap at p = 0.25 on turn $n",
                beforeSwap.map { it.coverIndex },
                afterSwap.map { it.coverIndex },
            )

            // At p = 0.25: front (slot 0, 30°) and rear (slot 1, 150°) align horizontally & in tilt,
            // with rear strictly smaller and behind front (100% occluded).
            val atSwap = AiDjOrbitMath.evaluate(
                phaseRad = (n + swapFrac) * 2.0 * PI / 3.0,
                coverCount = coverCount,
                still = false,
            )
            val frontSleeve = atSwap.first { it.slot == 0 }
            val rearSleeve = atSwap.first { it.slot == 1 }
            assertEquals("Front and rear centers must match horizontally at p=0.25", frontSleeve.xFraction, rearSleeve.xFraction, 1e-4)
            assertEquals("Front and rear tilts must match at p=0.25", frontSleeve.rotationDeg, rearSleeve.rotationDeg, 1e-3)
            assertTrue("Front sleeve must sit above rear sleeve", frontSleeve.zIndex > rearSleeve.zIndex)
            assertTrue("Rear sleeve must be smaller than front sleeve", rearSleeve.scale < frontSleeve.scale)
            assertTrue("Rear sleeve must be marked occluded at p=0.25", rearSleeve.isOccludedForSwap)
            assertFalse("Front sleeve must never be marked occluded", frontSleeve.isOccludedForSwap)
        }

        assertEquals("All 9 covers must visit front once per 27s cycle", 9, frontSequence.toSet().size)
        val atStepNine = AiDjOrbitMath.evaluate(
            phaseRad = 9 * 2.0 * PI / 3.0,
            coverCount = coverCount,
            still = false,
        ).maxBy { it.zIndex }.coverIndex
        assertEquals("Step 9 must wrap back to step 0 front cover", frontSequence.first(), atStepNine)
    }

    @Test
    fun textureHoldControllerNeverSwapsVisibleSleeveMidGapWhenBitmapLoadsLate() {
        val controller = AiDjSleeveTextureController()
        // Initial display for sleeve 0 is cover A (loaded).
        assertEquals(
            "cover-A",
            controller.resolveDisplayedKey(
                sleeveIndex = 0,
                targetKey = "cover-A",
                isTargetLoaded = true,
                isOccluded = false,
                stillMode = false,
            ),
        )
        // At occlusion window, target changes to cover B, which is NOT loaded yet -> hold cover-A!
        assertEquals(
            "cover-A",
            controller.resolveDisplayedKey(
                sleeveIndex = 0,
                targetKey = "cover-B",
                isTargetLoaded = false,
                isOccluded = true,
                stillMode = false,
            ),
        )
        // Later, cover B finishes loading asynchronously while sleeve is VISIBLE (mid-gap) -> MUST STILL HOLD cover-A!
        assertEquals(
            "cover-A",
            controller.resolveDisplayedKey(
                sleeveIndex = 0,
                targetKey = "cover-B",
                isTargetLoaded = true,
                isOccluded = false,
                stillMode = false,
            ),
        )
        // Next time sleeve is occluded and cover B is ready -> swap cleanly to cover-B!
        assertEquals(
            "cover-B",
            controller.resolveDisplayedKey(
                sleeveIndex = 0,
                targetKey = "cover-B",
                isTargetLoaded = true,
                isOccluded = true,
                stillMode = false,
            ),
        )
    }

    @Test
    fun orbitIsFrameRateSmoothAt60HzForEverySleeveAcrossStepTransitions() {
        val frames = (0..framesPerPeriod(60).roundToInt()).map { t ->
            AiDjOrbitMath.evaluate(
                phaseRad = 2.0 * PI * t / framesPerPeriod(60),
                coverCount = 9,
                still = false,
            )
        }
        for (sleeve in 0..2) {
            for (i in 1 until frames.size) {
                val prev = frames[i - 1][sleeve]
                val cur = frames[i][sleeve]
                assertTrue(
                    "60Hz rotation jump for sleeve $sleeve at frame $i: ${cur.rotationDeg - prev.rotationDeg}",
                    abs(cur.rotationDeg - prev.rotationDeg) < 0.60,
                )
                assertTrue(
                    "60Hz scale jump for sleeve $sleeve at frame $i: ${cur.scale - prev.scale}",
                    abs(cur.scale - prev.scale) < 0.008,
                )
                if (i >= 2) {
                    val before = frames[i - 2][sleeve]
                    val secondRotation = abs(cur.rotationDeg - 2.0 * prev.rotationDeg + before.rotationDeg)
                    val secondScale = abs(cur.scale - 2.0 * prev.scale + before.scale)
                    assertTrue(
                        "60Hz rotation acceleration spike for sleeve $sleeve at frame $i: $secondRotation",
                        secondRotation < 0.1,
                    )
                    assertTrue(
                        "60Hz scale acceleration spike for sleeve $sleeve at frame $i: $secondScale",
                        secondScale < 0.001,
                    )
                }
            }
        }
    }

    @Test
    fun textureWindowTransitionsAt120HzKeepRearSquareInsideLeaderAtBothSizes() {
        fun halfWidth(frame: AiDjSleeveFrame, referenceRotationDeg: Double): Double {
            val delta = Math.toRadians(frame.rotationDeg - referenceRotationDeg)
            return frame.scale * (abs(cos(delta)) + abs(sin(delta))) / 2.0
        }
        fun assertRearFullyInsideLeader(
            rear: AiDjSleeveFrame,
            leader: AiDjSleeveFrame,
            sizeDp: Double,
            label: String,
        ) {
            val angle = Math.toRadians(leader.rotationDeg)
            val dx = rear.xFraction - leader.xFraction
            val dy = (rear.yDp - leader.yDp) / sizeDp
            val limit = leader.scale / 2.0 - halfWidth(rear, leader.rotationDeg)
            val alongLeaderX = abs(dx * cos(angle) + dy * sin(angle))
            val alongLeaderY = abs(dy * cos(angle) - dx * sin(angle))
            assertTrue(
                "$label at ${sizeDp.roundToInt()}dp: alongX=$alongLeaderX alongY=$alongLeaderY limit=$limit",
                alongLeaderX < limit && alongLeaderY < limit,
            )
        }

        var transitions = 0
        var previous = AiDjOrbitMath.evaluate(0.0, 9, false)
        for (t in 1..framesPerPeriod(120).roundToInt()) {
            val current = AiDjOrbitMath.evaluate(2.0 * PI * t / framesPerPeriod(120), 9, false)
            for (sleeve in 0..2) {
                if (previous[sleeve].isOccludedForSwap == current[sleeve].isOccludedForSwap) continue
                transitions++
                for ((sideName, sideFrames) in listOf("before" to previous, "after" to current)) {
                    val rear = sideFrames[sleeve]
                    val leader = sideFrames.maxBy { it.zIndex }
                    assertTrue(
                        "Leader must not be the rear sleeve at transition t=$t",
                        leader.sleeveIndex != rear.sleeveIndex,
                    )
                    for (sizeDp in listOf(128.0, 164.0)) {
                        assertRearFullyInsideLeader(
                            rear = rear,
                            leader = leader,
                            sizeDp = sizeDp,
                            label = "swap window $sideName t=$t sleeve=$sleeve",
                        )
                    }
                }
            }
            previous = current
        }
        assertTrue("Expected six swap window transitions in a full cycle, got $transitions", transitions >= 6)
    }

    @Test
    fun visibleRotatedSquaresStaySeparatedOnXAtLeaderHandoffAt30And60HzWithSubframeShift() {
        fun halfExtentX(frame: AiDjSleeveFrame, sizeDp: Double): Double {
            val angle = Math.toRadians(frame.rotationDeg)
            return sizeDp * frame.scale * (abs(cos(angle)) + abs(sin(angle))) / 2.0
        }
        fun assertVisibleSquaresSeparatedOnX(frames: List<AiDjSleeveFrame>, sizeDp: Double, label: String) {
            val visible = frames.sortedByDescending { it.zIndex }.take(2)
            for (i in visible.indices) {
                for (j in i + 1 until visible.size) {
                    val a = visible[i]
                    val b = visible[j]
                    val centerDistance = abs(a.xFraction - b.xFraction) * sizeDp
                    val projectedHalfWidths = halfExtentX(a, sizeDp) + halfExtentX(b, sizeDp)
                    assertTrue(
                        "$label at ${sizeDp.roundToInt()}dp: X projections overlap " +
                            "(sleeves ${a.sleeveIndex}/${b.sleeveIndex}, distance=$centerDistance, " +
                            "halfWidths=$projectedHalfWidths)",
                        centerDistance > projectedHalfWidths,
                    )
                }
            }
        }

        val subframeShift = 0.37
        for (fps in listOf(30, 60)) {
            val frameCount = kotlin.math.ceil(framesPerPeriod(fps)).toInt()
            var previous: List<AiDjSleeveFrame>? = null
            var previousLeaderSleeve = -1
            var handoffs = 0
            for (k in 0 until frameCount) {
                val phaseRad = 2.0 * PI * (k + subframeShift) / framesPerPeriod(fps)
                val frames = AiDjOrbitMath.evaluate(phaseRad, 9, false)
                val leaderSleeve = frames.maxBy { it.zIndex }.sleeveIndex
                val prevFrames = previous
                if (prevFrames != null && leaderSleeve != previousLeaderSleeve) {
                    handoffs++
                    for (sizeDp in listOf(128.0, 164.0)) {
                        assertVisibleSquaresSeparatedOnX(
                            prevFrames,
                            sizeDp,
                            "fps=$fps frame=$k before leader $previousLeaderSleeve->$leaderSleeve",
                        )
                        assertVisibleSquaresSeparatedOnX(
                            frames,
                            sizeDp,
                            "fps=$fps frame=$k after leader $previousLeaderSleeve->$leaderSleeve",
                        )
                    }
                }
                previous = frames
                previousLeaderSleeve = leaderSleeve
            }
            assertTrue("Expected leader handoffs at $fps Hz, got $handoffs", handoffs >= 3)
        }
    }

    @Test
    fun originalFanPoseIsKeptAtZeroProgressAndInReducedMotion() {
        fun assertOriginalFanPose(frame: AiDjSleeveFrame, label: String) {
            val a = frame.slot * 2.0 * PI / 3.0
            assertEquals("$label xFraction", 0.48 * sin(a), frame.xFraction, 1e-9)
            assertEquals("$label rotationDeg", 15.0 * sin(a), frame.rotationDeg, 1e-9)
            assertEquals("$label scale", 0.87 + 0.13 * cos(a), frame.scale, 1e-9)
        }

        // p = 0 at the start of every step along the 60Hz rotation cycle (including step boundaries).
        for (step in 0..2) for (holdMs in listOf(0.0, 500.0, AiDjOrbitMath.HOLD_MS)) {
            val t = step * AiDjOrbitMath.STEP_MS + holdMs
            val frames = AiDjOrbitMath.evaluate(2.0 * PI * t / AiDjOrbitMath.PERIOD_MS, 9, false)
            frames.forEach { frame ->
                assertOriginalFanPose(frame, "p=0 t=$t sleeve=${frame.sleeveIndex}")
            }
        }

        // Reduced motion (still = true) must keep the same original fan pose regardless of phase.
        for (phaseRad in listOf(0.0, 0.37, PI / 3.0, 2.0 * PI / 3.0, 4.0 * PI / 3.0, 7.1)) {
            val frames = AiDjOrbitMath.evaluate(phaseRad, 9, true)
            frames.forEach { frame ->
                assertOriginalFanPose(frame, "still phase=$phaseRad sleeve=${frame.sleeveIndex}")
            }
        }
    }

    @Test
    fun staticDeckHandlesZeroOneTwoAndSingleAlbumOstCovers() {
        assertEquals(AiDjVisualMode.WAVEFORM_FALLBACK, AiDjDeckBuilder.visualMode(emptyList()))
        assertEquals(AiDjVisualMode.STATIC_DECK, AiDjDeckBuilder.visualMode(sampleCovers(1)))
        assertEquals(AiDjVisualMode.STATIC_DECK, AiDjDeckBuilder.visualMode(sampleCovers(2)))
        assertEquals(AiDjVisualMode.ORBITAL_DECK, AiDjDeckBuilder.visualMode(sampleCovers(3), hasTrack = false))
        assertEquals(AiDjVisualMode.ORBITAL_DECK, AiDjDeckBuilder.visualMode(sampleCovers(3), hasTrack = true))

        // Single-album OST collapses to 1 cover in active session.
        val ostTracks = (1..5).map { idx ->
            DualTrackItem(
                id = "ost-$idx",
                uri = "spotify:track:ost-$idx",
                title = "OST Track $idx",
                artist = "Taku Iwasaki",
                album = "Gachiakuta Original Soundtrack",
                coverUri = "https://example.com/gachiakuta.jpg",
                service = ServiceSource.SPOTIFY,
                playUrl = "spotify:track:ost-$idx",
            )
        }
        val activeOstCovers = AiDjDeckBuilder.buildActiveCovers(ostTracks.first(), ostTracks.drop(1))
        assertEquals(1, activeOstCovers.size)
        assertEquals("https://example.com/gachiakuta.jpg", activeOstCovers.first().coverUri)

        // Multi-album queue shows current release in front + up to 8 distinct upcoming releases (cap 9).
        val mixed = listOf(
            DualTrackItem(id = "t1", uri = "spotify:track:t1", title = "Song 1", artist = "A1", album = "Alb 1", coverUri = "https://ex/1.jpg", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:t1"),
            DualTrackItem(id = "t2", uri = "spotify:track:t2", title = "Song 2", artist = "A1", album = "Alb 1", coverUri = "https://ex/1.jpg", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:t2"),
            DualTrackItem(id = "t3", uri = "ytmusic:track:t3", title = "Song 3", artist = "A2", album = "Alb 2", coverUri = "https://ex/2.jpg", service = ServiceSource.YTM, playUrl = "ytmusic:track:t3"),
            DualTrackItem(id = "t4", uri = "spotify:track:t4", title = "Song 4", artist = "A3", album = "Alb 3", coverUri = "https://ex/3.jpg", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:t4"),
            DualTrackItem(id = "t5", uri = "spotify:track:t5", title = "Song 5", artist = "A4", album = "Alb 4", coverUri = "https://ex/4.jpg", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:t5"),
        )
        val activeMixed = AiDjDeckBuilder.buildActiveCovers(mixed.first(), mixed.drop(1))
        assertEquals(listOf("https://ex/1.jpg", "https://ex/2.jpg", "https://ex/3.jpg", "https://ex/4.jpg"), activeMixed.map { it.coverUri })
    }

    @Test
    fun dailyPreviewCoversPickTopSixByWeekListeningPlusThreeSeededLikesAndRespectEmptyProfile() {
        val nowMs = 1_765_800_000_000L
        val dayMs = 86_400_000L
        val events = listOf(
            AiDjListenSample("alb-1", "A1", "Art1", "https://ex/1.jpg", playedMs = 600_000L, atMs = nowMs - 1 * dayMs),
            AiDjListenSample("alb-2", "A2", "Art2", "https://ex/2.jpg", playedMs = 500_000L, atMs = nowMs - 2 * dayMs),
            AiDjListenSample("alb-3", "A3", "Art3", "https://ex/3.jpg", playedMs = 400_000L, atMs = nowMs - 3 * dayMs),
            AiDjListenSample("alb-4", "A4", "Art4", "https://ex/4.jpg", playedMs = 300_000L, atMs = nowMs - 4 * dayMs),
            AiDjListenSample("alb-5", "A5", "Art5", "https://ex/5.jpg", playedMs = 200_000L, atMs = nowMs - 5 * dayMs),
            AiDjListenSample("alb-6", "A6", "Art6", "https://ex/6.jpg", playedMs = 100_000L, atMs = nowMs - 6 * dayMs),
            // Older than 7 days -> must NOT enter top 6.
            AiDjListenSample("alb-old", "Old", "ArtOld", "https://ex/old.jpg", playedMs = 9_000_000L, atMs = nowMs - 8 * dayMs),
        )
        val likes = (7..12).map { i ->
            AiDjCoverItem("alb-$i", "Like $i", "Art$i", "https://ex/$i.jpg")
        }

        val first = AiDjDeckBuilder.buildDailyPreviewCovers(
            listens = events,
            liked = likes,
            hiddenKeys = setOf("alb-8"),
            profileId = "user-1",
            localDate = "2026-12-15",
            nowMs = nowMs,
        )
        val second = AiDjDeckBuilder.buildDailyPreviewCovers(
            listens = events,
            liked = likes,
            hiddenKeys = setOf("alb-8"),
            profileId = "user-1",
            localDate = "2026-12-15",
            nowMs = nowMs,
        )

        assertEquals(9, first.size)
        assertEquals("Deterministic for same profile + local day", first, second)
        assertEquals(listOf("alb-1", "alb-2", "alb-3", "alb-4", "alb-5", "alb-6"), first.take(6).map { it.key })
        assertFalse("Hidden album must be excluded", first.any { it.key == "alb-8" })
        assertFalse("Old >7d listen must not enter top 6", first.take(6).any { it.key == "alb-old" })

        val empty = AiDjDeckBuilder.buildDailyPreviewCovers(
            listens = emptyList(),
            liked = emptyList(),
            hiddenKeys = emptySet(),
            profileId = "fresh-user",
            localDate = "2026-12-15",
            nowMs = nowMs,
        )
        assertTrue("Empty profile yields 0 covers -> triggers Variant B", empty.isEmpty())
    }

    @Test
    fun animationPauseRulesAndVariantBDragMapping() {
        assertTrue(shouldAnimateAiDjVisual(hasTrack = false, isPlaying = false, isVisible = true, reduceMotion = false))
        assertTrue(shouldAnimateAiDjVisual(hasTrack = true, isPlaying = true, isVisible = true, reduceMotion = false))
        assertTrue(shouldAnimateAiDjVisual(hasTrack = true, isPlaying = false, isVisible = true, reduceMotion = false))
        assertFalse(shouldAnimateAiDjVisual(hasTrack = false, isPlaying = false, isVisible = false, reduceMotion = false))
        assertFalse(shouldAnimateAiDjVisual(hasTrack = false, isPlaying = false, isVisible = true, reduceMotion = true))

        assertEquals(AiDjCharacterMode.FAMILIAR, AiDjVariantBMath.modeForDragPosition(xPx = 10f, widthPx = 400f))
        assertEquals(AiDjCharacterMode.BALANCE, AiDjVariantBMath.modeForDragPosition(xPx = 150f, widthPx = 400f))
        assertEquals(AiDjCharacterMode.DISCOVERY, AiDjVariantBMath.modeForDragPosition(xPx = 250f, widthPx = 400f))
        assertEquals(AiDjCharacterMode.POPULAR, AiDjVariantBMath.modeForDragPosition(xPx = 390f, widthPx = 400f))
        assertEquals(AiDjCharacterMode.FAMILIAR, AiDjVariantBMath.modeForDragPosition(xPx = -20f, widthPx = 400f))
        assertEquals(AiDjCharacterMode.POPULAR, AiDjVariantBMath.modeForDragPosition(xPx = 500f, widthPx = 400f))
    }

    // -------------------------------------------------------------------------
    // 2. Compose UI interaction tests (ported from dj-ui.test.cjs + DJ.md)
    // -------------------------------------------------------------------------

    @Test
    fun idleScreenShowsVariantCNoAutoStartTwoIdeasAndNoHardcodedM83Subtitle() {
        var playClicks = 0
        val state = AiDjUiState(
            covers = sampleCovers(9),
            ideas = sampleIdeas(),
            characterMode = AiDjCharacterMode.BALANCE,
        )

        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = state,
                    actions = AiDjUiActions(onPlayPause = { playClicks++ }),
                    reduceMotion = true,
                )
            }
        }

        rule.onNodeWithText("ИИ DJ").assertIsDisplayed()
        rule.onNodeWithText("Ваш поток").assertIsDisplayed()
        rule.onNodeWithText("Знакомое и новое").assertIsDisplayed()
        rule.onNodeWithText("M83", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Tycho", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("ai_dj_cover_deck").assertIsDisplayed()
        rule.onNodeWithTag("ai_dj_waveform_fallback").assertDoesNotExist()
        rule.onNodeWithText("В плеер").assertDoesNotExist()
        rule.onNodeWithText("Включить личный поток").assertDoesNotExist()
        rule.onNodeWithContentDescription("Слушать").assertIsDisplayed()
        rule.onNodeWithContentDescription("Дальше").assertDoesNotExist()
        rule.onNodeWithContentDescription("Запустить запрос").assertIsNotEnabled()
        assertEquals(2, rule.onAllNodesWithTag("ai_dj_idea_row").fetchSemanticsNodes().size)
        assertEquals("Entering screen must NEVER auto-start playback", 0, playClicks)
    }

    @Test
    fun emptyProfileShowsVariantBFallbackAndSwitchesToDeckOnceTrackStarts() {
        var uiState by mutableStateOf(
            AiDjUiState(
                covers = emptyList(),
                ideas = sampleIdeas(),
            ),
        )

        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = uiState,
                    actions = AiDjUiActions(
                        onPlayPause = {
                            uiState = uiState.copy(
                                active = true,
                                isPlaying = true,
                                currentTrackTitle = "Midnight City",
                                currentTrackArtist = "M83",
                                covers = sampleCovers(1),
                            )
                        },
                    ),
                    reduceMotion = true,
                )
            }
        }

        rule.onNodeWithTag("ai_dj_waveform_fallback").assertIsDisplayed()
        rule.onNodeWithTag("ai_dj_cover_deck").assertDoesNotExist()

        rule.onNodeWithContentDescription("Слушать").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("ai_dj_cover_deck").assertIsDisplayed()
        rule.onNodeWithTag("ai_dj_waveform_fallback").assertDoesNotExist()
        rule.onNodeWithContentDescription("Пауза").assertIsDisplayed()
    }

    @Test
    fun ideaLaunchPauseStrictPromptFreeFlowAndStatusNoticeLifecycle() {
        var uiState by mutableStateOf(
            AiDjUiState(
                covers = sampleCovers(9),
                ideas = sampleIdeas(),
            ),
        )
        var openedPlayer = 0
        var submittedPrompt = ""
        var refreshedIdeas = 0
        var resetCount = 0

        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = uiState,
                    actions = AiDjUiActions(
                        onPlayPause = {
                            uiState = if (!uiState.active) {
                                uiState.copy(active = true, isPlaying = true, currentTrackTitle = "Awake", currentTrackArtist = "Tycho")
                            } else {
                                uiState.copy(isPlaying = !uiState.isPlaying)
                            }
                        },
                        onSkip = {
                            uiState = if (uiState.isStrictQuery) {
                                uiState.copy(
                                    isStrictQuery = false,
                                    isFullOrderOst = false,
                                    statusNotice = "Дальше — музыка для вас",
                                    currentTrackTitle = "Veridis Quo",
                                    currentTrackArtist = "Daft Punk",
                                )
                            } else {
                                uiState.copy(
                                    statusNotice = null,
                                    currentTrackTitle = "Space Song",
                                    currentTrackArtist = "Beach House",
                                )
                            }
                        },
                        onSelectIdea = { idea ->
                            uiState = uiState.copy(
                                active = true,
                                isPlaying = true,
                                isStrictQuery = true,
                                currentTrackTitle = "Fiery",
                                currentTrackArtist = "Taku Iwasaki",
                                statusNotice = null,
                                prompt = idea.queryPrompt,
                            )
                        },
                        onSubmitPrompt = { prompt ->
                            submittedPrompt = prompt
                            uiState = uiState.copy(
                                active = true,
                                isPlaying = true,
                                isStrictQuery = true,
                                isFullOrderOst = prompt.contains("целиком", ignoreCase = true),
                                currentTrackTitle = "The Purge Directive",
                                currentTrackArtist = "Taku Iwasaki",
                                prompt = prompt,
                            )
                        },
                        onSwitchToPersonalFlow = {
                            uiState = uiState.copy(
                                isStrictQuery = false,
                                isFullOrderOst = false,
                                prompt = "",
                                currentTrackTitle = "Awake",
                                currentTrackArtist = "Tycho",
                            )
                        },
                        onRefreshIdeas = { refreshedIdeas++ },
                        onOpenPlayer = { openedPlayer++ },
                        onReset = {
                            resetCount++
                            uiState = AiDjUiState(covers = sampleCovers(9), ideas = sampleIdeas())
                        },
                    ),
                    reduceMotion = true,
                )
            }
        }

        // Tap first idea -> starts immediately
        rule.onNodeWithText("ОСТ «Гачиакуты»").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("В эфире").assertIsDisplayed()
        rule.onNodeWithContentDescription("Пауза").assertIsDisplayed()
        rule.onNodeWithText("В плеер").assertIsDisplayed()
        rule.onNodeWithText("Fiery — Taku Iwasaki · Лучшее из OST").assertIsDisplayed()
        rule.onNodeWithText("Включить личный поток").assertIsDisplayed()

        // Pause preserves track and switches label to "Продолжить"
        rule.onNodeWithContentDescription("Пауза").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Продолжить").assertIsDisplayed()
        rule.onNodeWithText("На паузе").assertIsDisplayed()

        // "В плеер" callback works while paused
        rule.onNodeWithText("В плеер").performClick()
        assertEquals(1, openedPlayer)

        // Skip finishes strict OST -> shows "Дальше — музыка для вас" once, then clears on next skip
        rule.onNodeWithContentDescription("Дальше").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Дальше — музыка для вас · Veridis Quo — Daft Punk").assertIsDisplayed()

        rule.onNodeWithContentDescription("Дальше").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Дальше — музыка для вас", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Space Song — Beach House").assertIsDisplayed()

        // Submit full-order OST prompt
        rule.onNodeWithContentDescription("Запрос для DJ").performTextInput("ОСТ Гачиакуты целиком")
        rule.onNodeWithContentDescription("Запустить запрос").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals("ОСТ Гачиакуты целиком", submittedPrompt)
        rule.onNodeWithText("The Purge Directive — Taku Iwasaki · По порядку").assertIsDisplayed()

        // Switch to personal flow hides strict button
        rule.onNodeWithText("Включить личный поток").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Включить личный поток").assertDoesNotExist()
        rule.onNodeWithText("Awake — Tycho").assertIsDisplayed()

        // Refresh ideas & reset
        rule.onNodeWithContentDescription("Другие идеи").performClick()
        assertEquals(1, refreshedIdeas)

        rule.onNodeWithText("Сначала").performClick()
        rule.waitForIdle()
        assertEquals(1, resetCount)
        rule.onNodeWithText("Ваш поток").assertIsDisplayed()
        rule.onNodeWithText("В плеер").assertDoesNotExist()
    }

    @Test
    fun playerDjReturnBadgeShowsOnlyForActiveNonStaticAiDjIncludingPaused() {
        assertFalse(shouldShowPlayerAiDjBadge(AiDjSessionState(active = false, isStaticMix = false)))
        assertFalse(shouldShowPlayerAiDjBadge(AiDjSessionState(active = true, isStaticMix = true)))
        assertTrue(shouldShowPlayerAiDjBadge(AiDjSessionState(active = true, isStaticMix = false)))

        var badgeClicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                PlayerAiDjReturnBadge(
                    enabled = true,
                    onClick = { badgeClicks++ },
                )
            }
        }
        rule.onNodeWithContentDescription("Открыть ИИ DJ")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Открыть ИИ DJ")
            .performClick()
        assertEquals(1, badgeClicks)
    }

    // -------------------------------------------------------------------------
    // 3. Wave 2 dj-engine binding tests (#42 / #43 contract)
    // -------------------------------------------------------------------------

    @Test
    fun sessionStateToUiStateBindsAllEngineFieldsAndIsolatesStaticMix() {
        DjCharacterMode.entries.forEach { engineMode ->
            assertEquals(engineMode, engineMode.toUiMode().toEngineMode())
        }

        val track1 = DualTrackItem(
            id = "ost-1",
            uri = "spotify:track:ost-1",
            title = "Fiery",
            artist = "Taku Iwasaki",
            album = "Gachiakuta OST",
            coverUri = "https://ex/gachi.jpg",
            service = ServiceSource.SPOTIFY,
            playUrl = "spotify:track:ost-1",
        )
        val dailyCovers = listOf(
            OrbitalAlbumArt("daily-1", "Daily 1", "Art 1", "https://ex/d1.jpg", "40 мин за неделю"),
        )
        val ideas = listOf(
            DjIdea("id-1", "Ночной синт", "В вашем вкусе", "Ночной синтвейв", "https://ex/i1.jpg", false),
            DjIdea("id-2", "Открытия джаза", "Попробуйте новое", "Японский джаз", "https://ex/i2.jpg", true),
        )

        val liveState = AiDjSessionState(
            active = true,
            isStaticMix = false,
            phase = DjSessionPhase.STRICT_QUERY,
            isPlaying = true,
            characterMode = DjCharacterMode.DISCOVERY,
            prompt = "ОСТ Гачиакуты целиком",
            currentIndex = 0,
            entries = listOf(AiDjQueueEntry(track = track1, waveNumber = 1, djLine = "", sessionTitle = "ОСТ")),
            statusNotice = "Часть треков недоступна",
            modeAppliesAfterCurrentNote = "Характер применится к личной волне после этого OST",
            personalIdeas = ideas,
            dailyOrbitalCovers = dailyCovers,
            isStrictQuery = true,
            isFullOrderOst = true,
        )

        val ui = liveState.toUiState(initialInput = "")
        assertTrue(ui.active)
        assertTrue(ui.isPlaying)
        assertEquals(AiDjCharacterMode.DISCOVERY, ui.characterMode)
        assertEquals("Fiery", ui.currentTrackTitle)
        assertEquals("Taku Iwasaki", ui.currentTrackArtist)
        assertEquals("Часть треков недоступна", ui.statusNotice)
        assertEquals("Характер применится к личной волне после этого OST", ui.modeNote)
        assertTrue(ui.isStrictQuery)
        assertTrue(ui.isFullOrderOst)
        assertEquals(1, ui.covers.size)
        assertEquals("https://ex/gachi.jpg", ui.covers.first().coverUri)
        assertEquals(listOf("id-1", "id-2"), ui.ideas.map { it.id })

        // PAUSED phase must report isPlaying == false even if boolean was stale.
        val pausedUi = liveState.copy(phase = DjSessionPhase.PAUSED, isPlaying = true).toUiState()
        assertFalse(pausedUi.isPlaying)
        assertTrue(pausedUi.hasTrack)

        // Static mix must NOT appear as an active AI DJ session; falls back to daily covers.
        val staticMixUi = liveState.copy(isStaticMix = true).toUiState()
        assertFalse(staticMixUi.active)
        assertFalse(staticMixUi.hasTrack)
        assertEquals(listOf("daily-1"), staticMixUi.covers.map { it.key })
    }

    @Test
    fun boundScreenShowsModeAppliesAfterCurrentNoteAndSupportsIdeaLongPressDismiss() {
        val engineState = AiDjSessionState(
            active = true,
            isStaticMix = false,
            phase = DjSessionPhase.STRICT_QUERY,
            isPlaying = true,
            characterMode = DjCharacterMode.POPULAR,
            prompt = "ОСТ Гачиакуты целиком",
            currentIndex = 0,
            entries = listOf(
                AiDjQueueEntry(
                    track = DualTrackItem(
                        id = "t1",
                        uri = "spotify:track:t1",
                        title = "The Purge Directive",
                        artist = "Taku Iwasaki",
                        album = "Gachiakuta OST",
                        coverUri = "https://ex/g.jpg",
                        service = ServiceSource.SPOTIFY,
                        playUrl = "spotify:track:t1",
                    ),
                    waveNumber = 1,
                    djLine = "",
                    sessionTitle = "ОСТ",
                ),
            ),
            modeAppliesAfterCurrentNote = "Характер применится после окончания OST",
            personalIdeas = listOf(
                DjIdea("idea-taste", "В духе M83", "По истории", "В духе M83", "", false),
                DjIdea("idea-disc", "Джаз-фьюжн", "Попробуйте новое", "Джаз-фьюжн", "", true),
            ),
            isStrictQuery = true,
            isFullOrderOst = true,
        )

        val dismissed = mutableListOf<String>()
        val selected = mutableListOf<String>()
        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = engineState.toUiState(),
                    actions = AiDjUiActions(
                        onSelectIdea = { selected += it.id },
                        onDismissIdea = { dismissed += it },
                    ),
                    reduceMotion = true,
                )
            }
        }

        rule.onNodeWithText("Характер применится после окончания OST").assertIsDisplayed()
        rule.onNodeWithText("В духе M83").performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals(listOf("idea-taste"), dismissed)
        assertTrue("Long-press dismiss must not launch the idea", selected.isEmpty())
    }

    @Test
    fun realSessionStateToScreenPipelineUnifiesCoversForCountsZeroThroughTwelveDuplicatesAndMissingArtwork() {
        fun makeEntry(
            id: String,
            album: String,
            artist: String = "Artist $id",
            coverUri: String = "https://example.com/$id.jpg",
        ) = AiDjQueueEntry(
            track = DualTrackItem(
                id = id,
                uri = "spotify:track:$id",
                title = "Track $id",
                artist = artist,
                album = album,
                coverUri = coverUri,
                service = ServiceSource.SPOTIFY,
                playUrl = "spotify:track:$id",
            ),
            waveNumber = 1,
            djLine = "",
            sessionTitle = "Поток",
        )

        fun sessionFor(entries: List<AiDjQueueEntry>) = AiDjSessionState(
            active = true,
            isStaticMix = false,
            phase = DjSessionPhase.FREE_FLOW,
            isPlaying = true,
            currentIndex = if (entries.isEmpty()) -1 else 0,
            entries = entries,
        )

        var uiState by mutableStateOf(sessionFor(emptyList()).toUiState())
        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = uiState,
                    actions = AiDjUiActions(),
                    reduceMotion = true,
                )
            }
        }

        // 0 covers -> WAVEFORM_FALLBACK
        assertEquals(0, uiState.covers.size)
        assertEquals(AiDjVisualMode.WAVEFORM_FALLBACK, AiDjDeckBuilder.visualMode(uiState.covers))
        rule.onNodeWithTag("ai_dj_waveform_fallback").assertIsDisplayed()
        rule.onAllNodesWithTag("ai_dj_cover_deck").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        // 1, 2, 3, 9, 12 distinct albums through real AiDjSessionState -> toUiState -> AiDjScreenContent
        for (count in listOf(1, 2, 3, 9, 12)) {
            val entries = (1..count).map { idx -> makeEntry("t$idx", "Album $idx", "Artist $idx", "https://ex/$idx.jpg") }
            val session = sessionFor(entries)
            val expectedCount = count.coerceAtMost(AiDjSessionState.MAX_ORBITAL_COVERS)
            val nextUi = session.toUiState()
            assertEquals(expectedCount, nextUi.covers.size)
            assertEquals(
                (1..expectedCount).map { "https://ex/$it.jpg" },
                nextUi.covers.map { it.coverUri },
            )
            assertEquals(
                AiDjDeckBuilder.buildActiveCovers(session.currentTrack, session.upcomingEntries.map { it.track }),
                nextUi.covers,
            )

            uiState = nextUi
            rule.waitForIdle()
            rule.onNodeWithTag("ai_dj_cover_deck").assertIsDisplayed()
            rule.onAllNodesWithTag("ai_dj_waveform_fallback").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        }

        // Missing artwork (blank coverUri) + duplicate album/artist collapses cleanly and still fills up to 9
        val messyEntries = listOf(
            makeEntry("blank-cur", "Blank Current", "Art 0", coverUri = ""),
            makeEntry("dup-1a", "Shared Album", "Main Artist, Feat A", coverUri = "https://ex/shared.jpg"),
            makeEntry("dup-1b", "  shared   album ", "Main Artist", coverUri = "https://ex/shared-dup.jpg"),
            makeEntry("blank-mid", "Blank Mid", "Art X", coverUri = "   "),
        ) + (2..10).map { idx ->
            makeEntry("valid-$idx", "Valid Album $idx", "Valid Artist $idx", "https://ex/v$idx.jpg")
        }
        val messyUi = sessionFor(messyEntries).toUiState()
        assertEquals(9, messyUi.covers.size)
        assertEquals("https://ex/shared.jpg", messyUi.covers.first().coverUri)
        assertTrue(messyUi.covers.none { it.coverUri.isBlank() })

        uiState = messyUi
        rule.waitForIdle()
        rule.onNodeWithTag("ai_dj_cover_deck").assertIsDisplayed()

        // All tracks missing artwork -> falls back to WAVEFORM_FALLBACK
        val allBlankUi = sessionFor(listOf(makeEntry("b1", "Alb 1", coverUri = ""), makeEntry("b2", "Alb 2", coverUri = " "))).toUiState()
        assertEquals(0, allBlankUi.covers.size)
        uiState = allBlankUi
        rule.waitForIdle()
        rule.onNodeWithTag("ai_dj_waveform_fallback").assertIsDisplayed()
    }
}
