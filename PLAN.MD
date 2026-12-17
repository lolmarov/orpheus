# Orpheus 0.5.9 · План исправлений и оптимизации (по итогам живого аудита 0.5.8)

План составлен по результатам живого тестирования сборки **0.5.8 (`versionCode=508`)** на реальном телефоне **POCO X6 Pro 5G (`2311DRK48G`, Android 16 / SDK 36)** по ADB при активном **NekoBox+ VPN (`tun0`)**, **Wi-Fi 5 ГГц (`866 Mbps`)** и выводе звука на **Bluetooth A2DP**.

---

## 1. Контекст и диагностика сети (Приложение vs VPN)

**Вывод:** на телефоне сам VPN быстрый и стабильный — многосекундные задержки и сбои вызываются в основном кодом приложения, а не каналом связи.

- **VPN / сеть (`tun0`):**
  - `ping 1.1.1.1`: `39.6–42.1 мс` (среднее `40.7 мс`, `0%` потерь)
  - `ping www.youtube.com`: `56.1–58.7 мс` (среднее `57.7 мс`, `0%` потерь)
  - Spotify `token.get`: `283–668 мс`, `player.state` / `player.queue`: `2–17 мс`, `relay PUT /volume`: `103–107 мс`
- **Профиль UI и ресурсов (`0.5.8`):**
  - Скролл `Любимые треки` Spotify (1 127 треков, 6 свайпов): **1 136 кадров, Janky `3 (0.26%)`, p50 `8 ms`, p95 `16 ms`, p99 `18 ms`, Slow UI thread `2`** (сильное улучшение по сравнению с `0.5.6`: `0.42%`, p99 `42 ms`, Slow UI `318`).
  - Общий профиль за всю сессию: **21 658 кадров, Janky `135 (0.62%)`, p50 `8 ms`, p95 `10 ms`, p99 `17 ms`, Slow UI thread `22`, CPU `62.9%` при пике перехода, RSS `564M`**.

---

## 2. Сводка живых замеров с телефона (`0.5.8`)

| Сценарий | Открытие / API | Старт звука (`READY` / `rise`) | Видео / детали |
| :--- | :--- | :--- | :--- |
| **Холодный старт** (`am force-stop`, PID `7453`) | `am start -W`: `837 мс`; WebView `page ready`: `+11.4 с` | Connect `+13.7 с`, `signed-in` `+20.3 с` | `Skipped 31` + `33` кадров, 2× GC `>2.1 с`, 2× загрузка `open.spotify.com`, преждевременные вызовы моста (`FAILED`), краш `MusicVideoMatch` `+10.9 с` |
| **YTM кэш** (`BIRDBRAIN`, `Lemon`, `Machine Love`) | `openMs = 2–3 мс` | `71–121 мс` | Звук мгновенный |
| **YTM с read-ahead** (`I'M A BLACKHOLE`, `StreamHead` 256 КБ) | `openMs = 123 мс` | `184 мс` | Поиск клипа упал на `NoClassDefFoundError` через `+0.7 с` |
| **YTM холодный** (`Hoshi No Arika`, `Meant To Be`) | `openMs = 5 194–6 529 мс` | `5 805–7 128 мс` | При возврате после короткого буфера — ещё ребуфер `1 302 мс` |
| **Клип `BIRDBRAIN`** (1-й вход vs возврат, VP9 1080p) | — | аудио `71 мс` (при возврате) | **2 369 мс** до 1-го кадра (`-2276 ms off`), возврат **6 162 мс** (`-5505 ms off at 5816 ms`, flush `MediaCodec`, `Drop:97`) |
| **Клип `Lemon`** (вперёд vs быстрый возврат) | — | `98–99 мс` | **2 123 мс** (`-1560 ms off`); при быстром возврате за `4.5 с` не успел отрендерить кадр |
| **Spotify Онлайн** (после YTM / холодный -> тёплый Next/Prev) | `connect-state`: `2 272` / `368–403 мс`, DRM `~270 мс` | Холодный/после YTM: **4.56–4.98 с**; тёплый Next/Prev: **0.84 с** | `player-bridge.js` fade и `elem_swap` (`el:1 -> el:1`) отработали без возврата старого звука; единичный `pos rollback (raw=0, predicted=1901)` |
| **ИИ DJ (`Ваш поток`)** | Локальный старт `<0.9 с`, сервер `directiveMs = 25 630 мс` (`totalMs = 28 724 мс`) | `ready_after_260ms`; переключение локальных FLAC `<0.2 с` | При автопереходе на `ytm:YJkOxWVn0SU` сработал `OfflineSwitchController` -> убил очередь ИИ DJ (`1/1`) и упал в `NoAudioException` |
| **Медиатека / Обзор / Поиск / Настройки** | Мгновенно (`Найдено 284`) | — | Двойной вход в Медиатеку без спиннера и `"Найдено 2"`; Обзор в правильном порядке; Поиск `Phantom Liberty` быстрый |

---

## 3. P0 — Критические дефекты (исправить в первую очередь)

### P0.1 · Крэш поиска клипов на Android ICU (`MusicVideoMatch.kt`)
- [x] **Проблема:** На Android `com.android.icu.util.regex.PatternNative` выбрасывает `PatternSyntaxException` на неэкранированную закрывающую скобку `}` в `\{.*?}`. Это навсегда ломает статическую инициализацию `object MusicVideoMatch` (`ExceptionInInitializerError`), после чего **каждый** вызов `YouTubeSource.videoCandidates()` в процессе тратит **0.7–4.4 с** на сетевые запросы (`info`, `musicVideoType`, NewPipe search) и падает с `NoClassDefFoundError` (`W/MusicVideo: YTM video resolution failed: NoClassDefFoundError`), уходя в 30-секундный cooldown.
  - **Статус (0.5.9):** Исправлено в коде (`\[.*?\]|\{.*?\}`), добавлен регрессионный тест и сканер всех `Regex(...)` в `:app` (`RegexAndP0SafetyTest` — green); живая проверка клипа на телефоне ожидает подключения `8PK7AAYTUKFYQSAE`.
- **Где:** [MusicVideoMatch.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/video/MusicVideoMatch.kt#L42) (`titleNoise`).
- **Что сделать:**
  1. Экранировать фигурную скобку `\{.*?\}` (проверить также остальные `Regex(...)` в модуле `video/` и всём `:app` / `:api-*`, чтобы нигде не было сырых `{` / `}` без экранирования или квантификатора — как в `TrackMatcher.kt`).
  2. Добавить автотест, компилирующий все паттерны (и/или прогон на Robolectric / инструменте с Android ICU-проверкой `\}`, чтобы квантификаторный парсер гарантированно не пропускал ошибку в релиз).

### P0.2 · Автопереход ИИ DJ на онлайн-трек сбрасывает очередь в `1/1` и ломает поток (`OfflineSwitchController` + `YtmPlayback`)
- [x] **Проблема:** В живом тесте ИИ DJ (`orpheus:aidj:live`, очередь 9 треков) при автопереходе с локального файла (`THE BADDEST`) на онлайн YTM-трек (`ytm:YJkOxWVn0SU`, `Abyss`) сработала ветка:
  - **Статус (0.5.9):** Исправлено в коде (`OfflineSwitchLogic.isSelfManagedMixedQueueContext` для `orpheus:aidj:live`, разделён `sourceLabel = "YT Music"` в `AudioRoute` / `OfflineCrypto`, проброшены `streamHeaders` и muxed fallback в `YtmAudioResolver`). Проверено модульными тестами (`OfflineSwitchControllerTest`, `RegexAndP0SafetyTest`); живой прогон на телефоне ожидает подключения `8PK7AAYTUKFYQSAE`.
  - `offline-switch: restoring Online YTM mode (auto-advance) -> ytm:YJkOxWVn0SU in 'orpheus:aidj:live' (knownTracks=0)` ([OfflineSwitchController.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/OfflineSwitchController.kt#L523-L554)).
  - Т.к. `orpheus:aidj:live` отсутствует в `contextTracksMap`, вызывается `YtmPlayback.playYtmSongs(listOf(song), 0, ...)` — это **вызывает `AiDjSessionManager.deactivate()`** ([YtmPlayback.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/YtmPlayback.kt#L94)), **уничтожает очередь ИИ DJ из 9 треков**, заменяя её на `item=1/1`, а при сбое резолва этого YTM-трека выбрасывает вводящую в заблуждение ошибку от extension-маршрута `NoAudioException: no extension has the audio of this song` ([AudioRoute.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/extensions/AudioRoute.kt#L75), [OfflineCrypto.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/data/offline/OfflineCrypto.kt#L195-L213)) и останавливает воспроизведение (`stopped on Abyss`).
- **Где:** [OfflineSwitchController.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/OfflineSwitchController.kt#L512-L554), [YtmPlayback.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/YtmPlayback.kt#L94), [OfflineCrypto.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/data/offline/OfflineCrypto.kt#L193-L214), [AudioRoute.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/extensions/AudioRoute.kt#L75).
- **Что сделать:**
  1. Никогда не вызывать `restoreOnlineOnTrack` (перезаписывающий контекст и вызывающий `AiDjSessionManager.deactivate()`) для контекста `orpheus:aidj:live` (и иных смешанных локально-онлайн очередей, где онлайн-элементы уже лежат в `LocalPlayer` с `ytmusic:track:` URI — достаточно просто позволить `LocalPlayer` играть следующий элемент очереди!).
  2. В `OfflineCrypto.kt` / `AudioRoute.kt` разделить диагностику для схемы `ytmusic:` и `ext:` (не писать `"no extension has the audio of this song"`, когда отказал `YtmAudioResolver`).
  3. Разобраться, почему `ytm:YJkOxWVn0SU` не отдал аудио (проверить резолв `YJkOxWVn0SU` через `YouTubeSource.info` / fallback при пустых или age/format-ограниченных потоках).

### P0.3 · Зависания при пробуждении и цикл убийства `SpeakerKeepAlive` на Bluetooth/MIUI
- [x] **Проблема:** За 11+ минут воспроизведения Spotify онлайн с выключенным экраном (`05:33:19–05:46:11`) ОС и VPN работали стабильно (`GreezeManager`/`PowerKeeper` не замораживали процесс `7453`, `0` underruns в `AudioFlinger`, автопереключение треков сработало), но при пробуждении экрана (`05:44:29–05:44:31`) произошёл заметный затык (`Skipped 40 + 35 frames`, `relay reply #78 waited 280 ms for the main thread`, `PipelineWatcher: pipelineFull: too many frames in pipeline (6)`).
  - **Статус (0.5.9):** Исправлено универсально через стандартный Android `AudioManager.AudioDeviceCallback`: `SpeakerKeepAlive` активируется только для встроенного динамика (`SpeakerKeepAlivePolicy`), вынесен с главного потока на `controlExecutor`, добавлен возрастающий cooldown при OS-stall (`30 -> 60 -> 120 с`) и экстраполяция `positionMs` в `PlaybackService`. Проверено в `SpeakerKeepAliveTest` и `:host-android:testDebugUnitTest`; замер на телефоне при lock/wake через Bluetooth ожидает подключения `8PK7AAYTUKFYQSAE`.
  - Причина: `SpeakerKeepAlive` запускался даже на Bluetooth-наушниках (`realme Buds Air8`), каждую минуту HyperOS `isLongTimeZeroData` глушила его тихий `48 kHz mono` `AudioTrack` (`stopped (stalled_zero_writes)`), а повторный `SpeakerKeepAlive.start()` выполнялся **синхронно на главном UI-потоке (`main.post`)**, блокируя UI/WebView (~173 мс) и провоцируя `AudioFlinger` перевешивать глобальные эффекты (`JamesDSP v4.01`).
- **Где:** [SpeakerKeepAlive.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/SpeakerKeepAlive.kt), [SongPlayer.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/SongPlayer.kt#L1201), [ScreenWatch.kt](file:///E:/Work/Projects/orpheus/base/host-android/src/main/kotlin/app/myspoti/host/android/ScreenWatch.kt#L51-L78).
- **Что сделать (универсально для всех Android-устройств и OEM):**
  1. Полностью убрать `SpeakerKeepAlive.start()` с главного потока (`Looper.getMainLooper()`) в `controlExecutor` (`keepalive-control`).
  2. Подключать `AudioManager.AudioDeviceCallback` (стандартный Android API) и активировать `SpeakerKeepAlive` **только** при выводе через встроенный динамик (отключать на Bluetooth A2DP/BLE/SCO, проводных/USB-наушниках, HDMI и внешнем аудио).
  3. Добавить возрастающий cooldown после OS-mute/stall (`30 с -> 60 с -> 120 с`) вместо мгновенного самоперезапуска из `finally`.
  4. Исправить расчёт `positionMs` в `ScreenWatch.kt` / `PlaybackService.kt`, чтобы диагностика выключенного экрана учитывала экстраполяцию позиции во время воспроизведения вместо ложных `position moved 0 ms since`.

---

## 4. P1 — Производительность, загрузки, клипы, холодный старт, ИИ DJ и полосы

### P1.1 · Долгая загрузка холодных треков YT Music (`openMs = 5.2–6.5 с`, `READY = 5.8–7.1 с`)
- [x] **Причина (P1.1):** (в коде уменьшена задержка прогрева на Wi-Fi `5 000 -> 1 200 мс`, порог буфера `12 -> 4 с`, добавлен прогрев `+1`/`+2` трека, прокинуты `streamHeaders`; `StreamWarmupTest` green; живой замер скорости на телефоне ожидает `8PK7AAYTUKFYQSAE`)
  2. В [LocalPlayer.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/LocalPlayer.kt#L526-L569) и [LocalPlayer.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/di/LocalPlayer.kt#L2692-L2696) `prefetchNext` ждёт **`5 000 мс`** задержки на Wi-Fi и буфер текущего трека `>= 12 000 мс`, причём прогревает только **1** следующий трек — поэтому при 2+ быстрых переключениях каждый следующий трек холодный (`5.8–7.1 с`).
- **Что сделать:**
  1. Прокидывать `streamHeaders(best.content)` (User-Agent Android/iOS-клиента) в `AudioStream.headers` в `YtmAudioResolver.kt` и рассмотреть быстрый single-client InnerTube resolve (или кэш/приоритизацию клиента) перед полным `StreamInfo.getInfo`.
  2. Сократить `streamWarmupDelayMs` на безлимитном Wi-Fi (с `5 000 мс` до ~`1 000–1 500 мс`) и предзагружать URL (+ лёгкий `StreamHead`) для **2 ближайших** треков очереди (следующий и через один, без конкуренции за полосу с активным плеером).

### P1.2 · Долгий старт и синхро-скачок клипов (`BIRDBRAIN`: `2.37 с` / `6.16 с`, `Lemon`: `2.12 с`)
- [x] **Причина (P1.2):** (в коде добавлен `CacheDataSource.Factory` с `SimpleCache`, `720p` AUTO по умолчанию, `CLOSEST_SYNC` стартовый sync, per-track `CompletableDeferred` вместо глобального `resolveLock`, отмена `prefetchJobs`, увеличенный touch target пилюли `Аудио | Клип`; `PlayerMediaSessionTest` green; живой замер клипа на телефоне ожидает `8PK7AAYTUKFYQSAE`)
  2. Пока DASH-манифест и первые фрагменты 1080p качаются `2.1–6.2 с`, звук уходит вперёд; как только декодер выдаёт 1-й кадр с `0:00`, sync-цикл ([MusicVideoController.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/video/MusicVideoController.kt#L745-L763)) сразу видит `clip: -5505 ms off at 5816 ms, put back`, делает hard seek -> flush `MediaCodec` -> теряется 97 кадров (`Drop:97`).
  3. В [PlayerMediaSession.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/video/PlayerMediaSession.kt#L1021-L1033) `resetForTrack()` отменяет `prepareJob`/`refineJob`, но **не** отменяет фоновый `prefetchJobs`, тогда как `YouTubeClipResolver.resolve()` ([ClipResolver.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/video/ClipResolver.kt#L237)) блокируется одним `resolveLock`.
- **Что сделать:**
  1. Добавить дисковый `CacheDataSource` / HTTP connection pool для сегментов клип-ExoPlayer, чтобы повторный возврат на трек (`BIRDBRAIN`, `Lemon`) открывался мгновенно из кэша, а не качал DASH-сегменты заново.
  2. Уточнять целевую позицию при переходе к `STATE_READY` / до декодирования первого кадра (с учётом ушедших `2–6 с` звука и `SeekParameters.CLOSEST_SYNC` для первого стартового прыжка) — чтобы 1-й кадр сразу попадал в актуальное время песни без моментального flush `MediaCodec`.
  3. В режиме `AUTO` при первом старте отдавать приоритет `720p` (или адаптивному старту с быстрым `bufferForPlaybackMs`) вместо обязательного тяжёлого `1080p VP9`.
  4. Отменять конкурирующие `prefetchJobs` (или передавать приоритет активному треку вместо общего `resolveLock`) при ручном переключении.
  5. Также проверить и починить попадание по сегменту `Клип` внутри пилюли `Аудио | Клип` в карточке обложки в режиме `Аудио` ([PlayerScreen.kt](file:///E:/Work/Projects/orpheus/base/app/src/main/java/com/music/spotui/ui/screens/PlayerScreen.kt#L680-L689) — в живом тесте тап в центр/край правого сегмента на обложке не переключал режим).

### P1.3 · Холодный старт приложения и фоновый опрос `token.get` каждые 10 с
- [x] **Проблема на холодном старте (`am force-stop -> start`):** (в коде защита от двойного `loadUrl` в `WebPlayerHost`, пропуск `library.contains` до `ready`, отложенная инициализация `Rhino`/`GeniusMeaning`; живой замер старта на телефоне ожидает `8PK7AAYTUKFYQSAE`)
  - `Choreographer`: пропущен **31 кадр** при запуске и ещё **33 кадра** на `+4.6 с`; две долгие сборки мусора **2.19 с** и **2.14 с** + компиляция Rhino JS (`6.7 MB` при загрузке `dev.mark.lossless`).
  - Преждевременные вызовы моста (`library.contains`, `token.get`, `gql.query(getTrack)`) до готовности WebView (`the bridge is not in this page` / cancelled); `open.spotify.com` загрузился **дважды** (`05:19:50.079`, затем `05:19:51.245 -> 05:19:57.976` = `6.7 с`); `page ready` наступил только на `+11.4 с`, регистрация Connect на `+13.7 с` (`relay POST 2004 ms`), `signed-in` статус на `+20.3 с`.
  - Прямо во время холодного старта в фоне запустились `LyricTranslate` (`+8.8 с`) и поиск клипа (`+10.9 с`).
- [x] **Фоновый опрос `token.get` каждые 10 секунд:** (в коде `SIGNED_IN_FRESH_MS = 60_000L` и остановка 10-секундного цикла в `MyspotiRuntime` после подтверждения входа и плана; `:api-spotify:test` и `:host-android:testDebugUnitTest` green)
  - В [MyspotiRuntime.kt](file:///E:/Work/Projects/orpheus/base/host-android/src/main/kotlin/app/myspoti/host/android/MyspotiRuntime.kt#L112) цикл каждые 10 с вызывает `isSignedIn()` -> `Gql.isSignedIn()` ([Gql.kt](file:///E:/Work/Projects/orpheus/base/api-spotify/src/main/kotlin/app/myspoti/spotify/gql/Gql.kt#L136-L158,L371)), где `SIGNED_IN_FRESH_MS = 10_000L`. Т.к. период цикла равен TTL кэша (`10 с`), кэш сбрасывается **каждый тик**, и приложение каждые 10 с ходит в WebView за `token.get` (`283–668 мс`) **под эксклюзивным `Gql.lock.withLock`**, блокируя параллельные Spotify GQL-запросы (именно то, что комментарий на строке 138 просил избегать!).
- **Что сделать:**
  1. В `MyspotiRuntime.kt:112` не дергать `isSignedIn()` каждые 10 секунд, когда `spotifySignedIn` уже подтверждён и `AccountPlan.premium.value != null` (или проверять только при неинициализированном плане/смене состояния, оставив редкую проверку истечения токена).
  2. Не запускать `library.contains` / `gql.query` / `MusicVideo` / `LyricTranslate` до готовности моста `spotify.ready` и активного UI-сценария, а загрузку тяжёлого расширения (`Rhino`) сдвинуть так, чтобы не конкурировать с главным потоком UI и запуском WebView на первых 3–5 секундах.

### P1.4 · Холодный / кросс-сервисный старт треков Spotify (`4.56–4.98 с`), `fade_restore` и переводы
- [x] **Проблема (P1.4):** (в коде усилена защита `fade_restore` при паузе/тишине в `player-bridge.js` — `16/16` passed, батч переводов `GeniusMeaning.pretranslate`, перенос старта на момент реального воспроизведения)
  2. При запуске ИИ DJ поверх игравшего трека Spotify (`05:23:35.965`) лог зафиксировал `fade_start (media.fade) -> vol_set vol=1 by fade_restore` в момент паузы WebView — нужно гарантировать, что `fade_restore` не поднимает громкость у элемента в момент перехода на внешний/локальный плеер.
  3. Во время прослушивания Spotify-трека `Fiery` (у которого нет текста на `lrclib.net` — `404`) `LyricTranslate` выполнил серию мелких переводов по **1–3 строки** через Google Translate (`05:15:12–13`) — проверить источник этих вызовов (префетч/предыдущий трек/Genius) и объединять их в единый батч.

### P1.5 · ИИ DJ: медленная генерация волны сервером (`directiveMs = 25.6 с`) и детали экрана
- [x] **Проблема (P1.5):** (в `AiDjEngine` пропущен медленный повторный LLM-запрос при долгом первом ответе `>= 8 с` с сохранением быстрого retry, увеличен правый отступ `Play`, подбор обложек идей по артистам; `AiDjEngineTest` и `RegexAndP0SafetyTest` green)
  2. На экране ИИ DJ круглая кнопка `▶` (`Ваш поток`) прижата к правому краю экрана (`x≈480`), частично соприкасаясь с системной боковой панелью/жестом MIUI, а в списке `Идеи DJ` у идеи `"Hatsune Miku & Cuntsniffer"` показана обложка от другого трека (`Flower In A Hurricane`).

### P1.6 · Серые и чёрные полосы сверху и снизу у клипов и нестандартных обложек
- [x] **У клипов (`PortraitClipOverlay`):** (адаптивный aspect ratio контейнера в `MusicVideo.kt`)
- [x] **У обложек нестандартного формата (`BIRDBRAIN`, `Make It Bun Dem`):** (детекция и обрезка вшитых 4:3 полос в `DataSaverGlide.YtLetterboxTrim` + `RegexAndP0SafetyTest` green; визуальная проверка на телефоне ожидает `8PK7AAYTUKFYQSAE`)
  - На скриншотах плеера и списка треков YTM видны чёрные полосы сверху и снизу внутри самой картинки. В [Models.kt](file:///E:/Work/Projects/orpheus/base/api/src/main/kotlin/app/myspoti/api/Models.kt#L64-L123) `cleanYtmThumbnailUrl` вырезает query-параметры `?sqp=...&rs=...` из URL `i.ytimg.com` (которые у YouTube как раз отдают обрезанный 1:1/без-полей вариант) и оставляет сырой 4:3 `hqdefault.jpg` / `sddefault.jpg` с вшитыми в JPEG чёрными полосами.
  - **Что сделать:** Не удалять нужный `sqp`/`rs` или предпочитать `maxresdefault` / обрезку известных 4:3 letterbox-превью `i.ytimg.com` (и/или кроп однотонных чёрных/серых верхних и нижних полей при рендере обложки в плеерах и списках).

---

## 5. P2 — Мелкие визуальные и UX-замечания (зафиксированы на телефоне)

- [x] На экране **Главная** карточка `Любимые · Spotify` показывает только `"Spotify"` без числа треков, тогда как `Любимые · YT Music` показывает `"YT Music · 489"`. (Добавлен SharedPreferences-кэш `hub_liked_counts` и fallback `Api.LikedCache` в `HomeFeed.kt`)
- [x] В **Медиатеке** у строки `Любимые треки · Spotify` отсутствует стрелка `>` и счётчик треков, а у YTM-плейлиста `Anison!` в подзаголовке дублируется сервис: `"YT Music · YouTube Music · 424 треков"`. (Исправлено в `HubLibraryStore.kt` и `HubLibraryScreen.kt`)
- [x] В **Обзоре** переключение `Spotify | YT Music` в блоке `Чарты сейчас` привязано к правой части строки (близко к системному боковому краю MIUI) — отступ увеличен в `HubExploreScreen.kt`; живую загрузку чартов YT Music допроверить на подключённом телефоне.

---

## 6. Что уже работает хорошо на 0.5.8 (сохранить и не сломать)

- Скролл длинного списка **Любимые треки (1 127 треков)**: `0.26%` jank, p99 `18 мс`.
- **Медиатека**: мгновенное открытие (`Найдено 284`) без спиннера, мигания `"Найдено 2"` и затупов на повторном входе.
- **Обзор и Поиск**: правильный порядок блоков (`Новые релизы` -> `Чарты сейчас` -> `Настроения и жанры`), быстрый отклик поля поиска и нахождение `Phantom Liberty`.
- **Настройки**: быстрый переход, чистая структура категорий.
- **Кэшированный YTM** (`71–121 мс`), **`StreamHead`** (`184 мс`), **тёплый `Next`/`Prev` Spotify** (`0.84 с`, чистый `fade_switch`), **быстрый локальный старт ИИ DJ** (`<0.9 с`, переключения `<0.2 с`).

---

## 7. Проверка для выпуска 0.5.9

1. [x] Автотесты и релизная сборка `0.5.9`:
   - Все модули Gradle (`:api:test`, `:api-spotify:test`, `:api-ytmusic:test`, `:automix:test`, `:extensions:test`, `:extensions-cli:test`, `:host-android:testDebugUnitTest`, `:app:testDebugUnitTest` — **1 435** тестов `:app`, **0** падений).
   - JS/Python-тесты: `player-bridge-fade.test.js` (**16/16**), `player-bridge-ad.test.js` (**4/4**), `our-extensions/lossless/test-title.js` (**47/47**), `test-audio-source.js` (**10/10**), `server/dj` unittest (**41** тест OK).
   - Собрана release-сборка `E:\Orpheus-0.5.9-arm64-v8a.apk` (`42 491 249` байт, `versionCode=509`, `versionName=0.5.9`, подпись SHA-256 `a5de3b8f...84aa39` совпадает с `0.5.8` для обновления поверх `adb install -r`).
2. [ ] На телефоне `8PK7AAYTUKFYQSAE` (не выполнен в этом прогоне — физический телефон отключён от ADB, ожидается подключение):
   - [ ] Холодный старт: без premature bridge errors, быстрый `page ready`, отсутствие 10-секундных блокировок `token.get` под `Gql.lock`, блокировка/пробуждение по Bluetooth (`0` `isLongTimeZeroData` / main-thread stall).
   - [ ] Поиск клипов работает без `NoClassDefFoundError` (`MusicVideoMatch`); клип `BIRDBRAIN` и возврат к нему стартуют заметно быстрее и без мгновенного сброса кодека + без серых/чёрных полос сверху и снизу (как у клипа, так и у обложек вроде `BIRDBRAIN` и `Make It Bun Dem`).
   - [ ] Холодные YTM-треки стартуют быстрее; ИИ DJ при переходе с локального файла на онлайн-трек сохраняет очередь и продолжает играть; `Главной` / `Медиатеки` / `Обзора`.
