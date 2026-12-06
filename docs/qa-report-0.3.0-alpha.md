# QA-отчёт Orpheus v0.3.0-alpha (Тикет 02: `/bug-hunt`)

Ветка: `orpheus-0.3.0-alpha`  
Базовый коммит сравнения: `orpheus-0.2.0-alpha`  
Пайплайн: 3 изолированных субагента (`Hunter` → `Skeptic` → `Referee`) по правилам `bug-hunt`.

---

## 1. Проверенная область (`git diff --name-only orpheus-0.2.0-alpha...HEAD -- '*.kt'`)

Аудит проведён по 28 Kotlin-файлам изменений v0.3.0-alpha (плюс связанные тестовые файлы в диффе):

- `base/api-spotify/src/main/kotlin/app/myspoti/spotify/SpotifyMore.kt`
- `base/api-ytmusic/src/main/kotlin/app/myspoti/ytmusic/YtmLibrary.kt`
- `base/api-ytmusic/src/main/kotlin/app/myspoti/ytmusic/YtmParse.kt`
- `base/app/src/main/java/app/myspoti/MainActivity.kt`
- `base/app/src/main/java/com/music/spotui/App.kt`
- `base/app/src/main/java/com/music/spotui/data/NewReleaseNotifier.kt`
- `base/app/src/main/java/com/music/spotui/data/api/Api.kt`
- `base/app/src/main/java/com/music/spotui/data/api/Features.kt`
- `base/app/src/main/java/com/music/spotui/data/preferences/HubFeedPrefs.kt`
- `base/app/src/main/java/com/music/spotui/data/preferences/PlayerPreferences.kt`
- `base/app/src/main/java/com/music/spotui/data/repository/DualHomeRepository.kt`
- `base/app/src/main/java/com/music/spotui/di/YtmAudioResolver.kt`
- `base/app/src/main/java/com/music/spotui/extensions/ExtensionAudio.kt`
- `base/app/src/main/java/com/music/spotui/ui/components/HubCinemaPlaylistHeader.kt`
- `base/app/src/main/java/com/music/spotui/ui/components/MusicVideo.kt`
- `base/app/src/main/java/com/music/spotui/ui/navigation/MyNavHost.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/AllRecommendationsScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/ContextScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/HubFeedEditorSheet.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/HubHomeScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/LibraryScreeen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/PlayerScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/SettingsScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/SettingsSearch.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/WhatsNewScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/YtmModeScreens.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/YtmNativeLogic.kt`
- `base/app/src/main/java/com/music/spotui/video/MusicVideoController.kt`

---

## 2. Итоги отбора Skeptic и Referee

| Этап | Найдено / принято | Отсеяно (False Positive) | Итоговая классификация |
|---|---:|---:|---|
| **Hunter** | 12 | — | 4 Critical, 8 Medium |
| **Skeptic** | 12 | 0 | 12 подтверждено (ACCEPT) |
| **Referee** | 12 | 0 | **4 Critical**, **7 Medium**, **1 Low** (`BUG-10` понижен с Medium до Low) |

- Ложных срабатываний (`NOT A BUG`): **0**.
- Все **11** дефектов уровня **Critical** и **Medium** исправлены в коде и закрыты регрессионными JVM unit-тестами.
- Дефект `BUG-10` (Low — одноразовый `Player.Listener` в `MusicVideoController.start()`, не снимающийся при остановке/ошибке до первого кадра) оставлен за рамками Critical/Medium правок.

---

## 3. Исправленные дефекты и регрессионные тесты

| ID | Уровень | Модуль / Файл | Суть бага и внесённое исправление | Регрессионный тест |
|---|---|---|---|---|
| **BUG-1** | Critical | `DualHomeRepository.kt` | Коллизия `id` полок (`ytm-sec-${out.size + idx}-${s.title}`) в `DualHomeMerge.mergeYtmShelves` при пагинации YTM (краш `LazyColumn`). Исправлено на уникальный индекс `out.size` с проверкой `seenIds`. | `DualHomeMergeTest.mergeYtmShelvesAvoidsIdCollisionAcrossContinuationsWithSameTitle` |
| **BUG-2** | Critical | `YtmNativeLogic.kt`, `YtmModeScreens.kt` | `YtmMoodDetailSheet` склеивал карточки из разных полок без дедупликации перед `LazyRow(key = { it.uri.ifBlank { it.id } })`. Добавлен `YtmNativeLogic.flattenMoodCards` с `.distinctBy { it.uri.ifBlank { it.id } }`. | `YtmNativeLogicTest.flattenMoodCardsDeduplicatesSharedCardsAcrossShelves` |
| **BUG-3** | Critical | `YtmLibrary.kt`, `YtmNativeLogic.kt` | Дубликаты треков в `YtmLibrary.songs()` между страницами `VLLM` ломали `LazyColumn` в `YtmLibraryScreen` (`key = "song:${url}"`). Добавлена дедупликация по `uri` в `YtmLibrary.songs()` и по `url` в `YtmNativeLogic.sortSongs`. | `InnerTubeTest.likedTracks deduplicates repeated songs across VLLM continuation pages`, `YtmNativeLogicTest.sortSongsDeduplicatesRepeatedTrackUrls` |
| **BUG-4** | Critical | `MusicVideoController.kt` | При переключении трека в `prepare()` и `onAudioBuffering()` с активным `clipSound` сбрасывался `on.value` без вызова `hush(false)`, оставляя Spotify без звука. Выделен `ClipHushState` и добавлен вызов `hush(false)` в оба метода. | `ClipHushStateTest` |
| **BUG-5** | Medium | `ContextScreen.kt` | Ранний `return@launch` в `ContextViewModel.load()` для YTM-страниц пропускал сброс `refreshing.value = false`. Вынесена обёртка `ContextPageLogic.runRefreshableLoad` с `finally` и проверкой `key != null` в `refresh()`. | `ContextPageLogicTest.runRefreshableLoad always resets refreshing on YTM branch success and error` |
| **BUG-6** | Medium | `ContextScreen.kt` | Повторные `load("liked", "")` / `reload()` плодили незавершаемые коллекторы `SongPlayer.likedTaps` и `likedChanges`. Внедрён `SingleJobSlot`, отменяющий предыдущие коллекторы при перезапуске. | `ContextPageLogicTest.single job slot cancels previous collector when reloaded` |
| **BUG-7** | Medium | `ContextScreen.kt` | `ContextViewModel.loadRecs()` не фильтровал пустые `spotifyTrackId` и не дедуплицировал рекомендации перед `items(recs, key = { "rec-" + it.spotifyTrackId })`. Добавлен `ContextPageLogic.filterUniqueRecommendations`. | `ContextPageLogicTest.filterUniqueRecommendations removes blank ids, seen tracks, and duplicates` |
| **BUG-8** | Medium | `ExtStreamCache.kt`, `YtmAudioResolver.kt` | При проигрывании Spotify-трека `ExtensionAudio.forgetAllBut` вызывал `YtmAudioResolver.forgetAllBut(null)`, что чистило и `ext:`-ключи. `ExtStreamCache.evictAllExcept` параметризован по `prefixes`, для `YtmAudioResolver` ограничен префиксом `setOf("ytm:")`. | `YtmAudioResolverTest.ytm cache eviction scoped to ytm prefix preserves active spotify ext keys` |
| **BUG-9** | Medium | `DualHomeRepository.kt` | Параллельные вызовы `DualHomeRepository.loadHome()` (двойной `LaunchedEffect` на старте Хаба, быстрое переключение чипов YTM) перезаписывали новое состояние устаревшим ответом. Добавлен `LatestGenerationGate` и `finally`-сброс `loading`. | `DualHomeMergeTest.latestGenerationGateRejectsStaleTokensUnderConcurrentRequests` |
| **BUG-11** | Medium | `SettingsSearch.kt`, `SettingsScreen.kt` | Поиск по настройкам кеша/хранилища и текста песен вёл на `SUB_DOWNLOAD_QUALITY` и `SUB_SYSTEM` вместо `SUB_STORAGE` и `SUB_LYRICS`. Добавлены `PLACE_STORAGE`, `PLACE_LYRICS` и `subScreenForPlace`. | `SettingsSearchTest.storageAndLyricsEntriesRouteToTheirOwnSubScreens` |
| **BUG-12** | Medium | `Api.kt`, `AutoBrowser.kt`, `SearchScreen.kt` | При `Features.PODCASTS = false` `Api.getCategoryPlaylists()` и `Api.searchEverything()` продолжали отдавать подкасты/шоу/эпизоды, `AutoBrowser` их показывал, а `SearchScreen` скрывал статус пустого поиска. Все точки закрыты проверкой `Features.PODCASTS` и `Api.allowedCategoryKinds`. | `PodcastGateTest` |

---

## 4. Результаты прогона тестов

Команда проверки (без сборки APK):
```powershell
.\gradlew.bat :api-ytmusic:test :app:testDebugUnitTest "-Dorg.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8" --no-daemon
```

- `:api-ytmusic:test`: **27** тестов пройдено, **0** ошибок, **0** пропущено.
- `:app:testDebugUnitTest`: **800** тестов пройдено, **0** ошибок, **0** пропущено.
- Итого: **827 / 827** зелёных JVM unit-тестов (`BUILD SUCCESSFUL`).
