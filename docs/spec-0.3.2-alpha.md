# Orpheus `v0.3.2-alpha` — Product & Technical Specification

> **Target Release:** `0.3.2-alpha` (`app.orpheus.music`, branch `orpheus-0.3.0-alpha`)  
> **Visual Spec:** [docs/orpheus-design.figcraft](file:///e:/Work/Projects/orpheus/docs/orpheus-design.figcraft) (`v0.3.0-alpha Redesign` + `v0.3.2-alpha Redesign Variants`)  
> **Status:** Approved by user — ready for vertical ticket execution (`docs/tickets-v0.3.2/`)

---

## Problem Statement

After real-device testing of `v0.3.1-alpha`, users face 11 interrelated quality, accuracy, and visual-craft issues across all three modes (`HUB`, `SPOTIFY`, `YTM`):
1. **AI DJ accuracy failures:** Specific soundtrack/franchise prompts (e.g., `"ОСТ Гачиакута"`) return only 1 track from the requested work while filling the rest of the queue with generic anime openings (`SPECIALZ`, `The Rumbling`, `unravel`), and mood prompts (`"спокойный вайб"`) leak jarring/unrelated personal taste tracks because of strict single-artist windowing, prompt bias, global chart/supermix pollution, and no candidate-level verification.
2. **YouTube Music Search, Covers, Search Chrome & Double-Like:** Searching official tracks/clips like `"Phantom Liberty"` misses `Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty` and official clips due to geo-locking (`gl="RU"`), missing search `params` filters, and row parsing omissions; YTM search thumbnails stay low-res (`?sqp=` crops / `w120-h120` metadata); the pinned search header overlaps the Android status bar and leaks taps through the gap below the search input into tracks behind it; and Double-Like matching from Spotify fails when YTM search misses the official track.
3. **Static Sound Bar (`Волна 64`):** The waveform scrubber uses a frozen 64-bar preset array identical across every track rather than reflecting the real loudness contour of each song at higher bar density.
4. **Playlist Collage Horizontal Seam & Style Options:** `HubCinemaPlaylistHeader` renders a `220.dp` clipped bottom box for its radial gradient, creating a sharp horizontal seam across the middle of the cover; users want 2 richer multi-cover (4–6 cover) variants selectable in Appearance settings alongside the classic 3-cover style.
5. **Spotify-cloned Mini-Player, "Слушать на" Clutter, and Quality Badge Flicker:** Hub still shows a Spotify-style flat MiniPlayer bar with unwanted "Слушать на" (`ic_devices` / Connect) controls; meanwhile, the player's quality badge (`SP · AAC 128 kbit/s`) resets and reloads from scratch every time the player sheet collapses and reopens.
6. **YouTube Clip Black Screen on Collapse/Reopen:** Collapsing and expanding the player while a YouTube Music clip is active detaches and recreates the `TextureView` without re-syncing/seeking the decoder, leaving a solid black video frame while audio plays.
7. **Cluttered Settings, Non-Functional Equalizer, Broken Transitions Screen & Missing Spotify/YTM Mix Continuity:** Settings contains dead/unwanted features (`Скрытые треки`, `Радио в эфире`, `Кнопки наушников: 15 с в подкастах`, `Перемешивание Orpheus`, `Spotify Connect` / `Cast`, `Показать романизацию`, `Частота экрана`, `Поворот экрана`), generic Tailwind/shadcn `white/10` boxes, misfiled items (`Язык и частота экрана`), `Другие источники текстов` defaulting to `false`, an Equalizer bypassed on 24/32-bit FLAC and inactive on native Spotify WebView, and a horizontally-clipped `Переходы` screen without working cross-engine transitions in Hub.
8. **Hub `Сегодня` — «Находки дня» Empty Save Duplicate:** `"Находки дня"` misclassifies 9 square song cards as wide videos and shows only `"Рекомендации для вас"` (duplicating Top Recommendations slot 2).
9. **Hub `Обзор` Flicker & Thin Variety:** Leaving and re-entering `Обзор` triggers `force = true` reloads every visit, causing shelves to pop in and disappear continuously while duplicating `Сегодня` and showing too few discovery shelves.
10. **Generic Settings Aesthetics:** Settings looks like AI-generated Tailwind/shadcn dark mode rather than intentional Studio Audio Console craft (`Variant B` in FigCraft).
11. **Missing Spotify `Радар новинок` Cover:** The Release Radar slot in `Главные рекомендации` displays a blank fallback cover when Spotify's personalized image shape isn't resolved.

---

## Solution

Deliver a cohesive upgrade (`v0.3.2-alpha`) that fixes every playback, search, feed, and AI DJ pipeline flaw at its root while elevating Orpheus Hub's visual identity according to the user's approved FigCraft choices:
- **Search & Double-Like:** Geo-neutral YTM catalog routing (`gl` override keeping `hl="ru"`), tab `params` search filtering, unclipped 600px+ cover upgrades, inset-safe touch-isolated search header.
- **Hub Discovery (`Сегодня` & `Обзор`) + Release Radar:** Accurate square-song detection in `"Находки дня"`, stable caching in `HubExploreScreen`, richer non-overlapping discovery shelves in `Обзор`, and guaranteed cover resolution for `Радар новинок`.
- **Media Reliability:** Automatic `TextureView` decoder re-sync on player reopen and persistent per-URI stream quality caching (`0 ms` re-display).
- **AI DJ 2.1:** Franchise/OST-aware album retrieval, relaxed single-artist window on targeted OSTs/albums, clean prompt isolation, and a fast Stage 3.5 LLM verification & reranker pass.
- **Unified Audio Engine:** One global Equalizer in Settings (24/32-bit PCM support in `EqualizerProcessor` + Android 9+ `DynamicsProcessing` for native Spotify WebView) and a redesigned `Переходы` screen with crossfade working across Spotify, YTM, and mixed Hub queues.
- **Approved Visual Redesign:** Settings **Variant B (Studio Audio Console)** with clean 8-section taxonomy (and all requested removals + `Другие источники текстов` defaulting to `true`), dedicated **Оформление** section featuring **Adaptive 96-bar loudness waveform** (Hub player only, Spotify + YTM) and **3 selectable Collage Header styles** (Variant A `MOSAIC_5` default, Variant B `GALLERY_6`, Variant C `CLASSIC_3` — all seamless without horizontal seams), and Hub-only **MiniPlayer Variant C (`VinylSplitPill`)** with `"Слушать на"` removed everywhere.

---

## User Stories

1. As a listener searching YouTube Music for `"Phantom Liberty"`, I want to find the official Dawid Podsiadło release and official 16:9 music videos directly in both Orpheus Hub and YTM modes, so search results match what I see on music.youtube.com over VPN.
2. As a user opening the Search tab, I want the search box cleanly below the phone status bar and impervious to accidental clicks in the gap above the filter chips, so I never accidentally skip tracks while searching.
3. As a user browsing YouTube Music search results, I want crisp 600px covers instead of cropped low-resolution thumbnails, so tracks and clips look sharp.
4. As a user holding the heart button on a Spotify track, I want Double-Like to reliably locate and like the exact counterpart on YouTube Music, so my dual-library stays in sync.
5. As a Hub user scrolling `Сегодня`, I want `"Находки дня"` to show diverse recommended songs instead of just a duplicate `"Рекомендации для вас"` card, so the feed delivers genuine daily discovery.
6. As a Hub user switching to and from `Обзор`, I want the Explore shelves to stay stable without flickering or vanishing every 5 seconds and to offer rich non-repetitive discovery across genres, decades, charts, and clips.
7. As a Hub user looking at `Главные рекомендации`, I want Spotify `"Радар новинок"` to display its real playlist artwork reliably, so the 2×2 grid looks complete.
8. As a user collapsing and reopening the player while watching a YouTube music video clip, I want video frames to resume immediately without turning into a black rectangle.
9. As a user minimizing and reopening the player during playback, I want the quality pill (`SP · AAC 128 kbit/s`, `YM · OPUS ...`) to stay visible immediately without vanishing and reloading every time.
10. As a user asking AI DJ for `"ОСТ Гачиакута"`, I want a cohesive queue of actual Gachiakuta OST tracks rather than 1 OST track padded with unrelated anime openings.
11. As a user asking AI DJ for `"спокойный вайб"`, I want an LLM-verified calm queue without jarring heavy/unrelated tracks mixed in.
12. As a listener tweaking the single Equalizer in Settings, I want audible frequency changes whether playing Spotify, YouTube Music, Hub mixed queues, or 24-bit FLAC extensions.
13. As a user opening `Переходы`, I want a clean, legible mode picker where `Выкл.`, `Плавный переход`, and `AutoMix` all fit on screen and smooth transitions work across Spotify, YTM, and mixed Hub queues.
14. As a Hub listener in the full player, I want a 96-bar sound bar that mirrors the actual loudness profile of both Spotify and YouTube Music songs, so quiet intros and loud choruses are visually distinct.
15. As a user opening Hub playlists or «Любимые треки», I want a seamless blurred collage header free of any horizontal banding across the middle, with the ability in `Оформление` to switch between `Мозаика 5` (default), `Галерея 6`, and `Классика 3`.
16. As a Hub user, I want the signature floating `VinylSplitPill` (Variant C) MiniPlayer without any `"Слушать на"` button cluttering any mode.
17. As a user navigating Settings, I want the Studio Console (Variant B) aesthetic divided into logical sections (`Аккаунты и сервисы`, `ИИ-подбор`, `Воспроизведение и аудио`, `Оформление`, `Загрузки и источники`, `Тексты песен`, `Система`, `О приложении`), free of cut features and generic dark-slate cards.
18. As a listener opening synced lyrics, I want `Другие источники текстов` enabled by default on fresh installs while keeping its toggle in Settings, and without the romanization clutter.

---

## Implementation Decisions

- **YTM API & Parsing (`api-ytmusic`):**
  - `YtmSessionManager` passes a non-geo-restricted country code when OS locale is `"RU"` (keeping UI language `"ru"`) so official tracks and clips remain searchable over VPN/global routing; `InnerTube.search` supports official YouTube Music tab `params` tokens (`SONGS`, `VIDEOS`, `ALBUMS`, `PLAYLISTS`, `ARTISTS`) consumed by filter views and Double-Like song lookup.
  - `YtmParse.readRow` checks `watchEndpoint` even when secondary `browseEndpoint` tokens exist inside runs, preventing official video clips from being dropped; `YtmParse.upgradeThumbnailUrl` strips `?sqp=`/`&rs=` query parameters on `i.ytimg.com` and stamps upgraded `600×600` (or `640×360`) dimensions on `Image`; `isWideCard` prioritizes `MUSIC_TWO_ROW_ITEM_THUMBNAIL_ASPECT_RATIO_SQUARE` over generic crop tags so square songs in `"Находки дня"` remain songs.
- **Hub Home, Explore & Spotify Cover Fallbacks (`HomeFeed`, `Api`, `SpotifyMore`, `HubExploreScreen`):**
  - `DualRecSection.itemCount()` avoids double-counting songs placed in both `cards` and `tracks`; `"Находки дня"` strips duplicate `"Рекомендации для вас"` when already present in Top Recommendations.
  - `HubExploreScreen` removes unconditional `force = true` from composition `LaunchedEffect` and invokes `loadExplore(force = false)`, while `HomeFeed.loadExplore` excludes sections already active in Hub `Сегодня`, fetches broader category pages, and maintains up to 10 stable alternating discovery shelves.
  - Spotify `Радар новинок` (`37i9dQZEVX` / Release Radar) resolves covers from Home, `madeForYou`, direct `playlists.info` fallback, or first track cover when artwork URLs are absent or formatted across `images.items`.
- **Search Overlay & Touch Isolation (`HubSearchScreen`):**
  - Pin search bar + filter chip strip inside a dedicated top `Column` with `statusBarsPadding()`, opaque background, and click-consuming `pointerInput` barrier above the scrolling results `LazyColumn`.
- **Clip Surface Resume & Stream Quality Persistence (`MusicVideo.kt`, `MusicVideoController.kt`, `PlayerMediaSession.kt`, `PlayerSheets.kt`, `SongPlayer.kt`):**
  - `PlayerMediaSession` pauses active clip video decoding while `surfaces == 0`, and re-attaches + `seekTo(CLOSEST_SYNC)` + resumes `playWhenReady` whenever `surfaces` transitions `0 → 1` or `TextureView.surfaceTextureListener.onSurfaceTextureAvailable` fires.
  - `StreamQualityCache` caches resolved quality strings (`SP · AAC ...`, `YM · OPUS ...`, `MC/TD · FLAC ...`) keyed by normalized `trackUri` outside composable `PlayerScreen` scope, rendering instantly on player reopen.
- **AI DJ 2.1 (`DjDirective`, `CatalogGateway`, `CandidateRetriever`, `WaveScorer`, `AiDjEngine`):**
  - Introduce `DjIntentMode.FRANCHISE_OST` (with album-search + `albumTracks` retrieval on `CatalogGateway`), relax `ARTIST_WINDOW_SIZE` when targeting a named OST/composer/album, suppress global chart/supermix/unrelated `TasteIsland` injection on `FRANCHISE_OST` and `EXPLICIT_THEME`/`MOOD_ACTIVITY` when unblended, and clean sample anime prompt bias.
  - Add Stage 3.5 `CandidateVerifier` (fast second LLM call on candidate shortlist JSON returning strictly verified track IDs + ordering + honest short-queue retention when the theme catalog itself is small, falling back safely to deterministic scoring if the LLM request fails).
- **Unified Equalizer & Cross-Mode Transitions (`EqualizerProcessor`, `SystemEqBridge`, `LocalPlayer`, `SongPlayer`, `TransitionPref`):**
  - Extend `EqualizerProcessor` to decode/process `PCM_24BIT`, `PCM_24BIT_BIG_ENDIAN`, and `PCM_32BIT` alongside `16BIT` and `FLOAT`.
  - Add Android 9+ (`minSdk 29`) `DynamicsProcessing` 10-band EQ controller tracking `EqualizerPref` frequencies/gains/preamp whenever `!LocalPlayer.active.value` (Spotify WebView playback), automatically bypassed/reset when `LocalPlayer.active.value` handles EQ directly.
  - Implement smooth cross-engine handoff fade when Hub queues switch between Spotify WebView and `LocalPlayer` (YTM/extension/local), and verify fade behavior across all three app modes.
- **UI & Preferences Overhaul (`SettingsScreen`, `EqualizerScreen`, `TransitionsRow`, `SettingsPref`, `PlayerPreferences`, `WaveformEnvelopeStore`, `HubCinemaPlaylistHeader`, `AppComponents`):**
  - Apply Studio Console (**Variant B**) styling across Settings & sub-screens (2×2 top status telemetry cards, crisp `8.dp` radius, tabular values, zero `white/10` generic cards).
  - Remove dead settings/components (`Скрытые треки`, `Радио в эфире`, `Кнопки наушников 15 с`, `Перемешивание Orpheus` setting toggle, `Spotify Connect`, `Cast`, `DevicesSheet` / `"Слушать на"`, `Показать романизацию`, `Частота экрана`, `Поворот экрана`); default `Другие источники текстов` (`KEY_LYRICS_EXTRA`) to `true`.
  - Add `Оформление` category housing **Soundbar 96 (Hub adaptive loudness waveform)** vs `Чистая лента` and **Collage Style** (`MOSAIC_5` default, `GALLERY_6`, `CLASSIC_3`), fixing the clipped `220.dp` gradient box seam across all 3 collage modes.
  - Build `WaveformEnvelopeStore` computing 96-bar loudness envelopes (`TrackAnalysis.barDb` / background decoder / Spotify preview+fallback) rendered in `OrpheusWaveformScrubber` exclusively in `AppMode.HUB` for both Spotify and YTM tracks.
  - Render Hub-only `MiniPlayer` **Variant C (`VinylSplitPill`)** with overhanging cover art breaking the top bar edge, Double-Like heart, and tactile Play/Pause capsule while removing `"Слушать на"` everywhere.

---

## Testing Decisions

- **Boundary-based unit verification:** Test external contracts of parsers, repositories, audio processors, matchers, and scorers via JVM unit tests (`:api:test`, `:api-ytmusic:test`, `:api-spotify:test`, `:automix:test`, `:app:testDebugUnitTest`).
- **Key modules under test:**
  - `YtmParseTest` / `InnerTubeSearchTest`: geo parameter overrides, search tab `params`, `i.ytimg.com` `?sqp=` cleanup, square song classification in `"Находки дня"`, official video row parsing.
  - `HomeFeedTest` / `DualHomeMergeTest`: `"Находки дня"` rich items, `Explore` non-duplication & stable cache, `Радар новинок` cover resolution fallback.
  - `AiDjEngineTest` / `WaveScorerTest`: `FRANCHISE_OST` album retrieval, relaxed artist window, Stage 3.5 LLM verifier pass & fallback, mood accuracy filtering.
  - `EqualizerProcessorTest` & `TrackWaveformTest`: 24/32-bit PCM equalization & flat bit-exact bypass, 96-bar normalization & caching.
  - `StreamQualityCacheTest`, `ClipSessionTest`, `ScrubberGeometryTest`, `SettingsPrefTest`: quality label persistence, video surface resume intent, 96-bar geometry, `KEY_LYRICS_EXTRA` default `true`, collage style defaults.

---

## Out of Scope

- Native Spotify (`AppMode.SPOTIFY`) and native YTM (`AppMode.YTM`) full UI theme rewrites (they must retain original Spotify/YTM home, search, playlist headers, and native mini-bar looks minus `"Слушать на"`).
- Podcast/audiobook features (`Features.PODCASTS` remains `false`).
- Spotify Connect / Google Cast / DLNA playback (explicitly removed per user request).

---

## Further Notes

- All living documentation (`Plan.md`, `DESIGN.md`, `PRODUCT.md`, `docs/ARCHITECTURE.md`) must stay synchronized as tickets `01`–`07` complete.
- Ticket execution uses `1 Hydrogen session = 1 vertical ticket` strictly on branch `orpheus-0.3.0-alpha`.
