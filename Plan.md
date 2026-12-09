# План работ Orpheus (`v0.3.4-alpha` поверх ветки `orpheus-0.3.0-alpha`)

> **Статус:** **Завершён (`v0.3.4-alpha`)** — реализованы исправления клипов и пагинации YTM, реальная адаптивная волна `WF97` + профили EQ + выравнивание громкости, ручные и ИИ-переводы текстов, встроенный `dev.mark.lossless` без онлайн-обновлений и магазина расширений, полировка Хаба, «Сегодня» раз в 3 дня, разделение Главной и Обзора, UX-улучшения и выпуск `0.3.4-alpha` (`versionCode = 206`) по [docs/spec-0.3.4-alpha.md](file:///e:/Work/Projects/orpheus/docs/spec-0.3.4-alpha.md).

---

## Согласованные решения пользователя (`v0.3.4-alpha`)

1. **Клипы и библиотека YT Music:** устранение чёрного прямоугольника при сворачивании/разворачивании плеера, жёсткая синхронизация аудио и видео, снятие лимита `100` и поддержка русского счётчика треков в «Любимых треках · YT Music».
2. **Адаптивная волна 96 + звук:** декодирование реального полного трека из `LocalPlayer.currentPlaybackUri` / `OfflineStore` (смена `MAGIC = "WF97"`), профили Эквалайзера по устройствам и переключатель «Выравнивание громкости».
3. **Тексты песен:** приоритетные **ручные переводы** (при совпадении строк без рассинхрона) + **контекстный ИИ-перевод** через ключ ИИ DJ + машинный фоллбэк и дисковый кеш; кнопка возврата к текущей строке и шаринг цитаты с переводом.
4. **Отказ от онлайн-обновлений и магазина расширений:** полное удаление `UpdateChecker`/`AppUpdater`/`OrpheonPrompt`, «Проверить обновления сейчас», сторонних репозиториев и блокировки `minAppVersion`; упаковка `dev.mark.lossless` вшитым расширением из коробки.
5. **Полировка UI Хаба и Оформления:** устранение горизонтального шва шапки, кнопка лайка плейлиста сразу за Play, показ обложек треков и в альбомах, точное размытие мини-плеера «Стеклянная панель» под FigCraft, прокрутка длинных названий, реалистичные превью шапки плейлиста в «Оформлении» (без «Вариант A/B» и «по умолчанию»), отключение `SpotifyCodeSheet` в Хабе и YT Music.
6. **Полки, Обзор и Главная:** значки Spotify/YT Music только на смешанных обложках (односервисные — только в заголовке категории), фикс заглушки «Радара новинок», сгруппированный «Для тебя» в нативном Spotify, персональные миксы в «Ещё от Spotify», «Сегодня» со сменой категорий раз в 3 дня при постоянном обновлении содержимого и чёткое разделение Главной (с чипами настроений) и Обзора.
7. **UX и 2-в-1 фишки:** свайп в очередь в Хабе, «Отменить» при удалении из очереди, таймер сна прямо в плеере, «Найти клип / открыть в YT Music / Spotify», «Общий микс любимых», перенос плейлиста, умный офлайн-баннер, фильтры Медиатеки и виджет в стиле Хаба.

---

## Чеклист тикетов `v0.3.4-alpha` (`docs/tickets-v0.3.4/`)

- [x] **Тикет 01:** Фикс чёрного экрана/синхронизации клипов при сворачивании + реальное число и пагинация любимых треков YTM — [01-clip-surface-sync-and-ytm-liked-count.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/01-clip-surface-sync-and-ytm-liked-count.md)
- [x] **Тикет 02:** Настоящая Адаптивная волна 96 + профили EQ по устройствам + Выравнивание громкости — [02-adaptive-waveform-eq-and-loudness.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/02-adaptive-waveform-eq-and-loudness.md)
- [x] **Тикет 03:** Ручные переводы текстов + контекстный ИИ-перевод + UX текстов и шаринг — [03-manual-and-ai-lyrics-translation-ux.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/03-manual-and-ai-lyrics-translation-ux.md)
- [x] **Тикет 04:** Удаление онлайн-обновлений и старых расширений + вшитый `dev.mark.lossless` — [04-remove-updates-legacy-extensions-bundle-lossless.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/04-remove-updates-legacy-extensions-bundle-lossless.md)
- [x] **Тикет 05:** Шов коллажа, лайк плейлиста, обложки треков, превью в Оформлении, Стеклянная панель под FigCraft и чистый Share — [05-playlist-header-seam-like-covers-previews-glass-stage.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/05-playlist-header-seam-like-covers-previews-glass-stage.md)
- [x] **Тикет 06:** Бейджи на смешанных обложках, Радар новинок, Spotify «Для тебя», «Ещё от Spotify», 3-дневное «Сегодня» и Главная vs Обзор — [06-home-explore-badges-radar-spotify-mfy-3day-today.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/06-home-explore-badges-radar-spotify-mfy-3day-today.md)
- [x] **Тикет 07:** Эргономика, свайпы, Undo очереди, таймер сна в плеере, 2-в-1 фишки, офлайн-баннер, фильтры и виджет Хаба — [07-ux-ergonomics-swipes-sleep-cross-service-offline-widget.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/07-ux-ergonomics-swipes-sleep-cross-service-offline-widget.md)
- [x] **Тикет 08:** Версия `0.3.4-alpha` (`versionCode = 206`), полный прогон тестов, Release APK и синхронизация доков — [08-version-bump-release-verify-docs.md](file:///e:/Work/Projects/orpheus/docs/tickets-v0.3.4/08-version-bump-release-verify-docs.md)

---

<details>
<summary>Архив предыдущего этапа: v0.3.3-alpha (завершён на коммите 1749e460)</summary>

- [x] Тикеты 01–06 (`docs/tickets-v0.3.3/`) — выполнены, протестированы (`1382` юнит-теста) и помечены тегом `v0.3.3-alpha`.

</details>

## Ведение живой `.md`-документации
При завершении тикетов синхронизируются: [Plan.md](file:///e:/Work/Projects/orpheus/Plan.md), [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md), [PRODUCT.md](file:///e:/Work/Projects/orpheus/PRODUCT.md), [docs/ARCHITECTURE.md](file:///e:/Work/Projects/orpheus/docs/ARCHITECTURE.md).
