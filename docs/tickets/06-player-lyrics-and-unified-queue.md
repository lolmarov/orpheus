# 06: Экран «Текст песни» (`15`) с переводом/романизацией и «Общая очередь» (`16`)

**What to build:** Обновить экраны **Текст песни (`15`)** и **Очередь воспроизведения (`16`)** в дизайне Orpheus и подключить их к кнопкам `Текст | Очередь` нового плеера (Тикет 05). Перевод и романизация текста должны работать через уже существующие `LyricTranslate.kt`, `LyricsRomanize.kt` и `LyricsViewModel.kt`, а очередь — показывать единый смешанный поток Spotify + YT Music (без фильтра «только клипы»).

**Blocked by:** `05: Новый плеер Orpheus — обложка, авто-Canvas (тап), клипы (вертикаль и горизонт)`

**Status:** `ready-for-agent`

## Read First
- `DESIGN.md` и `prototype/index.html` (секции `Player_Lyrics_View`, `Player_Queue_View`, `openLyricsOverlay`, `openQueueOverlay`)
- `base/app/src/main/java/com/music/spotui/ui/screens/LyricsScreen.kt` & `QueueScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/viewmodel/LyricsViewModel.kt`
- `base/app/src/main/java/com/music/spotui/data/api/LyricTranslate.kt` & `LyricsRomanize.kt`

## Exact Scope & Files to Create/Modify
1. **Экран текста (`15` в `LyricsScreen.kt`):**
   - Верхняя шапка: `↓` (`36×36 dp`), мини-обложка + название/артист по центру, кнопка **`Перевод`** справа (подключается к `LyricTranslate.translateLines` через `LyricsViewModel`, плюс сохраняет поддержку романизации через `LyricsRomanize`).
   - Синхронный список строк: прошедшие приглушены (`#4D566B`), текущая строка с левой коралловой полосой `#E6536D` (`22 sp Bold #F2F4F8`) и переводом под ней (`13.5 sp #E6536D`), тап по любой строке перематывает трек к её таймкоду.
   - Компактная нижняя панель (`#131620`, `r=22`): мини-скраббер-волна, кнопка размера шрифта **`Aa`** (переключает размер текста и сохраняет), `Prev · Play Squircle · Next`, и кнопка перехода в **Очередь (`☰`)**.
2. **Экран общей очереди (`16` в `QueueScreen.kt`):**
   - Шапка: `↓`, `Очередь`, кнопка `Очистить` справа.
   - Карточка **«Сейчас играет»** (`#171B29`, коралловое название + анимированный 4-штриховый EQ).
   - Список **«Далее в очереди · Spotify + YT Music»**: смешанные треки из обоих сервисов с цветной точкой сервиса (`#1DB954` / `#E5394F`), ручкой перетаскивания `≡` (drag-and-drop reorder) и переходом по тапу. **Без фильтра «только клипы».**
   - Компактные контролы воспроизведения снизу.

## Implementation Rules for Executor (Hydrogen)
- **Не пиши заново переводчик текста!** Используй готовые `LyricTranslate.kt`, `LyricsRomanize.kt` и `LyricsViewModel.kt` — только обнови UI под Orpheus `15` и привяжи кнопки.
- Также добавь поддержку текста/субтитров для треков YouTube Music (через `LyricsApi` / `LyricsMatch` по `title + artist`).
- Не собирать release APK.

## Acceptance Criteria
- [ ] Тап по `Текст` в плеере открывает экран `15`, где работает синхронизация строк, перемотка по тапу на строку, кнопка `Перевод` (`LyricTranslate`) и размер шрифта `Aa`.
- [ ] Тап по `Очередь` открывает экран `16` со смешанными треками Spotify + YT Music, перетаскиванием и очисткой.
- [ ] Перевод корректно работает для иностранных треков без создания дублирующего переводчика.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-06): wire Lyrics translation/romanization UI (15) & Unified Queue (16)"`
