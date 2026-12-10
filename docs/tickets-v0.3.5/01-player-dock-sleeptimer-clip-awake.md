# Тикет 01: Плеер (таймер сна вверх, док 2 кнопки), сон экрана при клипе и баги Player/Queue/MusicVideo

**Status:** pending
**Ветка:** `orpheus-0.3.0-alpha`
**Приоритет:** High

## Цель
Переместить кнопку таймера сна `🌙` в верхнюю шапку плеера (`OrpheusPlayerHeader`), оставить в нижнем доке плеера ровно две кнопки (`Текст | Очередь`), убрать дублирующую кнопку Очереди на статических миксах, не давать экрану засыпать при просмотре клипа, и закрыть подтверждённые баги Player / Queue / Sleep Timer / MusicVideo (`BUG-18`, `BUG-19`, `BUG-20`, `BUG-21`, `BUG-22`, `BUG-23`, `BUG-24`, `BUG-25`, `BUG-26`, `BUG-27`, `BUG-32`).

## Что нужно сделать

1. **Нижний док и верхняя шапка плеера (`base/app/src/main/java/com/music/spotui/ui/screens/PlayerScreen.kt`):**
   - `OrpheusUtilityDock` (~L1775–1892): убрать 3-ю секцию таймера сна (`🌙`) и лишние параметры `sleepLabel`, `onSleepClick`. Оставить ровно 2 равные секции `[Текст | Очередь]`.
   - `OrpheusPlayerHeader` (~L557, L985–1100): добавить `sleepLabel: String? = null` и `onSleepClick: () -> Unit = {}`. Справа (рядом с `HeaderIconButton` для `+`) разместить `Row` (`Arrangement.spacedBy(4.dp)`): слева кнопка таймера сна с `Icons.Default.Bedtime` (`enabled = !mediaState.canvasClean`), справа `+`. Если `sleepLabel != null`, рендерить компактную пилюлю с `Bedtime` + `sleepLabel` в коралловом цвете (`OrpheusColors.AccentCoral`), чтобы она аккуратно помещалась рядом с `+` и при `showClipSwitch == true` (ширина ~360dp); если `sleepLabel == null` — стандартный `HeaderIconButton` под стиль `+`. Доступно во всех режимах (обычный, статический микс, живой ИИ DJ).
   - `BUG-18` (L846): передать `isAiDj = aiDjState.active && !aiDjState.isStaticMix` в `OrpheusTransportRow` — для статических миксов возвращается кнопка «Повтор», уходит вторая «Очередь».
   - `BUG-19` (L999): заменить `val isAiDj = aiDjState.active` на `val isAiDj = aiDjState.active && !aiDjState.isStaticMix` в `OrpheusPlayerHeader`.
   - `BUG-20` (L244, L276–284): удалить неиспользуемое состояние `showMenu` и блок `if (showMenu) { PlayerOptionsSheet(...) }` в `PlayerScreen` (`PlayerOptionsSheet` как функцию оставить, если нужна в других местах, либо проверить вызовы).
   - `BUG-21` (L792, L1312–1378): в `OrpheusWaveformScrubber` обернуть `onDrag` и `onRelease` через `rememberUpdatedState` и добавить параметр `enabled: Boolean = true`, передавая `enabled` в оба `pointerInput(enabled)` с ранним `if (!enabled) return@pointerInput`. В `PlayerScreen.kt` передавать `enabled = !mediaState.canvasClean`.

2. **Экран не засыпает при проигрывании клипа (`base/app/src/main/java/com/music/spotui/ui/components/MusicVideo.kt`):**
   - В `VideoSurface` (L119–167): считать `val playing = Graph.currentSongState.playingState.value` и `val keepAwake = active && mine && !pip && playing`.
   - В `AndroidView(..., update = { it.keepScreenOn = keepAwake })` обновлять флаг на живой `TextureView`, а в `DisposableEffect.onDispose` обязательно сбрасывать `v?.keepScreenOn = false`. Это покрывает и портретный `PortraitClipOverlay`, и полноэкранный `VideoFullscreen` без конфликтов с `MainActivity` (`FLAG_KEEP_SCREEN_ON`) и `LyricsScreen`.

3. **Очередь и Таймер сна (`QueueScreen.kt`, `SongPlayer.kt`):**
   - `BUG-22` (`QueueScreen.kt:972–1001`): в `OrpheusQueueBottomControls` читать `SongPlayer.getDuration().coerceAtLeast(0L)` прямо внутри `onRelease` (вместе с `rememberUpdatedState` в `OrpheusWaveformScrubber`).
   - `BUG-23` (`QueueScreen.kt:549–568, 869–896`): в `SwipeLeftToRemoveQueueRow` обернуть `onRemove` в `val currentOnRemove by rememberUpdatedState(onRemove)` и вызывать `currentOnRemove()`. Кроме того, в самом `onRemove` определять актуальный индекс по `song` / идентичности элемента перед `removeAt`, чтобы быстрые повторные свайпы не удалили соседний трек и не упали с `IndexOutOfBoundsException`.
   - `BUG-24` (`QueueScreen.kt:552`, `SongPlayer.kt:3415–3423`): вычислять `beforeItem` внутри своего списка (`if (wasQueued) queued.getOrNull(localIdx + 1) else nextUp.getOrNull(localIdx + 1)`) и выполнять `restoreToQueue` внутри `queueMove { ... }`.
   - `BUG-25` (`QueueScreen.kt:433–440`): учитывать `(AiDjSessionManager.isActiveSession() && nextUp.isNotEmpty())` для тоста `Очередь очищена` и оптимистично очищать локальный `nextUp`.
   - `BUG-26` + `BUG-27` (`SongPlayer.kt:2981–3029`): в `startSleepFade()` сохранять успех `val faded = runCatching { api.player.pauseSlowly(SLEEP_FADE_MS) }.onFailure { if (it is CancellationException) throw it }.isSuccess` и вызывать `if (playing) { _sleepEndsAt.value = null; pauseSilently(send = !faded) }`. Дополнительно сверять `_sleepEndsAt` против `SystemClock.elapsedRealtime()` (если `sleepRunnable`/`sleepFadeRunnable` сработал позже или проснулся телефон — корректировать остаток или немедленно ставить паузу).

4. **Контроллер видеоклипов (`MusicVideoController.kt`):**
   - `BUG-32` (L195–211, L633–634): сохранять одноразовый `firstFrameListener` в поле и снимать его при `stop()` и перед повторным `start()`; учитывать `!LocalPlayer.active.value` при вычислении `withSound` чтобы не тянуть аудиопоток Ютуба зря в локальном режиме.

## Критерии приёмки
- [ ] Нижний док плеера содержит только 2 кнопки (`Текст`, `Очередь`), таймер сна перенесён в шапку рядом с `+`.
- [ ] Статические миксы не дублируют кнопку «Очередь» и не подписываются как `ИИ DJ · AI`.
- [ ] При проигрывании клипа `VideoSurface` держит `keepScreenOn = true` и сбрасывает на паузе/уходе.
- [ ] Исправлены `BUG-18..27` и `BUG-32`, добавлены/обновлены юнит-тесты в `:app`, `./gradlew :app:testDebugUnitTest` зелёный.
- [ ] Сделан чистый коммит `fix(v0.3.5-t01): ...`.
