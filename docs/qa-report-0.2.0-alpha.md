# QA Report — Orpheus v0.2.0-alpha (Ticket 07)

- **Branch:** `orpheus-0.2.0-alpha`
- **Scope:** Ticket 07 (`docs/tickets-v0.2/07-qa-polish-lint-and-verification.md`) — final QA audit, lifecycle/UI/lint polish, and full debug verification against `docs/spec-0.2.0-alpha.md`, `DESIGN.md`, Tickets `01`–`06`, and FigCraft pages `v0.2.0-alpha Redesign` and `v0.2.0-alpha Final & Double Like` in `docs/orpheus-design.figcraft`.
- **Release build policy:** Release APK / `assembleRelease` was NOT built per Ticket 07 constraints. Version strings remain unchanged (`v0.2.0-alpha` version bump belongs to a separate release commit, matching the `v0.1.0-alpha` workflow).

---

## 1. Defects Found and Fixed (Ticket 07)

| Area | File | Issue | Fix |
| :--- | :--- | :--- | :--- |
| **YTM Samples Playback** | `base/app/src/main/java/com/music/spotui/ui/screens/YtmSamplesScreen.kt` | `LaunchedEffect(pagerState.currentPage, items)` re-triggered whenever `loadMoreSamples()` appended continuation items, restarting the active sample clip and resetting `userPaused = false`. | Keyed clip preparation on `LaunchedEffect(pagerState.currentPage, currentVideoId)` (`currentSample?.videoId`) and split next-clip `YouTubeSource.info` prefetch into `LaunchedEffect(pagerState.currentPage, nextVideoId)`. |
| **YTM Samples / PlayerSheet Audio Overlap** | `base/app/src/main/java/com/music/spotui/ui/screens/YtmSamplesScreen.kt` | Opening `PlayerSheet` over `Samples` or resuming the lifecycle with `PlayerSheet` open could leave the Samples `ExoPlayer` racing against `SongPlayer` / `LocalPlayer`. | Added `LaunchedEffect(playerSheetOpen, exoPlayer)` to set `userPaused = true` and pause `exoPlayer` when `PlayerSheet.open.value` becomes `true`, and updated the `ON_RESUME` lifecycle observer to check `!PlayerSheet.open.value` and pause `SongPlayer` / `LocalPlayer` before resuming `exoPlayer`. |
| **TextureView / PlayerView Detachment** | `base/app/src/main/java/com/music/spotui/ui/screens/YtmSamplesScreen.kt`, `base/app/src/main/java/com/music/spotui/ui/screens/PlayerScreen.kt` | `AndroidView` blocks for `Samples` (`TextureView`) and `CanvasVideo` (`PlayerView` backed by singleton `CanvasPlayer.exo`) lacked `onRelease` cleanup callbacks on view disposal. | Added `onRelease` on `Samples` (`if (textureView === tv) textureView = null; exoPlayer.clearVideoTextureView(tv)`) and on `CanvasVideo` (`it.player = null`). |
| **Android Lint & KTX Hygiene** | `PlayerScreen.kt`, `MusicVideo.kt`, `YtmSamplesScreen.kt` | Baseline lint reported `AutoboxingStateCreation` (x3 in `PlayerScreen.kt`), `DefaultLocale` (`String.format` in `MusicVideo.kt`), and `UseKtx` (`Uri.parse` x2 in `YtmSamplesScreen.kt`). | Switched `PlayerScreen.kt` states to `mutableFloatStateOf(1f)` and `mutableLongStateOf(position())`; passed `Locale.ROOT` in `MusicVideo.kt` (`formatClipTime`); replaced `Uri.parse(...)` with `.toUri()` (`androidx.core.net.toUri`) in `YtmSamplesScreen.kt`. |
| **Unused v0.2 Stub Strings & Stale KDoc** | `values/strings.xml`, `values-ru/strings.xml`, `LyricsScreen.kt` | Six unused Ticket 01/03/05 placeholder string keys remained in EN/RU `strings.xml`, triggering `UnusedResources`; `LyricsScreen` KDoc still referenced removed `Aa` and Queue actions. | Removed the 6 unused resource keys (`mode_hub_title`, `mode_ytm_stub_subtitle`, `mode_spotify_stub_subtitle`, `explore_stub_subtitle`, `explore_open_releases`, `ytm_samples_placeholder_subtitle`) from EN and RU resources and updated `LyricsScreen` KDoc. |

---

## 2. Spec & FigCraft Compliance Audit (Tickets 01–06)

| Ticket | Spec & FigCraft Coverage | Verified Components / Implementation | Status |
| :--- | :--- | :--- | :--- |
| **01 — Player Editorial Minimal** | `01_Final_Player_Wave64`, `02_Final_Player_CleanRail`, `03_Settings_Appearance_Scrubber`, `GlassDock`, `CleanStudioRail` | No `OrpheusFiligree` watermark remains; fullscreen Canvas (`CanvasVideo`) + cover backdrop on `LyricsScreen` / `QueueScreen`; `PlayerQualitySourcePill` shown; `OrpheusUtilityDock` centers `Текст \| Очередь`; `ScrubberStylePref` switches `WAVE_64` and `CLEAN_RAIL` without top ticks; `LyricsScreen` omits bottom-left Queue and `Aa` controls. | Verified |
| **02 — Double Like Engine & Overlay** | `07_DoubleLike_All_States`, `SettingsScreen` switch, 150–550 ms hold, all player/list/video/samples entrypoints | Short tap mutates only native service; hold (150–550 ms) gated by `DoubleLikePref.on && spotifyConnected && ytmConnected`; root `DoubleLikeOverlayHost()` in `App.kt` positions 64 dp above anchor and clamps `>= 16.dp` from edges with all 4 phases (`Charging`, `DualLiked`, `PartialNotFound`, `DualUnliked`); wired across `PlayerScreen`, `ContextScreen`, `HubSearchScreen`, `SearchScreen`, `YtmModeScreens`, `MusicVideo`, `AppComponents` (MiniPlayer), and `YtmSamplesScreen`. | Verified |
| **03 — 3-Mode Shell & Bottom Bar** | `07_ModeSwitcher_And_Bars` | 50 dp `CenterModeOrb` with 26 dp `OrpheusLyreMark`, `1.25.dp` accent ring, and switcher-open-only glow (`0.12f` open / `0.0f` resting); symmetrical 3-bar `ic_library_big.xml`; `ModeSwitcherOverlay` expands active mode pill (`116.dp` vs `42.dp`); 5-slot tabs per mode (`HUB`, `SPOTIFY`, `YTM`) with safe fallback to `Routes.Home`; clean `SpotifyCreatePlaylistSheet` without AI DJ. | Verified |
| **04 — Hub Merge & YTM Badge** | Unified Hub recommendations, YTM attribution, AI DJ removal | `AllRecommendationsScreen` renders categorized carousels with Back; `YouTubeMusicBadge` draws authentic red disc + white ring + white triangle; AI DJ removed from `YtmHomeScreen` and `SpotifyCreatePlaylistSheet`; `DualHomeRepository` and `YtmLibrary` integrated cleanly. | Verified |
| **05 — Native YTM Parity (Home / Samples / Explore / Library)** | YTM Home Quick Picks & Listen Again, Samples short-video pager, Explore tiles/moods/charts/videos, Library filters/collections | `YtmHomeScreen` provides 4-row swipeable `HorizontalPager` Quick Picks + `Воспроизвести все`, 3-column Listen Again grid, dynamic shelves, and `continuation` pagination; `YtmSamplesScreen` plays short vertical clips via ExoPlayer; `YtmExploreScreen` provides 3 top tiles, 3-row moods, charts, and 16:9 videos; `YtmLibraryScreen` handles filters, sorting, liked songs, and collections. | Verified |
| **06 — Lossless v4.2.0 & Unified Offline** | `our-extensions/lossless` v4.2.0 (`versionCode: 39`), extension/YTM resolver routing, unified offline library | `our-extensions/lossless/manifest.json` (`versionCode: 39`), `main.js`, and `lossless-sources-4.2.0.zip` (flat `manifest.json` + `main.js` byte-identical to source); `ExtensionAudio`, `YtmAudioResolver`, `OfflineStore`, `OfflineCollections`, `OfflineDownloader`, `OfflineSwitchController`, `YtmPlayback`, and offline switches/libraries (`HubLibraryScreen`, `LibraryScreeen`, `YtmModeScreens`, `ContextScreen`, `SongOptionsSheet`, `LocalPlayer`, `DownloadsScreen`). | Verified |

---

## 3. Automated Verification Results

### 3.1 Gradle Compilation, Unit Tests & Lint

Executed in Windows environment (`JAVA_HOME = F:\DevTools\jdk17`, `ANDROID_HOME = F:\DevTools\android-sdk`, `GRADLE_USER_HOME = F:\DevTools\gradle-home`) from `base/`:

```powershell
.\gradlew.bat :extensions:test :api-ytmusic:test :automix:test :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug --no-configuration-cache "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```

- **Build Result:** `BUILD SUCCESSFUL in 8m 31s` (exit code `0`, 96 actionable tasks: 23 executed, 73 up-to-date).

#### Unit Test Summary (from JUnit XML reports)

| Module | Suites | Tests | Passed | Skipped | Failures | Errors |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| `:extensions` | 28 | 235 | 235 | 0 | 0 | 0 |
| `:api-ytmusic` | 2 | 25 | 25 | 0 | 0 | 0 |
| `:automix` | 10 | 171 | 171 | 0 | 0 | 0 |
| `:app` (`testDebugUnitTest`) | 114 | 767 | 767 | 0 | 0 | 0 |
| **Total** | **154** | **1,198** | **1,198** | **0** | **0** | **0** |

#### Android Lint Summary (`:app:lintDebug`)

- Report: `base/app/build/reports/lint-results-debug.sarif`
- **Total findings:** `634` (reduced from `646` baseline)
  - **Errors:** `0`
  - **Warnings:** `601`
  - **Notes / Info:** `33`
- Zero findings exist in `YtmSamplesScreen.kt` and `MusicVideo.kt`; no new findings were introduced in any modified files. Remaining items in `PlayerScreen.kt`, `LyricsScreen.kt`, and `values/strings.xml` are pre-existing baseline diagnostics.

### 3.2 Extension Verification (`our-extensions/lossless`)

| Command | Result | Details |
| :--- | :--- | :--- |
| `python check-manifest.py` | Pass (exit `0`) | `манифест годен: 5 действий, 2 настроек` |
| `node test-audio-source.js` | Pass (exit `0`) | `test-audio-source: ALL PASSED (3/3 scenarios)` |
| `node test-title.js` | Pass (exit `0`) | `итого: 21 верно, 0 ошибок` |
