# 04: Архитектурный кандидат 01 — глубокий module HomeFeed за адаптерами

**What to build:**  
Объединить `DualHomeRepository` и `DualHomeMerge` в глубокий модуль `HomeFeed` за двумя реальными адаптерами источников (`SpotifyFeedAdapter`, `YtmFeedAdapter`), сохранив `DualHomeRepository` как тонкий singleton-фасад приложения и полностью убрав утечку логики мержа и ротации в UI:

1. **Реальные интерфейсы-адаптеры (`ports & adapters`):**
   - Выделить `SpotifyFeedAdapter` (работа с Spotify Home, страницей «Для тебя», недавними, релизами, лайками) и `YtmFeedAdapter` (работа с `FEmusic_home`, continuation, `FEmusic_mixed_for_you`, настроениями, лайками) с дефолтными production-реализациями для приложения.
   - Инъектировать оба адаптера и провайдер текущей даты (`epochDay`) в единый глубокий класс `HomeFeed`, чтобы сценарии `loadHome`, `loadExplore` и `loadMoreYtmHome` (включая `ytmMixedShelf`, `mergedRecents`, `spReleaseCards` и защиту гонок `LatestGenerationGate`) тестировались напрямую через фейковые адаптеры.
2. **Удаление мелких прослоек (`deletion test`):**
   - Убрать 5 shallow pass-through обёрток (таких как `bestCover`, `cardToDual` и аналогичных тривиальных перебросов), которые не несут самостоятельной глубины.
   - Перенести сборку готовых секций для UI (включая `dailyTodayShelves` на уровне состояния/API `HomeFeed`, вместо прямого вызова `DualHomeMerge.selectDailyTodayShelves` из `HubHomeScreen`, а также убирание ручных fallback-обёрток секций из `AllRecommendationsScreen`) внутрь `HomeFeed`, чтобы экраны читали готовые секции и не зависели от внутренностей `DualHomeMerge`.
3. **Сохранение всех правил `v0.3.0-alpha` и тесты:**
   - Сохранить все инварианты спецификации `docs/spec-0.3.0-alpha.md` (строгие 4 «Главные рекомендации», исключение `EveryDayMix` / `Риплей Микс` / подкастов, порядок «от универсальных к узким», ротация `Сегодня`, `LatestGenerationGate`).
   - Добавить JVM unit-тесты на `HomeFeed` через фейковые `SpotifyFeedAdapter` / `YtmFeedAdapter` (`loadHome`, `loadExplore`, `loadMoreYtmHome`, конкурентные загрузки), сохранив зелёным `DualHomeMergeTest`.

**Blocked by:** None (can start immediately).

**Status:** ready-for-agent

## Acceptance criteria

- [ ] Определены `SpotifyFeedAdapter` и `YtmFeedAdapter` с production-адаптерами для Spotify/YTM; `DualHomeRepository` делегирует работу глубокому `HomeFeed`.
- [ ] Удалены 5 shallow перебросов и прямые вызовы логики мержа/фоллбэков из `HubHomeScreen` и `AllRecommendationsScreen`.
- [ ] Новые JVM-тесты проверяют `HomeFeed.loadHome`, `loadExplore` и `loadMoreYtmHome` напрямую без сети; все существующие тесты зелёные.
- [ ] Пройдены `:api-ytmusic:test :app:testDebugUnitTest` (с `-Xmx2048m --no-daemon`, **без сборки APK**) и выполнен чистый коммит в ветку `orpheus-0.3.0-alpha`.
