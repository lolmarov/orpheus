# 01: Очистка наследия Immersive и каркас темы/оболочки Orpheus

**What to build:** Полностью удалить остатки удалённого режима `Immersive` (`ui/immersive/**`, настройки/ключи темы-стиля), внедрить палитру и логотип Orpheus (из `assets/orpheus-logo.svg`), а также базовый каркас 3-режимного приложения (`Хаб`, `YouTube Music`, `Spotify`) с 5-слотовой нижней панелью и всплывающим переключателем над центральной кнопкой.

**Blocked by:** None (can start immediately)

**Status:** `ready-for-agent`

## Read First (обязательно перед правками)
- `docs/spec-0.1.0-alpha.md` (раздел D1)
- `DESIGN.md` и `prototype/index.html` (секции `nav-bar`, `center-orb`, `mode-switcher`)
- `assets/orpheus-logo.svg`
- `base/app/src/main/java/com/music/spotui/ui/theme/Color.kt`
- `base/app/src/main/java/com/music/spotui/ui/theme/Theme.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/` (искать все импорты `ui.immersive` и `Immersive*` по проекту)

## Exact Scope & Files to Create/Modify
1. **Удалить legacy Immersive:**
   - Удалить весь пакет `base/app/src/main/java/com/music/spotui/ui/immersive/**`.
   - Поиск по `base/` на `immersive` / `Immersive` / `AppLook`: убрать переключатель стилей Classic vs Immersive и все мёртвые ветки, оставив только чистый единый роутинг.
2. **Тема и логотип Orpheus (`ui/theme/`):**
   - Добавить токены Orpheus в `Color.kt` / `Theme.kt`: `#0A0C12` background, `#131620` surface, `#1B1F2E` elevated surface, `#22293D` hairline border, `#E6536D` solid coral accent, `#F2F4F8` primary text, `#8C95AA` secondary text.
   - Реализовать `OrpheusLyreMark` (Compose `Canvas` / `ImageVector` по путям из `assets/orpheus-logo.svg`, где градиент `#FF9052 → #FF4569 → #CA24A5` используется **строго только** внутри самой лиры).
3. **Оболочка 3 режимов (`AppModeShell`):**
   - Добавить `enum class AppMode { HUB, YTM, SPOTIFY }` в state/prefs.
   - Нижняя панель навигации ровно в 5 слотов: `Главная · Обзор · [Orpheus Центр 44×44 dp вровень] · Поиск · Медиатека`.
   - Отдельной вкладки «Загрузки» нет; кнопки Настроек на Главной нет (позже открывается через аватар профиля справа сверху).
   - При нажатии/удержании на центральную круглую кнопку плавно всплывает капсула переключения 3 режимов (**Хаб**, **YouTube Music**, **Spotify**) над доком.

## Implementation Rules for Executor (Hydrogen)
- Работать строго на ветке `orpheus-0.1.0-alpha`. Не создавать и не собирать release APK.
- Градиент `#FF9052 → #FF4569 → #CA24A5` запрещён на кнопках, карточках и фонах экранов — только внутри самой векторной лиры Orpheus!
- Не трогать бизнес-логику `:api-spotify` и не добавлять пока экран логина/YT Music (это Тикет 02). В режимах `YTM` и `SPOTIFY` пока можно рендерить заглушку-переходник к существующим экранам до Тикета 03.

## Acceptance Criteria
- [ ] Пакет `ui/immersive` и все ссылки на него/переключатель `Classic/Immersive` полностью удалены.
- [ ] В `Color.kt` и `Theme.kt` определена матовая ночная палитра Orpheus и `OrpheusLyreMark`.
- [ ] Нижняя панель строго на 5 слотов с центральной кнопкой `44×44 dp` вровень (без выпирания).
- [ ] По нажатию центральной кнопки появляется/скрывается плавающий переключатель 3 режимов `HUB / YTM / SPOTIFY`.
- [ ] Нет вкладок «Загрузки» и лишних кнопок «Настройки» в нижней панели.

## Verification Commands
```powershell
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest
```
Затем: `git add -A; git commit -m "feat(ticket-01): remove Immersive, add Orpheus theme, lyre & 3-mode nav shell"`
