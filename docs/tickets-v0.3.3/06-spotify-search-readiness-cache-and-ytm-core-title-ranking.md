# 06: Ожидание готовности Spotify при поиске (без ложного «Ничего не найдено» в кэше) и точный приоритет оригиналов YTM (`extractCoreTitle`)

**What to build:** Устранить 2 причины, проявившиеся на устройстве при проверке поиска:
1. **`DualCatalogService.kt` (`DualSearchExecutor`) + `SearchViewModel.kt` + `HubSearchScreen.kt` — ожидание готовности Spotify WebView и защита кэша поиска:**
   - Сейчас при `spotifyReady() == false` в момент поиска `DualSearchExecutor` устанавливал `spotifyConnected = false` и мгновенно возвращал пустой бакет Spotify, из-за чего UI показывал «В Spotify ничего не найдено», а `DualSearchCache` кэшировал этот пустой результат на 3 минуты!
   - Добавить `awaitSpotifyReady: suspend (Long) -> Boolean = { spotifyReady() }` в `DualSearchExecutor` (в `DualCatalogService` подключить к `withTimeoutOrNull(timeoutMs) { MyspotiRuntime.api.ready.first { it } } == true`).
   - Если `includeSpotify == true` и `!spotifyReady()`, внутри `spDef` (параллельно с YTM) ждать готовности до `4_000L` мс; при таймауте возвращать `Result.failure(...)` (`spotifyFailed = true`, `spotifyConnected = true`), чтобы этот результат никогда не считался пустым и никогда не попадал в `DualSearchCache`.
   - В `SearchViewModel.retry()`: принудительно удалять/обходить старую запись из `RecentDualSearches` и запускать `searchDual(query, immediate = true)`.
   - В `HubSearchScreen`: подписаться на `MyspotiRuntime.api.ready` и автоматически сделать один guarded `retry()`, когда Spotify догрузился после неудачной/неготовой попытки.
2. **`YtmParse.kt` (`extractCoreTitle` + точный приоритет оригиналов поверх малоизвестных полных совпадений вроде `Biz`, `Russian Nightmare`):**
   - Выделить `extractCoreTitle(normTitle)` (снимающий префикс вида `"artist — "` и суффиксы вроде `"(official ...)"`, `"[official ...]"`, `"(music video)"`, `"(from ...)"`, если нет маркеров кавера/AMV/лайва).
   - Поднять `isOfficial` + совпадение `coreTitle == normQuery` в Tier `0` **перед** неофициальными малоизвестными совпадениями без тега `official`, чтобы *Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty (Official Cyberpunk 2077 Music Video)* стабильно стоял **#1**, даже если YTM отдаёт его обычной строкой, а не `Top Card`.

**Blocked by:** 05

**Status:** ready-for-agent

## Acceptance criteria
- [ ] `DualCatalogService.kt`: при `includeSpotify == true` и временной неготовности Spotify `DualSearchExecutor` ждёт `awaitSpotifyReady(4_000L)`, возвращает `spotifyConnected = includeSpotify` и `spotifyFailed = true` при таймауте (`isCacheable == false`), не отравляя `DualSearchCache`.
- [ ] `SearchViewModel.kt` & `HubSearchScreen.kt`: `retry()` сбрасывает кэш для текущего ключа, а `HubSearchScreen` автоматически перезапрашивает поиск при переходе `spotifyReady` -> `true`, если секция Spotify ещё пустая/ошибочная.
- [ ] `YtmParse.kt`: `Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty (Official Cyberpunk 2077 Music Video)` стабильно ранжируется **#1** выше `"Phantom Liberty" — Biz` и `"Phantom Liberty" — Russian Nightmare` даже без `musicCardShelfRenderer`.
- [ ] Добавлены юнит-тесты в `:api-ytmusic:test` и `:app:testDebugUnitTest`; `:api-ytmusic:test :app:testDebugUnitTest` проходят (0 failures, 0 errors), `:app:assembleRelease :app:collectApks` собирает свежий `Orpheus-0.3.3-alpha-ARMv8.apk`.
