# 05: Архитектурный кандидат 02 — однопроходный YtmParse и типизированная полка без утечки эвристик

**What to build:**  
Углубить и унифицировать парсер `YtmParse` в модуле `:api-ytmusic` вокруг единого внутреннего `RendererReader` и строго типизированного контракта `YtmShelf`, прекратив утечку эвристик подкастов и определения раскладки полок через границу `:api-ytmusic` → `:app`:

1. **Единый внутренний `RendererReader` и однопроходный разбор:**
   - Свернуть дублирующиеся пути разбора JSON-рендереров (`row`, `twoRow`, `videoCard`, `sampleFromObject`, `searchVideos` и их повторяющиеся хелперы для `watch`/миниатюр/`runs`) в единый внутренний `RendererReader`.
   - Устранить двойной обход карточек внутри `parseShelf(...)` — разбирать каждую полку за один проход, сохраняя высокий апскейл обложек (`w600-h600` / `w640-h360` + `hqdefault.jpg` fallback) и строгое правило `album == null` для строчных треков там, где это проверяется тестами.
2. **Типизированный `YtmShelf` и закрытие утечек на шве `:api-ytmusic` → `:app`:**
   - Добавить `YtmParse.Item.Video` и `YtmParse.ShelfLayoutHint` (`CARDS`, `TRACKS_4ROW`, `VIDEOS_16_9`, `MIXED`), сведя пересекающиеся списки `YtmShelf` к единому каноническому списку типизированных элементов `items` и явному `layoutHint` (обновив всех потребителей в `:api-ytmusic` и `:app`, включая `HomeFeed` / `YtmModeScreens` / `DualHomeRepository`).
   - Замкнуть фильтрацию подкаст-чипов/полок и классификацию типа полки (`layoutHint`) строго внутри `YtmParse`, упростив YTM-маппинг в `:app` (`HomeFeed`) до чистого преобразования моделей без повторного угадывания `"видеоклип"` / `"подкаст"`.
3. **Тесты:**
   - Сохранить все контракты `YtmParseTest` и `InnerTubeTest` (`liked music`, `album page`, mixed `Находки дня`, `mixedForYou` без `list=LM`) и добавить тесты на `Item.Video`, `ShelfLayoutHint` и однопроходный разбор.

**Blocked by:** `04: Архитектурный кандидат 01 — глубокий module HomeFeed за адаптерами`

**Status:** ready-for-agent

## Acceptance criteria

- [ ] В `:api-ytmusic` работает единый внутренний `RendererReader` без double-walk в `parseShelf`.
- [ ] `YtmShelf` использует единый типизированный контракт `items` (с `Item.Video`) и `layoutHint`; дублирующие эвристики подкастов и типов видео-полок удалены со стороны `:app` (или сведены к минимальному маппингу).
- [ ] Все тесты `:api-ytmusic:test` и `:app:testDebugUnitTest` (с `-Xmx2048m --no-daemon`, **без сборки APK**) зелёные, изменения чисто закоммичены в `orpheus-0.3.0-alpha`.
