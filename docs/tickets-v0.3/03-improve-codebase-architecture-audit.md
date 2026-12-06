# 03: Архитектурный аудит Orpheus v0.3.0-alpha (/improve-codebase-architecture)

**What to build:**  
Провести целевой архитектурный аудит горячих точек ветки `orpheus-0.3.0-alpha` строго по методике `C:\Users\lolmy\.agents\skills\improve-codebase-architecture\SKILL.md` и словарю `C:\Users\lolmy\.agents\skills\codebase-design\SKILL.md`:

1. **Область анализа (hot spots v0.3.0-alpha):**
   - Репозиторий и агрегатор лент: `DualHomeRepository.kt` (1100+ строк: смешение сетевых запросов, логики мержа, кеширования, сортировки и ротации).
   - Парсер YTM: `YtmParse.kt` (монолитный разбор карточек, треков, клипов, продолжений, фильтрации подкастов и миксов).
   - Плеер и видео: связка `PlayerScreen.kt` + `MusicVideoController.kt` + `MusicVideo.kt` (дублирование контролов, сложное состояние `Audio | Клип | Canvas` и синхронизация таймингов).
   - Дублирование UI-рендеринга полок и экранов плейлиста: `AllRecommendationsScreen.kt` vs `YtmModeScreens.kt` vs `ContextScreen.kt` + `HubCinemaPlaylistHeader.kt`.
2. **Выходной артефакт:**
   - Подготовить 3–5 конкретных архитектурных кандидатов (с оценкой по критериям *module, interface, depth, seam, adapter, leverage, locality, deletion test* и выявлением мелких прослоек / границ тестирования).
   - Сгенерировать автономный визуальный HTML-отчёт `%TEMP%\orpheus-architecture-review-v03.html` (Tailwind CDN, Mermaid-диаграмма текущих связей и целевых глубоких модулей, до/после карточки, матрица кандидатов и «Top Recommendation») и открыть его командой `Start-Process`.
   - **Не изменять продакшн-код (без спекулятивного рефакторинга и без сборки APK):** остановиться после формирования HTML-отчёта и краткой сводки для выбора пользователем.

**Blocked by:** `02: Поверхностный /bug-hunt изменений v0.3.0-alpha и регресс-тесты`

**Status:** ready-for-agent

## Acceptance criteria

- [ ] Выполнен анализ hot-spot модулей `v0.3.0-alpha` в терминах *deep modules*, *narrow seams* и *locality of behavior*.
- [ ] Создан и открыт валидный автономный HTML-отчёт в `%TEMP%\orpheus-architecture-review-v03.html` с Mermaid-диаграммами и матрицей 3–5 кандидатов.
- [ ] Продакшн-код репозитория не затронут спекулятивными правками (git status чистый), APK не собирался.
- [ ] В итоговом ответе сессии приведены путь к HTML-отчёту, перечень кандидатов и Top Recommendation для согласования с пользователем.
