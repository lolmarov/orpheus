# План работ Orpheus (`v0.3.5-alpha` поверх ветки `orpheus-0.3.0-alpha`)

> **Статус:** **Завершён (`v0.3.5-alpha`, `versionCode = 207`, `1670` тестов)** — фиксы по результатам аудита (`/bug-hunt` + `/ponytail`), перенос таймера сна в шапку плеера, 2 кнопки в нижнем доке, блокировка сна экрана на клипах, починка скачков полок и обложки Радара новинок, укрепление `dev.mark.lossless` v4.2.1 и выпуск `0.3.5-alpha` (`versionCode = 207`) по [docs/spec-0.3.5-alpha.md](file:///e:/Work/Projects/orpheus/docs/spec-0.3.5-alpha.md).

---

## Чеклист тикетов `v0.3.5-alpha` (`docs/tickets-v0.3.5/`)

- [x] **Тикет 01:** Плеер (`Текст | Очередь` снизу, `🌙` в шапке), анти-дубль Очереди на миксах, `keepScreenOn` на клипах и баги Player/Queue/MusicVideo — [01-player-dock-sleeptimer-clip-awake.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.5/01-player-dock-sleeptimer-clip-awake.md)
- [x] **Тикет 02:** Устранение скачков полок в Обзоре/Настроениях, фикс обложки «Радара новинок», кэш Главной и загрузка экранов — [02-feeds-explore-release-radar-loading.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.5/02-feeds-explore-release-radar-loading.md)
- [x] **Тикет 03:** Системные фиксы стабильности, гонок, утечек, Поиска, ИИ DJ, звука, текстов и офлайна — [03-stability-search-aidj-audio-lyrics-offline.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.5/03-stability-search-aidj-audio-lyrics-offline.md)
- [x] **Тикет 04:** Укрепление `dev.mark.lossless` v4.2.1 (fast-fail на 308/401/502), авто-апгрейд assets и прогон 20+20 треков — [04-lossless-extension-hardening-and-test.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.5/04-lossless-extension-hardening-and-test.md)
- [x] **Тикет 05:** Версия `0.3.5-alpha` (`versionCode = 207`), полный прогон тестов, Release APK и синхронизация доков — [05-release-v0.3.5-verify-apk.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.5/05-release-v0.3.5-verify-apk.md)

---

<details>
<summary>Архив завершённых этапов: v0.3.4-alpha (2b8a3324) и v0.3.3-alpha (1749e460)</summary>

## Этап `v0.3.4-alpha` (`2b8a3324`, `versionCode = 206`, `1652` тестов)
- [x] **Тикет 01:** Фикс чёрного экрана/синхронизации клипов при сворачивании + реальное число и пагинация любимых треков YTM — [01-clip-surface-sync-and-ytm-liked-count.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/01-clip-surface-sync-and-ytm-liked-count.md)
- [x] **Тикет 02:** Настоящая Адаптивная волна 96 + профили EQ по устройствам + Выравнивание громкости — [02-adaptive-waveform-eq-and-loudness.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/02-adaptive-waveform-eq-and-loudness.md)
- [x] **Тикет 03:** Ручные переводы текстов + контекстный ИИ-перевод + UX текстов и шаринг — [03-manual-and-ai-lyrics-translation-ux.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/03-manual-and-ai-lyrics-translation-ux.md)
- [x] **Тикет 04:** Удаление онлайн-обновлений и старых расширений + вшитый `dev.mark.lossless` — [04-remove-updates-legacy-extensions-bundle-lossless.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/04-remove-updates-legacy-extensions-bundle-lossless.md)
- [x] **Тикет 05:** Шов коллажа, лайк плейлиста, обложки треков, превью в Оформлении, Стеклянная панель под FigCraft и чистый Share — [05-playlist-header-seam-like-covers-previews-glass-stage.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/05-playlist-header-seam-like-covers-previews-glass-stage.md)
- [x] **Тикет 06:** Бейджи на смешанных обложках, Радар новинок, Spotify «Для тебя», «Ещё от Spotify», 3-дневное «Сегодня» и Главная vs Обзор — [06-home-explore-badges-radar-spotify-mfy-3day-today.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/06-home-explore-badges-radar-spotify-mfy-3day-today.md)
- [x] **Тикет 07:** Эргономика, свайпы, Undo очереди, таймер сна в плеере, 2-в-1 фишки, офлайн-баннер, фильтры и виджет Хаба — [07-ux-ergonomics-swipes-sleep-cross-service-offline-widget.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/07-ux-ergonomics-swipes-sleep-cross-service-offline-widget.md)
- [x] **Тикет 08:** Версия `0.3.4-alpha` (`versionCode = 206`), полный прогон тестов, Release APK и синхронизация доков — [08-version-bump-release-verify-docs.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/08-version-bump-release-verify-docs.md)

## Этап `v0.3.3-alpha` (`1749e460`)
- [x] Тикеты 01–06 (`docs/tickets-v0.3.3/`) — выполнены, протестированы (`1382` юнит-теста) и помечены тегом `v0.3.3-alpha`.

</details>

## Ведение живой `.md`-документации
При завершении тикетов синхронизируются: [Plan.md](file:///e:/Work/Projects/orpheus/Plan.md), [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md), [PRODUCT.md](file:///e:/Work/Projects/orpheus/PRODUCT.md), [docs/ARCHITECTURE.md](file:///e:/Work/Projects/orpheus/docs/ARCHITECTURE.md).
