# Orpheus — Архитектура и устройство приложения (`v0.3.2-alpha`)

Этот документ описывает реальное техническое устройство Orpheus в ветке `orpheus-0.3.0-alpha` (включая архитектурное углубление ключевых модулей после тикетов `v0.3.2-alpha`): модули Gradle, поток воспроизведения аудио и видеоклипов, агрегацию лент Spotify и YouTube Music, единые UI-блоки полок/шапок, студийные Настройки, адаптивную волну 96 и офлайн-хранилище.

---

## 1. Модульная структура (`base/`)

| Модуль | Ответственность |
|---|---|
| `:api` | Общие доменные модели (`Track`, `Album`, `Artist`, `Playlist`, `Image`, `MediaKind`) и контракты API. |
| `:api-spotify` | Клиент Spotify Web Player (`Gql`, `SpotifyMore`, `SpotifyContent`, `SpotifyLibrary`) с обходом защиты через профиль реального браузера. |
| `:api-ytmusic` | Клиент YouTube Music (`InnerTube`, `YtmAccount`, `YtmLibrary`, `YtmParse`, `YtmPage`) поверх cookies/SAPISIDHASH и скрытой WebView-сессии. |
| `:host-android` | Общий Android runtime: `Covers`, `Logbook`, `PageHost`/`SessionCookies`, инициализация `MyspotiRuntime`. |
| `:extensions` | Контракт и IPC для внешних аудио-провайдеров (`AudioStream`, выбор кодеков/расширений). |
| `:automix` | Детекция BPM/громкости и планирование плавных переходов. |
| `:app` | Jetpack Compose UI (`ui/screens`, `ui/components`, `ui/navigation`), аудиоплеер (`SongPlayer`, `LocalPlayer`), медиасессия/клипы (`PlayerMediaSession`, `ClipResolver`, `MusicVideoController`), агрегатор лент (`HomeFeed`, `DualHomeRepository`), офлайн (`OfflineCollections`, `OfflineStore`) и ИИ DJ (`ai/`). |

---

## 2. Сессии и 3 режима интерфейса

Режим интерфейса хранится в `AppModePref` (`HUB`, `SPOTIFY`, `YTM`) и переключается из любой точки через центральную орбиту в нижней панели (`MyNavHost` / `OrpheusModeSwitcher`):
- **Сквозной плеер, барьер касаний и единая резолюция обложек:** независимо от выбранного режима нижний мини-плеер (`MiniPlayer`), `PlayerOverlay` (`PlayerSheet.kt`), `PlayerScreen`, `QueueScreen` и `QueueSheet` (`PlayerSheets.kt`) управляют единой очередью из треков Spotify (`spotify:track:*`) и YouTube Music (`ytmusic:track:*`). Внутри `PlayerOverlay` при `shown == true` первым дочерним слоем позади контента плеера смонтирован безиндикационный фоновый барьер касаний (`Modifier.fillMaxSize()` + `clickable(indication = null)` + `pointerInput` consume), исключающий прокликивание пустых зон плеера в `MyNavHost` без блокировки скроллов, скраббера, пейджера и свайпа закрытия. Единая чистая функция `resolveYtmCoverUri` в `:api` (`Models.kt`, используется также в `Track.bestCoverUrl`) апскейлит миниатюры Google/YTM до `=w600-h600-l90-rj` (`=w640-h360-l90-rj` для 16:9) и восстанавливает обложку `https://i.ytimg.com/vi/<vid>/hqdefault.jpg` по 11-символьному `videoId` во всех точках: `OfflineCollections.offlinePage` (`normalizeOfflinePageCovers`), `OfflineStore`, `OfflineDownloader`, `YtmPlayback`, `MiniPlayer`, `QueueScreen`, `QueueSheet`, `HubSearchScreen`/`YtmSearchScreen`, `ContextScreen`, `SongPlayer`, `LocalPlayer` и мапперах `SongsModel`.
- **Раздельный дизайн экранов контекста (`ContextHeader`):**
  - Вычисление офлайн-метрик, флагов доступности действий и единый узкий интерфейс `(ContextHeaderState, ContextHeaderActions)` сосредоточены в `ui/components/ContextHeader.kt`.
  - В режиме `AppMode.HUB` отображается фирменная шапка [HubCinemaPlaylistHeader.kt](file:///e:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/ui/components/HubCinemaPlaylistHeader.kt) с тремя выбираемыми в `Настройки → Оформление` раскладками коллажа: `Мозаика 5` (`CollageStyle.MOSAIC_5`, по умолчанию), `Галерея 6` (`GALLERY_6`, сетка `3×2`) и `Классика 3` (`CLASSIC_3`). `selectCinemaBackdropCovers(pageCoverUri, tracks, targetCount)` отбирает и апскейлит обложки 600px+ (пропуская низкокачественные миниатюры, до 60 треков, дедупликация и циклическое добивание до `targetCount`), `4.dp` blur, читаемая прозрачность (`0.68f` на API 31+ / `0.45f` до API 31), мягкий скрим + полноэкранный радиальный коралловый залив (`Brush.radialGradient` в `drawBehind`, без обрезанного `Box(220.dp)` — горизонтальный шов снят во всех трёх вариантах). Нативные режимы `SPOTIFY` и `YTM` рендерят собственные нативные заголовки с безопасным `statusBarsPadding()`.
- **Мини-плеер Хаба Вариант C (`VinylSplitPill`, только `AppMode.HUB`):** `HubMiniPlayerVinylSplitPill` в [AppComponents.kt](file:///e:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/ui/components/AppComponents.kt) — плавающая пилюля `14.dp` с выступающей вверх на `6 dp` обложкой `52 dp`, микро-бейджем источника (`SP` / `YM` / `EXT` / `LOC`), сердцем Двойного лайка, коралловой Play/Pause-пилюлей и коралловой полосой прогресса. В нативных режимах остаётся прежний мини-плеер. Кнопка и диалог `DevicesSheet` / `"Слушать на"` (`ic_devices`) удалены из Настроек, Плеера и Мини-плеера во всех трёх режимах.
- **Нативные режимы без ограничений и артефактов Хаба:**
  - `AppMode.SPOTIFY` (`HomeScreen.kt`, `Api.kt`, `SearchScreen.kt`, `LibraryScreeen.kt`, `CategoryScreen.kt`): сохраняет нативный порядок секций Главной, верхнюю 2-колоночную сетку, слияние дублей и свёртку 1-карточных discovery-блоков в «Похоже на твои вкусы» (`compactSpotifyHomeSections`), круглых артистов без бейджей Хаба, 1-клик поиск с автоподсказками, и полную фильтрацию подкастов/аудиокниг (включая локализованные категории в `BrowseAllSection` через `DualHomeMerge.isExcludedExploreCategory` и полки в `Api.getHomeFeed`).
  - `AppMode.YTM` (`YtmModeScreens.kt`, `YtmSamplesScreen.kt`, `YtmSearchScreen` в `HubSearchScreen.kt`): использует изолированные чипы настроений (`ytmChip*`, защита от холостых тапов без `params`), «Быстрый выбор», «Послушайте снова», бесконечную подгрузку `continuation` без бейджей Хаба (`ShelfStyle.YTM_NATIVE`), и нативный поиск по всем фильтрам (`Всё` с треками/клипами/альбомами/плейлистами/артистами, `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты`) с `SearchHistoryPrefs` и `SearchTrendsBuilder` без хаб-артефактов и захардкоженных подсказок.
- **Подкасты отключены:** `Features.PODCASTS = false` скрывает шоу, аудиокниги и эпизоды из «Что нового», Главной, Поиска (`BrowseAllSection` и результатов), Библиотеки, `AutoBrowser`, Настроек, парсера YTM и перехвата маршрутов `show/{id}` / `episode/{id}` в `MyNavHost`.

---

## 3. Поток аудио и метка качества (`ExtensionAudio` + `YtmAudioResolver`)

1. Треки YouTube Music (`ytmusic://track/<videoId>`) проходят через `YtmAudioResolver`:
   - Если подключено расширение уровня lossless (например Monochrome), оно опрашивается первым (`YtmResolverEngine.askExtension`).
   - Иначе `YouTubeSource.info()` получает аудиопотоки через NewPipeExtractor и выбирает лучший `averageBitrate`.
2. Формирование и кеширование строки качества для `PlayerQualitySourcePill`:
   - `ExtensionAudio.compactStreamLabel(...)` нормализует провайдера (`YM`, `SP`, `MC`, `TD`), извлекает реальный кодек (`OPUS`, `AAC`, `OGG`, `FLAC` с разрядностью/частотой; голый `WEBM` от YTM отображается как `OPUS`) и битрейт в `kbit/s` (с фоллбэком на `exoBitrateKbps` из активного трека ExoPlayer).
   - Итог в интерфейсе: `YM · OPUS 131 kbit/s`, `YM · AAC 128 kbit/s`, `SP · OGG 320 kbit/s`, `MC · FLAC 16/44.1`.
   - Процессный LRU-синглтон `StreamQualityCache` (`StreamQualityStore`, до 256 записей, `StateFlow`) кеширует резолвленную метку по нормализованному `trackUri` вне жизненного цикла `PlayerScreen`, поэтому при сворачивании и повторном открытии плеера без смены трека бейдж качества отображается мгновенно без 1.5s ожидания (с автоинвалидацией `spotify:` при смене настройки стримингового качества).

---

## 4. Видеоклипы, Canvas и единая машина состояний (`PlayerMediaSession` + `ClipResolver`)

- **Разделение слоёв и разрыв циклов:**
  - `PlayerPreferences` хранит и публикует настройки (`ClipQuality`, `PreferredMediaMode`) без обратной зависимости на контроллер.
  - `ClipResolver` (`YouTubeClipResolver`) изолирует поиск видеоклипа, кэширование на диске и построение `AudioAlign.TimeMap`.
  - `PlayerMediaSession` объединяет переходы режимов (`MediaVisualMode`: `AUDIO`, `CANVAS`, `CANVAS_CLEAN`, `CLIP`, `FULLSCREEN`), таймер скрытия оверлея, выбор качества и безопасный сброс `ClipHushState` при смене трека за узким `ClipPlaybackPort`.
  - `MusicVideoController` реализует `ClipPlaybackPort` поверх ExoPlayer с буфером `15s min / 45s max / 1.2s playback / 2.5s rebuffer`, `8s` back-buffer, deadband синхронизации `120 ms` (гистерезис до `60 ms`) и кулдауном `seekTo >= 2s`. При сворачивании плеера (`surfaces == 0`) декодирование клипа ставится на паузу без сброса подготовленного медиа (`stop(clearMedia = false)` + сброс `hushed`), а при разворачивании (`surfaces: 0 → 1` и `ClipTextureView.SurfaceTextureListener.onSurfaceTextureAvailable` → `MediaIntent.SurfaceAvailable`) принудительно перепривязывается `setVideoTextureView`, выполняется `seekTo(SeekParameters.CLOSEST_SYNC)` на актуальную позицию и запускается `playWhenReady`.
- **Выбор качества (`ClipQuality`) и общие оверлеи (`MusicVideo.kt`):**
  - Поддерживаются `AUTO`, `1080p HD`, `720p HD`, `480p`, `360p` через общую шестерёнку `⚙` и `ClipQualityPopover` без паузы основного звука.
  - Портретный `Popup` в `PortraitClipOverlay` монтируется строго при `shouldShowQualityPopup(isCurrentPage, qualityMenuVisible, fullscreen)` (исключая дублирование от предкомпозированных страниц), повторное нажатие на шестерёнку закрывает меню в портрете и фуллскрине, а тап мимо поповера в `VideoFullscreenOverlay` вызывает `MediaIntent.DismissQualityMenu`.
  - Полноэкранный `VideoFullscreenOverlay` работает строго в режиме `Fit` с выносом кнопок `[v]`, `[+]`, `[♥]`, `[⚙]`, `[⛶]` на чёрные поля.
  - В режиме `CANVAS_CLEAN` (`chromeAlpha = 0f`) скрываются все текстовые строки, сердце и логотип сервиса.

---

## 5. Парсер YTM, агрегатор `HomeFeed` и единый рендерер полок (`ShelfSection`)

1. **Однопроходный парсер YTM (`YtmParse.kt`):**
   - Внутренний `RendererReader` объединяет разбор JSON-рендереров (`musicResponsiveListItemRenderer`, `musicTwoRowItemRenderer`, `playlistPanelVideoRenderer`), устраняя двойной обход `parseShelf`.
   - `YtmShelf` отдаёт канонический типизированный список `items` (`Song`, `Video`, `AlbumItem`, `ArtistItem`, `PlaylistItem`) и `ShelfLayoutHint` (`CARDS`, `TRACKS_4ROW`, `VIDEOS_16_9`, `MIXED`).
   - Апскейл миниатюр (`=w600-h600-l90-rj` / `=w640-h360-l90-rj`, очистка `?sqp=...&rs=...` на `i.ytimg.com` через `cleanYtmThumbnailUrl` и обновление `Image.width`/`height` в `YtmParse.images()`, фоллбэк `hqdefault.jpg`), приоритет `aspectRatio` (`MUSIC_TWO_ROW_ITEM_THUMBNAIL_ASPECT_RATIO_SQUARE`) над `MUSIC_THUMBNAIL_CROP_UNSPECIFIED` в `isWideCard`, прямое хранение обложек в `Track.images` + `Track.bestCoverUrl()` (работает даже при `album == null`), запасные заголовки для полок без `title` (`Видеоклипы для вас` / `Треки для вас`), сохранение треков в смешанных полках (`Находки дня`), `FEmusic_mixed_for_you` без `list=LM`, параллельный `YtmLibrary.explore()` (`FEmusic_explore` + `FEmusic_charts` + `FEmusic_moods_and_genres` + `FEmusic_new_releases` с фоллбэком чартов на видео-строки и подгрузку треков первого чарт-плейлиста «Топ-100 / Trending») и отсев подкастов локализованы внутри `:api` и `:api-ytmusic`.
   - Двухклиентский поиск YTM (`YtmLibrary.dualSearchPages` / `YtmMetadata.searchAll` параллельно через `WEB_REMIX` и мобильный `ANDROID_MUSIC` `7.21.50` / SDK `34` с объединением/дедупликацией по `videoId`/URI и приоритетом точного совпадения через `YtmParse.mergeSearchPages`, с гео-нейтрализацией `gl = "RU" -> "US"` при сохранении `hl = "ru"` и официальными `YtmSearchFilter` tab `params`: `ALL`, `SONGS`, `VIDEOS`, `ALBUMS`, `PLAYLISTS`, `ARTISTS`, `searchSuggestions` / `next` без обязательного `SAPISID` и с анонимным ретраем при 401/403) разбирает `musicCardShelfRenderer` (включая вложенные `contents` и `buttons`/`onTap`), `itemSectionRenderer` и классические полки, сохраняя гибридные официальные треки+клипы и отдавая треки, клипы и коллекции.
2. **Глубокий модуль `HomeFeed` + компактификация Spotify (`HomeFeed.kt`, `DualHomeRepository.kt`, `Api.kt`):**
   - Оркестрация `loadHome` (включая ожидание `spotify.awaitReady(8_000L)` на холодном старте, сохранение ранее загруженных секций сервиса при кратковременном сбое, резолв обложки «Радар новинок» через `Mappers` `images.items`/`coverArt.sources`/`newjams-images.scdn.co` + `madeForYou` + `playlists.playlist(uri)` + фоллбэк обложки первого трека и изоляцию чипов настроений YTM в отдельные поля `ytmChip*`, не трогающие Хаб), прогрессивная `loadExplore` (стабильный кеш без `force = true` при переключении вкладок и без `state.loading` в `LaunchedEffect` в `HubExploreScreen`, немедленная публикация готовых базовых секций YTM и Spotify до завершения медленных `categoryPage`, `spotify.awaitReady(8_000L)`, до `16` категорий Spotify без подкастов, подборки `categoryPage`, `ytm.explore()`, исключение полок активного блока `Сегодня` и отбор до `20` чередующихся полок `exploreShelves`), `mergedRecents`, `LatestGenerationGate` и расчёт секций (`pinnedSections`, `dailyTodayShelves`, `sectionsFor`) сосредоточены в тестируемом `HomeFeed` поверх `SpotifyFeedAdapter` и `YtmFeedAdapter`; `DualHomeRepository` выступает singleton-фасадом.
   - Каталог категорий и настроений Хаба (`DualCategoryLoader` поверх `CategoryCatalogPort` в `HomeFeed.kt` + `CategoryViewModel.loadHubCatalog` + `CategoryScreen` + `HubExploreScreen` + `AllRecommendationsScreen`): тап по плитке жанра/настроения в «Обзор» открывает экран реальных полок/плейлистов категории (`category/{genre}?title=...&browseId=...&params=...&query=...`) с параллельной загрузкой Spotify + YTM и фоллбэком на поиск плейлистов, где опционально доступна кнопка «✨ Собрать микс с ИИ DJ» (также доступная отдельным CTA в «Обзор» без перехвата плиток); под «Клипы и лайвы» выводятся 4–6 чередующихся полок `ShelfSection(ShelfStyle.HUB)` с меню треков `⋮` (`SongOptionsSheet`), а кнопки «Все ›» (`releases`, `videos`, `categories`) ведут на наполненные экраны в `AllRecommendationsScreen`.
   - `HomeFeed.loadHome` сохраняет исходный нативный порядок Главной витрины Spotify (`spHomeSections`) перед слиянием с `spMfySections` («Для тебя») и исходный порядок YTM (`ytmFirstSections` + continuation), отслеживая глубину (`DualRecSection.isDeep`: первые 7 полок Главной — верхний слой, далее + «Для тебя» / continuation — глубокий слой); `DualHomeMerge.sortSectionsUniversalFirst` сохранён как чистый хелпер.
   - В `Api.getHomeFeed` (`compactSpotifyHomeSections`), `DualHomeMerge.buildSpotifySections` и `DualHomeMerge.mergeSpotifySectionLists` одноимённые и нормализованно-совпадающие полки Spotify («Только для тебя…», «Made for you…», «Soundtrack your…») объединяются, а разрозненные 1-карточные полки (кроме базовых системных категорий) сворачиваются в единую карусель «Похоже на твои вкусы».
   - Строгие 4 «Главные рекомендации»: YTM `Мой супермикс` и `Рекомендации для вас`, Spotify `Открытия недели` и `Радар новинок` (без `EveryDayMix` и `Риплей Микс`), при этом `DualRecSection.itemCount()` дедуплицирует `cards + tracks`, а дубликат «Рекомендации для вас» исключается из хаб-полки «Находки дня».
   - Конструктор «Мои категории» с drag-by-long-press в `HubFeedPrefs` (`HubFeedStore`) / `HubFeedEditorSheet` и двухслойная ротация `Сегодня` (Вариант А, `maxRows = 10`, обновление **2 раза в день** по 12-часовому слоту `epochDay * 2 + hour / 12`): 6 верхних строк (`3 YTM + 3 Spotify`) + 4 глубоких (`2 YTM + 2 Spotify`) со строгим порогом `>= 3` элементов (ноль 1–2-карточного мусора) и защитой пинов от дублей одновременно по `(service, stableKey)` и `(service, normalizedTitle)`. История доступна через Bento-плитку `История` без дублирующей строки снизу экрана.
3. **Унифицированный рендерер полок (`ShelfSection.kt`):**
   - Один параметризованный стилем компонент `ShelfSection` (`ShelfStyle.HUB` vs `ShelfStyle.YTM_NATIVE`) рендерит `CARDS`, `TRACKS_4ROW`, `VIDEOS_16_9` и `MIXED` на Главной Хаба, экранах «Все ›», конструкторе и нативной Главной YouTube Music, отображая круглые портреты артистов (`circularArtistCards = true` и в `HUB`, и в `YTM_NATIVE`), заголовки для первичных и вторичных блоков видеоклипов (`shelfSecondaryBlockTitle`: «Видеоклипы» / «Треки») и единое подключение меню `⋮` (`SongOptionsSheet`).

---

## 6. Переводы текстов, Двойной лайк и Офлайн

- **Переводы (`LyricTranslate`):** 4-ступенчатый фоллбэк (`Google Translate POST` → `Yandex` → `Bing/Edge` → `MyMemory`) для построчного перевода текста.
- **Двойной поиск и Двойной лайк (`DualCatalogService` + `SearchViewModel` + `HubSearchScreen`):** `DualSearchExecutor` объединяет поиск и автоподсказки Spotify + YouTube Music (внутри `YtmMetadata` параллельно опрашиваются `WEB_REMIX` и мобильный `ANDROID_MUSIC`) с пробросом `YtmSearchFilter` (`HubSearchFilter` → `YtmSearchFilter`) и явным учётом сбоев (`spotifyFailed` / `ytmFailed`); `DualSearchCache` изолирует кеш по режиму и активному фильтру и не кеширует частичные сбои или пустые ответы подключённых сервисов; экран Поиска (`HUB` и `YTM`) закрепляет верхнюю шапку и чипы фильтров в отдельном непрозрачном `Column` с `statusBarsPadding()` и безопасным `clickable(indication = null)` без перехвата `PointerEventPass.Main` над `LazyColumn`, поддерживает все фильтры (`buildSectionRows`: `Всё` с треками/клипами/альбомами/плейлистами/артистами, `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты`), хранит персистентную историю `SearchHistoryPrefs` (`SearchHistoryStore`), показывает живые автоподсказки и строит тренды/категории (`SearchTrendsBuilder`) из `DualHomeRepository.exploreState`. Сопоставление трека для двойного лайка (по ISRC / названию + артисту с отсечением каверов/караоке, включая `YtmSearchFilter.SONGS`) вызывается по долгому удержанию `♥`.
- **Офлайн (`OfflineCollections` + `OfflineStore`):** загрузка и удаление кешированных треков с единой изоляцией префиксов `ExtStreamCache` (`ytm:` не затирает `ext:`).

---

## 7. ИИ DJ 2.1 (`ai/`)

- **Stage 1 (`DjDirective`, `DirectorPrompt`, `DirectorFallback`):** классифицирует запрос в `DjIntentMode` (`FRANCHISE_OST`, `EXPLICIT_THEME`, `MOOD_ACTIVITY`, `ARTIST_SEED`, `OPEN_FLOW`). Системный промпт очищен от шаблонных примеров JJK/AoT; для `FRANCHISE_OST` разрешены точные запросы без выдуманных `anchorPicks`, а `DirectorFallback` выделяет конкретное произведение (например, `"ОСТ Гачиакута"`) отдельно от общих аниме-подборок.
- **Stage 2 (`CatalogGateway`, `CandidateRetriever`):** добавлены `searchAlbums` и `albumTracks` (`CandidateSource.ALBUM_MINED`) для Spotify и YouTube Music, предметная фильтрация плейлистов при `FRANCHISE_OST` и строгая изоляция: глобальные чарты (`chartTracks`) и `ytmSupermixTracks` работают только в `OPEN_FLOW`, чужие `TasteIsland` подключаются только в `OPEN_FLOW` или при явном запросе смешивания со вкусом, а случайное радио (`trackRadio`, `ytmUpNextTracks`) отключается на `FRANCHISE_OST`, `EXPLICIT_THEME` и несмешанных mood-промптах.
- **Stage 3 & 3.5 (`WaveScorer`, `CandidateVerifier`, `AiDjEngine`):** для `FRANCHISE_OST`, `ARTIST_SEED` и явных альбомных/композиторских запросов снимается ограничение `ARTIST_WINDOW_SIZE = 6` (`WaveScorer.shouldEnforceArtistWindow`); при непустом текстовом промпте и успешном Stage 1 второй вызов `LlmClient.chatCompletionJson` (`CandidateVerifier`, до 32 кандидатов) строго отбрасывает неподходящие по теме/настроению треки и выстраивает порядок (сохраняя честную короткую подборку `< 8` треков для узкой франшизы и детерминированный фоллбэк на `WaveScorer` при ошибке сети/JSON). Все пользовательские тексты про ИИ DJ описывают результат простыми словами («Собирает подборки и живые потоки треков по твоему запросу и настроению»), без номеров версий, названий стадий, «BYOK» и прочих технических формулировок.

---

## 8. Единый Эквалайзер и Переходы (`EqualizerProcessor`, `SystemEqBridge`, `EngineTransitionPolicy`)

- **Единый 10-полосный Эквалайзер (`EqualizerPref` + `EqualizerProcessor` + `SystemEqBridge`):**
  - `EqualizerProcessor` в цепочке `LocalPlayer` (`AudioRenderers` / `DeckRenderers`) обрабатывает `C.ENCODING_PCM_16BIT`, `C.ENCODING_PCM_24BIT`, `C.ENCODING_PCM_24BIT_BIG_ENDIAN`, `C.ENCODING_PCM_32BIT` и `C.ENCODING_PCM_FLOAT` с сохранением побитового копирования при выключенном/плоском состоянии (`settledFlat()`), обеспечивая работу на YouTube Music, 24/32-bit FLAC расширений и офлайн-файлах.
  - `SystemEqBridge` (`SystemEqController` поверх Android 9+ `android.media.audiofx.DynamicsProcessing` на глобальной выходной шине `audioSession = 0`, 10 полос на `EqBands.FREQUENCIES` + `inputGain` preamp + лимитер `-0.1 dBFS`) автоматически активируется при нативном воспроизведении Spotify WebView (`!LocalPlayer.active.value && EqualizerPref.enabled && !tuning.flat`) и мгновенно отключается (`enabled = false`) при активации `LocalPlayer`, исключая двойную эквализацию.
- **Переходы во всех 3 режимах и на стыках `Spotify ↔ YTM` (`SettingsScreen`, `SpotifyPlayer`, `LocalPlayer`, `SongPlayer`, `EngineTransitionPolicy`):**
  - Экран `Переходы` (`TransitionsRow` + `TransitionModeCard` в `SettingsScreen.kt`) переведён на вертикальные карточки выбора режима (`Выкл.`, `Плавный переход`, `AutoMix`) со скруглением `8.dp` в стиле Студийной консоли (`OrpheusColors`), табличным бейджем длительности, интерактивным описанием и `CrossfadeSlider` (`1–12 с`).
  - В режиме `SPOTIFY` и для Spotify-треков в Хабе работает bridge-затухание `SpotifyPlayer.tickCrossfade` (включая `hasExternalNext` для смешанной очереди `AiDjSessionManager`); в `LocalPlayer` (YTM, расширения, загрузки) работают перекрытие `CrossfadeRamp` и `AutoMix`; на междвижковых стыках `Spotify ↔ LocalPlayer` в Хабе (`EngineTransitionPolicy` в `SongPlayer`, `LocalPlayer`, `SpotifyPlayer.fadeIn`) выполняется плавный `volume` fade-out/fade-in без наложения при возврате того же трека (`sameTrack = true`).
  - Экран `Эквалайзер` (`EqualizerScreen.kt`) переведён на студийный вид: живой монитор `EQ CURVE` (`EqCurvePreviewCanvas`), бейдж текущего тракта (`BYPASS` / `DYNAMICS` для Spotify WebView / `24/32 PCM` для `LocalPlayer`), табличные значения `PRE … dB` и `8 dp` скругления.

---

## 9. Настройки «Студийная консоль» (`SettingsScreen`) и чистка функций

- **Структура **Вариант B (Studio Audio Console):** верхний блок живой телеметрии (2×2: `AUDIO ENGINE`, `EQ CURVE`, `TRANSITION`, `SCRUBBER`) и восемь логичных разделов — `Аккаунты и сервисы`, `ИИ-подбор`, `Воспроизведение и аудио`, `Оформление`, `Загрузки и источники`, `Тексты песен`, `Система`, `О приложении`. Скругления `8 dp`, табличные цифры (`fontFeatureSettings = "tnum"`), ноль карточек `white/10`.
- **Удалённые настройки и поверхности:** `Скрытые треки` (пункт «Не интересно» убран и из `SongOptionsSheet`), `Радио в эфире` (`RadioFeaturePref` принудительно `false` и сбрасывает сохранённый флаг, `RadioPlayer.stop()`), `Кнопки наушников: 15 с в подкастах`, `Перемешивание Orpheus`, `Spotify Connect` и `Cast` (включая `"Слушать на"` / `DevicesSheet` / `ic_devices` из Настроек, Плеера, Мини-плеера и описания `Фоновое воспроизведение`), `Показать романизацию` (типографика и префы удалены), `Частота экрана` (`DisplayRefreshRatePref` удалён, окно следует системной частоте, `EnergySettings` по-прежнему может ограничить её) и `Поворот экрана` (`OrientationPref` удалён, `MainActivity.orientationFor` фиксирует портрет на телефонах и `UNSPECIFIED` на больших экранах/DeX/мультиокне).
- **`Другие источники текстов` (`KEY_LYRICS_EXTRA`)** теперь по умолчанию `true` (`isLyricsExtraSources` и `LyricsApi.extraSources`), тумблер в разделе `Тексты песен` сохранён; `SettingsBackup` пишет `lyricsExtraSources`, `scrubberStyle`, `collageStyle` и версию `0.3.2-alpha` вместо удалённых полей.

---

## 10. Адаптивная саунд-строка 96 (`WaveformEnvelopeStore`)

- **Источники огибающей (по приоритету):** дисковый/памятный кеш `cacheDir/waveform96/<sha256>.bin` (формат `WF96` + `96` float) → уже посчитанный `:automix` `TrackAnalysis.barDb`/`barStarts`/`duration` → фоновый PCM-декод `TrackDecoder.decode` для локальных/YTM-файлов и потоков расширений → 30-секундный Spotify `previewUrl`, извлечённый из публичной embed-страницы и декодированный `MediaExtractor` + `MediaCodec` → детерминированный музыкальный контур по хешу трека, пока идёт извлечение.
- **Нормализация:** `normalizeBarDb` пересэмплирует dB в `96` точек (по таймлайну баров либо линейно), берёт `p10`/`p95`, сводит в `MIN_BAR_LEVEL = 0.14f … MAX_BAR_LEVEL = 1.0f` со степенным сглаживанием `0.85`, поэтому тихие интро и громкие припевы визуально различимы.
- **Потокобезопасность и кадры:** LRU `LinkedHashMap` на 128 записей под `synchronized`, `inFlight` дедуплицирует параллельные запросы, `revision: MutableIntState` будит скраббер по завершении декода. Композиция читает **только памятную карту** (`memoryEnvelope`), а дисковый кеш — через `requestAsync`/`cachedEnvelope` на `Dispatchers.IO`, поэтому главный поток не блокируется файловыми операциями.
- **Область применения:** `OrpheusWaveformScrubber` подменяет геометрию только при `AppMode.HUB` и `ScrubberStyle.WAVE_96` (для Spotify и YTM одинаково); в нативных режимах и при `CLEAN_RAIL` рисуется `drawCleanRailScrubber`. Выбор стиля — `Настройки → Оформление` (`ScrubberStylePref`).

---

## 11. Финальный аудит `v0.3.2-alpha` (три режима)

- **`HUB`:** новый мини-плеер `VinylSplitPill`, три стиля коллажа, волна 96 — только здесь; общая очередь Spotify ↔ YTM, переходы и единый эквалайзер работают на стыках движков.
- **`SPOTIFY` и `YTM`:** сохраняют аутентичный нативный облик и навигацию; правки Хаба их не затрагивают, кроме сквозного удаления `"Слушать на"` / Connect / Cast.
- **Проверка Release:** `isMinifyEnabled = true` + `isShrinkResources = true` с `proguard-android-optimize.txt` и `proguard-strip-logs.pro` (для не-beta). Новые классы (`WaveformEnvelopeStore`, `SystemEqBridge`, `EqualizerProcessor`, `StreamQualityCache`, `CandidateVerifier`, `CollageStylePref`) не требуют reflection-правил — они вызываются напрямую, а `:automix` уже покрыт `-keep` для ONNX Runtime.
