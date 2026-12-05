# Orpheus v0.1.0-alpha — Полная спецификация (`/to-spec`)

**Статус:** `ready-for-agent`  
**Ветка разработки:** `orpheus-0.1.0-alpha` (точка отката: ветка `fork-2.2.0`, тег `pre-0.1.0-alpha`)  
**Дизайн-спека:** [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md) · **Прототип:** [prototype/index.html](file:///e:/Work/Projects/orpheus/prototype/index.html)

---

## Problem Statement

1. Текущая база Orpheus (форк MySpoti) поддерживает только Spotify, не имеет встроенной поддержки YouTube Music, а в коде накопились тяжёлые остатки удалённого режима `Immersive` (`ui/immersive/**`).
2. Слушателю, у которого часть любимой музыки, лайвов и игровых/аниме OST находится в Spotify, а часть (редкие ремиксы, каверы, концерты, клипы) — только в YouTube Music, приходится держать два отдельных приложения с разными очередями, разными библиотеками и разрозненным поиском.
3. При этом единый режим не должен ломать привычку пользоваться оригинальным Spotify или YouTube Music, когда нужен конкретный сервис, а встроенный ИИ DJ не должен быть «тупым» генератором из 15 случайных артистов или привязкой к последним 3 лайкам, если пользователь редко жмёт на сердечко.

---

## Solution

Orpheus `0.1.0-alpha` — клиент **2-в-1 (Spotify + YouTube Music)** на Android (Jetpack Compose / Material 3) в единой матовой ночной палитре Orpheus (`#0A0C12` фон, `#E6536D` акцент, градиент `#FF9052 → #FF4569 → #CA24A5` строго внутри векторной лиры логотипа):

1. **Три мгновенно переключаемых режима** через центральную круглую кнопку в нижней панели (плавающий переключатель над доком): **Хаб (Orpheus)**, **YouTube Music** (родной тёмный стиль YT Music `#030303`), **Spotify** (родной интерфейс Spotify).
2. **Обязательный старт и честная архитектура без локальных плейлистов:** при первом входе без аккаунтов открывается обязательный экран подключения минимум одного сервиса (`Spotify` и/или `YouTube Music`). Плейлисты и лайки живут напрямую в сервисах; в настройках доступен переключатель **«Двойной лайк»** (короткий тап `♥` лайкает в оба сервиса).
3. **Новый плеер Orpheus (`07`, `10`–`16`):** радиальное свечение под цвет обложки, скраббер в виде акустической волны, сквиркл Play/Pause, музыкальный заголовок без лишних ярлыков, нижняя панель **`Текст | Очередь`**, автоматический **Canvas по умолчанию** с тапом по экрану для скрытия интерфейса (как в Spotify), и **запоминаемый 2-позиционный переключатель `Аудио | Клип`**, который показывается только если у трека есть клип (в вертикальном `16:9` и горизонтальном полноэкранном виде).
4. **ИИ DJ 2.0 (без TTS-диктора, с универсальным BYOK API):** 4-этапный интеллектуальный движок (LLM-дирижёр `DjDirective` → глобальный multi-source поиск кандидатов → пассивная память вкусов `TasteMemory` + скорер популярности/динамики/анти-повторов → бесшовная оркестрация волн).

---

## User Stories

1. As a music listener, I want the legacy `Immersive` UI completely removed from the app shell and preferences, so that navigation is clean and maintainable.
2. As a new user, I want to be required to sign in to Spotify and/or YouTube Music before entering the Hub, so that all recommendations, likes, and playback work with real accounts.
3. As a user in Spotify, I want to keep my authentic Spotify WebView cookie session and playback controls untouched, so that Spotify features continue working reliably.
4. As a user in YouTube Music, I want to sign in via an official `music.youtube.com` WebView capturing `SAPISID` session cookies cleanly into `:api-ytmusic`, so that my YT Music library, Supermix, likes, playlists, and videos sync without brittle OAuth keys.
5. As a user of the bottom navigation bar, I want a flush circular Orpheus center button (`44×44 dp`) inside a 5-slot bar (`Главная · Обзор · [Центр] · Поиск · Медиатека`), so that I can switch between **Хаб**, **YouTube Music**, and **Spotify** with one tap.
6. As a user in YouTube Music mode, I want to see the authentic dark YouTube Music experience (`#030303`, mood chips, Quick Picks, Supermix, `16:9` video thumbnails), so that it feels native to YouTube Music.
7. As a user in Spotify mode, I want to use the authentic Spotify experience without forced Orpheus re-theming, so that native mode stays true to Spotify.
8. As a user on the Hub Home screen (`01`), I want to open Settings via my top-right profile avatar without a cluttered Settings button in the header, so that Home stays focused on music.
9. As a user on the Hub Home screen (`01`), I want an asymmetric Bento block containing Liked Spotify, Liked YT Music, quick **ИИ DJ** launch, and History, followed by 2×2 Main Recommendations (`Супермикс`, `Рекомендации для вас`, `Открытия недели`, `Новинки недели`) with `22×22 dp` bottom-left service squares, horizontal Spotify & YT Music shelves with working **`Все ›`**, and Recently Played, so that both catalogs live together naturally.
10. As a user opening Hub Explore (`05`), I want New Releases, Moods, interactive Current Charts (`Spotify | YT Music` switch), and YT Music `16:9` Videos & Lives, so that discovering across both platforms takes zero effort.
11. As a user searching in Hub (`03`), I want search results clearly grouped into separate `Spotify` and `YouTube Music` sections with clean `48×48 dp` covers without cramped corner badges, so that I always know which catalog each track comes from.
12. As a user adding a track to a playlist (`04`), I want the sheet to display ONLY playlists belonging to that track's own service (and NO local playlists), so that playlists stay synced natively.
13. As a dual-service user, I want a single tap on `♥` to add a track to BOTH Spotify and YouTube Music when the **«Двойной лайк»** toggle is enabled in Settings (with automatic cover/karaoke/8D filtering), without needing any long-press hold gesture.
14. As a listener using the Player (`10`, `11`), I want an acoustic waveform scrubber, a squircle Play/Pause button, a `+` playlist button in the top bar, and a subtle color-matched cover glow, so that the player feels modern and distinct.
15. As a Spotify listener, I want Canvas to play automatically by default blended smoothly into the matte `#0A0C12` UI, with zero manual `Canvas` switcher button in the player, so that visual motion stays effortless.
16. As a user viewing a Canvas (`14`), I want a single tap on the Canvas background to hide chrome/controls like Spotify (leaving only title, artist, service badge, and subtle restore hint) and a second tap to restore them, so that I can admire the artwork unobstructed.
17. As a listener on tracks with music videos (`12`, `13`), I want ONLY a 2-state **`Аудио | Клип`** toggle (which hides automatically when the track has no clip) whose preference is remembered permanently across tracks, and a **`Во весь экран ↗`** button to watch in full `844×390` landscape.
18. As a listener watching a music video (`12`), I want the Next Queue to remain unified across Spotify and YT Music audio/video tracks rather than filtering strictly to clips, so that my listening flow never gets trapped in video-only tracks.
19. As a listener tapping **Текст** (`15`), I want synced lyrics with highlighted current line, toggleable translation (`Перевод` via existing `LyricTranslate` & `LyricsRomanize`), font size button `Aa`, and compact bottom playback controls, so that foreign songs and OSTs are immediately understandable.
20. As a listener tapping **Очередь** (`16`), I want to view the mixed Spotify + YT Music queue with current track highlighted, tap to jump, reorder, or clear, without any unimplemented "Устройства" clutter inside the bottom dock.
21. As a power user configuring AI DJ (`09`), I want presets for **DeepSeek**, **Gemini**, **OpenAI**, and custom OpenAI-compatible URLs, where entering `Base URL` + `API Key` automatically calls `GET /models` and shows a searchable list of models, so that I can plug in any LLM key effortlessly.
22. As a listener using **ИИ DJ** (`07`), I want prompts like *"ОСТ популярный из аниме"*, *"Вайбовая лёгкая музыка под работу"*, or *"Драйв музыка"* to produce recognizable, cohesive, non-obscure tracks verified across both Spotify and YT Music, with ONE unified bottom AI DJ dock (`djLine` + **`↻ Новая волна`** + **`Направить ИИ…`**) and no duplicate `DJ` button or TTS voice.
23. As a listener who rarely presses Like or Skip, I want AI DJ to understand my long-term global taste passively (completed listens, replays, early skips, listening time-of-day, library history across Taste Islands) and continue generating fresh waves seamlessly in the background without ever repeating recent tracks.

---

## Implementation Decisions

### D1 — Removing Immersive & Orpheus Shell / Theme
- Delete `ui/immersive/**` and every Immersive/theme-style setting or preference key. Three modes ONLY: `AppMode.HUB`, `AppMode.YTM`, `AppMode.SPOTIFY`, switched via the flush `44×44 dp` circular center button inside the 5-slot bottom bar (`Главная · Обзор · [Orpheus] · Поиск · Медиатека`).
- **Orpheus Palette & Brand Rule:** Matte nocturnal background `#0A0C12`, surface `#131620`, elevated surface `#1B1F2E`, divider `#22293D`, solid coral primary `#E6536D`. Gradient `#FF9052 → #FF4569 → #CA24A5` is permitted **strictly** inside the Orpheus lyre stroke icon (imported from `assets/orpheus-logo.svg` SVG paths), never on cards/buttons.
- Spotify mode keeps current classic Spotify Compose screens; YT Music mode uses native dark `#030303` aesthetic with mood chips, Quick Picks, Supermix, and `16:9` clips shelf. **No** theme-sync toggle in Settings.

### D2 — `:api-ytmusic` Port & Mandatory Auth (`06`)
- Copy and adapt `:api-ytmusic` from `_archive/upstream-orpheon/base/api-ytmusic` into `base/api-ytmusic` and register it in `base/settings.gradle.kts`.
- YT Music auth uses official `music.youtube.com` inside Android `WebView`, capturing `SAPISID` / cookie jar into `SessionCookies` (same pattern as `YtmAccount.kt` + `InnerTube.kt`).
- On app launch, if **neither** Spotify nor YouTube Music has an active authenticated session, route strictly to mandatory Welcome screen (`06`, no "Skip" button). Navigating to Home unlocks as soon as 1+ service signs in.

### D3 — Dual Catalog Unified Domain & Strict Double Like (`04`)
- Maintain a unified dual-source facade (`DualCatalogService`) merging Spotify + YT Music home feeds, charts, search (grouped into separate `Spotify` and `YouTube Music` sections without corner badges on `48×48` list thumbs), and service-scoped playlist addition (showing ONLY playlists owned by `track.service`).
- **Double Like:** Configured via a single Settings toggle (`doubleLikeEnabled`). Short tap on `♥` always triggers like in native service; if `doubleLikeEnabled == true` and the secondary account is connected, `TrackMatcher` searches the partner catalog and rejects mismatches (karaoke, tribute, cover, nightcore, slowed/reverb, >±12s duration drift) before liking.

### D4 — Elevated Orpheus Player (`07`, `10`–`16`)
- **Top Header:** Down chevron (`36×36 dp`), musical context header (`● SPOTIFY · АЛЬБОМ / After Hours` or `● ИИ DJ · DEEPSEEK / Ночная сессия` — never display `CANVAS` or `КЛИП` as a top label), and `+` Add-to-Playlist (`36×36 dp`).
- **Artwork / Auto-Canvas (`10`, `11`, `14`):** Canvas runs automatically by default when `track.hasCanvas && canvasAndClipsEnabled`. In Canvas mode, the motion backdrop fills the upper region fading smoothly into `#0A0C12`; **tapping the Canvas backdrop toggles clean viewing mode (`14`)**, smoothly hiding chrome/controls while keeping track title, artist, service badge, and subtle restore hint visible.
- **Persistent `Аудио | Клип` (`12`, `13`):** 2-option pill rendered **only when `track.hasVideo == true`**. Preference (`AUDIO` vs `VIDEO`) is saved in DataStore/SharedPreferences and applies automatically on tracks that support video. Clip renders in portrait `16:9` with **`Во весь экран ↗`** launching full `Landscape` (`13`).
- **Waveform Scrubber & Transport:** Vertical acoustic bar scrubber + squircle Play/Pause (`78×58 dp`, `r:22 dp`). In standard non-DJ mode, bottom capsule holds **`Текст | Очередь`** (`Устройства` omitted for v0.1.0-alpha). Opening **Текст** renders `15` backed by existing `LyricsViewModel`, `LyricTranslate.kt`, and `LyricsRomanize.kt`; opening **Очередь** renders `16` with unified Spotify + YT Music queue.

### D5 — AI DJ 2.0 (Universal BYOK API + 4-Stage Intelligent Engine, No TTS)
- **Universal BYOK Client (`LlmClient`):** Works with DeepSeek (`https://api.deepseek.com/v1`), Gemini (`https://generativelanguage.googleapis.com/v1beta/openai`), OpenAI (`https://api.openai.com/v1`), or any custom URL via `/chat/completions` and `/models`. Entering Base URL + Key triggers `GET /models` with live model search (`09`).
- **4-Stage Music Director Pipeline (replaces naive "top 15 artists" prompting):**
  1. **Stage 1 — Intent & Musical Direction (`DjDirective` JSON):** Single structured LLM call turns user prompt (or auto-wave context) into strict JSON:
     - `intentMode`: `EXPLICIT_THEME | MOOD_ACTIVITY | ARTIST_SEED | OPEN_FLOW`
     - `tasteBlend`: `Float` (`0.0` = strictly match explicit prompt like anime OST without injecting unrelated user pop/rap likes; `0.85` = personal taste blend for *"поставь мне что-то в моём духе"* or open flow)
     - `popularityTier`: `MAINSTREAM_HITS | BALANCED | DEEP_CUTS` (so *"ОСТ популярный из аниме"* enforces mainstream hits, rejecting "3 калеки" obscure tracks!)
     - `energyArc`: `{ bpmMin, bpmMax, vocalPolicy: INSTRUMENTAL_PREFERRED | SOFT_VOCALS | ANY, dynamicsCurve: STEADY_FOCUS | RAMP_UP | WAVE_PEAKS }` (so *"вайбовая лёгкая музыка под работу"* prioritizes steady BPM 70–115, `SOFT_VOCALS`/`INSTRUMENTAL_PREFERRED`, low loudness jumps; *"драйв музыка"* targets 125–175 BPM, `RAMP_UP`)
     - `retrievalQueries`: 3–5 playlist/chart search strings (e.g. `"Top Anime Openings Spotify"`, `"Demon Slayer Jujutsu Kaisen Attack on Titan OST"`, `"lofi chill beats work focus"`)
     - `anchorPicks`: 4–6 concrete artist + title seeds
     - `djLine`: concise Russian 1–2 line host note shown in Unified AI DJ Dock (`07`)
  2. **Stage 2 — Global Multi-Source Candidate Retrieval (40–80 real verified tracks):**
     - **Chart & Playlist Mining:** Searches playlists/albums on Spotify + YT Music via `retrievalQueries`, harvesting tracks ordered by playlist prominence/popularity (guarantees authentic well-known hits instead of hallucinated covers!).
     - **Anchor Resolution & Neighbor Expansion:** Resolves `anchorPicks` via `DualCatalogService` + calls existing `SpotifyLibrary.recommended()`, `SpotifyContent.relatedArtists()`, `SpotifyMore.radio()`, YT Music `InnerTube` Up-Next & `Supermix`.
  3. **Stage 3 — Passive Global `TasteMemory` + Deterministic Scorer:**
     - **Global Passive Signals (works even if user never taps Like/Skip):** Tracks `completionRatio >= 0.80` (+strong passive affinity), replay/seek-back count, immediate skip `< 15s` (fatigue/mismatch signal — temporary suppression), listening hour-of-day buckets (morning vs night work), plus **all-time** Spotify & YT Music library artists/tracks.
     - **Taste Islands Clustering:** Groups user's taste into 4–6 distinct thematic clusters (e.g. *Synthwave/OST*, *Indie Rock*, *High-Energy Phonk/Electronic*, *Soft Acoustic*) so open-flow & **`↻ Новая волна`** intentionally switch Taste Islands instead of looping the same 10 tracks.
     - **7-Day Anti-Repeat & Anti-Slop Hard Rules:** Rejects karaoke/tribute/8D/nightcore/sped-up; enforces popularity floor for `MAINSTREAM_HITS`; restricts to max 1 track per artist within 6 consecutive tracks and zero repeats from last 7 days (except explicit song request); uses `base/automix` audio analysis (`Analyzer` / BPM / vocal risk) when cached to smooth transitions along `dynamicsCurve`.
  4. **Stage 4 — Wave Sequencing & Prefetch:** Emits 8–10 verified real tracks into an ephemeral live DJ queue (no saved playlist created); 2 tracks before wave end, triggers next background wave evolving naturally within theme (`EXPLICIT_THEME`/`MOOD_ACTIVITY`) or rotating Taste Island (`OPEN_FLOW`/`↻ Новая волна`). No TTS audio voice is ever synthesized or played.

---

## Technical Reuse Map (Exact Files for Fresh Agent Sessions)

- **Logo & Brand SVG:** [assets/orpheus-logo.svg](file:///e:/Work/Projects/orpheus/assets/orpheus-logo.svg)
- **Gradle Settings & Modules:** [base/settings.gradle.kts](file:///e:/Work/Projects/orpheus/base/settings.gradle.kts)
- **YT Music Reference Module (to port):** [_archive/upstream-orpheon/base/api-ytmusic](file:///e:/Work/Projects/orpheus/_archive/upstream-orpheon/base/api-ytmusic) (`InnerTube.kt`, `YtmAccount.kt`, `YtmLibrary.kt`, `YtmPage.kt`, `YtmParse.kt`, `YtmSession.kt`)
- **Spotify API Module:** `base/api-spotify/src/main/kotlin/app/myspoti/spotify/` (`SpotifyApi.kt`, `SpotifyLibrary.kt`, `SpotifyContent.kt`, `SpotifyMore.kt`, `SpotifyPlayer.kt`, `SpotifyRecents.kt`)
- **Video / Clips Engine:** `base/app/src/main/java/com/music/spotui/video/` (`MusicVideoController.kt`, `YouTubeSource.kt`, `AudioAlign.kt`)
- **Lyrics & Translation / Romanization:** `base/app/src/main/java/com/music/spotui/data/api/` ([LyricTranslate.kt](file:///e:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/data/api/LyricTranslate.kt), `LyricsRomanize.kt`, `LyricsApi.kt`), `ui/viewmodel/LyricsViewModel.kt`, `ui/screens/LyricsScreen.kt`
- **AutoMix Audio Analysis:** `base/automix/src/main/kotlin/app/myspoti/automix/` (`Analyzer.kt`, `TrackAnalysis.kt`, `Features.kt`, `VocalRisk.kt`)
- **Legacy Immersive to Delete:** `base/app/src/main/java/com/music/spotui/ui/immersive/**`
- **Design Reference:** [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md) & [prototype/index.html](file:///e:/Work/Projects/orpheus/prototype/index.html)

---

## Testing Decisions

- **Boundary & Seam Philosophy:** Test behavior at repository/engine boundaries rather than mocking Compose internals:
  1. `TrackMatcher` unit tests: canonical match accuracy + rejection of karaoke/cover/8D/nightcore & duration mismatches.
  2. `LlmClient` unit tests (`MockWebServer` / Fake HTTP): DeepSeek, Gemini, OpenAI, Custom URL request serialization + `GET /models` parsing and search filtering.
  3. `AiDjEngine` & `TasteMemory` unit tests: prompt intents (`"ОСТ популярный из аниме"`, `"Вайбовая лёгкая музыка под работу"`, `"Драйв музыка"`, open flow), verifying `tasteBlend`, `popularityTier`, anti-repeat 7-day cooldown, artist spread (max 1 per 6), passive completion/skip updates, and wave prefetching.
  4. `:api-ytmusic` parser tests (`InnerTubeTest`, `YtmParseTest`): playlist, library, Supermix, video metadata parsing.
  5. Player StateStore unit tests: persistent `Audio | Clip` state across tracks, hiding clip switcher when `hasVideo == false`, Canvas tap clean-mode toggle, single-tap Double Like honoring Settings flag.
- **Full Gradle Compile & QA Pass:** Every ticket ends with module compilation (`:app:compileDebugKotlin`) + unit tests for touched modules. Final QA Ticket `10` performs full project compilation, unit suite execution, and manual/static bug audit **without generating a release APK**.

---

## Out of Scope

- Voice TTS narrator / audio commentary for AI DJ.
- Local offline-only custom playlists created outside Spotify / YouTube Music.
- Connect / Cast device picker inside the player bottom dock (`Устройства` omitted from player bottom bar; Connect/Cast toggle stays in Settings only).
- Building/signing final release `.apk` (explicitly deferred until user & agent complete the full QA bug-hunt after implementation).

---

## Further Notes

- Tickets are executed sequentially on branch `orpheus-0.1.0-alpha` (or strict frontier order `01` → `02` → …) in fresh single-ticket sessions using lightweight Gemini Flash / Hydrogen tier to keep token & rate limits minimal.
- Every implementation ticket must strictly inspect the existing files listed in its **Read First** section before modifying code.
