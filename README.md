<div align="center">

<img src="assets/orpheus-logo.svg" alt="Orpheus" width="84" />

# Orpheus

Spotify и YouTube Music в одном Android-приложении

[Скачать последнюю версию](https://github.com/lolmarov/orpheus/releases/latest) · Android 10+ · `v0.8.0`

</div>

Orpheus объединяет две медиатеки, очереди и рекомендации в одном плеере на Jetpack Compose. Можно слушать музыку в общем «Хабе» или переключаться на отдельные экраны Spotify и YouTube Music.

## Что умеет

- Общая медиатека, любимые треки, «Микс любимых» и единая очередь для Spotify и YouTube Music.
- Официальные видеоклипы и Canvas прямо в плеере, переключение между аудио и клипом в одно касание, портретный и полноэкранный режимы, выбор качества.
- ИИ DJ: «Моя волна» по вкусу, подборки по текстовому запросу и лента коротких музыкальных сэмплов.
- Скачивание треков и плейлистов в FLAC, 320 кбит/с или AAC/Opus, общий плейлист «Скачанное» и офлайн-режим.
- AutoMix для плавных переходов в такт, нормализация громкости и 10-полосный эквалайзер с профилями под разные наушники.
- Синхронизированные тексты песен с переводом на русский.
- Общая история прослушиваний, статистика «Моя музыка» и учёт онлайн-прослушиваний в аккаунтах сервисов.
- Встроенные уведомления о новых версиях и обновление APK из приложения.

## Модули

| Папка | Что внутри |
| --- | --- |
| `base/app` | Приложение: экраны, плеер, клипы, ИИ DJ, офлайн-загрузки и обновления |
| `base/api` | Общие модели треков, альбомов, артистов и плейлистов |
| `base/api-spotify` | Интеграция со Spotify |
| `base/api-ytmusic` | Интеграция с YouTube Music |
| `base/extensions` | Поддержка внешних источников звука |
| `base/automix` | Анализ ритма и плавные переходы |
| `base/host-android` | Обложки, кеш и системная прослойка Android |
| `our-extensions/lossless` | Встроенное расширение источников |
| `server/sources` | Сервер источников и выдачи обновлений |
| `server/dj` | Серверная часть ИИ DJ |

## Сборка

Нужны JDK 17 и Android SDK (`compileSdk 37`, `minSdk 29`).

```bash
cd base

# Тесты
./gradlew :api-ytmusic:test :extensions:test :host-android:testDebugUnitTest :app:testDebugUnitTest

# Lint
./gradlew :app:lintVitalRelease

# Release APK (arm64-v8a)
./gradlew :app:assembleRelease -Pabis=arm64-v8a
```

---

<div align="center">
  <img src="https://vibecoded.fyi/badges/flat/animated/llms/gemini.svg" alt="Gemini" />
</div>
