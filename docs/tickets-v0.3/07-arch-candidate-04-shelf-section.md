# 07: Архитектурный кандидат 04 — единый параметризованный ShelfSection

**What to build:**  
Свернуть три параллельные реализации рендеринга полок и 4-строчных трековых колонок (`CategorizedShelfBlock` в `AllRecommendationsScreen` / `HubHomeScreen`, `YtmDynamicShelfBlock` в `YtmModeScreens`, а также `HubHomeScreen.HorizontalRecShelf`) в один глубокий UI-компонент `ShelfSection` с параметризацией стиля (`HUB` vs `YTM_NATIVE`):

1. **Глубокий composable `ShelfSection` (`ui/components/ShelfSection.kt`):**
   - Поддержать единую обработку всех вариантов полок (`CARDS`, `TRACKS_4ROW`, `VIDEOS_16_9`, `MIXED`), унифицированную карточку и единую прокидку меню трека `⋮` (`onTrackMenu` → `SongOptionsSheet`) на всех экранах.
   - Сохранить визуальные различия между стилем Хаба (`ShelfStyle.HUB` — скругления, `ServiceCornerBadge`, горизонтальная лента 4-row) и нативным стилем YouTube Music (`ShelfStyle.YTM_NATIVE` — `HorizontalPager` для 4-row, нативный вид карточек/клипов) строго через объект/конфиг стиля без копирования Compose-деревьев.
2. **Удаление дублей и shallow прослойки:**
   - Заменить `CategorizedShelfBlock`, `YtmDynamicShelfBlock` и `HubHomeScreen.HorizontalRecShelf` вызовами общего `ShelfSection` (сохранив поддержку `headerAction` и `onHeaderLongClick` для «Мои категории» и конструктора «+ Добавить»).
   - Убрать тривиальную прослойку `YtmNativeLogic.shelfRenderBlocks(...)` (или заменить её реальной тестопригодной моделью без 25-строчного pass-through), обновив соответствующие unit-тесты.

**Blocked by:** `06: Архитектурный кандидат 03 — PlayerMediaSession за швом ClipResolver`

**Status:** ready-for-agent

## Acceptance criteria

- [ ] Создан единый `ShelfSection` со стилями для Хаба и нативного YTM; `CategorizedShelfBlock`, `YtmDynamicShelfBlock` и `HorizontalRecShelf` удалены, а меню `⋮` работает единообразно на всех экранах.
- [ ] Мелкая прослойка `YtmNativeLogic.shelfRenderBlocks()` удалена (или сведена в тестируемое представление без дублирования), а инварианты раскладок покрыты тестами.
- [ ] Пройдены `:api-ytmusic:test :app:testDebugUnitTest` (с `-Xmx2048m --no-daemon`, **без сборки APK**) и выполнен чистый коммит в `orpheus-0.3.0-alpha`.
