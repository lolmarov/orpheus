# 08: Версия `0.3.4-alpha` (`versionCode = 206`), полный прогон тестов, Release APK и живая документация

**What to build:** Финализировать релиз `0.3.4-alpha`:
1. Обновить `version` -> `"0.3.4-alpha"` и `versionCode` -> `206` в `base/app/build.gradle.kts` (включая task `collectApks`).
2. Запустить полный прогон юнит-тестов по всем модулям: `:api-ytmusic:test :api-spotify:test :automix:test :extensions:test :app:testDebugUnitTest`.
3. Собрать чистые Release APK (`:app:assembleRelease :app:collectApks`), убедиться в наличии `Orpheus-0.3.4-alpha-ARMv8.apk`, `-ARMv7.apk`, `-universal.apk`, `-TV.apk` в `base/app/build/release-apks/`.
4. Синхронизировать `Plan.md`, `PRODUCT.md`, `DESIGN.md`, `docs/ARCHITECTURE.md` до `v0.3.4-alpha` и сделать финальный коммит тикета 08.

**Blocked by:** Тикет 07

**Status:** pending

## Acceptance criteria
- [ ] В `base/app/build.gradle.kts` выставлены `versionName = "0.3.4-alpha"` и `versionCode = 206`.
- [ ] Все юнит-тесты всех модулей (`:api-ytmusic`, `:api-spotify`, `:automix`, `:extensions`, `:app`) проходят с `0 failures, 0 errors`.
- [ ] Собраны свежие APK в `base/app/build/release-apks/Orpheus-0.3.4-alpha-*.apk`.
- [ ] `Plan.md`, `PRODUCT.md`, `DESIGN.md`, `docs/ARCHITECTURE.md` синхронизированы, `git status --short` чист.
