# 10: Полный баг-хант, аудит соответствия спеке и прогон тестов (БЕЗ сборки финального APK)

**What to build:** Провести сквозной технический аудит и поиск багов по всему проекту после реализации Тикетов 01–09: прогнать все модульные тесты во всех Gradle-модулях, проверить lint / статический анализ, выловить и починить все несостыковки с `docs/spec-0.1.0-alpha.md` и `DESIGN.md`, и оформить краткий отчёт `docs/qa-report-0.1.0-alpha.md`. **Финальный APK НЕ собирать!**

**Blocked by:** `01`, `02`, `03`, `04`, `05`, `06`, `07`, `08`, `09`

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md`
- `DESIGN.md` и `PRODUCT.md`
- `docs/tickets/01-*`..`09-*`

## Exact Scope & Checklist Audit
1. **Сквозная проверка соответствия требованиям (Bug Hunt):**
   - Остались ли где-то ссылки/ресурсы/строки `Immersive`? Если да — удалить.
   - Появляется ли кнопка «Пропустить вход»? Должен быть обязательный вход 1+ сервиса (`06`).
   - Есть ли где-то кнопка настроек на Главной (кроме аватара профиля справа)? Есть ли вкладка «Загрузки» в нижней панели? Есть ли упоминания «Устройства» или очереди «только клипы» в плеере? Есть ли слова `CANVAS` или `КЛИП` в шапке плеера? Если найдено — исправить.
   - Присутствует ли жест «зажатия ♥» или дублирующая кнопка `DJ` в ряду транспорта плеера? Если да — удалить.
   - Работает ли скрытие переключателя `Аудио | Клип` на треках без видео, и сохраняется ли он навсегда для треков с видео?
   - Тап по Canvas скрывает/возвращает интерфейс (`14`)?
   - Краш-кейсы и null-safety: работа приложения при подключённом только Spotify, только YT Music, пустом API-ключе ИИ, оффлайне при `GET /models`, пустом ответе `LyricsApi` / `LyricTranslate`.
   - Работа расширений (`audio-source` и `download-source`) с треками YouTube Music: приоритет расширений над нативным YouTube-потоком, автоматический фолбэк на `YouTubeSource`, инвалидация кэша при смене расширений и файлобезопасные ключи офлайна.
2. **Полный прогон тестов и проверки сборки (без релизного APK):**
   - Прогнать юнит-тесты всех модулей: `:api:test`, `:api-spotify:test`, `:api-ytmusic:test`, `:automix:test`, `:app:testDebugUnitTest`.
   - Прогнать `:app:compileDebugKotlin` и `:app:lintDebug` (починить все ошибки и критичные варнинги в новом коде).
3. **Зафиксировать итоги:**
   - Записать найденные и исправленные баги + вывод всех прогнанных тестов в `docs/qa-report-0.1.0-alpha.md`.

## Implementation Rules for Executor (Hydrogen)
- **СТРОГО ЗАПРЕЩЕНО собирать релизный APK (`assembleRelease`, `bundleRelease`, подпись релизного билда).** По условию задачи сначала тестируем баги, и пользователь сам решит, когда собирать APK.
- Запрещено ослаблять/удалять ассерты в тестах ради прохождения — чинить надо сам код.

## Acceptance Criteria
- [ ] Все Gradle-модули компилируются (`compileDebugKotlin` exit 0) и проходят unit-тесты (`test` / `testDebugUnitTest` exit 0).
- [ ] Проверен весь чеклист требований спеки `docs/spec-0.1.0-alpha.md` и `DESIGN.md`, найденные баги устранены.
- [ ] Создан `docs/qa-report-0.1.0-alpha.md` со сводкой проверок и статусом готовности.
- [ ] Релизный APK не собирался.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat test :app:testDebugUnitTest :app:compileDebugKotlin :app:lintDebug "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "chore(ticket-10): full bug hunt, fixes & QA report for v0.1.0-alpha"`
