# 09: Живая сессия ИИ DJ и единый док плеера (`07`) + телеметрия `TasteMemory`

**What to build:** Связать движок ИИ DJ 2.0 (Тикет 08) с UI: реализовать компактную шторку запуска промпта с карточки **ИИ DJ** в Bento на Главной, контроллер живой временной сессии (без создания статичных плейлистов, с фоновым prefetch за 2 трека до конца волны), **единый нижний док `07`** в плеере (`djLine` + **`↻ Новая волна`** + **`Направить ИИ…`**, без дублирующей кнопки `DJ` в ряду транспорта), и подключение реальной телеметрии прослушивания (прогресс, >80% дослушивание, <15с скип) к `TasteMemory`.

**Blocked by:** `05`, `06`, `08`

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md` (раздел D4 & D5)
- `DESIGN.md` и `prototype/index.html` (секции `AI_DJ_Player`, `dj-sheet-scrim`, `openAiPrompt`, `shiftDjWave`, `runDjPrompt`)
- `base/app/src/main/java/com/music/spotui/ui/screens/PlayerScreen.kt` (после Тикета 05)
- `base/app/src/main/java/com/music/spotui/ui/screens/HomeScreen.kt` (карточка `ИИ DJ` из Тикета 03)

## Exact Scope & Files to Create/Modify
1. **Контроллер живой сессии (`AiDjSessionManager`):**
   - `startPromptSession(prompt: String)` / `startOpenFlowSession()` → запускает Stage 1–4 `AiDjEngine`, помещает 8–10 реальных треков во временную живую очередь и сразу запускает воспроизведение + открывает `PlayerScreen` в режиме AI DJ.
   - `shiftWave()` → запрашивает у `AiDjEngine` свежую волну с инкрементом ротации Острова вкуса / переосмыслением настроя, обновляет `djLine` и плавно переключает на первый трек новой волны.
   - `redirectSession(newPrompt: String)` → моментально перестраивает остаток живой сессии под новый запрос.
   - Авто-prefecth: отслеживает индекс в волне; когда остаётся 2 трека, вызывает `AiDjEngine.prepareNextWave()` в фоне и бесшовно дописывает треки в живую очередь.
2. **UI запуска (шторка с Главной Bento) и единый док в `PlayerScreen` (`07`):**
   - По тапу на карточку **`ИИ DJ`** в Bento: открывается компактная шторка с полем промпта + быстрыми идеями + кнопкой «Запустить поток» (можно запустить и с пустым промптом → `OPEN_FLOW`).
   - В `PlayerScreen` при активной AI DJ сессии:
     - Шапка: `● ИИ DJ · <Провайдер>` / `<Имя сессии>`.
     - В ряду транспорта кнопка справа — обычная **`☰ Очередь`** (открывает экран `16`, **никакой второй кнопки `DJ`!**).
     - Внизу вместо `Текст | Очередь` отображается **единый док `07`**:
       - 4-штриховый значок + живая строка `djLine`
       - Разделитель + кнопка **`↻ Новая волна`** слева + поле **`Направить ИИ…`** с коралловой стрелкой `↑` справа.
3. **Телеметрия прослушиваний для пассивной `TasteMemory`:**
   - Слушатель плеера отслеживает факт дослушивания `>= 80%`, повторное проигрывание или ранний скип `< 15 сек` (для **всех** треков — и обычных, и из ИИ DJ) и передаёт в `TasteMemory`.

## Implementation Rules for Executor (Hydrogen)
- Не создавай статичных сохранённых плейлистов при запуске ИИ DJ! Сессия живёт строго как живой поток/очередь.
- Если пользователь не задал API-ключ для ИИ → при тапе на `ИИ DJ` покажи аккуратный диалог/кнопку перехода прямо в экран `09` («Настройки ИИ API»).
- Не собирать release APK.

## Acceptance Criteria
- [ ] Тап по `ИИ DJ` на Главной открывает шторку запуска (или предлагает настроить API-ключ на экран `09`, если ключ пуст).
- [ ] В режиме ИИ DJ плеер показывает шапку провайдера, единый док `07` (`djLine` + `↻ Новая волна` + `Направить ИИ…`) и обычную `☰ Очередь` без дубля кнопки `DJ`.
- [ ] Фоновая дозагрузка следующей волны за 2 трека до конца работает бесшовно (проверено unit/интеграционным тестом `AiDjSessionManagerTest`).
- [ ] Пассивные события дослушивания/раннего скипа пишутся в `TasteMemory`.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-09): wire AI DJ live session, unified dock (07) & playback telemetry"`
