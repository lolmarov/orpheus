# Спецификация Orpheus `v0.3.5-alpha`

**Ветка:** `orpheus-0.3.0-alpha` (`app.orpheus.music`, `versionCode = 207`, релиз `0.3.5-alpha`, статус: **выполнен**).

## Цели релиза

1. **Плеер, клипы без засыпания экрана, Очередь и Таймер сна (Тикет 01):**
   - В нижнем доке плеера (`OrpheusUtilityDock`) оставить только 2 равные кнопки: `[Текст | Очередь]`.
   - Иконку Таймера сна (`🌙` / `Icons.Default.Bedtime`, с коралловым отсчётом при активности) перенести в правую часть верхней шапки плеера (`OrpheusPlayerHeader`) рядом с `+` (доступна во всех режимах, включая ИИ DJ и статические миксы).
   - Исправить дублирование кнопки «Очередь» и ошибочную пометку `ИИ DJ · AI` на статических миксах (`isAiDj = aiDjState.active && !aiDjState.isStaticMix`).
   - Предотвратить выключение экрана телефона при воспроизведении видеоклипов (`VideoSurface` выставляет `keepScreenOn` при `active && mine && !pip && playing`).
   - Исправить баги скраббера, свайпа удаления в Очереди, восстановления `beforeItem` при Undo, неверного тоста очистки в миксе, рассинхрона таймера сна в deep sleep и несрабатывания паузы при сбое `pauseSlowly`, а также утечку слушателей и лишний аудио-микс в `MusicVideoController`.

2. **Стабильная загрузка лент без прыжков, Радар новинок и экраны (Тикет 02):**
   - Устранить перепрыгивание/замену верхних полок в «Обзоре» (`HomeFeed.loadExplore`) и на «Главной» при выборе настроения (`selectHubMood`): стабильные ID полок по `cat.uri`, якорение уже показанных полок сверху и дописывание новых ниже, потокобезопасный `AtomicReferenceArray`, дедупликация `(service, id)`.
   - Починить обложку «Радара новинок» при серверной заглушке `newjams-images.scdn.co` (принудительный запрос обложки первого трека `playlistFirstTrackCover` с сохранением текущей картинки только при отсутствии трек-арта) и обновить ветку `preserveSp` в `HomeFeed.kt`.
   - Убрать дублирующиеся вызовы `loadHome(force = true)` и блокировку `TabReselect.home` на `HubHomeScreen`, исправить залипание флага `spotifyReadyRetried` в `HubExploreScreen`, добавить индикатор загрузки и дедупликацию в `HubLibraryScreen`, защитить `refreshing`/`combinedMixLoading` через `try/finally`, исправить конкуренцию и гонки в `CategoryViewModel` и `ContextViewModel` (`prefetch` + `refreshSaved`).

3. **Надёжность, конкурентность, поиск, ИИ DJ, звук, тексты и офлайн (Тикет 03):**
   - `AiDjSessionManager`: `opMutex` в `ensureAndAdvanceAtEnd`, `try/finally` + `NonCancellable` для сброса `shifting = false`, `Toast` на Main-потоке и корректный `hasUpcomingTrack()` на статических миксах.
   - `WaveformEnvelopeStore` & `EqualizerProcessor`: инкремент `revision` на Main, пересчёт `estFrames` при `INFO_OUTPUT_FORMAT_CHANGED`, проверка PCM-формата и отмены цикла декодирования, `isFinite()`-санитизация сэмплов EQ.
   - `SearchViewModel` & `LlmClient`: проброс `CancellationException` через `runCatching` (чтобы отмена при наборе не рисовала ошибку).
   - `SessionActions`: полная очистка `DualHomeRepository`, `AiDjSessionManager`, `OfflineSwitchController` и кэшей `SearchViewModel` при выходе/смене аккаунта.
   - `App.kt`: безопасный разбор URI `split(':').getOrNull(1)`.
   - `LyricsViewModel` & `HumanLyricsTranslate`: отмена `earlyJob`, чтение кэша на `Dispatchers.IO`, in-memory перевод до `DataSaver`, ID модели в `configKey`, корректный порядок `&amp;` в HTML-декодере.
   - `DualCatalogService`, `OfflineStore`, `CrossServiceFeatures`, `YtmPlayback`, `OfflineSwitchController`, `OfflineDownloader`: корректное снятие `ytmusic:video:`, потокобезопасный `snapshotTracks()`, `MediaKind.TRACK` и чистые префиксы YTM в `openRecCard()`, отключение двойного шаффла в `startHybridSliceAt()`, защита `SnapshotStateMap` и порядка статусов в `OfflineDownloader`.
   - `Extensions.kt`, `Gql.kt`, `MediaDataSource.kt`, `YtmAudioResolver.kt`: обновление `providedState` на Main, синхронизация `uninstall(id)`, защита `deviceId`/`client` + `executeCancellable` + `toMediaTypeOrNull` в `SpotifyHttp`, закрытие HTTP 416 ответа, полосатые локи `inFlightLocks`.

4. **Укрепление встроенного `dev.mark.lossless` v4.2.1 и прогон 20+20 треков (Тикет 04):**
   - Быстрый отказ (fast-fail cooldown без повторных лишних запросов) на редирект/авторизацию Monochrome (`308/301/302/401/403` -> cooldown) и ошибки `502/503/504` у Rhythmax, с сохранением стабильной выдачи через YouTube Music (`VISIONOS` AAC).
   - Убедиться, что автообновление встроенного расширения обновляет установленную версию при росте `versionCode` (39 -> 40) без потери пользовательских настроек.
   - Пересобрать `base/app/src/main/assets/extensions/dev.mark.lossless.zip` и прогнать 20 треков Spotify Liked + 20 треков YouTube Music в Node-песочнице без авто-редиректов (`followRedirects = false`).

5. **Релиз `v0.3.5-alpha` (`versionCode = 207`), полные тесты и синхронизация доков (Тикет 05):**
   - Поднять `version = "0.3.5-alpha"`, `versionCode = 207` во всех точках (`build.gradle.kts`, `SettingsBackup.kt`, `myspoti_strings.xml`).
   - Прогнать полный набор модульных тестов (`:api`, `:api-ytmusic`, `:api-spotify`, `:automix`, `:extensions`, `:app`) — 0 падений.
   - Собрать свежие Release APK (`ARMv7`, `ARMv8`, `TV`, `universal`) и синхронизировать документацию.
