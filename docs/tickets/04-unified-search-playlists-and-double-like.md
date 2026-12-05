# 04: Поиск по сервисам (`03`), шторка плейлистов (`04`), «Двойной лайк» и `TrackMatcher`

**What to build:** Реализовать поиск в Хабе с разделением по секциям **Spotify** и **YouTube Music** (`03`), шторку «Добавить в плейлист» строго по сервису трека без локальных плейлистов (`04`), единый `TrackMatcher` (с отсечением караоке/каверов/8D/nightcore) и тумблер **«Двойной лайк»** (короткий тап `♥` лайкает в оба сервиса).

**Blocked by:** `02`, `03`

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md` (раздел D3 и Testing Decisions)
- `DESIGN.md` и `prototype/index.html` (секции `Search_Grouped_Clean`, `playlist-sheet`)
- `base/app/src/main/java/com/music/spotui/ui/screens/SearchScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/components/AddToPlaylistSheet.kt`

## Exact Scope & Files to Create/Modify
1. **`TrackMatcher` (в домене / `DualCatalogService`):**
   - Чистая Kotlin-функция сопоставления трека между Spotify и YT Music: нормализация названия/артиста (`feat.`, скобки), допуск по длительности `±12 сек`.
   - Жёсткий анти-мусорный фильтр: отклонять варианты, содержащие слова `karaoke`, `instrumental cover`, `tribute`, `8d audio`, `nightcore`, `slowed`, `reverb` — если их не было в исходном треке!
   - Покрыть подробными unit-тестами `TrackMatcherTest`.
2. **Поиск по сервисам (`03` в `SearchScreen.kt`):**
   - В режиме `HUB` чипы фильтра (`Всё`, `Треки`, `Видео / клипы`, `Плейлисты`, `Артисты`) и две чёткие секции: **Spotify** и **YouTube Music**.
   - Квадратные обложки списков `48×48 dp` — **чистые, без тесных логотипов в углу** (принадлежность очевидна из заголовка секции).
3. **Шторка «Добавить в плейлист» (`04` в `AddToPlaylistSheet.kt`):**
   - **Никаких локальных плейлистов.** Показывать шапку трека с его сервисом (`Spotify` или `YT Music`) и **только** реальные плейлисты этого же сервиса. Сохранение через API соответствующего сервиса.
4. **Двойной лайк:**
   - Состояние `doubleLikeEnabled: Boolean` в настройках (никакого долгого зажатия `♥`).
   - При обычном тапе на `♥`: всегда лайк в родном сервисе трека; если `doubleLikeEnabled == true` и второй сервис авторизован → в фоне ищем совпадение через `TrackMatcher` и ставим лайк во втором сервисе.

## Implementation Rules for Executor (Hydrogen)
- Нигде не добавляй подсказки «Зажатие ♥ = оба сервиса» и не вешай long-press на сердечко! Только обычный тап + настройка.
- На строках поиска в Хабе (`48×48 dp`) обложки должны быть чистыми без угловых иконок.
- Не собирать release APK.

## Acceptance Criteria
- [ ] `TrackMatcherTest` проходит: точные совпадения находятся, а каверы/караоке/8D/nightcore/сильный рассинхрон по длительности отклоняются.
- [ ] Поиск в Хабе (`03`) разделён на секции `Spotify` и `YouTube Music` с чистыми обложками `48×48 dp`.
- [ ] `AddToPlaylistSheet` (`04`) показывает только плейлисты того сервиса, откуда трек.
- [ ] Короткий тап `♥` при включённом тумблере «Двойной лайк» лайкает в оба сервиса без ложных совпадений.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-04): grouped search, service-only playlists, TrackMatcher & Double Like"`
