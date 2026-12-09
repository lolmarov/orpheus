# 01: Фикс чёрного экрана и рассинхрона клипов при сворачивании + реальное число лайкнутых треков YTM

**What to build:** Устранить две критические проблемы воспроизведения и библиотеки:
1. При сворачивании и повторном разворачивании полноэкранного плеера видео-поверхность (`TextureView`) в `MusicVideoController` / `MusicVideo.kt` / `PlayerMediaSession` нередко остаётся чёрной до перемотки или ожидания следующего сегмента, а сам клип после загрузки подтормаживает относительно аудио или стартует с задержкой.
2. В «Любимые треки · YT Music» всегда отображается «100 треков» из-за английской регулярки `YtmParse.COUNT`, отсутствия пагинации в `YtmLibrary.likedCount()` и жёсткого лимита `lib.likedTracks(0, 100)` в `ContextScreen.kt`.

**Blocked by:** —

**Status:** pending

## Concrete changes
1. `MusicVideoController.kt`, `MusicVideo.kt`, `PlayerMediaSession.kt`:
   - В `attachSurface(player, view)`: если `view.isAvailable` уже `true`, сразу вызывать `onSurfaceTextureAvailable(view)`.
   - В `onSurfaceTextureAvailable` / `handleSurfaceAvailable` / `start`: использовать `SeekParameters.EXACT` и при привязке к активному клипу немедленно делать точный keyframe seek к `(SongPlayer.getCurrentPosition() - outputLagMs()).coerceAtLeast(0)` и синхронизировать `playWhenReady`, чтобы кадр рисовался без ожидания следующего I-frame.
   - В `sync()`: снизить порог жёсткого ресинка без звука с `2_500 мс` до `450 мс` (cooldown `800 мс`), по достижении `STATE_READY` сразу подгонять при `abs(drift) > 150 мс`.
2. `YtmParse.kt`, `YtmLibrary.kt`, `ContextScreen.kt`:
   - Расширить `YtmParse.COUNT` на русские формы (`трек`, `трека`, `треков`, `композиц...`, `пес...`) и неразрывные пробелы.
   - В `YtmLibrary.likedCount()` при отсутствии числа в шапке догружать страницы `songs(LIKED_MUSIC, 2000)` вместо возврата размера 1-й страницы.
   - В `ContextScreen.kt` (`type == "liked-ytm"`) загружать все страницы любимых треков через `lib.likedTracks(offset, 100)` до конца (или лимита `2000`) и показывать реальное общее количество.

## Acceptance criteria
- [ ] Сворачивание/разворачивание плеера с активным клипом мгновенно перепривязывает `TextureView` и отрисовывает актуальный кадр без чёрного экрана.
- [ ] Рассинхрон клипа и музыки исправляется с точностью `SeekParameters.EXACT` и порогом `450 мс`.
- [ ] «Любимые треки · YT Music» загружают свыше 100 треков и отображают реальное число композиций (в т.ч. на русском интерфейсе YTM).
- [ ] Проходят тесты `:api-ytmusic:test` и `:app:testDebugUnitTest` (добавлены тесты на `YtmParse.countOf`/`likedCount` на русском и на `PlayerMediaSession` surface-reopen/sync).
