# План работ Orpheus (`v0.3.2-alpha` поверх ветки `orpheus-0.3.0-alpha`)

> **Статус:** **Готово (`v0.3.2-alpha`)** — спека [docs/spec-0.3.2-alpha.md](file:///e:/Work/Projects/orpheus/docs/spec-0.3.2-alpha.md) и тикеты [docs/tickets-v0.3.2/](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2) выполнены полностью (01–07). Ветка `orpheus-0.3.0-alpha`, релизные APK собраны.

---

## Согласованные пользователем варианты и правила (`/grill-me`)

1. **Настройки:** **Вариант B (`Studio Audio Console`)** — [docs/orpheus-design.figcraft](file:///e:/Work/Projects/orpheus/docs/orpheus-design.figcraft) (`02_Settings_B_StudioConsole`), с верхним 2×2 блоком телеметрии (`AUDIO ENGINE`, `EQ CURVE`, `TRANSITION`, `SCRUBBER`), строгими `8 dp` скруглениями и логичной структурой из 8 разделов (`Аккаунты и сервисы`, `ИИ-подбор`, `Воспроизведение и аудио`, `Оформление`, `Загрузки и источники`, `Тексты песен`, `Система`, `О приложении`).
   - **Полное удаление:** `Скрытые треки`, `Радио в эфире`, `Кнопки наушников: 15 с в подкастах`, `Перемешивание Orpheus` (из настроек), `Spotify Connect` и `Cast` (из настроек, мини-плеера, плеера и описания `Фоновое воспроизведение`), `Показать романизацию`, `Частота экрана`, `Поворот экрана`.
   - **`Другие источники текстов`:** по умолчанию `true`, тумблер в `Тексты песен` остаётся.
2. **Коллаж плейлистов Хаба:** в `Настройки → Оформление → Стиль коллажа плейлистов` доступны **все 3 варианта** (`Мозаика 5` [Вариант A, **по умолчанию**], `Галерея 6` [Вариант B], `Классика 3` [текущий, как Вариант C]); во всех 3 устранён горизонтальный шов от обрезанного `Box(220.dp)`.
3. **Мини-плеер Хаба:** **Вариант C (`VinylSplitPill`)** (`08_MiniPlayer_C_VinylSplitPill` с выступающей обложкой), применяется **только в `AppMode.HUB`**; кнопка и экран «Слушать на» вырезаются во всех 3 режимах.
4. **Саунд-строка (адаптивная волна):** **96 столбиков** по реальной громкости трека (`TrackWaveformRepository` / `:automix`), работает **только в плеере Хаба (`AppMode.HUB`)**, но как для **Spotify**, так и для **YouTube Music**, расширений и загрузок.
5. **Единый Эквалайзер и Переходы:** 1 общий Эквалайзер в Настройках для всех режимов (24/32-bit PCM в `EqualizerProcessor` + Android 9+ `DynamicsProcessing` для Spotify WebView); переделанный экран `Переходы` и плавные переходы во всех 3 режимах (включая стыки `Spotify ↔ YTM` в Хабе).
6. **ИИ DJ:** `FRANCHISE_OST` / альбомный поиск OST + снятие лимита 1 артист / 6 треков на конкретных OST/композиторах + Stage 3.5 LLM-верификатор очереди. В пользовательском интерфейсе движок не описывается технически — только результат: «Собирает подборки и живые потоки треков по твоему запросу и настроению».
7. **Архитектурный принцип режимов:** `AppMode.SPOTIFY` и `AppMode.YTM` сохраняют аутентичный облик оригиналов (без подкастов и ограничений, но без `Spotify Connect`/`Cast`/«Слушать на»), а `AppMode.HUB` объединяет фирменные паттерны Orpheus.

---

## Чеклист тикетов `v0.3.2-alpha` (`docs/tickets-v0.3.2/`)

- [x] **Тикет 01:** Поиск YTM (`gl`, tab `params`, `readRow`), обложки 600px+ (`?sqp=` cleanup), шапка `HubSearchScreen` (`statusBarsPadding()` + барьер касаний) и Двойной лайк — [01-ytm-search-geo-covers-ui-and-double-like.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2/01-ytm-search-geo-covers-ui-and-double-like.md)
- [x] **Тикет 02:** «Находки дня» (`isWideCard` + `itemCount()`), стабильный богатый «Обзор» Хаба (без `force = true`) и обложка Spotify «Радар новинок» — [02-hub-daily-discoveries-stable-rich-explore-and-release-radar-cover.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2/02-hub-daily-discoveries-stable-rich-explore-and-release-radar-cover.md)
- [x] **Тикет 03:** Исправление чёрного экрана видеоклипов YouTube при сворачивании (`TextureView` re-sync) и кэш бейджа качества потока (`SP · AAC 128 kbit/s`) — [03-video-clip-reopen-and-stream-quality-cache.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2/03-video-clip-reopen-and-stream-quality-cache.md)
- [x] **Тикет 04:** ИИ DJ 2.1 (`FRANCHISE_OST`, альбомный поиск, отключение 1-artist окна для OST, Stage 3.5 LLM-верификатор кандидатов) — [04-ai-dj-2-1-ost-album-retrieval-and-llm-reranker.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2/04-ai-dj-2-1-ost-album-retrieval-and-llm-reranker.md)
- [x] **Тикет 05:** Единый Эквалайзер во всех режимах (24/32-bit `EqualizerProcessor` + `DynamicsProcessing` для Spotify) и Переходы (новый UI + работа во всех режимах) — [05-unified-equalizer-and-all-modes-transitions.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2/05-unified-equalizer-and-all-modes-transitions.md)
- [x] **Тикет 06:** Редизайн Настроек **Вариант B** + чистка функций + `Оформление` (Волна 96 в Хабе + Коллаж 5/6/3 со снятым швом) + Мини-плеер **Вариант C** в Хабе (без «Слушать на») — [06-settings-b-redesign-cleanup-waveform96-collage3-miniplayer-c.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2/06-settings-b-redesign-cleanup-waveform96-collage3-miniplayer-c.md)
- [x] **Тикет 07:** Финальный аудит 3 режимов, синхронизация `.md` (`Plan.md`, `DESIGN.md`, `PRODUCT.md`, `docs/ARCHITECTURE.md`), прогон всех тестов и сборка Release APK — [07-final-audit-living-docs-tests-and-release-apks.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.2/07-final-audit-living-docs-tests-and-release-apks.md)

---

## Ведение живой `.md`-документации
При завершении тикетов синхронизируются: [Plan.md](file:///e:/Work/Projects/orpheus/Plan.md), [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md), [PRODUCT.md](file:///e:/Work/Projects/orpheus/PRODUCT.md), [docs/ARCHITECTURE.md](file:///e:/Work/Projects/orpheus/docs/ARCHITECTURE.md).
