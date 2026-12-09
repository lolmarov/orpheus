# 04: Вырезать онлайн-обновления и старые расширения + вшить `dev.mark.lossless`

**What to build:** Удалить весь рудиментарный хвост обновлений приложения и магазина расширений от старого Orpheus, но сохранить и встроить прямо в приложение наше расширение Lossless (`our-extensions/lossless/`):
1. Удалить из UI и фона онлайн-проверки обновлений (`UpdateChecker.check/refresh`, `OrpheonPrompt`, «Проверить обновления сейчас» в `SettingsScreen.kt` и `App.kt`).
2. Вырезать магазин расширений (`OFFICIAL_REPO`, GitHub discovery, добавление сторонних репозиториев, `blocked.json`, `ExtensionUpdates.daily()`) и убрать блокирующую проверку совместимости версий `minAppVersion` в `:extensions` и `:app`.
3. Собрать `our-extensions/lossless/` (`manifest.json`, `main.js`) в `base/app/src/main/assets/extensions/dev.mark.lossless.zip`, автоустанавливать и включать его в `Extensions.init`, а `ExtensionsScreen.kt` переделать в простой экран «Источники звука (Lossless)» с настройками источника и опциональной загрузкой локального `.zip`.

**Blocked by:** Тикет 03

**Status:** pending

## Concrete changes
1. Упаковать `manifest.json` + `main.js` из `our-extensions/lossless/` в `base/app/src/main/assets/extensions/dev.mark.lossless.zip` и проверить, что `ExtensionPackage` читает его без ошибок.
2. В `:extensions` (`Catalog.kt`, `Store.kt`) и `ExtensionUpdates.kt` убрать отказ по `minAppVersion` (`compatible(...)` проверяет только базовый формат/apiVersion или всегда разрешает локальное расширение).
3. В `App.kt` и `SettingsScreen.kt` убрать вызовы `UpdateChecker`, диалоги обновлений и кнопку/текст «Проверить обновления сейчас».
4. В `Extensions.kt`, `ExtensionStore.kt`, `ExtensionUpdates.kt`, `ExtensionsScreen.kt`: убрать вкладку Store/GitHub discovery/репозитории/фоновый поллинг `daily()`/`blocks`, при старте распаковывать и авто-включать встроенный `assets/extensions/dev.mark.lossless.zip`, а экран настроек оставить максимально чистым (тумблер Lossless-источников, настройки `dev.mark.lossless` и кнопка «Обновить из .zip»).

## Acceptance criteria
- [ ] В приложении и `SettingsScreen` полностью отсутствуют «Проверить обновления сейчас», фоновые проверки GitHub Releases и диалоги Orpheon.
- [ ] Вырезаны магазин сторонних расширений, GitHub discovery и проверка совместимости `minAppVersion`.
- [ ] `dev.mark.lossless` вшит в `assets/extensions/dev.mark.lossless.zip`, автоматически установлен и работает из коробки, в настройках есть управление им.
- [ ] Проходят тесты `:extensions:test` и `:app:testDebugUnitTest`.
