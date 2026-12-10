# Тикет 02: Стабильные ленты без скачков, обложка Радара новинок, кэш и загрузка экранов

**Status:** pending
**Ветка:** `orpheus-0.3.0-alpha`
**Приоритет:** Critical

## Цель
Устранить визуальное перепрыгивание/замену полок в Обзоре и Настроениях Главной, починить реальную обложку «Радара новинок» на телефоне, убрать лишние сетевые перезагрузки кэша Главной и закрыть подтверждённые баги экранов и ViewModel (`BUG-1..8`, `BUG-11..17`).

## Что нужно сделать

1. **Ленты, прогрессивный Обзор, Настроения и Радар новинок (`base/app/src/main/java/com/music/spotui/data/repository/HomeFeed.kt`):**
   - **Обложка Радара новинок** (~L407–442, L2437–2496): по скриншоту с телефона Spotify сейчас отдаёт для «Радара новинок» URL на `newjams-images.scdn.co/.../release-radar/...`, на котором сам CDN рисует пустой серый силуэт ноты. В `isPlaceholderReleaseRadarCover(coverUri)` распознавать URL `newjams-images.scdn.co` с `release-radar` (или считать его требующим резолва), а в `resolveReleaseRadarCard(...)` при таком URL обязательно пытаться взять обложку первого трека через `spotify.playlistFirstTrackCover(target.uri)` и подменять её (если первый трек не нашёл обложку — оставлять исходный `target.coverUri`, не затирая его на пустую строку).
   - `BUG-17` (L1917–1921): схлопнуть дублирующие ветки `preserveSp` и пробрасывать `resolvedSpReleaseCover` в сохранённую `latest.spotifyShelf`.
   - `BUG-1` + `BUG-2` (L681–726, L2101–2270):
     - Заменить небезопасный обычный массив `orderedPages` на `AtomicReferenceArray<Pair<Category, BrowsePage>?>` (либо обновлять/читать внутри `publishMutex.withLock`).
     - Дать полкам Spotify Explore стабильные `id`, завязанные на `cat.uri` (а не на индекс волны `idx`).
     - Прекратить «вытеснение» уже показанных верхних полок при догрузке волнами: если `exploreShelves` в рамках текущей загрузки уже не пуст, уже опубликованные полки (по стабильному `service + id`) должны оставаться в своём текущем порядке сверху, а вновь пришедшие добавляются снизу (без вставки Spotify поверх показанного YTM).
   - `BUG-3` + `BUG-4` (L2527–2626): в `selectHubMood()` при уже показанных `instantMatched` не заменять верх новыми `interleaved`-полками: закреплять `instantMatched` сверху, добавлять новые ниже (либо если `instantMatched` пуст — просто показывать новые), и обязательно делать `.distinctBy { it.service to it.id }` перед `.take(12)`.
   - `BUG-5` (L1828, L1889–1894, L1960–1985): повторно проверять `if (!homeLoadGate.isLatest(requestToken)) return@coroutineScope` сразу после `resolveReleaseRadarCard(...)` до записи `homeLoadedAt`, `_homeState` и `_exploreState`.

2. **Экраны Хаба (`HubHomeScreen.kt`, `HubExploreScreen.kt`, `HubLibraryScreen.kt`):**
   - `HubHomeScreen.kt`:
     - `BUG-6` + `BUG-7` (L128–148): вынести `TabReselect.home.collect` в отдельный `LaunchedEffect(Unit)`. Убрать 4 пересекающихся `loadHome()` при входе: при первом запуске вызывать `loadHome(force = false)` (уважая `FRESH_MS`), а `force = true` запускать только когда `(account.spotifyConnected, account.ytmConnected)` реально изменились относительно предыдущего значения.
     - `BUG-13` (L183–191, L322–331): сбрасывать `refreshing` и `combinedMixLoading` в `try { ... } finally { ... }`.
   - `HubExploreScreen.kt`:
     - `BUG-8` (L150–158): добавить `state.loading` в ключи `LaunchedEffect` и выставлять `spotifyReadyRetried = true` только внутри ветки `if (!cur.loading && cur.spotifyCategories.isEmpty() && cur.spotifyCharts.isEmpty())`.
     - `BUG-13` (L181–185): сбрасывать `refreshing = false` в `try/finally`.
   - `HubLibraryScreen.kt`:
     - `BUG-11` (L162–298, L612): добавить `.distinctBy { "${it.service}:${it.kind}:${it.uri}" }` при сборке итогового списка в `loadItems()`.
     - `BUG-12` (L119–121, L300–304, L597–610): добавить состояние `loading`, показывать `CircularProgressIndicator` пока `loading && shown.isEmpty()` вместо мгновенного «Медиатека пуста».
     - `BUG-13` (L512–545): сбрасывать `refreshing`/`combinedMixLoading` в `try/finally`.

3. **ViewModel и Контекст (`CategoryViewModel.kt`, `ContextScreen.kt`):**
   - `CategoryViewModel.kt` (`BUG-14`, L70–115): аннотировать `hubCatalogKey` как `@Volatile`, сохранять и отменять `loadJob`/`hubCatalogJob` при новом вызове, очищать `sections = emptyList()` при смене ключа категории.
   - `ContextScreen.kt` (`BUG-15`, `BUG-16`, L177–188, L231–245, L526–577): сохранять и отменять `refreshSavedJob` при вызове `load()`, проверять актуальный `loadGen`/URI перед записью `savedUris`/`contextSaved`/`editableContext`/`members`/`adders`/`collabLocked`, пометить `loadGen`/`savedChecked` как `@Volatile`, и делать ранний `return` в `prefetch()` для `ytmusic:` и `liked-ytm`.

## Критерии приёмки
- [ ] В `HomeFeedTest` покрыты сценарии: отсутствие скачков полок в `loadExplore` и `selectHubMood`, стабильные ID полок, проверка `homeLoadGate` после `resolveReleaseRadarCard`, дедупликация `(service, id)` и резолв обложки Радара новинок.
- [ ] Исправлены `BUG-1..8`, `BUG-11..17` и обложка Радара новинок; все тесты `:app:testDebugUnitTest` зелёные.
- [ ] Сделан чистый коммит `fix(v0.3.5-t02): ...`.
