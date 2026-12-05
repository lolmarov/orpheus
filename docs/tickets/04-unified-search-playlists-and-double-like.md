# 04: Поиск по сервисам (`03`), шторка плейлистов (`04`), «Двойной лайк» и `TrackMatcher`

**What to build:** Реализовать поиск в Хабе с разделением по секциям **Spotify** и **YouTube Music** (`03`), шторку «Добавить в плейлист» строго по сервису трека без локальных плейлистов (`04`), единый `TrackMatcher` (с отсечением караоке/каверов/8D/nightcore) и тумблер **«Двойной лайк»** (короткий тап `♥` лайкает в оба сервиса).

**Blocked by:** `02`, `03`

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md` (раздел D3 и Testing Decisions)
- `DESIGN.md` и `prototype/index.html` (секции `Search_Grouped_Clean`, `playlist-sheet`)
- `base/app/src/main/java/com/music/spotui/ui/screens/SearchScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/components/AddToPlaylistSheet.kt`
- `base/api-ytmusic/src/main/kotlin/app/myspoti/ytmusic/InnerTube.kt`
- `base/app/src/main/java/com/music/spotui/di/YtmPlayback.kt`
- `base/app/src/main/java/com/music/spotui/data/offline/ExtStreamCache.kt`
- `base/app/src/main/java/com/music/spotui/data/offline/OfflineCrypto.kt`
- `base/app/src/main/java/com/music/spotui/data/offline/OfflineDownloader.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/YtmModeScreens.kt`

## Exact Scope & Files to Create/Modify
1. **`TrackMatcher` (в домене / `DualCatalogService`):**
   - Чистая Kotlin-функция сопоставления трека между Spotify и YT Music: нормализация названия/артиста (`feat.`, скобки), допуск по длительности `±12 сек`.
   - Жёсткий анти-мусорный фильтр: отклонять варианты, содержащие слова `karaoke`, `instrumental cover`, `tribute`, `8d audio`, `nightcore`, `slowed`, `reverb` — если их не было в исходном треке!
   - Покрыть подробными unit-тестами `TrackMatcherTest`.
2. **Поиск по сервисам (`03` в `SearchScreen.kt`):**
   - В режиме `HUB` чипы фильтра (`Всё`, `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты`) и две чёткие секции: **Spotify** и **YouTube Music**.
   - Квадратные обложки списков `48×48 dp` — **чистые, без тесных логотипов в углу** (принадлежность очевидна из заголовка секции).
3. **Шторка «Добавить в плейлист» (`04` в `AddToPlaylistSheet.kt`):**
   - **Никаких локальных плейлистов.** Показывать шапку трека с его сервисом (`Spotify` или `YT Music`) и **только** реальные плейлисты этого же сервиса. Сохранение через API соответствующего сервиса.
4. **Двойной лайк:**
   - Состояние `doubleLikeEnabled: Boolean` в настройках (никакого долгого зажатия `♥`).
   - При обычном тапе на `♥`: всегда лайк в родном сервисе трека; если `doubleLikeEnabled == true` и второй сервис авторизован → в фоне ищем совпадение через `TrackMatcher` и ставим лайк во втором сервисе.
5. **YouTube Music write-эндпоинты в `base/api-ytmusic/src/main/kotlin/app/myspoti/ytmusic/InnerTube.kt`:**
   - Добавить авторизованные `SAPISIDHASH` мутации через существующий `post(...)`:
     - `suspend fun like(videoId: String): JsonObject` → `post("like/like", body { putJsonObject("target") { put("videoId", videoId) } })`
     - `suspend fun removeLike(videoId: String): JsonObject` → `post("like/removelike", body { putJsonObject("target") { put("videoId", videoId) } })`
     - `suspend fun addToPlaylist(playlistId: String, videoId: String): JsonObject` → `post("browse/edit_playlist", body { put("playlistId", playlistId.removePrefix("VL")); putJsonArray("actions") { addJsonObject { put("action", "ACTION_ADD_VIDEO"); put("addedVideoId", videoId) } } })`
     - `suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String): JsonObject` → `post("browse/edit_playlist", body { put("playlistId", playlistId.removePrefix("VL")); putJsonArray("actions") { addJsonObject { put("action", "ACTION_REMOVE_VIDEO"); put("removedVideoId", videoId); put("setVideoId", setVideoId) } } })`
   - Прокинуть эти методы в `YtmLibrary` / `YtmSessionManager` и подключить их к «Двойному лайку» и `AddToPlaylistSheet` (для треков `ServiceSource.YTM`).
   - Покрыть unit-тестами в `base/api-ytmusic/src/test/kotlin/app/myspoti/ytmusic/InnerTubeTest.kt` (проверка URL, заголовка `Authorization: SAPISIDHASH ...` и JSON-тела запросов).
6. **Мгновенный запуск и ленивое разрешение потоков YT Music (`YtmPlayback.kt`, `ExtStreamCache.kt`, `OfflineCrypto.kt`, `LocalPlayer.kt`):**
   - Убрать блокирующий цикл `tracks.take(20).mapNotNull { YouTubeSource.info(...) }` в `YtmPlayback.kt:114-131` (который тормозил старт на несколько секунд, ограничивал очередь 20 треками и протухал через ~6 часов).
   - Создать `YtmAudioResolver` (аналог `ExtensionAudio`, схема `const val SCHEME = "ytmusic"`, URI вида `ytmusic://track/<videoId>`): кэширует найденный audio stream URL (`YouTubeSource.info("https://www.youtube.com/watch?v=$videoId")`) на 20 минут, умеет `resolve(videoId, forceRefresh = false)`.
   - В `YtmPlayback.playYtmQueue(...)`: для каждого трека формировать `LocalTrack` мгновенно (без сетевого ожидания всей очереди!): если трек уже скачан в `OfflineStore` (`ytm:$videoId`), подставлять локальный `file://` URI, иначе `Uri.parse("ytmusic://track/$videoId")`. Сразу передавать весь список в `LocalPlayer.play(...)`.
   - В `ExtStreamCache.kt`: пропускать `uri.scheme == YtmAudioResolver.SCHEME` через `viaCache` с ключом `"ytm:" + uri.lastPathSegment.orEmpty()` (аналогично `ExtensionAudio.SCHEME`).
   - В `OfflineCrypto.kt`: обрабатывать `dataSpec.uri.scheme == YtmAudioResolver.SCHEME` в `open(...)` прямо рядом с `ExtensionAudio.SCHEME` — на потоке загрузки ExoPlayer вызывать `YtmAudioResolver.resolve(videoId, forceRefresh)` (с 1 автоматическим ретраем с `forceRefresh = true` при 401/403/404/410) и открывать через `openUrl(...)`.
   - В `LocalPlayer.kt:prefetchNext`: добавить поддержку `uri.scheme == YtmAudioResolver.SCHEME` (после `AHEAD_DELAY_MS` разогревать `YtmAudioResolver.resolve` + `ExtStreamCache.cacheAhead`).
7. **Офлайн-загрузка треков YouTube Music (`OfflineDownloader.kt`, `ContextScreen.kt`):**
   - В `OfflineDownloader.kt`: если `r.trackId.startsWith("ytm:")`, скачивать лучший аудиопоток напрямую через `YouTubeSource.info("https://www.youtube.com/watch?v=${r.trackId.removePrefix("ytm:")}")` (без требования Spotify `download-source` расширения!), сохранять в `audioTmp`, шифровать через `OfflineCrypto.encryptInPlace(...)`, сохранять обложку и регистрировать в `OfflineStore` как `lossy` (`m4a`/`webm`).
   - Убедиться, что в `ContextScreen.kt` на экранах `LikedYtm` / `ytmusic:playlist:*` / `ytmusic:album:*` кнопки `↓ Скачать`, `🗑 Удалить` и переключатель `Онлайн` (зелёный) | `Офлайн` (белый) работают с ключом `"ytm:$videoId"` так же стабильно, как в Spotify.
8. **Полировка экранов YT Music (`YtmModeScreens.kt`):**
   - Сверить `YtmHomeScreen` и `YtmLibraryScreen` с описанием экранов `20` и `21` в `DESIGN.md` (OLED `#030303`, шапка с логотипом `Music`, кнопкой поиска и профилем, белые активные mood-чипы, «Быстрый выбор», «Супермикс и подборки», `16:9` клипы, библиотека с чипами и индикатором `↓` для скачанных).

## Implementation Rules for Executor (Hydrogen)
- Нигде не добавляй подсказки «Зажатие ♥ = оба сервиса» и не вешай long-press на сердечко! Только обычный тап + настройка.
- На строках поиска в Хабе (`48×48 dp`) обложки должны быть чистыми без угловых иконок.
- Не собирать release APK.

## Acceptance Criteria
- [ ] `TrackMatcherTest` проходит: точные совпадения находятся, а каверы/караоке/8D/nightcore/сильный рассинхрон по длительности отклоняются.
- [ ] Поиск в Хабе (`03`) разделён на секции `Spotify` и `YouTube Music` с чистыми обложками `48×48 dp`.
- [ ] `AddToPlaylistSheet` (`04`) показывает только плейлисты того сервиса, откуда трек.
- [ ] Короткий тап `♥` при включённом тумблере «Двойной лайк» лайкает в оба сервиса без ложных совпадений.
- [ ] `InnerTubeTest` проверяет `like`, `removeLike`, `addToPlaylist`, `removeFromPlaylist` с `SAPISIDHASH`.
- [ ] `YtmPlayback` + `YtmAudioResolver` + `ExtStreamCache` + `OfflineCrypto` + `LocalPlayer` лениво разрешают потоки без блокировки старта очереди.
- [ ] `OfflineDownloader` умеет скачивать `ytm:<videoId>` напрямую через `YouTubeSource`, а `YtmModeScreens` соответствует экранам `20`–`21` в `DESIGN.md`.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :api-ytmusic:test :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-04): grouped search, service-only playlists, TrackMatcher & Double Like"`
