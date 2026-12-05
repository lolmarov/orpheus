# 03: Главная Хаба (`01`), Обзор (`05`), «Все ›» и нативные экраны YT Music / Spotify

**What to build:** Построить реальные экраны **Главной Хаба (`01`)**, **Обзора (`05`)** и экран полного списка рекомендаций **`Все ›`**, подключить к реальным данным Spotify + `:api-ytmusic`, а также довести до рабочего состояния переключение режимов на оригинальный **YouTube Music** (`#030303`) и оригинальный **Spotify** (без переключателя синхронизации темы).

**Blocked by:** `01`, `02`

**Status:** `ready-for-agent`

## Read First
- `DESIGN.md` и `prototype/index.html` (секции `#screen-home`, `#screen-explore`, `#all-overlay`, режимы `mode === 'ytm'` и `mode === 'spotify'`)
- `base/app/src/main/java/com/music/spotui/ui/screens/HomeScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/screens/DiscoverScreens.kt`
- `base/api-spotify/src/main/kotlin/app/myspoti/spotify/SpotifyContent.kt`
- `base/api-ytmusic` (`InnerTube.kt`, `YtmLibrary.kt`, `YtmParse.kt`)

## Exact Scope & Files to Create/Modify
1. **Единый фасад лент `DualHomeRepository`:**
   - Параллельно грузит с учётом подключённых аккаунтов: количество любимых треков Spotify/YTM, историю прослушиваний, YT Music *Супермикс* + *Рекомендации для вас* + остальные подборки YTM, Spotify *Открытия недели* + *Новинки недели* + «Ещё от Spotify», чарты Spotify и YT Music, клипы и лайвы YT Music (`16:9`).
2. **Главная Хаба (`01`):**
   - Шапка: марка Orpheus слева + **только** аватар профиля справа сверху (тап открывает Настройки). Без текста-овала «Хаб», без кнопки настроек в шапке.
   - Bento «Главное»: *Любимые Spotify*, *Любимые YT Music*, **ИИ DJ** (перехватит клик для запуска диалога промпта — сам движок в Тикете 09), *История*.
   - Сетка 2×2 «Главные рекомендации» (`Супермикс`, `Рекомендации для вас`, `Открытия недели`, `Новинки недели`) с квадратиком сервиса `22×22 dp` в левом нижнем углу (`8 dp` отступ).
   - Горизонтальные полки **«Ещё от Spotify»** и **«Ещё от YouTube Music»** с рабочей кнопкой **`Все ›`**, открывающей экран со всеми подборками выбранного сервиса; блок **«Недавно слушал»**.
3. **Обзор (`05`) + Нативный режим YT Music + Нативный режим Spotify:**
   - **Обзор Хаба (`05`):** Новые релизы, Настроения/жанры, «Чарты сейчас» с переключателем `Spotify | YT Music`, «Клипы и лайвы» (`16:9` карточки YT Music).
   - **Режим YouTube Music:** оригинальный тёмный `#030303` стиль YTM (верхние чипы *Энергия / Релакс / Тренировка / В дорогу / Фокус*, *Быстрый выбор*, *Супермикс*, клипы `16:9`).
   - **Режим Spotify:** оригинальный экран Spotify (текущий `HomeScreen` / `SearchScreen` Spotify без перекраски в Orpheus).

## Implementation Rules for Executor (Hydrogen)
- Обязательно показывай аккуратный бейдж сервиса `22×22 dp` (отступ `8 dp`) в левом нижнем углу обложек плейлистов/рекомендаций в Хабе.
- Если подключён только один сервис (например, только Spotify), корректно скрывай или показывай аккуратную плашку подключения для второго — без крашей и пустых ошибок.
- Не собирать release APK.

## Acceptance Criteria
- [ ] Главная Хаба (`01`) полностью соответствует макету: Bento (включая `ИИ DJ`), 2×2 Главные рекомендации, полки Spotify и YT Music с рабочими `Все ›`, Недавно слушал.
- [ ] В шапке Главной справа только аватар профиля (открывает Настройки), овальных слоп-плашек нет.
- [ ] Экран Обзор (`05`) показывает Новые релизы, Настроения, Чарты (`Spotify | YT Music`) и Клипы и лайвы `16:9`.
- [ ] Переключение в `YTM` показывает родной `#030303` интерфейс YouTube Music, а в `SPOTIFY` — родной интерфейс Spotify.

## Verification Commands
```powershell
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest
```
Затем: `git add -A; git commit -m "feat(ticket-03): implement Hub Home, Explore, All shelves & native YTM/Spotify views"`
