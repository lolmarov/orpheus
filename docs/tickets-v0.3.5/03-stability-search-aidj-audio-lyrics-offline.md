# Тикет 03: Стабильность, краши, потокобезопасность, Поиск, ИИ DJ, Аудио, Тексты и Офлайн

**Status:** pending
**Ветка:** `orpheus-0.3.0-alpha`
**Приоритет:** Critical

## Цель
Устранить все оставшиеся подтверждённые Critical, Medium и Low баги ядра (`BUG-28..31`, `BUG-33..41`, `BUG-43..50`), исключив краши при скролле/свайпе/выходе/диплинках, гонки потоков и проглатывание отмен корутин.

## Что нужно сделать

1. **ИИ DJ (`base/app/src/main/java/com/music/spotui/ai/AiDjSessionManager.kt`):**
   - `BUG-28` (L262–290, L359–379, L686–743): защитить `ensureAndAdvanceAtEnd()` мьютексом `opMutex` и обернуть все три блока со `shifting = true` в `try { ... } finally { withContext(NonCancellable + mainDispatcher) { if (epoch == sessionEpoch) mutableState.value = mutableState.value.copy(shifting = false) } }`.
   - `BUG-29` (L817–822, L892–896): диспатчить `Toast` в `AndroidAiDjPlaybackBridge.showMessage` на Main `Handler`; поправить `hasUpcomingTrack()` на `cur.currentIndex + 1 in cur.entries.indices || (!cur.isStaticMix && !cur.shifting)`.

2. **Аудио-волна и Эквалайзер (`WaveformEnvelopeStore.kt`, `EqualizerProcessor.kt`, `YtmAudioResolver.kt`):**
   - `WaveformEnvelopeStore.kt` (`BUG-30`, `BUG-31`, L67, L200–351): обновлять `revision++` строго на Main-потоке; сделать `estFrames` `var` и пересчитывать при `INFO_OUTPUT_FORMAT_CHANGED`; аккуратно проверять `currentEncoding` и вызывать `currentCoroutineContext().ensureActive()` + ограничить число итераций без прогресса в `while (!outputDone)`.
   - `EqualizerProcessor.kt` (`BUG-33`, L172–312): фильтровать `!isFinite()` у float PCM сэмплов в `readSample()` и `writeSample()` (заменять на `0f`).
   - `YtmAudioResolver.kt` (`BUG-50`, L51, L93–116): заменить безграничный `inFlightLocks` на фиксированный пул полосатых локов `Array(32) { Any() }` (по `(cleanId.hashCode() and 0x7fffffff) % 32`).

3. **Поиск, ИИ-клиент, Аккаунты и Диплинки (`SearchViewModel.kt`, `LlmClient.kt`, `SessionActions.kt`, `App.kt`):**
   - `SearchViewModel.kt` (`BUG-34`, L195–236): пробрасывать `CancellationException` в `runCatching` у `dualSuggestionsJob` и `dualSearchJob`.
   - `LlmClient.kt` (`BUG-48`, L114–203): пробрасывать `CancellationException` в `fetchModels()` и `chatCompletionJson()`.
   - `SessionActions.kt` (`BUG-35`, L62–101): в `leaveAccount()` также вызывать `DualHomeRepository.invalidate()`, `AiDjSessionManager.deactivate()`, `OfflineSwitchController.clearSession()` и очистку кэшей `SearchViewModel`.
   - `App.kt` (`BUG-36`, L104–115): заменить `uri.split(':')[1]` на `uri.split(':').getOrNull(1)` и проверять `id.isNotBlank()`.

4. **Тексты песен и HTML-декодер (`LyricsViewModel.kt`, `HumanLyricsTranslate.kt`):**
   - `LyricsViewModel.kt` (`BUG-37`, `BUG-38`, L164–269): хранить и отменять `earlyJob`/`fetchJob` в `load()` и `finally`; перенести чтение дискового кэша `readCachedTrackTranslation` на `Dispatchers.IO`; проверять уже загруженный `cur.lyrics.translationsFor(targetLang)` до раннего выхода по `DataSaver.active`; добавить идентификатор активного провайдера/модели ИИ в `configKey`.
   - `HumanLyricsTranslate.kt` (`BUG-39`, L607–633): перенести `.replace("&amp;", "&")` в самый конец `decodeHtmlEntities()`.

5. **Кросс-сервисы, Переходы, Офлайн и Сеть (`DualCatalogService.kt`, `OfflineStore.kt`, `CrossServiceFeatures.kt`, `YtmPlayback.kt`, `OfflineSwitchController.kt`, `OfflineDownloader.kt`):**
   - `DualCatalogService.kt` (`BUG-40`, L383–399): корректно снимать как `"ytmusic:track:"`, так и `"ytmusic:video:"` в `trackIdOf()`.
   - `OfflineStore.kt` + `CrossServiceFeatures.kt` (`BUG-41`, L198, L240): добавить потокобезопасный `OfflineStore.snapshotTracks(): List<OfflineTrack>` под `synchronized(lock)` и использовать его в `startCombinedLikedMix()`.
   - `YtmPlayback.kt` (`BUG-43`, L206–240): добавить ветку `MediaKind.TRACK` для Spotify (`playDualTrack`) и снимать возможный префикс `ytmusic:album:`/`ytmusic:playlist:` перед сборкой маршрута.
   - `OfflineSwitchController.kt` (`BUG-44`, L61, L152–155, L611–623): передавать `shuffle = false` в `startHybridSliceAt()` (раз уж `hybridTracks` уже перемешан), добавить ограничение размера `contextTracksMap` (например, LRU до 64 записей) и `clearSession()`.
   - `OfflineDownloader.kt` (`BUG-45`, L253–262, L341, L447–457): не читать/не мутировать Compose `SnapshotStateMap` вне Main (`pauseOnNetworkLoss`, `removeAll`), очищать `OfflineStore.status`/`notAnswering`/`requests` на Main и писать `OfflineStatus.Queued` только если трек ещё не перешёл в `Downloading`/`Done`.

6. **Расширения, HTTP-клиент Spotify и MediaDataSource (`Extensions.kt`, `Gql.kt`, `MediaDataSource.kt`):**
   - `Extensions.kt` (`BUG-46`, L152, L175, L223, L399–410): обновлять `providedState.value` через `main.post`, запускать коллектор `guard.state` в общем `scope`, синхронизировать `uninstall(id)` под `startLocks.getOrPut(id) { Any() }`.
   - `Gql.kt` (`BUG-47`, L98–118, L208–239): защитить `deviceId`/`client` через `@Volatile`/`lock`, использовать `executeCancellable()` для `GET`/`HEAD` в `sendRaw()`, заменить `.toMediaType()` на `toMediaTypeOrNull() ?: JSON_TYPE.toMediaType()`.
   - `MediaDataSource.kt` (`BUG-49`, L56–60): вызывать `closeResponse()` до `return` в ветке HTTP 416 при точном EOF.

## Критерии приёмки
- [ ] Закрыты все перечисленные баги (`BUG-28..31`, `BUG-33..41`, `BUG-43..50`), написаны юнит-тесты на критические исправления (`SearchViewModel`, `AiDjSessionManager`, `CrossServiceFeatures`, `DualCatalogService`, `HumanLyricsTranslate`, `App` / URI-парсер и др.).
- [ ] `./gradlew :api-spotify:test :extensions:test :app:testDebugUnitTest` полностью зелёные.
- [ ] Сделан чистый коммит `fix(v0.3.5-t03): ...`.
