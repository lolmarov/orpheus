# Orpheus

**Orpheus** (`app.orpheus.music`) — объединённый Android-клиент **Spotify + YouTube Music** (Jetpack Compose / Material 3) с тремя визуальными режимами (**Хаб**, **YouTube Music**, **Spotify**), общим плеером и очередью, видеоклипами, ИИ DJ 2.0, офлайн-загрузками, переводами текстов и поддержкой расширений (`FLAC / OPUS / AAC`).

## Документация проекта

- [PRODUCT.md](file:///e:/Work/Projects/orpheus/PRODUCT.md) — продуктовая концепция и функционал (`v0.3.0-alpha`).
- [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md) — дизайн-система, макеты [docs/orpheus-design.figcraft](file:///e:/Work/Projects/orpheus/docs/orpheus-design.figcraft) и UI-правила.
- [docs/ARCHITECTURE.md](file:///e:/Work/Projects/orpheus/docs/ARCHITECTURE.md) — техническое устройство приложения (модули, поток воспроизведения, клипы, агрегация лент Хаба, переводы, офлайн, ИИ DJ).
- [docs/spec-0.3.0-alpha.md](file:///e:/Work/Projects/orpheus/docs/spec-0.3.0-alpha.md) — актуальная техническая спецификация релиза `v0.3.0-alpha`.
- [docs/api/](file:///e:/Work/Projects/orpheus/docs/api/CATALOG.md) · [docs/extensions/](file:///e:/Work/Projects/orpheus/docs/extensions/GUIDE.md) · [docs/automix/](file:///e:/Work/Projects/orpheus/docs/automix/README.md) — справочники API, расширений и AutoMix.

## Структура проекта

- `base/app` — основной UI (Compose), навигация, плеер, видеоклипы, Хаб, нативные экраны Spotify / YT Music, ИИ DJ, офлайн-движок.
- `base/api` — общие модели каталога (`Track`, `Album`, `Artist`, `Playlist`, `Image`, `HomeFeed`).
- `base/api-spotify` — клиент Spotify Web Player (GraphQL / persisted queries + сессия).
- `base/api-ytmusic` — клиент YouTube Music InnerTube (`FEmusic_home`, `FEmusic_mixed_for_you`, `explore`, библиотека, поиск, `YtmParse`).
- `base/extensions` & `our-extensions/lossless/` — система внешних аудио-расширений (Monochrome FLAC и др.).
- `base/automix` — анализ битов и бесшовных переходов между треками.
- `base/host-android` — Android host-прослойка (обложки, WebView, кеши, runtime).

## Сборка и тесты (Windows PowerShell)

```powershell
$env:JAVA_HOME = 'F:\DevTools\jdk17'
$env:ANDROID_HOME = 'F:\DevTools\android-sdk'
cd e:\Work\Projects\orpheus\base

# JVM unit-тесты
.\gradlew.bat :api-ytmusic:test :app:testDebugUnitTest --no-daemon

# Release APK (arm64-v8a / armeabi-v7a)
.\gradlew.bat :app:assembleRelease :app:collectApks --no-daemon
```
