# 06: Архитектурный кандидат 03 — PlayerMediaSession за швом ClipResolver

**What to build:**  
Собрать разбросанную машину состояний плеера (`Audio | Canvas | Clip | Clean | Fullscreen`, выбор качества и управление `ClipHushState`) в единый глубокий модуль `PlayerMediaSession` за тестируемым швом `ClipResolver`, разорвав цикл зависимостей и убрав дублирование клип-оверлеев:

1. **Разрыв цикла `PlayerPreferences ↔ MusicVideoController` и выделение `ClipResolver`:**
   - Сделать `PlayerPreferences` чистым хранилищем/потоком настроек (`ClipQuality` и др.) без обратных вызовов `MusicVideoController`; подписку и реакцию на смену качества перенести в контроллер/сессию.
   - Вынести поиск видеоклипа, выравнивание таймингов (`AudioAlign`) и кэширование потоков за узкий интерфейс-шов `ClipResolver` с production-реализацией по умолчанию (поверх `YouTubeSource`), позволяющий тестировать логику сессии без сети и ExoPlayer.
2. **Единый `PlayerMediaSession` (`MediaSessionState` + intents):**
   - Консолидировать разрозненные переходы режимов (`PlayerModeLogic`), цепочки `LaunchedEffect` в `PlayerScreen`, таймер автоскрытия контролов клипа, чистый Canvas (`chromeAlpha = 0f`) и `ClipHushState` в предсказуемый автомат состояний `PlayerMediaSession`.
   - Вынести общий переиспользуемый UI-оверлей клипа (пилюля/шестерёнка качества `ClipQualityPopover`, единые контролы скраббера/таймингов) между `PlayerScreen` и `MusicVideo`, а также удалить мёртвый код `VideoFullscreenButton`.
3. **Сохранение визуала `v0.3.0-alpha` и JVM-тесты:**
   - Полностью сохранить поведение `spec-0.3.0-alpha.md`: широкий кадр `16:10`, переключатель `Аудио | Клип` в шапке, тап-пилюля `[⚙ 1080p | ⛶]`, строгий Fit и боковые поля в фуллскрине, плавная синхронизация без лагов и безопасный `hush(false)` при смене трека.
   - Добавить JVM unit-тесты на полный автомат переходов `PlayerMediaSession` и подмену `ClipResolver`.

**Blocked by:** `05: Архитектурный кандидат 02 — однопроходный YtmParse и типизированная полка без утечки эвристик`

**Status:** ready-for-agent

## Acceptance criteria

- [ ] Цикл зависимостей `PlayerPreferences ↔ MusicVideoController` устранён; клип-резолвинг изолирован за интерфейсом `ClipResolver`.
- [ ] Логика режимов `Audio | Canvas | Clip | Clean | Fullscreen` собрана в тестируемом `PlayerMediaSession`; дублированный клип-оверлей и мёртвый `VideoFullscreenButton` удалены.
- [ ] Пройдены `:api-ytmusic:test :app:testDebugUnitTest` (с `-Xmx2048m --no-daemon`, **без сборки APK**) и выполнен чистый коммит в `orpheus-0.3.0-alpha`.
