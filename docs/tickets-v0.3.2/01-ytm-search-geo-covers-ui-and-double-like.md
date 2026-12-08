# 01: Поиск YouTube Music, гео-нейтральность, обложки 600px+, шапка поиска и Двойной лайк

**What to build:** Исправить поиск по YouTube Music и UI-баги экрана поиска, чтобы официальные треки и клипы (например, `"Phantom Liberty"` от Dawid Podsiadło и клипы 16:9) стабильно находились в Хабе, режиме YTM и при сопоставлении Двойного лайка, обложки в поиске были чёткими без мыльных `?sqp=`-кропов, а шапка поиска не наезжала на статус-бар и не пропускала нажатия сквозь зазоры.

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

## Acceptance criteria
- [ ] `YtmSessionManager` / `InnerTube` не передаёт гео-блокирующий `gl = "RU"` при поиске и загрузке каталога YTM (сохраняя `hl = "ru"` для русской локализации текстов/интерфейса).
- [ ] `InnerTube.search` поддерживает официальные YTM filter `params` (`ALL`, `SONGS`, `VIDEOS`, `ALBUMS`, `PLAYLISTS`, `ARTISTS`), а фильтры `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты` на экране поиска и `YtmMetadata.tracks` / `DoubleLikeEngine` используют релевантную выдачу без потерь официальных релизов.
- [ ] Парсер `YtmParse.readRow` и `YtmParse.searchAll` не отбрасывают официальные клипы и песни, у которых наряду с `watchEndpoint` присутствуют вспомогательные `browseEndpoint` в runs.
- [ ] `YtmParse.upgradeThumbnailUrl` и `YtmParse.images()` очищают кроп-параметры `?sqp=...&rs=...` на `i.ytimg.com`, апскейлят URL `yt3.googleusercontent.com` / `lh3.googleusercontent.com` до `=w600-h600-l90-rj` (`=w640-h360-l90-rj` для 16:9) и выставляют обновлённые размеры `width`/`height` в `Image`, чтобы `images.best(...)` выбирал чёткие обложки.
- [ ] В `HubSearchScreen` / `YtmSearchScreen` шапка с полем ввода и чипами фильтров (`Всё`, `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты`) закреплена с безопасным `statusBarsPadding()` (не пересекает часы/статус-бар) и непрозрачным барьером касаний (нажатие в пустом промежутке между строкой поиска и чипами не проваливается в список треков под ним).
- [ ] Написаны и проходят юнит-тесты в `:api-ytmusic:test` и `:app:testDebugUnitTest` (проверено командой `.\gradlew.bat :api-ytmusic:test :app:testDebugUnitTest`).
