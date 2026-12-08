# 07: Финальный аудит всех режимов, синхронизация `.md`, прогон тестов и сборка Release APK

**What to build:** Провести сквозной аудит `HUB`, `SPOTIFY` и `YTM`, полностью синхронизировать живые `.md` документы (`Plan.md`, `DESIGN.md`, `PRODUCT.md`, `docs/ARCHITECTURE.md`), прогнать все юнит-тесты без пропусков и пересобрать релизные APK `v0.3.0-alpha`.

**Blocked by:** 01, 02, 03, 04, 05, 06

**Status:** ready-for-agent

## Acceptance criteria
- [ ] Аудит подтвердил: нативные `AppMode.SPOTIFY` и `AppMode.YTM` не сломаны правками Хаба (убран только «Слушать на»/Connect/Cast); новый Мини-плеер Вариант C, Коллажи и Адаптивная волна 96 работают в `AppMode.HUB`; нет утечек подкастов или остатков удалённых настроек.
- [ ] Живая документация ([Plan.md](file:///e:/Work/Projects/orpheus/Plan.md), [DESIGN.md](file:///e:/Work/Projects/orpheus/DESIGN.md), [PRODUCT.md](file:///e:/Work/Projects/orpheus/PRODUCT.md), [docs/ARCHITECTURE.md](file:///e:/Work/Projects/orpheus/docs/ARCHITECTURE.md)) точно отражает архитектуру и UI `v0.3.2-alpha`.
- [ ] Полный прогон юнит-тестов (`.\gradlew.bat :api:test :api-ytmusic:test :api-spotify:test :automix:test :app:testDebugUnitTest`) зелёный (0 failures, 0 errors, проверено по `TEST-*.xml`).
- [ ] Собраны свежие Release APK (`.\gradlew.bat :app:assembleRelease :app:collectApks`), `Orpheus-0.3.0-alpha-ARMv8.apk` обновлён.
