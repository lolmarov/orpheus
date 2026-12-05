# 02: Порт модуля `:api-ytmusic`, логин WebView и обязательный стартовый экран (`06`)

**What to build:** Портировать рабочий модуль `:api-ytmusic` из `_archive/upstream-orpheon/base/api-ytmusic` в `base/api-ytmusic`, реализовать авторизацию YouTube Music через официальный WebView (`music.youtube.com` + `SessionCookies`), создать `AccountRepository` для обоих сервисов и экран обязательного входа (`06` — пока не подключён хотя бы 1 сервис, дальше в приложение войти нельзя).

**Blocked by:** `01: Очистка наследия Immersive и каркас темы/оболочки Orpheus`

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md` (раздел D2)
- `base/settings.gradle.kts` и `base/app/build.gradle.kts`
- `_archive/upstream-orpheon/base/api-ytmusic/**` (`InnerTube.kt`, `YtmAccount.kt`, `YtmLibrary.kt`, `YtmPage.kt`, `YtmParse.kt`, `YtmSession.kt`, тесты)
- `base/app/src/main/java/com/music/spotui/ui/screens/WelcomeScreen.kt` и `AccountBrowser.kt`

## Exact Scope & Files to Create/Modify
1. **Модуль `base/api-ytmusic`:**
   - Скопировать и адаптировать исходники и `build.gradle.kts` из `_archive/upstream-orpheon/base/api-ytmusic` под namespace/пакет текущего проекта (либо `app.myspoti.ytmusic`, совместимый с `base/api` и `base/api-spotify`), подключить `include(":api-ytmusic")` в `base/settings.gradle.kts` и зависимость `implementation(project(":api-ytmusic"))` в `base/app/build.gradle.kts`.
   - Перенести оба unit-теста (`InnerTubeTest`, `YtmParseTest`).
2. **Сессия и WebView-вход YouTube Music (`YtmSessionManager` + `AccountRepository`):**
   - Поднять реальную WebView-авторизацию на `https://music.youtube.com` с перехватом cookies (`SAPISID`) в `SessionCookies` по аналогии с `YtmAccount.kt`.
   - Единый `AccountRepository`: отдаёт `StateFlow<AccountStatus>` (`spotifyConnected`, `ytmConnected`, `spotifyUser`, `ytmUser`, `hasAnyAccount`).
3. **Обязательный экран входа (`06` в `WelcomeScreen.kt`):**
   - Убрать любую кнопку «Пропустить» / «Продолжить без входа».
   - Два чистых блока подключения: **Spotify** и **YouTube Music** (с реальными WebView-переходами), кнопка входа в Хаб активна **только** когда `spotifyConnected || ytmConnected`.

## Implementation Rules for Executor (Hydrogen)
- Не придумывай кастомный OAuth для YouTube Music — используй `InnerTube` + `SAPISID` WebView cookies точно как в `_archive/upstream-orpheon/base/api-ytmusic`.
- Проверь, чтобы при старте приложения и после рестарта состояние подключения обоих аккаунтов сохранялось и проверялось реактивно.
- Не собирать release APK.

## Acceptance Criteria
- [ ] Модуль `:api-ytmusic` собирается и проходит `InnerTubeTest` + `YtmParseTest`.
- [ ] Через `AccountBrowser` / WebView можно авторизоваться как в Spotify, так и в YouTube Music.
- [ ] `WelcomeScreen` (`06`) не имеет опции пропуска без входа и пускает в приложение только при наличии 1+ подключённого аккаунта.
- [ ] `AccountRepository` корректно отображает статус обоих сервисов.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :api-ytmusic:test :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-02): port api-ytmusic, WebView YTM auth & mandatory welcome gate"`
