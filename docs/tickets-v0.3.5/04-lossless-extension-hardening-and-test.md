# Тикет 04: Укрепление `dev.mark.lossless` (v4.2.1), авто-апгрейд и тест 20+20 треков

**Status:** done
**Ветка:** `orpheus-0.3.0-alpha`
**Приоритет:** High

## Контекст (проверено на живом устройстве и через curl)
В логах телефона `0.3.4-alpha` и при прямом сетевом зондировании обнаружено:
- `https://tracks.monochrome.st` отдаёт `HTTP 308 Permanent Redirect -> https://apiv2.monochrome.st/default/...`, где `/track/<id>` возвращает `401 {"error":"SESSION_REQUIRED"}` (требуется сессия браузера/Turnstile — **НИКАКИХ попыток обхода антибота**). Из-за отсутствия fast-fail в `main.js` расширение на каждом треке делало 2 лишних запроса к Monochrome (`mono.find: http 308`, `mono.find.artist_title: http 308`), теряя время.
- `https://hifi.odskyler.com` (Rhythmax) возвращает `HTTP 502 Bad Gateway`, из-за чего до отключения требовалось 3 неудачных трека с ретраями (`(1/3)`).
- При этом YouTube Music (`VISIONOS` AAC ~131 kbps + быстрый путь `ytm:<videoId>`) работает надёжно и выдаёт рабочий поток.

## Что нужно сделать

1. **Укрепление `our-extensions/lossless/main.js` и `manifest.json` (`version: "4.2.1"`, `versionCode: 40`):**
   - В `get()` / `getAll()`: если запрос к Monochrome (`mono.*` / `url.indexOf(MONO) === 0`) вернул HTTP `301`, `302`, `308`, `401` или `403`, немедленно ставить `monoDownUntil = now() + 300000` (5 мин cooldown), выставлять `monoFailedThisCall = true` и писать понятный лог (`monochrome: unavailable (http <code>), skipped for 300 s`), чтобы `mono.find.artist_title` / `mono.find.artist` НЕ срабатывали повторно!
   - В `rhyMarkDown()`: на HTTP `502`/`503`/`504` сразу уходить в короткий backoff (`60000` ms) вместо 3 последовательных неудачных треков с двойными попытками.
   - В `"Check the sources now"` (`myspoti.on('setting', ...)` для `key === 'check'`): корректно определять статус Monochrome (308/401/403 -> `auth/redirect (http <code>)`) и Rhythmax/Tidal (`502` -> `http 502`).
   - Убедиться, что быстрый YouTube Music (`VISIONOS` + `visitorData` + прямой `ytm:<videoId>`) и при необходимости переподтягивание свежего `visitorData` работают максимально стабильно и укладываются в бюджет даже при недоступном Monochrome/Tidal.
   - Никаких обходов Cloudflare Turnstile или `SESSION_REQUIRED` не добавлять.

2. **Проверка обновления встроенного расширения (`base/app/src/main/java/com/music/spotui/extensions/Extensions.kt`):**
   - Проверить логику автоустановки `dev.mark.lossless`: убедиться, что при обновлении приложения с `v0.3.4-alpha` (`versionCode = 39`) на `v0.3.5-alpha` (`versionCode = 40`) встроенный пакет в assets корректно обновляет уже установленное расширение на телефоне, сохраняя настройки пользователя и не ломая тесты `:extensions`.

3. **Пересборка `base/app/src/main/assets/extensions/dev.mark.lossless.zip`:**
   - Упаковать обновлённые `manifest.json` и `main.js` (без тестовых/мусорных файлов) в `base/app/src/main/assets/extensions/dev.mark.lossless.zip`.
   - Закоммитить через `git add -f` (так как `.gitignore` игнорирует `*.zip`) и проверить `git ls-files base/app/src/main/assets/extensions/dev.mark.lossless.zip`.

4. **Тестирование расширения (существующие тесты + прогон 20 Spotify Liked + 20 YTM Liked/Tracks):**
   - Прогнать `node our-extensions/lossless/test-title.js`, `test-quality.js`, `test-source.js`, `test-audio-source.js`.
   - Запустить честный прогон в Node-песочнице с отключённым авто-редиректом (`curl` БЕЗ `-L`, повторяя `followRedirects(false)` из `SafeNet.kt`!) по **20 трекам Spotify Liked** (из `our-extensions/lossless/likes100-cd.json`) и **20 трекам YouTube Music** (`ytm:<videoId>` и реальные треки): замерить процент найденных потоков, распределение провайдеров, срабатывание cooldown и задержку.

## Критерии приёмки
- [x] `dev.mark.lossless` обновлён до `4.2.1` (`versionCode = 40`), корректно отрабатывает fast-fail на 308/401/502 и находит потоки через YouTube Music в песочнице без `-L`.
- [x] При обновлении приложения встроенное расширение автообновляется до `versionCode = 40`.
- [x] `dev.mark.lossless.zip` пересобран и принудительно добавлен в git; тесты `:extensions:test`, `:app:testDebugUnitTest` и Node-прогон 20+20 зелёные.
- [x] Сделан чистый коммит `fix(v0.3.5-t04): ...`.

## Результаты прогонов (2026-12-11)
- `python our-extensions/lossless/check-manifest.py our-extensions/lossless/manifest.json` — валиден (5 действий, 2 настройки).
- `node our-extensions/lossless/test-title.js` — `21/21` OK (`0` ошибок).
- `node our-extensions/lossless/test-audio-source.js` — `6/6` сценариев PASSED (включая fast-fail Monochrome `308`, Rhythmax `502`, `"Check the sources now"` и обновление `visitorData` при `LOGIN_REQUIRED`).
- `node our-extensions/lossless/test-quality.js` и `test-source.js` — выполнены (с `-L` Monochrome 200; Rhythmax `token http 502` ушёл в cooldown `60 s` на первом запросе; YouTube Music `AAC 133 kbps`).
- **Честный Node-прогон без `-L` (`followRedirects = false`, имитация `SafeNet.kt`):**
  - `"Check the sources now"`: `Monochrome: auth/redirect (http 308) · Tidal: http 502 · YouTube: ok (6 rows) · Deezer: no answer`.
  - **20 треков Spotify Liked (`likes100-cd.json[0..19]`, `quality: hi-res`):** найдено `19/20` (`95%`), провайдеры: `YouTube Music` (`19`), `MISS` (`1` — `OK — E`), медиана `2917 ms` (`min 1337 ms`, `max 8492 ms`), на 1-м треке сработали fast-fail cooldown (`monochrome: unavailable (http 308), skipped for 300 s`, `rhythmax: token http 502, skipped for 60 s`).
  - **20 треков YouTube Music (`ytm:<videoId>`, `quality: hi-res`):** найдено `20/20` (`100%`), провайдеры: `YouTube Music` (`20`), медиана `540 ms` (`min 517 ms`, `max 8569 ms`), треки #2–#20 за `517–777 ms`.
- `.\gradlew.bat :extensions:test :app:testDebugUnitTest` — `BUILD SUCCESSFUL` (включая `BundledLosslessTest` для апгрейда `39 -> 40` с сохранением `settings.json`, `storage.json` и состояния `enabled`).
