# Orpheus — Архитектура и устройство приложения (`v0.3.0-alpha`)

Этот документ описывает реальное техническое устройство Orpheus в ветке `orpheus-0.3.0-alpha`: модули Gradle, поток воспроизведения аудио и видеоклипов, агрегацию лент Spotify и YouTube Music, конструктор Хаба, перевод текстов и офлайн-хранилище.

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
| `:app` | Jetpack Compose UI (`ui/screens`, `ui/components`, `ui/navigation`), воспроизведение (`SongPlayer`, `LocalPlayer`), видео (`MusicVideoController`, `YouTubeSource`), Хаб-репозиторий (`DualHomeRepository`), офлайн (`OfflineCollections`, `OfflineStore`) и ИИ DJ (`ai/`). |

---

## 2. Сессии и 3 режима интерфейса

Режим интерфейса хранится в `AppModePref` (`HUB`, `SPOTIFY`, `YTM`) и переключается из любой точки через центральную орбиту в нижней панели (`MyNavHost` / `OrpheusModeSwitcher`):
- **Сквозной плеер и очередь:** независимо от выбранного режима нижний мини-плеер, `PlayerScreen` и `UnifiedQueue` управляют единой очередью из треков Spotify (`spotify:track:*`) и YouTube Music (`ytmusic:track:*`).
- **Подкасты отключены:** в `v0.3.0-alpha` вырезаны шоу и эпизоды из фидов «Что нового» (`NewReleaseNotifier`, `WhatsNewScreen`), Главной, Поиска, Библиотеки, YTM-чипов и deep link маршрутов (`show/{id}`, `episode/{id}`).

---

## 3. Поток аудио и метка качества (`ExtensionAudio` + `YtmAudioResolver`)

1. Треки YouTube Music (`ytmusic://track/<videoId>`) проходят через `YtmAudioResolver`:
   - Если подключено расширение уровня lossless (например Monochrome), оно опрашивается первым (`YtmResolverEngine.askExtension`).
   - Иначе `YouTubeSource.info()` получает аудиопотоки через NewPipeExtractor и выбирает лучший `averageBitrate`.
2. Формирование строки качества для `PlayerQualitySourcePill`:
   - `ExtensionAudio.compactStreamLabel(...)` нормализует провайдера (`YM`, `SP`, `MC`, `TD`), извлекает реальный кодек (`OPUS`, `AAC`, `OGG`, `FLAC` с разрядностью/частотой; голый `WEBM` от YTM отображается как `OPUS`) и битрейт в `kbit/s` (с фоллбэком на `exoBitrateKbps` из активного трека ExoPlayer).
   - Результат в плеере: `YM · OPUS 131 kbit/s`, `YM · AAC 128 kbit/s`, `SP · OGG 320 kbit/s`, `MC · FLAC 16/44.1`.

---

## 4. Видеоклипы и Canvas (`MusicVideoController` + `PlayerScreen` + `MusicVideo`)

- **Подбор и выравнивание клипа:** `MusicVideoController` находит официальное музыкальное видео (`YouTubeSource`), строит `AudioAlign.TimeMap` для точной синхронизации позиции видео и аудиотрека (с учётом задержки Bluetooth через `OutputLag`).
- **Буферизация и стабильность:**
  - `ExoPlayer` использует буфер `15s min / 45s max / 1.2s playback / 2.5s rebuffer` (`DefaultLoadControl`) и `8s` back-buffer для стабильного воспроизведения через VPN.
  - Синхронизация в `sync(...)` не дёргает `PlaybackParameters` на мелком дрейфе (`<= 120 ms` в режиме фоновой синхронизации с гистерезисом до `60 ms`), а `seekTo` защищён кулдауном `>= 2s`.
- **Выбор качества (`ClipQuality` в `PlayerPreferences`):**
  - Поддерживаются режимы `AUTO`, `1080p HD`, `720p HD`, `480p`, `360p`.
  - Выбор качества через шестерёнку `[⚙]` (доступную и в вертикальном оверлее `[⚙ 1080p | ⛶]`, и на правом чёрном поле в полном экране) сбрасывает кэшированный `VideoSource`, пересобирает DASH `MediaSource` с ограничением `maxHeight` и бесшовно перематывает видео к текущей миллисекунде без паузы основного звука.
- **Полноэкранный `Fit`-макет (`VideoFullscreenOverlay`):**
  - В полной мере опирается на вычисленную ширину видео в строгом `Fit`: кнопка выхода `[v]` на левом чёрном поле, `[+]`/`[♥]` и `[⚙]`/`[⛶]` — на правом чёрном поле; внутри границ видео — `20 dp` безопасные отступы и контролы поверх градиентных скримов.
- **Чистый Canvas:** при включённом `canvasClean` весь UI-хром плеера (включая название, артиста, сердце и бейдж Spotify) плавно скрывается до `alpha = 0f`.

---

## 5. Агрегация лент, обложки YTM и конструктор Хаба (`DualHomeRepository` + `HubFeedPrefs`)

1. **Высокое качество обложек YTM (`YtmParse.kt`):**
   - URL миниатюр `googleusercontent.com` / `ggpht.com` автоматически масштабируются до `=w600-h600-l90-rj` (или `=w640-h360-l90-rj` для 16:9 видео), сортируются по убыванию площади `w*h`, а при отсутствии обложки у `videoId` используется фоллбэк `https://i.ytimg.com/vi/<videoId>/hqdefault.jpg`.
   - Смешанные полки вроде `Находки дня` больше не теряют треки при наличии одной карточки плейлиста.
2. **Параллельная загрузка лент (`DualHomeRepository.loadHome`):**
   - **YouTube Music:** `FEmusic_home` (+ автоматическая догрузка до 2 страниц `continuation`) + `YtmLibrary.mixedForYou()` (`FEmusic_mixed_for_you`).
   - **Spotify:** `api.home.home(...)` (без подкастов и шоу) + страница «Для тебя» (`spotify:page:0JQ5DAt0tbjZptfcdMSKl3`).
3. **Строгие 4 «Главные рекомендации» (`DualHomeMerge.buildMainRecommendations`):**
   - Выбираются исключительно алгоритмические миксы: YTM `Мой супермикс` (`FEmusic_mixed_for_you`) + YTM `Рекомендации для вас`, Spotify `Открытия недели` + Spotify `Радар новинок`. Пользовательские плейлисты (например `EveryDayMix`), `Недавние` и `Риплей микс` сюда не допускаются.
4. **Сортировка «от универсального к узкому» и «Мои категории»:**
   - `DualHomeMerge.sortSectionsUniversalFirst` ранжирует полки Spotify и YTM от общих (`Миксы для вас`, `Только для тебя`, `Персональные подборки`, `Быстрый выбор`, `Видеоклипы для вас`, динамические `Wrapped`/`Recap`) к жанровым и нишевым миксам.
   - Порядок закреплённых пользователем полок хранится в `HubFeedPrefs` (`StateFlow<List<PinnedShelfRef>>`) и настраивается через `HubFeedEditorSheet` (Шаг 1 — сортировка `☰`, Шаг 2 — визуальный каталог с кнопками `+ Добавить` / `✓ В ленте`).
   - Секция **`Сегодня`** *(меняется каждый день)* детерминированно по `LocalDate.now().toEpochDay()` отбирает **3–4 незакреплённые полки** в отдельные строки.

---

## 6. Переводы текстов, Двойной лайк и Офлайн

- **Переводы (`LyricTranslate`):** 4-ступенчатый фоллбэк (Google Translate POST -> Yandex -> Bing/Edge -> MyMemory) для построчного перевода текста.
- **Двойной лайк (`DualCatalogService`):** сопоставление трека между каталогами по ISRC / названию + артисту с отсечением каверов/караоке, вызывается по долгому удержанию `♥`.
- **Офлайн (`OfflineCollections` + `OfflineStore`):** загрузка и удаление кешированных треков внутри каждого плейлиста и «Любимых треков»; в режиме «Хаб» экран плейлиста оформлен по паттерну Full-Bleed Cinema с явной кнопкой очистки загрузок `🗑`.
