# 08: Умный движок ИИ DJ 2.0 (4 этапа: `DjDirective`, Multi-Source Retrieval, пассивная `TasteMemory`)

**What to build:** Построить полноценный 4-этапный движок **ИИ DJ 2.0** (без голоса TTS): Stage 1 LLM Music Director (`DjDirective` JSON) → Stage 2 глобальный сбор 40–80 реальных кандидатов из чартов/плейлистов/похожих треков Spotify и YT Music → Stage 3 пассивная память вкусов `TasteMemory` + Острова вкуса + детерминированный скорер популярности/динамики/анти-повторов → Stage 4 финальный секвенсор волны на 8–10 треков и фоновая оркестрация следующей волны.

**Blocked by:** `04` (`DualCatalogService` + `TrackMatcher`), `07` (`LlmClient`)

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md` (раздел D5 — обязательно изучить все 4 этапа и все параметры `DjDirective`)
- `base/api-spotify/src/main/kotlin/app/myspoti/spotify/SpotifyLibrary.kt` (`recommended`), `SpotifyContent.kt` (`relatedArtists`), `SpotifyMore.kt` (`radio`)
- `base/api-ytmusic` (`InnerTube.kt`, `YtmLibrary.kt`, `YtmParse.kt`)
- `base/automix/src/main/kotlin/app/myspoti/automix/` (`Analyzer.kt`, `TrackAnalysis.kt`, `VocalRisk.kt`)

## Exact Scope & Files to Create/Modify
1. **Модель директивы и Stage 1 (`DjDirectiveParser` + `DirectorPrompt`):**
   - Строгая JSON-схема `DjDirective`:
     - `intentMode`: `EXPLICIT_THEME | MOOD_ACTIVITY | ARTIST_SEED | OPEN_FLOW`
     - `tasteBlend`: `0.0..1.0` (0.0 — строго по промпту, например аниме OST; 0.85 — с учётом личного вкуса для открытого потока или лёгкой фоновой музыки)
     - `popularityTier`: `MAINSTREAM_HITS | BALANCED | DEEP_CUTS` (для «ОСТ популярный из аниме» строго `MAINSTREAM_HITS`, чтобы исключить треки «для 3 калек»)
     - `energyArc`: `bpmMin`, `bpmMax`, `vocalPolicy` (`INSTRUMENTAL_PREFERRED | SOFT_VOCALS | ANY`), `dynamicsCurve` (`STEADY_FOCUS | RAMP_UP | WAVE_PEAKS`)
     - `retrievalQueries`: 3–5 поисковых фраз для плейлистов/чартов
     - `anchorPicks`: 4–6 конкретных `(artist, title)` семян
     - `djLine`: короткая живая подводка на русском (1–2 предложения)
2. **Пассивная глобальная память вкусов `TasteMemory`:**
   - Работает **даже когда пользователь редко ставит лайки и скипы**:
     - Фиксирует дослушивания `>= 80%` длительности трека (`+strong passive score`), повторы/перемотки назад (`+affinity`), быстрые скипы `< 15 сек` (`-temporary suppression`), время суток (утро/день vs ночь), и **всю долгосрочную библиотеку** Spotify + YT Music (любимые, частые артисты, недавнее за всё время).
     - Формирует 4–6 **Островов вкуса (`TasteIsland`)**, чтобы в свободном потоке и по **`↻ Новая волна`** переключать тематический вектор целиком, а не крутить одни и те же 10 песен.
     - Хранит журнал проигранных ID за 7 дней (`AntiRepeatHistory`).
3. **Stage 2 — Глобальный сбор кандидатов (`CandidateRetriever`):**
   - По `retrievalQueries` ищет **плейлисты/подборки/чарты** в Spotify и YouTube Music, вытаскивает из них реальные треки с учётом позиции/популярности.
   - Резолвит `anchorPicks` через `DualCatalogService`.
   - Если трек популярен, расширяет пул через `SpotifyLibrary.recommended()`, `SpotifyContent.relatedArtists()`, `SpotifyMore.radio()`, YT Music `Supermix` / `UpNext`. Собирает пул 40–80 уникальных кандидатов.
4. **Stage 3 & 4 — Скорер и Оркестратор волн (`WaveScorer` + `AiDjEngine`):**
   - Отсекает каверы/караоке/8D/nightcore/sped-up (через `TrackMatcher` правила).
   - Отсекает треки из 7-дневного `AntiRepeatHistory` (кроме явного запроса конкретной песни).
   - Проверяет порог популярности при `MAINSTREAM_HITS` (не пропускает безвестные ремиксы с нулевой популярностью вместо хитов).
   - Учитывает кэшированный анализ из `:automix` (BPM, энергия, `VocalRisk`) для `STEADY_FOCUS` vs `RAMP_UP`.
   - Максимум **1 трек одного артиста на окно из 6 треков**; возвращает волну из 8–10 треков + `djLine`.
   - Метод `prepareNextWave(...)`: вызывается фоном за 2 трека до конца текущей волны (или явно при `shiftWave()`).

## Implementation Rules for Executor (Hydrogen)
- Запрещено делать «примитивный промпт с топ-15 артистами». На реальных запросах типа `"ОСТ популярный из аниме"`, `"Вайбовая лёгкая музыка под работу"`, `"Драйв музыка"` движок обязан выдавать разные `DjDirective`, разные `popularityTier`/`energyArc` и собирать кандидатов из реальных плейлистов/каталогов Spotify + YT Music!
- Если LLM вернул невалидный JSON или 0 распознанных якорей — мягкий 1 retry с жёсткой схемой + безопасный fallback на `retrievalQueries` без краша.
- Не собирать release APK.

## Acceptance Criteria
- [ ] Написан полный набор unit-тестов (`AiDjEngineTest`, `TasteMemoryTest`, `WaveScorerTest`) с фейковым/моковым `LlmClient` и каталогами:
  - [ ] Тест `"ОСТ популярный из аниме"` → `EXPLICIT_THEME`, `MAINSTREAM_HITS`, `tasteBlend <= 0.25`, отсекает безвестные каверы, выдаёт популярные аниме OST.
  - [ ] Тест `"Вайбовая лёгкая музыка под работу"` → `STEADY_FOCUS`, фильтрация агрессивного/громкого вокала при наличии альтернатив.
  - [ ] Тест `"Драйв музыка"` → высокий BPM / `RAMP_UP`.
  - [ ] Тест пассивного обучения `TasteMemory` без единого лайка: 3 дослушивания >80% поднимают вес кластера, ранний скип <15с подавляет, 7-дневный анти-повтор и max 1 артист / 6 треков соблюдаются строго.
- [ ] Сборка `:app:compileDebugKotlin` и все unit-тесты проходят на 100%.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-08): implement AI DJ 2.0 4-stage engine, TasteMemory & anti-slop scorer"`
