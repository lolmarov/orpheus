# 07: Настройки (`08`), экран ИИ API + автоподгрузка/поиск моделей (`09`) и универсальный `LlmClient`

**What to build:** Обновить главный экран Настроек (`08`) без лишних переключателей (без темы под сервис, без режима по умолчанию, тумблер `Двойной лайк` без упоминания зажатия, с `Spotify Connect и Cast` и `Canvas и клипы`), построить экран **Настройки ИИ API (`09`)** с автозагрузкой списка моделей `GET /models` и живым поиском, а также реализовать универсальный `LlmClient` для DeepSeek / Gemini / OpenAI / Custom OpenAI-compatible URL.

**Blocked by:** `02`, `04`, `05`

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md` (раздел D5 — `LlmClient`)
- `DESIGN.md` и `prototype/index.html` (секции `renderSettings`, `renderSettingsAiApi`)
- `base/app/src/main/java/com/music/spotui/ui/screens/SettingsScreen.kt` & `SettingsSearch.kt`

## Exact Scope & Files to Create/Modify
1. **Универсальный OpenAI-совместимый клиент `LlmClient` (в домене / `:api` или `:app/ai/`):**
   - Поддержка пресетов провайдеров:
     - DeepSeek: `https://api.deepseek.com/v1`
     - Gemini (OpenAI-compat): `https://generativelanguage.googleapis.com/v1beta/openai`
     - OpenAI: `https://api.openai.com/v1`
     - Custom URL (любой прокси / OpenRouter / Groq / локальный сервер).
   - `suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<LlmModelInfo>>` → `GET ${baseUrl.trimEnd('/')}/models` с `Authorization: Bearer $apiKey`, нормализует список `data[].id` (также корректно обрабатывает `models/gemini-...` если провайдер вернул префикс `models/`).
   - `suspend fun chatCompletionJson(config: AiConfig, systemPrompt: String, userPrompt: String): Result<String>` → `POST ${baseUrl}/chat/completions`, поддержка `response_format` JSON и фолбэк-парсинга JSON из markdown-блока (на случай кастомных прокси).
   - Зашифрованное/безопасное хранение API-ключа (`EncryptedSharedPreferences` / DataStore fallback).
   - **Unit-тесты (`LlmClientTest` через `MockWebServer`):** проверка запросов для всех 4 провайдеров, парсинг `/models`, ошибки 401/404/timeout, фолбэк извлечения JSON.
2. **Экран Настроек (`08` в `SettingsScreen.kt`):**
   - Поиск по настройкам (`SettingsSearch`).
   - Группы строго по спеке:
     1. *Аккаунты и сервисы:* Spotify, YouTube Music, тумблер **«Двойной лайк»** («Автоматически лайкать в Spotify и YT Music»).
     2. *ИИ-подбор:* переход в `09` (показывает активного провайдера и модель).
     3. *Воспроизведение и видео:* Звук/AutoMix/Эквалайзер, **«Canvas и клипы»**, **«Spotify Connect и Cast»**.
     4. *Загрузки и источники:* качество скачивания (`FLAC / AAC`), расширения (`ExtensionsScreen`).
     5. *Оформление и система:* текст песен (`Перевод, романизация, размер`), язык и частота экрана (`60/120 Гц`). **БЕЗ** тумблера «Тема под сервис»!
     6. *О приложении:* `0.1.0-alpha`, обновления, резервная копия, логи.
3. **Экран ИИ API (`09`):**
   - 4 пресета провайдера + поля `Base URL` и `API-ключ` (с кнопкой показать/скрыть).
   - Сразу после ввода/сохранения ключа и URL автоматически вызывается `fetchModels()` с индикатором загрузки, отображается количество найденных моделей и **поле поиска по моделям**, фильтрация списка в реальном времени и сохранение выбранного `modelId`.
   - **Без** лишних тумблеров «Режим по умолчанию», «Автопоток без траты API» и «Искать редкие треки в YT Music» (поиск в обоих каталогах всегда активен по умолчанию).

## Implementation Rules for Executor (Hydrogen)
- Убедись, что не захардкожен жёсткий список моделей вместо реального `GET /models` — список подгружается из API, а локальные дефолтные подсказки допустимы лишь как fallback при оффлайне с явной пометкой.
- Аватар профиля в Хабе (Тикет 03) и профиле должен открывать именно этот экран Настроек (`08`).
- Не собирать release APK.

## Acceptance Criteria
- [ ] `LlmClientTest` проходит: проверены `GET /models`, `POST /chat/completions` и ошибки авторизации.
- [ ] Экран Настроек (`08`) очищен от удалённых опций (`Тема под сервис`, `зажатие ♥`, лишних тумблеров ИИ).
- [ ] На экране `09` ввод URL и ключа автоматически грузит список моделей и фильтрует их строкой поиска.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-07): Settings (08), BYOK AI API + /models picker (09) & LlmClient"`
