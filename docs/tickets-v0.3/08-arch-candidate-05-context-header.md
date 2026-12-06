# 08: Архитектурный кандидат 05 — узкий interface ContextHeader (25 → 2 аргумента)

**What to build:**  
Сжать 25-параметровый интерфейс шапки плейлиста в `ContextScreen` / `HubCinemaPlaylistHeader` до узкой пары `(state: ContextHeaderState, actions: ContextHeaderActions)` и вынести расчёт офлайн-статистики, флагов доступности действий и нативные варианты шапки из инлайн-вёрстки `LazyColumn` в один модуль `ContextHeader`:

1. **Узкий интерфейс и вычисление состояния (`ui/components/ContextHeader.kt`):**
   - Определить immutable-модель `ContextHeaderState` и `ContextHeaderActions`, а также чистую JVM-тестируемую функцию построения состояния `ContextHeaderState.build(...)` (подсчёт `downloadedCount`, `totalDownloadable`, правила видимости кнопок добавления/поиска/сохранения/удаления скачанного, запрет «Перемешать»/«Сортировки»/`⋮` для `liked` в Хабе Cinema).
   - Вынести ~250 строк инлайн-шапок Spotify и YTM из `ContextScreen` в `ContextHeader`, оставив **полностью раздельное визуальное оформление**: в `AppMode.HUB` рендерится `HubCinemaPlaylistHeader` (Option A Full-Bleed Cinema), в нативных режимах Spotify и YTM — их нативные шапки с `statusBarsPadding()`.
2. **Обновление `HubCinemaPlaylistHeader` и `ContextScreen`:**
   - Перевести `HubCinemaPlaylistHeader` на приём `(state: ContextHeaderState, actions: ContextHeaderActions)` вместо 25 разрозненных параметров.
   - Делегировать шапку в `ContextScreen.kt` одному вызову `ContextHeader(...)`.
3. **Тесты:**
   - Добавить JVM unit-тесты на `ContextHeaderState.build(...)` (офлайн-метрики, флаги прав, отсутствие лишних кнопок в Cinema-режиме Хаба) и сохранить зелёными `HubCinemaPlaylistHeaderTest` и `ContextPageLogicTest`.

**Blocked by:** `07: Архитектурный кандидат 04 — единый параметризованный ShelfSection`

**Status:** ready-for-agent

## Acceptance criteria

- [ ] `HubCinemaPlaylistHeader` и нативные шапки объединены под общим модулем `ContextHeader(state, actions)` с сохранением раздельного визуального стиля по требованию `spec-0.3.0-alpha.md`.
- [ ] Инлайн-расчёт офлайн-статистики и флагов кнопок вынесен из `ContextContent` в чистую тестируемую модель `ContextHeaderState`.
- [ ] Новые и существующие JVM-тесты зелёные (`:api-ytmusic:test :app:testDebugUnitTest` с `-Xmx2048m --no-daemon`, **без сборки APK**), а изменения чисто закоммичены в `orpheus-0.3.0-alpha`.
