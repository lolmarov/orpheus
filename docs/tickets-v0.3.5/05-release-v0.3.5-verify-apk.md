# Тикет 05: Версия `0.3.5-alpha` (`versionCode = 207`), полный прогон тестов, Release APK и доки

**Status:** pending
**Ветка:** `orpheus-0.3.0-alpha`
**Приоритет:** High

## Цель
Поднять версию приложения до `0.3.5-alpha` (`versionCode = 207`), прогнать все модульные тесты проекта, собрать все Release APK (`ARMv7`, `ARMv8`, `TV`, `universal`) и синхронизировать документацию.

## Что нужно сделать

1. **Поднятие версии (`0.3.5-alpha`, `versionCode = 207`):**
   - `base/app/build.gradle.kts` — обновить обе строки версии (`version = "0.3.5-alpha"` и `collectApks`, а также `versionCode = 207`).
   - Проверить и обновить отображаемые строки версии в `SettingsBackup.kt` и `myspoti_strings.xml` (поиском по `0.3.4-alpha`).

2. **Полный прогон модульных тестов:**
   - Выполнить из `e:\Work\Projects\orpheus\base`:
     `.\gradlew.bat :api:test :api-ytmusic:test :api-spotify:test :automix:test :extensions:test :app:testDebugUnitTest "-Dorg.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8" --no-daemon --console=plain`
   - Убедиться по `TEST-*.xml`, что 0 failures, 0 errors, 0 skipped.

3. **Сборка Release APK:**
   - Выполнить `.\gradlew.bat :app:assembleRelease "-Dorg.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8" --no-daemon --console=plain`.
   - Проверить наличие свежих файлов в `base/app/build/release-apks/Orpheus-0.3.5-alpha-{ARMv7,ARMv8,TV,universal}.apk`.

4. **Синхронизация документации:**
   - Отметить завершение тикетов `v0.3.5-alpha` в `Plan.md` и `docs/tickets-v0.3.5/*.md`.
   - Актуализировать `PRODUCT.md`, `DESIGN.md`, `docs/ARCHITECTURE.md` и `docs/spec-0.3.5-alpha.md` (реальное состояние плеера с таймером сна в шапке и 2 кнопками внизу, keepScreenOn на клипах, фиксы стабильности и `dev.mark.lossless` v4.2.1).

## Критерии приёмки
- [ ] Все упоминания версии обновлены до `0.3.5-alpha` (`207`).
- [ ] Все модульные тесты во всех модулях зелёные.
- [ ] Собраны свежие APK `Orpheus-0.3.5-alpha-*.apk`.
- [ ] Живые `.md`-доки синхронизированы, сделан чистый коммит `chore(v0.3.5-t05): bump version to 0.3.5-alpha (207), verify tests & APKs, sync docs`.
