# План работ Orpheus (`v0.3.3-alpha` поверх ветки `orpheus-0.3.0-alpha`)

> **Статус:** **Завершён (`v0.3.3-alpha`)** — макет [docs/orpheus-design.figcraft](file:///e:/Work/Projects/orpheus/docs/orpheus-design.figcraft) (страница `v0.3.3-alpha Redesign`) и спецификация [docs/spec-0.3.3-alpha.md](file:///e:/Work/Projects/orpheus/docs/spec-0.3.3-alpha.md) реализованы во всех 5 вертикальных тикетах.

---

## Согласованные решения пользователя (`v0.3.3-alpha`)

1. **Настройки:** **Вариант B (`Warm Tonal Surfaces`, `03`–`04`)** — переработка с нуля: чистый двухуровневый список категорий в мягких тональных блоках без `1px` рамок `white/10`, без верхнего блока `Audio Engine / EQ Curve`, без номеров и без дублирования опций `Оформления` в корне; тап по категории открывает её отдельный подэкран.
2. **Мини-плеер Хаба (`AppMode.HUB` only):** в `Настройки → Оформление` доступны **оба варианта A и B** (`FROSTED_PILL` **по умолчанию**, `GLASS_STAGE` — 2-й вариант). Без бейджа `SP`, ровная обложка `44 dp`, без «Слушать на», с тёмным размытием и лёгким многоцветным градиентом из цветов обложки.
3. **Плейлист с одной обложкой без размытия:** для плейлистов/альбомов с 1 оригинальной обложкой (кроме «Любимых треков» и авто-мозаик) в `Настройки → Оформление` доступны **оба варианта A и B** (`FULL_BLEED` **по умолчанию**, `CENTERED` — 2-й вариант) без размытия.
4. **Верхняя часть плейлиста и удаление загрузок:** бейдж сервиса (`YT MUSIC` / `SPOTIFY`) перенесён наверх направо; дубль счётчика с сердечком убран; Play сжат до круглой иконки `▶` без текста «Слушать»; `Онлайн | Офлайн` перенесён в панель действий; кнопка удаления скачанных треков — **Вариант 1** (отдельная круглая кнопка корзины `#2B141A` + `#FF5C77` рядом с зелёной `✓`).
5. **Прогрузка плейлиста Хаба:** **всегда Скелетон B (`Centered Cover Shimmer`)** под нашу шапку вместо спотифаевского.
6. **Сочность цветов и шрифта:** замена variable `app_sans.ttf` (сваливающегося в `200 ExtraLight` на телефоне) на статические веса TTF (`400..800`) + обновление палитры Хаба (`OrpheusColors`) до насыщенных тонов FigCraft (при сохранении аутентичных цветов нативных режимов Spotify и YT Music).
7. **Исправления API и UI:** мобильный поиск YT Music (`ANDROID_MUSIC`) для треков+клипов вроде «Phantom Liberty», снятие блокировки тапов в шапке `HubSearchScreen`, устранение вечного обновления «Обзора» + расширение контента и починка Чартов YT Music.

---

## Чеклист тикетов `v0.3.3-alpha` (`docs/tickets-v0.3.3/`)

- [x] **Тикет 01:** Мобильный поиск YT Music (`ANDROID_MUSIC`), отзывчивость шапки Поиска, фикс вечного обновления «Обзора», богатый «Обзор» и работающие Чарты YT Music — [01-ytm-mobile-search-search-barrier-and-explore-charts-fix.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.3/01-ytm-mobile-search-search-barrier-and-explore-charts-fix.md)
- [x] **Тикет 02:** Статические веса типографики (400–800 TTF) и обновлённая сочная палитра `OrpheusColors` в Хабе — [02-typography-static-weights-and-vibrant-orpheus-palette.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.3/02-typography-static-weights-and-vibrant-orpheus-palette.md)
- [x] **Тикет 03:** Переделка Настроек с нуля (Вариант B), подэкран «Оформление» и два варианта Мини-плеера Хаба (`FROSTED_PILL` / `GLASS_STAGE`) с размытым градиентом обложки — [03-settings-b-redesign-appearance-hub-and-dual-miniplayer.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.3/03-settings-b-redesign-appearance-hub-and-dual-miniplayer.md)
- [x] **Тикет 04:** Шапка плейлистов (одиночная чёткая обложка `B`/`A`, `Онлайн/Офлайн` в доке, удаление загрузок Вариант 1), Скелетон Хаба `B`, живые доки, полный прогон тестов и Release APK — [04-playlist-header-single-cover-delete-button-skeleton-b-and-release-apks.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.3/04-playlist-header-single-cover-delete-button-skeleton-b-and-release-apks.md)
- [x] **Тикет 05:** Поиск YTM (анонимный `WEB_REMIX` без cookies + приоритет Top Result и оригиналов + дедупликация клипов в UI) и версия `0.3.3-alpha` (`versionCode = 205`) — [05-ytm-search-anon-web-remix-ranking-dedup-and-version-bump.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.3/05-ytm-search-anon-web-remix-ranking-dedup-and-version-bump.md)
- [ ] **Тикет 06:** Ожидание готовности Spotify при поиске + защита `DualSearchCache` и стабильный #1 приоритет официальных треков/клипов YTM через `extractCoreTitle` — [06-spotify-search-readiness-cache-and-ytm-core-title-ranking.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.3/06-spotify-search-readiness-cache-and-ytm-core-title-ranking.md)

---

## Ведение живой `.md`-документации
При завершении тикетов синхронизируются: [Plan.md](file:///e:/Work/Projects/orpheus/Plan.md), [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md), [PRODUCT.md](file:///e:/Work/Projects/orpheus/PRODUCT.md), [docs/ARCHITECTURE.md](file:///e:/Work/Projects/orpheus/docs/ARCHITECTURE.md).
