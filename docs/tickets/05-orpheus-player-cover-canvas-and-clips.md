# 05: Новый плеер Orpheus — обложка, авто-Canvas (тап), клипы (вертикаль и горизонт) (`10`–`14`)

**What to build:** Пересобрать `PlayerScreen` в новом дизайне Orpheus: фоновое свечение под цвет обложки, скраббер в виде акустической волны, сквиркл Play/Pause (`78×58 dp`), кнопка `+` в шапке, музыкальный заголовок (без слов `CANVAS` / `КЛИП`), нижняя панель из 2 кнопок **`Текст | Очередь`** (без `Устройства`), **авто-Canvas по умолчанию** с тапом по экрану для скрытия интерфейса (`14`), скрываемый при отсутствии клипа и запоминаемый навсегда 2-позиционный переключатель **`Аудио | Клип`**, а также клипы в **вертикальном (`12`) и горизонтальном полноэкранном (`13`)** режимах.

**Blocked by:** `01`, `02`, `04`

**Status:** `ready-for-agent`

## Read First
- `docs/spec-0.1.0-alpha.md` (раздел D4)
- `DESIGN.md` и `prototype/index.html` (секции `Player_Cover_Standard`, `Player_Canvas_Mode`, `Player_Video_Portrait`, `Player_Video_Landscape`, `Player_Canvas_Clean`)
- `base/app/src/main/java/com/music/spotui/ui/screens/PlayerScreen.kt`
- `base/app/src/main/java/com/music/spotui/ui/components/CanvasPlayer.kt` & `MusicVideo.kt`
- `base/app/src/main/java/com/music/spotui/video/MusicVideoController.kt`, `YouTubeSource.kt`, `AudioAlign.kt`

## Exact Scope & Files to Create/Modify
1. **`PlayerPreferences` / состояние плеера + unit-тесты:**
   - Постоянно сохраняемый `PreferredMediaMode` (`AUDIO` или `CLIP`) — единый глобальный флаг, переживающий смену треков и перезапуски.
   - Вычисляемое отображение: `showClipSwitch = track.hasVideo`; `effectiveIsClip = (preferredMode == CLIP) && track.hasVideo`; `effectiveIsCanvas = !effectiveIsClip && canvasAndClipsEnabled && track.hasCanvas`.
2. **Новый Compose UI плеера (`PlayerScreen.kt`):**
   - **Шапка:** `↓` слева, строго музыкальный заголовок в центре (например `● SPOTIFY · АЛЬБОМ / After Hours`), `+` справа (открывает `04`). **Запрещено** писать `CANVAS` или `КЛИП` в шапке!
   - **Обложка (`10`):** `346×316 dp`, `cornerRadius = 24 dp`, диагональный блик, мотив лиры Orpheus, бейдж сервиса `28×28 dp` в левом нижнем углу.
   - **Авто-Canvas (`11` и `14`):** `CanvasPlayer` разворачивается на верхнюю часть экрана с мягким градиентным переходом в `#0A0C12`. По тапу по Canvas включается `canvasClean = true` — шапка, переключатель, скраббер, транспорт и док плавно скрываются (`14`), остаются только название, исполнитель и мелкий бейдж; повторный тап всё возвращает.
   - **Переключатель `Аудио | Клип`:** рисуется **только** если `track.hasVideo`.
   - **Клип вертикальный (`12`) и горизонтальный (`13`):** интеграция с `MusicVideoController` (Spotify клипы через `YouTubeSource` / `AudioAlign`, а для YTM — по `videoId`). В вертикали — окно `16:9`, строка «Режим «Клип» сохранён», кнопка **`Во весь экран ↗`** → разворачивает горизонтальный ландшафтный режим (`Activity` orientation / fullscreen `13` с широким скраббером-волной, `Аудио | Клип`, `♥`, `+` и выходом из горизонта).
   - **Скраббер-волна, транспорт и док:** акустический скраббер из ~34 вертикальных штрихов с тапом/свайпом, `Shuffle · Prev (46 dp) · Squircle Play/Pause (78×58 dp, r=22) · Next (46 dp) · Repeat`, и 2-кнопочный док **`Текст | Очередь`** (без `Устройства`).

## Implementation Rules for Executor (Hydrogen)
- Не делай кнопку `Canvas` в плеере. Не добавляй «Устройства» в нижнюю панель. Не показывай очередь «только клипов» в режиме клипа (`12`).
- Обычный `♥` на плеере — короткий тап через логику Тикета 04, без индикаторов удержания.
- Не собирать release APK.

## Acceptance Criteria
- [ ] `PreferredMediaMode` (`AUDIO` / `CLIP`) сохраняется навсегда; при `track.hasVideo == false` переключатель скрыт.
- [ ] В Canvas-режиме (`11`/`14`) фон плавно уходит в `#0A0C12`, а тап по Canvas скрывает/возвращает элементы управления как в Spotify.
- [ ] Клипы работают как для Spotify (`MusicVideoController`), так и для YT Music — в вертикали (`12`) и в горизонтали (`13`).
- [ ] Скраббер-волна, сквиркл Play/Pause, музыкальный заголовок, `+` в шапке и 2-кнопочный док `Текст | Очередь` соответствуют `DESIGN.md`.
- [ ] Unit-тест `PlayerModeLogicTest` проверяет сохранение `CLIP`, скрытие на треках без видео и переключение `canvasClean`.

## Verification Commands
```powershell
$env:JAVA_HOME = "F:\DevTools\jdk17"
$env:ANDROID_HOME = "F:\DevTools\android-sdk"
$env:GRADLE_USER_HOME = "F:\DevTools\gradle-home"
Set-Location e:\Work\Projects\orpheus\base
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest "-Porg.gradle.java.installations.paths=F:\DevTools\jdk17" --console=plain
```
Затем: `git add -A; git commit -m "feat(ticket-05): build Orpheus player, tap-to-hide Canvas & Portrait/Landscape Clips"`
