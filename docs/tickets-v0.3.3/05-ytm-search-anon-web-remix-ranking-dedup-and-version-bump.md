# 05: Исправление выдачи поиска YT Music (анонимный `WEB_REMIX` + приоритет оригинала и Top Result), дедупликация клипов в UI и версия `0.3.3-alpha`

**What to build:** Устранить 3 причины потери и неправильного ранжирования официальных треков/клипов в поиске YT Music (`Herald of Darkness` проваливается на 4-е место, а `Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty` вообще пропадает) и поднять дефолтную версию сборки APK до `0.3.3-alpha`:
1. **`InnerTube.kt` + `YtmLibrary.kt` (анонимный `WEB_REMIX` без cookies как primary):**
   - Добавить `sendAuth: Boolean = true` в `InnerTube.post` и `InnerTube.search`. При `sendAuth = false` не отправлять `Cookie`, `Authorization` и `X-Goog-AuthUser` (для всех клиентов, включая `WEB_REMIX`), чтобы аккаунтные RU-ограничения Google не скрывали официальные клипы/треки вроде `u15tEo0wsQI` (`Phantom Liberty`).
   - В `YtmLibrary.dualSearchPages(...)` использовать **анонимный `WEB_REMIX` (`sendAuth = false`, `gl = "US"`, `hl = "ru"`)** как `primary` и **авторизованный `WEB_REMIX` (`sendAuth = true`)** как `secondary` (вместо 0-строчного `ANDROID_MUSIC`, который возвращал `listItemViewModel`).
2. **`YtmParse.kt` (приоритет Top Result и оригиналов над каверами/AMV):**
   - Сохранять `topResultKeys` / `topResultVideoIds` из `musicCardShelfRenderer` (`readTopResult`) в `YtmSearchPage`.
   - В `mergeSearchPages`:
     * Поднимать Top Result (`topResultKeys` / `topResultVideoIds`, если он релевантен запросу) на верхний приоритет, чтобы `Herald of Darkness (feat. Mr. Door и Alan Wake)` (`Old Gods of Asgard`) всегда стоял **#1** выше подсписка «СЛУШАЙТЕ НА YOUTUBE» (`thegameawards`, `GameSpot`, `Little V.`).
     * Улучшить `matchTier`: опускать фанатские/вторичные версии (`cover`, `кавер`, `amv`, `sub. español`, `sub español`, `french ver`, `piano version`, `acapella`, `live performance`, `musical performance`) ниже официальных оригиналов и поднимать `Official` / `Music Video` / точные совпадения, чтобы `Dawid Podsiadło, P.T. Adamczyk — Phantom Liberty (Official Cyberpunk 2077 Music Video)` выходил впереди AMV/каверов.
3. **`HubSearchScreen.kt` (`buildSectionRows`):**
   - На вкладке `HubSearchFilter.ALL` дедуплицировать `bucket.videos` по `videoId` против уже показанных `bucket.tracks` (чтобы один и тот же клип не дублировался дважды и не вытеснял следующие результаты), и увеличить выдачу до `tracks.take(6)` + `uniqueVideos.take(5)`.
4. **`base/app/build.gradle.kts`:**
   - Обновить дефолтные `version = "0.3.3-alpha"` и `versionCode = 205`, чтобы релизные APK собирались как `Orpheus-0.3.3-alpha-*.apk`.

**Blocked by:** 01

**Status:** ready-for-agent

## Acceptance criteria
- [ ] `InnerTube.kt` & `YtmLibrary.kt`: `dualSearchPages` делает основной поиск через анонимный `WEB_REMIX` (`sendAuth = false`) + доп. проход с авторизованным `WEB_REMIX` (`sendAuth = true`), не теряя официальные треки/клипы уровня `Phantom Liberty`.
- [ ] `YtmParse.kt`: Top Result из `musicCardShelfRenderer` сохраняет первое место перед дочерними строками «СЛУШАЙТЕ НА YOUTUBE», а оригинальные `Official` треки/клипы опережают AMV, каверы и лайвы.
- [ ] `HubSearchScreen.kt`: вкладка `ALL` не дублирует одинаковые `videoId` между треками и клипами и показывает до 6 треков + до 5 уникальных видео/клипов.
- [ ] `base/app/build.gradle.kts`: `version = "0.3.3-alpha"`, `versionCode = 205`.
- [ ] Новые/обновлённые юнит-тесты в `:api-ytmusic:test` и `:app:testDebugUnitTest` проходят (0 failures, 0 errors), а `:app:assembleRelease :app:collectApks` собирает `Orpheus-0.3.3-alpha-ARMv8.apk`.
