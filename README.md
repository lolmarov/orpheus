# Orpheus

Android-клиент Spotify с собственными расширениями: звук приходит из расширений, которые
ставятся отдельно (в этом репозитории — `dev.mark.lossless`: Monochrome FLAC + YouTube Music AAC).

## Структура проекта

- `base/` — Android-приложение на Kotlin / Jetpack Compose (модули `:app`, `:host-android`, `:api`, `:api-spotify`, `:extensions`, `:extensions-cli`, `:automix`).
- `our-extensions/lossless/` — исходники расширения `dev.mark.lossless` и готовый пакет `our-extensions/lossless-sources-4.0.3.zip`.
- `dist/` — собранные APK (`orpheus-4.0.3-r34-arm64.apk` и предыдущая сборка для отката).
- `FORK.md` — журнал правок и рецепт сборки на ПК.
- `docs/` — спецификации API и расширений (`docs/extensions/`), отчёты прогонов.

## Сборка APK (ПК)

```powershell
$env:JAVA_HOME='F:\DevTools\jdk17'
$env:ANDROID_HOME='F:\DevTools\android-sdk'
$env:GRADLE_USER_HOME='F:\DevTools\gradle-home'
cd base
.\gradlew.bat :app:assembleRelease -PoverDev "-PappVersionName=2.4.1-orpheus-r34" "-Pabis=arm64-v8a" --no-configuration-cache --no-daemon
```
