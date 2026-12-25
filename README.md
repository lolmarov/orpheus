<div align="center">

<img src="docs/design/player-options/logos/1-lyre.svg" alt="Orpheus" width="84" />

# Orpheus

**Объединённый Android-клиент Spotify + YouTube Music**

`app.orpheus.music` · Jetpack Compose / Material 3 · версия `0.8.0`

</div>

---

Orpheus объединяет **Spotify** и **YouTube Music** в одном приложении с общим плеером и очередью, видеоклипами, ИИ DJ, AutoMix, офлайн-загрузками через расширения и встроенной системой обновлений.

## Возможности

- **Три режима интерфейса:** общий **Хаб**, нативный **YouTube Music** и **Spotify** с независимым SWR-кешем Главной.
- **Единый плеер клипов YTM:** аудио и официальный клип YouTube Music (один `videoId` или постоянное смещение) воспроизводятся на одном `ExoPlayer` через `MergingMediaSource` — аппаратная синхронизация без рассинхрона и обрывов.
- **Лёгкий старт YTM:** `YtmBootstrapHttp` заменяет постоянный скрытый YTM WebView; `PoToken` запрашивается эфемерно по требованию.
- **Общий сетевой пул:** единый `SharedHttp` (`ConnectionPool` + `Dispatcher`) с переиспользованием TLS-соединений для `InnerTube`, `YouTubeSource`, расширений и обновлений.
- **ИИ DJ и AutoMix:** подбор волн по запросам, анализ битов/секций (`:automix`) и плавные переходы между треками.
- **Офлайн-загрузки:** скачивание в `FLAC`, `320` или `AAC/Opus` через сервер источников и локальное расширение с доказательным сопоставлением треков и дозагрузкой по `Range`.
- **Обновления приложения:** проверка релизов по `ETag`/`304`, автоскрытие верхнего баннера и загрузка с проверкой SHA-256 и подписи.

## Структура репозитория

| Путь | Назначение |
| --- | --- |
| `base/app` | UI (Compose / Material 3), навигация, плеер, видеоклипы, Хаб, ИИ DJ, офлайн-движок и обновления |
| `base/api` | Общие модели каталога (`Track`, `Album`, `Artist`, `Playlist`, `Image`, `HomeFeed`) |
| `base/api-spotify` | Клиент Spotify Web Player (GraphQL / persisted queries и сессия) |
| `base/api-ytmusic` | Клиент YouTube Music InnerTube (`YtmBootstrapHttp`, `YtmParse`, библиотека, поиск, трекинг истории) |
| `base/extensions` | Инфраструктура аудио-расширений и общий `SharedHttp` |
| `base/automix` | Анализ битов, тональности и границ секций для переходов |
| `base/host-android` | Android host-прослойка (WebView, обложки, кеши, `ProxyGate`, runtime) |
| `our-extensions/lossless` | Встроенное расширение lossless-источников |
| `server/sources` | Сервер шлюза источников и публикации обновлений APK |
| `server/dj` | Серверная часть ИИ DJ |
| `docs/` | Архитектура, отчёты проверок, дизайн-макеты и справочники |

## Сборка и тестирование

Требуются **JDK 17** и **Android SDK** (`compileSdk = 37`, `targetSdk = 36`, `minSdk = 29`).

```bash
cd base

# Полный набор JVM/Robolectric unit-тестов
./gradlew :api-ytmusic:test :extensions:test :host-android:testDebugUnitTest :app:testDebugUnitTest

# Проверка release lint
./gradlew :app:lintVitalRelease

# Сборка APK для arm64-v8a
./gradlew :app:assembleRelease -Pabis=arm64-v8a
```

Для подключения собственного шлюза источников и обновлений передайте публичный HTTPS-origin через Gradle-свойство:

```bash
./gradlew :app:assembleRelease -Pabis=arm64-v8a -PsourcesGatewayUrl=https://<your-gateway>
```

На Windows используйте `.\gradlew.bat` вместо `./gradlew`.

## Документация

| Документ | Описание |
| --- | --- |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Архитектура модулей, воспроизведения, клипов, Хаба и офлайна |
| [docs/LISTENING-SYNC-REPORT.md](docs/LISTENING-SYNC-REPORT.md) | Отчёт по синхронизации онлайн-прослушиваний Spotify и YouTube Music |
| [docs/api/CATALOG.md](docs/api/CATALOG.md) | Справочник моделей каталога |
| [docs/extensions/GUIDE.md](docs/extensions/GUIDE.md) | Руководство по расширениям источников |
| [docs/automix/README.md](docs/automix/README.md) | Описание модуля AutoMix |
| [PLAN.MD](PLAN.MD) | Актуальный план разработки и статус задач |

## Безопасность

> [!IMPORTANT]
> Ключи подписи (`*.jks`, `*.keystore`, `keystore.properties`), файлы `.env`, токены, куки, реквизиты серверов и содержимое `tools/qa-results/` исключены из Git через `.gitignore`. Не коммитьте адреса VPS, подписанные URL потоков или секреты в репозиторий.
