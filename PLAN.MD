# Orpheus 0.8.0 — Чистая архитектура фона, сети, YTM и клипов

> **Статус:** этапы 1–4 реализованы и проверены тестами, **Orpheus `0.8.0`** (`versionCode = 800`) собран (`E:\Orpheus-0.8.0-arm64-v8a.apk`, `43 225 107` байт, SHA-256 `f706080fe45fed96f1564f2c7a450857475868caed63a299d2c727fd3ed9a18c`, подпись `a5de3b8fe97ab1b2fe4e38125e75b4ddb8c989169c6ba99cd517b39cb284aa39`) и опубликован на сервере обновлений (`HTTP 200` + `Range 206` / `504b0304`). Осталась живая проверка на телефоне `8PK7AAYTUKFYQSAE` (не подключён по ADB).
> **Связанные материалы:** [AGENTS.md](AGENTS.md) · [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
> **Безопасность:** секреты, адреса VPS, токены, куки, пароли подписи и подписанные URL сюда и в Git не записываются.

**Вне зоны изменений:** серверные службы Hermes, `orpheus-dj` и `orpheus-sources` (кроме публикации финального APK `0.8.0`), Orpheus Monitor, сохранённые аккаунты, лайки и загрузки пользователя.

---

## 1. Подтверждённая картина по живым логам `0.7.2–0.7.5`

### Что уже работает с `0.7.4 / 0.7.5`
- **Диапазонная загрузка всего YTM-аудио чанками `512 КБ` (`HTTP 206`):** `read_gap = 0`, `audio_rebuffer_stall = 0`, скорость до `5,46 МБ/с` (в `0.7.2` было `14` зависаний по `6,3–9,3 с` при `~1,9 КБ/с`).
- **BotGuard `PoToken`:** отрабатывает за `~445 мс`, `WEB_REMIX` отвечает `OK` без проверки «подтвердите, что вы не робот».
- **Синхронное ожидание клипа при буферизации в середине трека:** `paired_buffer` подтверждён вживую на `Make It Bun Dem` (`held=true`, выровнял кадр за `116 мс` и продолжил синхронно).
- **Обновление приложения (`0.7.5`):** холодный старт проверяет сразу по `ETag`/`304`, кнопка `×` вынесена отдельным элементом `40.dp` и работает во всех состояниях через реактивный `StateFlow`, автоскрытие баннера через `7 с` (кроме активной полосы загрузки).
- **Короткие заголовки в плеере:** левый fade в `TitleMarquee` включается только при реальном переполнении строки.

### 5 подтверждённых корневых проблем, которые решает `0.8.0`
1. **Два постоянно живущих скрытых WebView (Spotify + YTM):** `66` падений Chromium GPU и предупреждения `tile memory limits exceeded` на холодном старте.
2. **22 отдельных `OkHttpClient` пула** (`YouTubeSource`, `MyspotiRuntime`, `SafeNet`, `AppUpdateManager`, `GatewayAuthManager` и др.): повторные холодные TLS-хендшейки по `~5,3 с` через VPN (`NekoBox+`).
3. **Лишние `0,5–6,1 с` на каждом треке:** `ytm-auth` дважды (`direct` + `webview`) вызывает `WEB_REMIX`, все `4` аудиодорожки приходят в `signatureCipher`, и `NewPipeExtractor 0.26.5` `deobfuscateSignature` падает с `ParsingException` — хотя прямой `VisionOS` (`playback_fast`) отдаёт рабочие URL за `~235–760 мс`.
4. **Хрупкая синхронизация двух `ExoPlayer` (~6,8 тыс. строк) и отмена первого запроса клипа:** на `Make It Bun Dem` клип был в кеше уже на `0:00` (`cache_hit`), но первый видеозапрос оборвался через `1 с` (`InterruptedIOException`), и клип появился только на `1:45`.
5. **Холодный старт Главной (`HomeFeed.kt`):** ожидание Spotify WebView (`8–10 с`) всё ещё блокирует финальную выдачу и продолжения YTM.

---

## 2. Этап 1 — Удаление постоянного скрытого YTM WebView

Цель: убрать постоянный фоновый Chromium-процесс YTM и устранить падения GPU / `tile memory limits exceeded`.

- [x] Новый легковесный `YtmBootstrapHttp` в `base/api-ytmusic/src/main/kotlin/app/myspoti/ytmusic/`:
  - один `GET https://music.youtube.com/` через OkHttp с куками из `CookieManager`;
  - парсинг `ytcfg.set({...})` (`INNERTUBE_CLIENT_VERSION`, `VISITOR_DATA`, `STS`, `SESSION_INDEX`, `DELEGATED_SESSION_ID`, `DATASYNC_ID`, `HL`, `GL`, `LOGGED_IN`);
  - кеш с TTL и сброс при смене аккаунта / выходе.
- [x] Убрать запуск фонового `HiddenPageHost` для YTM в `YtmSessionManager.kt` и `YtmAccount.kt`: куки читаются напрямую из `CookieManager`; интерактивный WebView открывается **только** на экране входа / смены аккаунта.
- [x] Сохранить одноразовый эфемерный `OrpheusPoTokenProvider` (создаётся по требованию и сразу уничтожается через `destroy()`).
- [x] Unit-тесты `YtmBootstrapHttpTest`: парсинг `ytcfg`, невалидный HTML, смена аккаунта, выход из аккаунта.

---

## 3. Этап 2 — Единый пул `OkHttpClient` и быстрая лестница `YtmStreamClient`

Цель: переиспользовать TLS-соединения через VPN и убрать `0,5–6,1 с` потерь на каждом треке.

- [x] Ввести единый корневой `ConnectionPool` + `Dispatcher` (на базе `SafeNet` / нового `SharedHttp`) и перевести на `.newBuilder()` от него:
  - `YouTubeSource.kt`
  - `MyspotiRuntime.kt` (`InnerTube` / `YtmAccount`)
  - `MediaDataSource.kt` / `StreamTiming.kt`
  - `AppUpdateManager.kt`
  - `GatewayAuthManager.kt`
- [x] Убрать потерю `0,5–6,1 с` на сломанный `signatureCipher` в `YouTubeSource.kt` / `YtmPlaybackInfo.kt`:
  - поставить быстрые прямые клиенты (`VisionOS` / `ANDROID_VR`, без `base.js` и `signatureCipher`) с переиспользованием TLS в начало лестницы для обычных треков;
  - добавить circuit-breaker / cooldown при `ParsingException` на `signatureCipher`, чтобы не гонять дважды заведомо падающий путь на каждом треке;
  - починить резервный авторизованный путь для возрастных / VPN-заблокированных треков (`SignInConfirmNotBotException`, кейс `ref=t8`): отфильтрованный `TVHTML5` (без `drmFamilies`, с Cobalt UA) и/или рабочий JS-расшифровщик `signatureCipher` с `PoToken`.
- [x] Проверить и исправить `kind=history stage=resolve reason=playability_unplayable_other` — переиспользовать `playbackTracking` из успешного ответа `/player`, где это возможно.
- [x] Unit-тесты на порядок клиентов, circuit-breaker `signatureCipher`, единый пул и `playbackTracking`.

---

## 4. Этап 3 — Надёжный старт клипов и единый `ExoPlayer` для YTM (`MergingMediaSource`)

Цель: клип появляется сразу на `0:00–0:03` и держит жёсткую аппаратную синхронизацию с аудио без гонок между двумя плеерами.

- [x] Найти и устранить корневую причину отмены первого видеозапроса на `0:01` (`InterruptedIOException`, кейс `Make It Bun Dem` `gen=8`), чтобы клип при `cache_hit` никогда не пропадал до середины трека.
- [x] Перевести воспроизведение **YTM аудио + YTM клип** (одинаковый `videoId` или парный OMV с постоянным смещением) на **один `ExoPlayer` с `MergingMediaSource(videoSource, audioSource)`** (и `ClippingMediaSource` для смещения):
  - аппаратная синхронизация аудио и видео средствами Media3 — при просадке интернета оба потока естественно ждут буфер и продолжают синхронно без `ClipStartBarrier`, `AudioMotion`, `ClipDriftBudget` и `paired_buffer`;
  - сворачивание/переоткрытие плеера = `clearVideoSurface()` / `setVideoTextureView()` + отключение `TRACK_TYPE_VIDEO` через `TrackSelectionParameters` после `12 с` в фоне (`0` переподключений, кадр `< 200 мс`);
  - полоса буфера = нативный `player.bufferedPosition / player.duration` (автоматически минимум аудио/видео).
- [x] Для **Spotify WebView + YouTube клип** (и многосегментных нелинейных `TimeMap`) сохранить отдельный компактный ведомый видеоконтроллер (без паузы аудио Spotify).
- [x] Регрессионные тесты: старт клипа, обрыв сети в середине трека, сворачивание/переоткрытие, быстрое переключение `Далее ×3`, смена качества, ручная пауза, переключение `Аудио ↔ Клип`.

---

## 5. Этап 4 — Независимый SWR холодного старта Главной (`HomeFeed.kt`)

Цель: мгновенный показ полок Главной без ожидания загрузки Spotify WebView (`8–10 с`).

- [x] Перенести чтение кеша Главной (`PrefsYtmHomeCache` / снапшот по стабильному `accountKey`) полностью на `Dispatchers.IO` без блокировки Main thread.
- [x] Разделить `refreshYtmHome()`, `refreshSpotifyHome()` и `refreshHistory()` в независимые корутины, обновляющие только свой срез `DualHomeState` — долгий старт Spotify WebView не блокирует полки YTM, продолжения YTM и историю.
- [x] Unit-тесты независимой доставки YTM при медленном / зависшем Spotify.

---

## 6. Этап 5 — Тестирование, живые проверки на телефоне и выпуск `0.8.0`

- [x] Полный прогон unit-тестов (`:api-ytmusic:test` 123, `:extensions:test` 239, `:host-android:testDebugUnitTest` 89, `:app:testDebugUnitTest` 1 912 — итого **2 363 теста, 0 ошибок**) и `:app:lintVitalRelease`.
- [x] Сборка подписанного release APK `E:\Orpheus-0.8.0-arm64-v8a.apk` (`versionCode = 800`, `43 225 107` байт, `SOURCES_GATEWAY_URL` встроен, подпись `a5de3b8fe97ab1b2fe4e38125e75b4ddb8c989169c6ba99cd517b39cb284aa39`, SHA-256 `f706080fe45fed96f1564f2c7a450857475868caed63a299d2c727fd3ed9a18c`, `arm64-v8a`, `assets/extensions/` на месте) и публикация на сервер обновлений (HTTPS `200` + `Range 206` / `504b0304`).
- [ ] Живая проверка на телефоне `8PK7AAYTUKFYQSAE` через `NekoBox+` VPN:
  - холодный старт: счётчик падений Chromium GPU и `tile memory limits exceeded` до/после, время появления полок Главной;
  - онлайн-воспроизведение + клипы на `IRIS OUT`, `Make It Bun Dem`, `Test Drive`, `I'M A BLACKHOLE (STAR)` (клип появляется сразу на `0:00–0:03`, не через полтрека, `read_gap = 0`);
  - тест на плохой интернет / обрыв сети в середине клипа (синхронное ожидание и восстановление);
  - сворачивание/переоткрытие плеера (`< 200 мс`), быстрое переключение `Далее ×3`, серая/светлая полоса буфера в портрете и фуллскрине;
  - самообновление `0.7.5 → 0.8.0` (кнопка `×` и автоскрытие верхнего баннера `7 с`);
  - визуальная проверка всех скриншотов через read-only субагента.
