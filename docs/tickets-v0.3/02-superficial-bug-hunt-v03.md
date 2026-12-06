# 02: Поверхностный /bug-hunt изменений v0.3.0-alpha и регресс-тесты

**What to build:**  
Провести **лёгкий / поверхностный аудит ошибок (`/bug-hunt`)** согласно инструкции навыка `C:\Users\lolmy\.agents\skills\bug-hunt\SKILL.md` (строго 3 последовательно-изолированных субагента по шаблонам `hunter.md` → `skeptic.md` → `referee.md`), ограниченный **исключительно Kotlin-файлами, изменёнными в ветке v0.3.0-alpha** (`git diff --name-only orpheus-0.2.0-alpha...HEAD -- '*.kt'`).

1. **Фокус охоты (только реальные высокорисковые баги, без стилевых придирок):**
   - Крэши, `IndexOutOfBoundsException`, `NullPointerException`, утечки или гонки потоков в `MusicVideoController` / `VideoFullscreenOverlay` (смена качества, выход из плеера, переключение аудио/клип).
   - Дубликаты `key` в Compose `LazyColumn` / `LazyRow` (`HubHomeScreen`, `AllRecommendationsScreen`, `HubFeedEditorSheet`, `YtmModeScreens`), способные вызывать `IllegalArgumentException` в рантайме.
   - Ошибки парсинга и границ коллекций в `:api-ytmusic` (`YtmParse`, `YtmLibrary`) и `DualHomeRepository` / `DualHomeMerge` (включая `Spotify` + `YTM` пагинацию, отсев подкастов, дневную ротацию и `HubFeedPrefs`).
   - Побочные эффекты скрытия подкастов (бесконечные циклы редиректа в `MyNavHost`, сломанный `WhatsNew` / `Search`).
2. **Исправления и верификация:**
   - Исправить все баги, получившие от Referee статус подтверждённого реального дефекта (Critical / Medium).
   - Написать точечные JVM регрессионные unit-тесты на каждый исправленный дефект.
   - Оформить краткий итоговый отчёт в `docs/qa-report-0.3.0-alpha.md` (что проверено, какие баги отсеяны Skeptic/Referee, что исправлено, какие тесты прошли).
   - Запустить `:api-ytmusic:test :app:testDebugUnitTest` (с `-Xmx2048m --no-daemon`, **строго без сборки APK**) и сделать чистый коммит в ветку `orpheus-0.3.0-alpha`.

**Blocked by:** `01: Оставшиеся доработки v0.3.0-alpha и drag-to-reorder конструктора`

**Status:** ready-for-agent

## Acceptance criteria

- [ ] Выполнен полный 3-шаговый пайплайн `/bug-hunt` (Hunter → Skeptic → Referee) с изоляцией контекста между субагентами по Kotlin-диффу `orpheus-0.2.0-alpha...HEAD`.
- [ ] Все подтверждённые Critical/Medium баги исправлены в коде и закрыты регрессионными JVM-тестами.
- [ ] Создан структурированный отчёт `docs/qa-report-0.3.0-alpha.md`.
- [ ] Тесты `:api-ytmusic:test :app:testDebugUnitTest` полностью зелёные (без сборки APK), рабочий каталог `git` чист, коммит сохранён в `orpheus-0.3.0-alpha`.
