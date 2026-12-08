# 05: Единый Эквалайзер во всех режимах (Spotify + YTM + Хаб) и обновлённые Переходы

**What to build:** Починить единый Эквалайзер (поддержка 24/32-bit PCM в `EqualizerProcessor` + системный 10-полосный `DynamicsProcessing` для нативного Spotify WebView), переработать сломанный UI экрана «Переходы» и обеспечить работу плавных переходов во всех режимах (Spotify, YTM и смешанная очередь Хаба).

**Blocked by:** None (sequential after 04 in orchestration)

**Status:** ready-for-agent

## Acceptance criteria
- [ ] `EqualizerProcessor` (и аудиоцепочка `LocalPlayer`) поддерживает `C.ENCODING_PCM_24BIT`, `C.ENCODING_PCM_24BIT_BIG_ENDIAN` и `C.ENCODING_PCM_32BIT` в дополнение к 16-bit/Float PCM — эквалайзер работает на треках YouTube Music, 24-bit FLAC расширений (Monochrome/Tidal) и офлайн-файлах.
- [ ] Реализован системный контроллер Android 9+ (`minSdk 29`) `DynamicsProcessing` (10 полос + preamp, синхронизированный с единым `EqualizerPref`), который включается при активном нативном воспроизведении Spotify WebView (`!LocalPlayer.active.value`) и отключается при переходе на `LocalPlayer` (без двойной обработки). В настройках остаётся один единый Эквалайзер для всех режимов.
- [ ] Экран `Переходы` переработан с логичной вертикальной компоновкой режимов (`Выкл.`, `Плавный переход`, `AutoMix`) без горизонтального выталкивания кнопок, с понятным описанием и слайдером секунд (1–12 с).
- [ ] Плавные переходы работают во всех 3 режимах: bridge-затухание на нативном Spotify, `LocalPlayer` crossfade/AutoMix на YTM/расширениях/загрузках, и плавный стыковой fade-переход при смене `Spotify ↔ YTM` внутри смешанной очереди Хаба.
- [ ] Написаны и проходят юнит-тесты в `:app:testDebugUnitTest` (`EqualizerProcessorTest` и др., проверено Gradle).
