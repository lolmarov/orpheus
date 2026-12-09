# 02: Настоящая Адаптивная волна 96 + профили Эквалайзера по устройствам + Выравнивание громкости

**What to build:** Починить искажённую / инвертированную «Адаптивную волну 96» и добавить два ключевых аудио-улучшения из аудита:
1. Сейчас `PlayerScreen` передаёт в `WaveformEnvelopeStore` логический URI (`ytmusic:track:...` / `spotify:track:...`) вместо реального аудиопотока из `LocalPlayer`. Из-за этого YTM всегда падает в рандомную синусоиду `deterministicFallback`, а Spotify декодирует только 30-секундное превью и растягивает его на весь 4-минутный трек — поэтому громкие и тихие части на волне не совпадают с музыкой.
2. Профили Эквалайзера по устройствам (`AudioDeviceCallback`: динамик телефона, конкретные Bluetooth-наушники вроде `realme Buds Air8`, проводной/USB-ЦАП).
3. Переключатель «Выравнивание громкости» (`KEY_LOUDNESS_NORM`) между YTM-клипами и Spotify/FLAC.

**Blocked by:** Тикет 01

**Status:** pending

## Concrete changes
1. `LocalPlayer.kt`, `PlayerScreen.kt`, `WaveformEnvelopeStore.kt`:
   - Экспонировать в `LocalPlayer` актуальный `currentPlaybackUri: State<Uri?>` (плюс проверка оффлайн-файла в `OfflineStore`).
   - Передавать реальный URI в `WaveformEnvelopeStore.rememberEnvelope(...)`.
   - Повысить `WaveformEnvelopeStore.MAGIC` до `0x57463937` (`"WF97"`), чтобы сбросить старые битые кеши на телефоне.
   - Убрать `fetchSpotifyPreviewUrl` (растяжение 30-сек превью) и заменить `deterministicFallback` на ровный спокойный профиль загрузки (`0.26f..0.34f`), а при наличии `AutoMix.analysis`, оффлайн-файла или локального/HTTP потока (`TrackDecoder` / `decodeRemoteAudioToEnvelope`) строить реальную кривую громкости полного трека по 96 корзинам (проверив монотонность: громче dB = выше столбик).
2. `EqualizerPref.kt`, `EqualizerScreen.kt`, `SystemEqBridge.kt`, `SettingsPref.kt`, `EqualizerProcessor.kt`, `SettingsScreen.kt`:
   - Добавить определение активного аудиоустройства (`AudioManager` + `AudioDeviceCallback`), сохранение отдельных профилей EQ на устройство в `EqualizerPref` и чип активного устройства в `EqualizerScreen`.
   - Добавить `KEY_LOUDNESS_NORM` в `SettingsPref` + тумблер в `Настройки → Воспроизведение и аудио`, применяемый через `SystemEqBridge` / `EqualizerProcessor`.

## Acceptance criteria
- [ ] `WaveformEnvelopeStore` декодирует полный реальный трек (без 30-сек превью-растяжки и псевдослучайной синусоиды), а столбики строго пропорциональны реальной громкости.
- [ ] Эквалайзер автоматически сохраняет и применяет отдельный пресет при смене устройства вывода (Bluetooth-модель / провод / динамик).
- [ ] В `Настройки → Воспроизведение и аудио` работает переключатель «Выравнивание громкости».
- [ ] Проходят тесты `:app:testDebugUnitTest` (тесты монотонности волны, сброса старой версии кеша `WF97`, per-device EQ, настройки громкости).
