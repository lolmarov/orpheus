# 06: Lossless Extensions (FLAC/YouTube Audio + Downloads) & Сквозная синхронизация офлайн-скачиваний (Хаб ↔ Spotify ↔ YT Music)

**What to build:** Починить и довести до надёжной работы расширение `our-extensions/lossless` (`dev.mark.lossless`) и app-пайплайн потокового аудио/скачиваний так, чтобы FLAC (Monochrome, Tidal via Rhythmax) и YouTube аудио стабильно стримились и скачивались во всех трёх режимах (**Хаб**, **Spotify**, **YouTube Music**); плюс реализовать сквозную мгновенную синхронизацию офлайн-статуса и офлайн-воспроизведения скачанных треков и плейлистов между Хабом, Spotify и YouTube Music.

**Blocked by:** #05 (`05-native-ytm-home-explore-samples-library`)

**Status:** `ready-for-agent`

## Context & Findings (Pre-audited)
- Расширение: `our-extensions/lossless/main.js`, `our-extensions/lossless/manifest.json`, валидатор `our-extensions/lossless/check-manifest.py`, тесты `our-extensions/lossless/test-*.js`, текущий архив `our-extensions/lossless-sources-4.1.1.zip` (плоская структура zip: `['manifest.json', 'main.js']`).
- Контракт хоста: `base/extensions/src/main/kotlin/app/myspoti/extensions/Hooks.kt` (`AudioStream.parse`), `ExtensionRuntime.kt`, `Extensions.kt`, `ExtensionAudio.kt`, `YtmAudioResolver.kt`.
- Офлайн-слой: `OfflineStore.kt`, `OfflineCollections.kt`, `OfflineDownloader.kt`, `OfflineSwitchController.kt`, `YtmPlayback.kt`, `ContextScreen.kt`, `HubLibraryScreen.kt`, `LibraryScreeen.kt`, `YtmModeScreens.kt`, `SongOptionsSheet.kt`.

## Acceptance Criteria

### Часть A — Расширение `dev.mark.lossless` и FLAC/YouTube-пайплайн во всех режимах
- [ ] **`audio.source` + `download.source` в `manifest.json` и `main.js`:**
  - В `our-extensions/lossless/manifest.json` добавлена capability `audio.source` (помимо `download.source`) для live-стриминга FLAC / YouTube аудио, соблюдены все лимиты `check-manifest.py` (`why` ≤ 80 симв., валидные `hosts` и т.д.).
  - В `main.js` реализован `myspoti.provide('audio-source', function (track) { ... })`, возвращающий корректный `AudioStream` по контракту `Hooks.kt` (`url` или base64 MPEG-DASH `manifest`, `headers`, `mimeType`, `durationMs`, `expiresInMs`, `bitDepth`, `sampleRate`, `codec`, `source`, а при отказе/лимите — корректный `{ outcome, ... }`).
  - Непосредственные потоки и DASH-манифесты из Monochrome и Tidal (Rhythmax) корректно проигрываются через `ExtensionAudio` (Spotify/Hub) и `YtmAudioResolver` (YT Music/Hub).
- [ ] **Конкретные исправления в `our-extensions/lossless/main.js`:**
  1. Для YouTube Music треков (`track.id` вида `ytm:<videoId>` или `ytm_<videoId>`) запрос к Songlink формируется на `SONGLINK + '/y/' + encodeURIComponent(cleanVideoId)` вместо `/s/...`.
  2. При `ytm:<videoId>` добавлен прямой fast-path `ytPlayer(cleanVideoId)` как точный fallback-кандидат без опоры только на поиск по названию.
  3. Исправлена строка `if (!lossyWanted && !mono && now() >= rhyDownUntil)`: не пропускать Tidal (Rhythmax) FLAC при наличии ответа Monochrome — возвращать в `files` кандидатов **обоих** FLAC-провайдеров (Monochrome + Tidal FLAC в правильном порядке приоритета), чтобы при 429/500/404 от Monochrome скачивание/стриминг падал на Tidal FLAC, а не сразу на YouTube 128k AAC.
  4. Проверены живые эндпоинты (`tracks.monochrome.st`, `hifi.odskyler.com`, `auth.odskyler.workers.dev`, `api.tidal.com`, `music.youtube.com`, `api.deezer.com`) через `our-extensions/lossless/test-*.js` и при необходимости обновлены заголовки/парсеры/таймауты.
- [ ] **Версия и упаковка расширения:**
  - Поднята версия в `our-extensions/lossless/manifest.json` до `4.2.0` (`versionCode: 39`).
  - Пройдены `python our-extensions/lossless/check-manifest.py` и Node-тесты расширения.
  - Старый `our-extensions/lossless-sources-4.1.1.zip` перенесён в `our-extensions/archive/`, собран новый `our-extensions/lossless-sources-4.2.0.zip` с плоским корнем (`manifest.json`, `main.js`).
- [ ] **Аудит app-стороны (`Extensions.kt`, `ExtensionAudio.kt`, `YtmAudioResolver.kt`, `OfflineDownloader.kt`):**
  - Устранены расхождения ключей `spotifyTrackId` vs `downloadKeyOf(song)` (включая `ytm:<videoId>`) при стриминге, прогреве (`warm`), `resolve`, очереди (`queueTrack`/`enqueue`) и локальном воспроизведении.

### Часть B — Сквозная синхронизация офлайн-скачиваний (Хаб ↔ Spotify ↔ YouTube Music)
- [ ] **Единая реактивность UI во всех режимах:**
  - `HubLibraryScreen.kt`: `isDownloaded` и порядок отзываются мгновенно на изменения `OfflineCollections.collections` / `OfflineStore.tracks` (убрать застревание в `remember` без snapshot-зависимости).
  - `YtmModeScreens.kt`: списки скачанных треков и бейджи коллекций используют реактивные `SnapshotStateMap` / `derivedStateOf`, а не устаревший `remember(OfflineStore.tracks.size)`.
  - `LibraryScreeen.kt` (нативный Spotify): отображаются реактивные статусы скачанных плейлистов/альбомов/Любимых треков (синхронизировано с Хабом).
- [ ] **Унификация URI коллекций и кросс-сервисное сопоставление треков:**
  - Нормализованы URI коллекций между Хабом и нативными режимами (`spotify:collection:tracks`, `spotify:playlist:<id>`, `spotify:album:<id>`, `ytmusic:collection:liked`, `ytmusic:playlist:<cleanIdWithoutVL>`, `ytmusic:album:<id>`), чтобы скачивание или удаление коллекции в Хабе мгновенно отражалось в Spotify/YTM и наоборот.
  - В `OfflineStore.kt` добавлен быстрый индекс/матчер `findDownloaded(song)` / `isDownloaded(song)` (точное совпадение по `downloadKeyOf`, затем нормализованное кросс-сервисное совпадение по названию + основному исполнителю + длительности ±4 с, с аккуратным кэшированием/обновлением индекса).
  - Подключено во все точки отображения и офлайн-проигрывания: `ContextScreen.kt`, `SongOptionsSheet.kt`, `HubHomeScreen.kt`, `YtmModeScreens.kt`, `YtmPlayback.kt`, `ExtensionAudio.kt`, `OfflineSwitchController.kt`, `LocalPlayer.kt`.
- [ ] **Unit-тесты и сборка:**
  - Добавлены JVM unit-тесты в `base/app/src/test/java/com/music/spotui/data/offline/` для нормализации URI, реактивности коллекций и кросс-сервисного поиска скачанных треков.
  - Проверки `:extensions:test :api-ytmusic:test :app:compileDebugKotlin :app:testDebugUnitTest` полностью зелёные.
