<div align="center">

<img src="assets/orpheus-logo.svg" alt="Orpheus" width="84" />

# Orpheus

**Объединённый Android-клиент Spotify + YouTube Music**

`app.orpheus.music` · Jetpack Compose / Material 3 · версия `0.8.0`

</div>

---

Orpheus объединяет **Spotify** и **YouTube Music** в одном музыкальном плеере — с общей медиатекой и очередью, официальными клипами, ИИ DJ, AutoMix, текстами с переводом, эквалайзером и офлайн-загрузкой в FLAC.

## Возможности

- **Spotify и YouTube Music в одном приложении:** единая медиатека, любимые треки, общий «Микс любимых», общая очередь и переключение между тремя режимами — **Хаб**, **Spotify** и **YouTube Music**.
- **Клипы прямо в плеере:** переключение между аудио, Canvas и официальным видеоклипом в одно касание, портретный и полноэкранный режимы, выбор качества и точная синхронизация звука с видео.
- **ИИ DJ и персональные волны:** запуск «Моей волны» по вкусу, подборки по текстовым запросам и настроению, а также лента музыкальных сэмплов.
- **Звук без потерь и офлайн-режим:** скачивание треков и плейлистов в **FLAC**, **320 кбит/с** или **AAC/Opus**, единый плейлист «Скачанное» и воспроизведение без интернета.
- **AutoMix и настройка звука:** плавные переходы между треками в такт, нормализация громкости и 10-полосный эквалайзер с профилями под разные наушники и устройства.
- **Тексты песен и перевод:** синхронизированные тексты в плеере с переводом на русский.
- **Статистика прослушиваний и история:** общая лента «Недавно прослушано», личная статистика «Моя музыка» и учёт онлайн-прослушиваний в аккаунтах Spotify и YouTube Music.
- **Обновления внутри приложения:** уведомления о новых версиях со списком изменений и установка в пару нажатий.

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

---

<div align="center">
  <img src="assets/made-with-gemini.svg" alt="Сделано с помощью Gemini" width="276" />
</div>
