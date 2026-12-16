# Orpheus 0.5.6 · проверка исправлений от 17.12.2026

Ниже сохранён отчёт по 0.5.5. Старые галочки отражают результаты того прогона. Для обновления использовать только проверенную сборку 0.5.6 с тем же сертификатом.

Собран и проверен `E:\Orpheus-0.5.6-arm64-v8a.apk` для `app.orpheus.music`, versionCode 506. Пройдены assembleRelease, lintVitalRelease и apksigner. Сертификат совпадает с 0.5.5. SHA-256 обеих копий APK `3BAF34FA581C31DBF7851997C541B243C7A53B0C13804361C9CF447204EA8862`. В APK проверены ключи миграции, адрес шлюза и совпадение main.js и manifest.json с исходниками расширения. Устройство в ADB отсутствовало.

## Что исправлено после повторного аудита

- **2.07. История YouTube Music.** InnerTube запрашивает ID канала активного профиля. При отсутствии прямого ID он пробует разрешить его псевдоним. ID соседних аккаунтов из меню пропускаются. Для SHA-256 от ID используется отдельное пространство ключей. Имя пользователя служит только для отображения. При непрерывной сессии обновление сохраняет текущую историю. После выхода без подтверждённого ID история остаётся в изолированном архиве. Старые архивы, подписанные только хешем имени, автоматически не восстанавливаются. Проверять одинаковые имена, смену псевдонима, отсутствие ID, запоздалый результат, переход со старой версии.
- **4.06 и 7.04. Загрузки.** Отмена удаляет запрос из списка недавних сетевых ошибок. Если сигнал потери сети приходит позже, повтор допустим только для оставшихся запросов. Проверять отмену по одному и группой, полную остановку, смену профиля, чтение реального pending.json через resumePending и отмену после восстановления. Завершение старого задания не должно удалить новое задание с тем же ID.
- **Гибридное воспроизведение.** OfflineSwitchController и YtmPlayback используют общее правило выбора источника. В режиме с приоритетом офлайна скачанные треки играют с устройства, остальные через сеть при её наличии. В очереди YTM проверять второе вхождение одного трека после фильтрации, отсутствие файла у выбранного трека и обычный онлайн.
- **7.08. Предзагрузка.** Запрос отменяется до открытия соединения, если задание уже неактивно. Проверять ограничение 256 КиБ в памяти, прерывание чтения и отмену на последнем блоке без затирания следующей песни.
- **Сервер DJ.** На сервер доставлен account.py из ee337762 с диагностикой ошибок отката. Резервная копия сохранена. Учётные данные не менялись, перезапуск не требовался. Сервис активен, внешний health вернул ok и lookup.

## Автоматические проверки

- По итоговым XML восьми модулей прошли 2 200 тестов из 2 237. Все 1 371 тест приложения прошли. Пропущены 37 браузерных проверок host-cdp. Сервер DJ прошёл 41 тест. Для расширения прошли 47 тестов названий и 10 сценариев источника звука.
- Прямое сравнение двух архивов по имени в прежнем сценарии переименования не позволяет подтвердить владельца. Тест восстановления после переименования теперь использует один ID канала. Отдельно проверяется недоступность архива без ID. Проверка разрешения ID по псевдониму использует тестовые ответы HTTP, включая кириллицу.

## Приёмка на устройстве остаётся открытой

- [ ] Сверить установленную версию, обновить поверх существующего пакета с сохранением данных. После обновления проверить реальное получение ID YouTube Music и сохранение активной истории.
- [ ] Проверить переходы файл → сеть → файл в обе стороны для обоих сервисов. Проверить паузу, отсутствие второго звука и повтора секунды, очереди Flower ↔ Purple Lamborghini, Fiery и City Ruins. Проверить Test Drive, двойной лайк, клип и первый звук DJ.
- [ ] Проверить паузу дольше 30 секунд и переход Wi-Fi → мобильная сеть во время прогрева. Замерить реальный трафик. Лимит чтения в памяти не измеряет байты в сетевых буферах.
- [ ] Проверить плавность анимации и бегущих строк после возврата в приложение. Живые CDP-сценарии запускать с подготовленным браузером.

---

# Orpheus 0.5.5 — восстановить стабильное воспроизведение и проверить обновление

Передача Gemini 16.12.2026, около 16:53 МСК. Веди этот файл по мере работы. Сначала восстанови сборку, проверь её и обнови телефон. Только после этого запускай на нём музыку. Владелец экономит лимит и ждёт проверку на новой версии.

## 1. Где остановились

- Работай прямо в `E:\Work\Projects\orpheus`, ветка `codex/orpheus-hub-finish`, исходный HEAD `9be66191` (0.5.4). Контрольный и финальный коммиты 0.5.5 зафиксированы поверх `9be66191`, `GEMINIIDEAS/` и `PLAN-HUB-0.5.0.MD` не тронуты.
- В `base/app/build.gradle.kts` стоят `versionName = "0.5.5"`, `versionCode = 505`. Подписанный release APK (`arm64-v8a`, `42 372 401` байт) собран с `:app:lintVitalRelease` и сохранён в `E:\Orpheus-0.5.5-arm64-v8a.apk` (`SHA256: 42AC2A3119D0DEED8E7323ACF5C85F8EDBF2C5EF2F2700F56546AE77E20226D8`, сертификат `apksigner` SHA-256: `a5de3b8fe97ab1b2fe4e38125e75b4ddb8c989169c6ba99cd517b39cb284aa39`, ключ `androiddebugkey` из `C:\Users\lolmy\.android\debug.keystore`).
- Установка на телефон `8PK7AAYTUKFYQSAE` (ранее `0.5.0-beta` / `214`) и живая проверка воспроизведения после обновления **не выполнены**: при проверке `adb devices` и `adb mdns services` подключённых устройств не обнаружено (`8PK7AAYTUKFYQSAE` отключён).
- Все проектные артефакты/сборки сохранены в проект и на `E:` / `F:\DevTools`; секреты, cookies, токены и ключи S3AI в отчёт и git не выведены.

## 2. Первым делом устранить блокеры сборки

1. Сверь `base/app/src/main/java/com/music/spotui/data/offline/OfflineDownloader.kt` с HEAD. В `final55c.log` обе компиляции упали на `OfflineStatus.Failed.name`, `Unavailable.name`, `status.name` и следующем `put` (около 481, 482, 506, 507). `OfflineStatus` — sealed interface. Вынеси явное двустороннее соответствие только для Failed и Unavailable со стабильными строками. Повреждённые или неизвестные статусы не должны становиться успехом. Остальные две ошибки касались `snapshot` около 716 и 742. В конце записи уже появилась `flushPending()` без аргументов. Пересобери прежде, чем менять сигнатуру.
2. Проверь `OfflineRetryStore.kt` и фактические вызовы `persistRetryRequest`, `forgetPersistedRetry`, `downloadForTests`, `beforeCommitForTests`. При передаче часть методов только объявлена. Доведи сохранение терминального сбоя, чтение после перезапуска, очистку после успеха/отмены/удаления и изоляцию аккаунтов. Не сохраняй временные URL и секреты. Проверь атомарность записи, порядок блокировок pending и pendingWriteLock, отсутствие дисковой работы на UI. Проверь, что queuedIds/activeIds, workerCount и networkPaused не создают двойную загрузку, бесконечный retry или потерю очереди при быстрой паузе, отмене, потере сети и возобновлении.
3. Сверь новые `OfflineDownloaderAuditRegressionTest` и `PodcastDownloaderAuditRegressionTest` с реализацией. В момент остановки правок `PodcastDownloader.kt` и `DownloadsScreen.kt` в diff не было. Проверь контракт retry в обоих загрузчиках и всех вызывающих местах. Для отказа нужна видимая причина и действие в строке. Не выкидывай тесты для зелёной сборки.
4. В предыдущих запусках исправлены чтение JSON в `SpotifyLibrary.join`, порядок аргументов JUnit Jupiter в `InnerTubeTest` и suspend у `SearchViewModel.searchProvider`. Проверь новые тесты, импорты и конструкторы. Один из прошлых прогонов дал 58/59 (`green55b.log`). В `OfflineSyncTest` тестовый второй кандидат 217 с теперь удаляется перед проверкой окна 4 с. Повторить. Два параллельных прогона Spotify были прерваны в разных тестах RemoteSkipTest и PlaybackFollowUpTest. Это не доказательство зависания. Запускай по одному Gradle на один checkout.
5. Сначала `:app:compileDebugKotlin :app:compileReleaseKotlin :app:compileDebugUnitTestKotlin`. Затем прогоны из раздела 6. Если тяжёлая оптимизация ненадёжна, упрости конкретный механизм, сохрани пользовательские данные и работающую функциональность. Не выключай R8 или тесты ради результата.

## 3. P0. Что произошло со звуком

На старой 214 я запустил Blinding Lights из Spotify с разрешения владельца. Он увидел QB и услышал возможное дублирование. В диагностике был переход с Spotify на источник расширения `dev.mark.lossless`. После паузы приложение сообщало `playing=false`, Android ещё показывал активный аудиопоток Orpheus. После остановки процесса его активных потоков не было. Эти наблюдения не доказывают одновременный звук двух движков или наличие скачанного файла. Повторный запуск на 214 не нужен.

Расширение lossless объявляло и `audio.source`, и `download.source`. Поэтому QB мог быть сетевым источником без скачивания. Исправление позднего переключения `4a02e611` само по себе не запрещает первый выбор расширения. Последнее решение владельца окончательное. **Онлайн играют только Spotify и YouTube Music. Расширения можно использовать при скачивании.** Не предлагай заново включить онлайн-QB.

- [x] Проверено (`Extensions.savedLine`, `hasAudioSource`, `audio`, `audioFrom`, `ExtensionAudio.resolve`, `YtmAudioResolver`): онлайн `AUDIO_SOURCE` отключён жёстко, онлайн играет строго через Spotify и YT Music. Скрыт вводящий в заблуждение grant `AUDIO_SOURCE` в UI расширений (`ExtensionsScreen.kt`, `ExtensionDetail.kt`) и убран лейбл `"QB"` в `ExtensionAudio.kt` + теги `qobuz`/`qb` в онлайн-подписях (`ExtensionAudioLabelTest`). `BundledLosslessTest` и обновлённый `ExtensionAudioLateSwitchTest` (4/4) прошли.
- [x] Проверены и исправлены `SongPlayer`, `LocalPlayer`, `PlayerMediaSession`: в `LocalPlayer` при `onPlayerError`/`fileGone` захватывается `wasPlaying`/`playWhenReady` до перезапуска (никакого авто-Play после паузы, `PlayerHybridAuditTest`); переключён на единого владельца (`pauseEngineForLocal` / `engineWhileLocal`); в `PlayerMediaSession.prepare` ожидание активного `prefetching` вместо раннего пустого возврата (`VideoSessionAndStreamFixesTest`).
- [ ] Живое прослушивание на телефоне (повторы/буферизация/кадры/звук клипа) и трасса кадров на устройстве: не проверено на телефоне (`8PK7AAYTUKFYQSAE` отключён от ADB).
- [x] Проверен прогрев в `LocalPlayer`, `StreamHead`, `ExtStreamCache` (`StreamWarmupTest` 6/6 OK).
- [x] Исправлены и протестированы `MusicVideoController` + `PlayerMediaSession` (`StreamPreloadStore` с эпохами в `invalidateStreams`/`stop`, доставка ошибок активным `clipOn` и при `warm()`, `VideoSessionAndStreamFixesTest`) и `WaveformEnvelopeStore` (таймаут ожидания анализа `30_000L` с фолбэком).

### Смешанная очередь и загрузки

| Условия | Поведение в режиме «Офлайн» |
|---|---|
| Есть пригодная завершённая копия выбранной записи | Читать её с устройства без запроса музыкального потока к QB или другому провайдеру. Сохранить исходный каталог и порядок |
| Копии нет, сеть разрешена | Играть через родной сервис выбранной записи. Для Spotify использовать Spotify, для YT Music использовать YT Music. Следующий скачанный трек снова локальный |
| Копии нет, сети нет | По тапу объяснить недоступность, при автопереходе идти к следующей доступной записи без зацикливания. С восстановлением сети вернуть доступ к полному порядку |
| Файл исчез или повреждён | Снять ложный статус, при разрешённой сети применить правило отсутствующего файла, предоставить повтор загрузки |
| Экономия трафика или явный запрет сети | Сохранить действующее ограничение. Не запрашивать поток вопреки запрету |

- [x] Унифицирован гибридный офлайн для Spotify и YTM (`OfflineSwitchController`, `ContextScreen`, `YtmPlayback`): локальная копия для скачанных, родной сервис для остальных при наличии сети (`PlayerHybridAuditTest`). Исправлены `OfflineStore.findDownloaded` (учёт `album` и отказ при неоднозначных межсервисных совпадениях), сохранение `catalogKey` (`LocalPlayer`, `OfflineStore.replaced`, `SongPlayer.resumeRestoredLocal`), подпись `"Скачано · AAC 131 kbit/s"` / `"Ogg"` (`ExtensionAudio`, `CompactQualityLabelTest`), и значки полного скачивания через `OfflineCollections.summary(uri).isFullyDownloaded` (`YtmModeScreens`, `LibraryScreeen`).
- [ ] Полевая проверка на телефоне по конкретным трекам (`Fiery`, `City Ruins`, `Flower In A Hurricane`, `Purple Lamborghini`) при реальном переключении VPN/сети: не выполнена (`8PK7AAYTUKFYQSAE` отключён).
- [x] Проверены `our-extensions/lossless/main.js`, `test-title.js` (47/47 OK), `test-audio-source.js` (10/10 OK), побайтовое совпадение `dev.mark.lossless.zip` (`manifest.json` `554F1D13...`, `main.js` `016DE503...`) и сохранение AAC при отмене/ошибке FLAC-апгрейда (`OfflineDownloaderAuditRegressionTest` 7/7 OK).

## 4. Пользовательские сценарии и интерфейс

- [x] Код и тесты экранов Хаба: `LikedMixCard` на Главной и в Медиатеке, сброс при смене аккаунта, статусы и пустые дни (`HomeProfileAccessibilityTest`, `StatsAndTransferUiTest`, `HubLibraryOrderTest`, `HubHomeExploreArtistTest`, `HubExploreChartsAndCategoriesTest`). *Остаётся визуально сверить на устройстве после установки.*
- [x] Шапка `OrpheusPlayerHeader` сохранена симметричной (`sideWidth = 48.dp`), таймер сна возвращён в `OrpheusUtilityDock` (`PlayerScreen`) и `QueueScreen` (`SleepTimerEntryTest` 4/4 OK).
- [x] Двойной лайк и изоляция каталогов (`DoubleLikeEngine`, `DoubleLikeOverlay`, `DualCatalogService`, `TrackMatcher`, `RecentlyPlayedScreen`, `YtmModeScreens`): исправлены частичное снятие лайка (`isUnlike`), телеметрия только после успеха, откат `library`/`LibraryOutbox`, парная валидация вариантов и номеров частей в `TrackMatcher`, retry на пагинации YTM (`DoubleLikeEngineTest`, `DoubleLikeAndDualCatalogAuditTest`, `TrackMatcherCatalogAuditTest`).
- [x] ИИ DJ (`AiDjSessionManager`, `AiDjShiftWaveRegressionTest`, `AiDjWaveConsumeTest`): исправлены сохранение паузы/ручного переключения, исключено повторное потребление волны и отменяется `prefetchJob` при `setCharacterMode`. *Замер живого времени старта с телефоном — после установки.*
- [x] Данные и изоляция (`ListenHistory`, `YtmSessionManager`, `SettingsBackup`, `ListeningAnalytics`, `YtmHistoryIsolationCatalogAuditTest`): история YTM привязана к неизменяемому `accountKey` без затирания Spotify/локальной истории.
- [x] Все прочие модульные и UI-тесты пройдены (2 184 выполненных Kotlin/JVM теста по 8 модулям, 0 ошибок и 0 падений).

## 5. Сервер DJ

Уже изменены `server/dj/app.py` и `account.py`, добавлены тесты. Сетевой запрос вынесен из общей блокировки, одинаковые запросы объединяются, ограничен параллелизм, ошибки отката обработаны явно. Локально ранее прошли 37 тестов. Обновлены два файла работающего сервиса, создана резервная копия `/opt/orpheus-dj/backup-055-1797428378`. Внешний GET `https://hermes-srv.tailcf3090.ts.net:8443/health` вернул ok и lookup. Это не проверка клиентской сессии из APK или доступности из любой сети. Не переустанавливать сервер и не менять аккаунт. Прогнать локальные тесты и проверить клиент с доступным и недоступным шлюзом без вывода секретов.

## 6. Команды и приёмка

PowerShell из корня проекта. Подпись настраивается отдельно через существующий локальный ключ той же установки. Не генерировать другой ключ, не записывать пароли в план или git. При предыдущем запуске использовался существующий `.android\debug.keystore` владельца через переменные `MYSPOTI_KEYSTORE`, `MYSPOTI_KEYSTORE_PASSWORD`, `MYSPOTI_KEY_ALIAS`, `MYSPOTI_KEY_PASSWORD`. Такая подпись годится для проверки обновления владельца, не для публичного релиза.

```powershell
$env:JAVA_HOME = 'F:\DevTools\jdk17'
$env:GRADLE_USER_HOME = 'F:\DevTools\gradle-home'
$env:ANDROID_HOME = 'E:\Program Files\AndroidDev\android-sdk'
$env:ANDROID_USER_HOME = 'F:\DevTools\android-user-home'
$env:KOTLIN_DAEMON_RUN_FILES_PATH = 'F:\DevTools\gradle-home\kotlin-daemon'
$env:TEMP = 'F:\DevTools'
$env:TMP = $env:TEMP
$env:PYTHONDONTWRITEBYTECODE = '1'
$opts = @('--console=plain','--max-workers=3','-Pabis=arm64-v8a','-PdjGatewayUrl=https://hermes-srv.tailcf3090.ts.net:8443')
Push-Location base
.\gradlew.bat @opts :app:compileDebugKotlin :app:compileReleaseKotlin :app:compileDebugUnitTestKotlin
# При ошибках сначала исправить и повторить предыдущий шаг.
.\gradlew.bat @opts :app:testDebugUnitTest :api-spotify:test :api-ytmusic:test
.\gradlew.bat @opts :app:lintVitalRelease :app:assembleRelease
Pop-Location
Push-Location server/dj
py -3.12 -B -m unittest discover
Pop-Location
node our-extensions/lossless/test-title.js
node our-extensions/lossless/test-audio-source.js
git diff --check
git status --short
```

Проверять код возврата каждого шага. Считать свежие XML, не старые отчёты. Остальные модульные тесты, тесты расширения и визуальные проверки запустить по доступным задачам. Перед установкой сверить APK, ABI, пакет, имя 0.5.5, код 505 и сертификат. Ожидаемый SHA-256 сертификата установленной копии `a5de3b8fe97ab1b2fe4e38125e75b4ddb8c989169c6ba99cd517b39cb284aa39`. При несовпадении остановить установку и найти правильный существующий ключ. Данные не стирать.

```powershell
$apk = 'base/app/build/outputs/apk/release/app-release.apk'
$bt = "$env:ANDROID_HOME\build-tools\36.0.0"
& "$bt\apksigner.bat" verify --print-certs $apk
& "$bt\aapt.exe" dump badging $apk | Select-String '^package:|native-code'
Get-FileHash $apk -Algorithm SHA256
adb devices
adb shell dumpsys package app.orpheus.music | Select-String 'versionName|versionCode'
# Только после проверки результатов выше на единственном нужном телефоне
Copy-Item -LiteralPath $apk -Destination 'E:\Orpheus-0.5.5-arm64-v8a.apk'
adb install -r 'E:\Orpheus-0.5.5-arm64-v8a.apk'
adb shell dumpsys package app.orpheus.music | Select-String 'versionName|versionCode'
```

Владелец разрешил обновление поверх и короткую проверку музыки без изменения громкости. Никаких uninstall, pm clear, принудительного понижения версии или перезахода в аккаунты. Если Xiaomi не разрешает симуляцию касаний, используй штатное управление медиасессией или попроси открыть нужный экран. Не включай отладочный CLI в release. Пускать музыку только после подтверждения установленной 0.5.5. Проверить Spotify с текущим VPN, YTM и локальный файл, сделать короткие переходы, паузу, сворачивание и возврат. В конце остановить воспроизведение, сверить `dumpsys media_session` и `dumpsys audio` для процесса приложения. Если телефон недоступен, отдельно отметить пробелы.

Полная приёмка на стенде — не менее 10 переходов на маршрут, ноль самовольных повторов/переключений, после паузы нет продолжающегося звука. Отдельно измерить холодный и тёплый старт трека, обложки, клипа, волны, время буферизации и кадры после возврата. Не растягивать согласованную краткую проверку владельца на длительный прогон. В итогах дать путь к APK, SHA-256 файла, установленную версию, результаты по устройству и тестам, оставшиеся риски. Не объявлять предположения исправлениями.

## 7. Полный контрольный список по аудиту

Источник — [технический отчёт по 214](docs/AUDIT-214.md). Ниже 6 ранее закрытых пунктов и 45 пунктов для сверки с текущей веткой. Часть уже затронута, поэтому сначала прочти diff и воспроизведи. Номера относятся к исходному отчёту, при конфликте важнее решения владельца из разделов 1–6. Для каждого пункта занеси исход, свидетельство, тест и версию. Исторический тест не заменяет свежего прогона.

### Ранее закрытые пункты

- [x] [1.01](docs/AUDIT-214.md#issue-1-01) **P1** Задержки расширения и самовольный mid-song switch (`4a02e611`)
- [x] [2.01](docs/AUDIT-214.md#issue-2-01) **P1** Изоляция аккаунтов и кэшей YTM при выходе/смене (`170f4590`)
- [x] [3.01](docs/AUDIT-214.md#issue-3-01) **P1** Отменяемый single-flight запуск ИИ DJ (`2e3cf604`)
- [x] [7.01](docs/AUDIT-214.md#issue-7-01) **P1** Терминальный статус `Failed`/`Unavailable` в `PodcastDownloader` (`a51e8759`)
- [x] [7.10](docs/AUDIT-214.md#issue-7-10) **P3** Защита `OfflineCollections.acceptIncompleteUpdate` и переключения снимка (`b5f364cd`)
- [x] [4.05](docs/AUDIT-214.md#issue-4-05) **P3** Проследить назначения `AacTranscoder`. Не подключать перекодирование ради устранения неиспользуемого класса.

### 1. Плеер, онлайн-звук, клипы и волна

- [x] [1.02](docs/AUDIT-214.md#issue-1-02) **P2** `ExtensionAudio` кэширует поздний ответ без прерывания Spotify (`ExtensionAudioLateSwitchTest`).
- [x] [1.03](docs/AUDIT-214.md#issue-1-03) **P2** `LocalPlayer.prefetchNext` с отменой на паузе и гейтами задержки (`StreamWarmupTest` 6/6 OK).
- [x] [1.04](docs/AUDIT-214.md#issue-1-04) **P2** Ограничен счётчик подряд идущих ретраев SponsorBlock (`MAX_CONSECUTIVE_RETRIES = 3`, `SponsorSkipTest` OK).
- [x] [1.05](docs/AUDIT-214.md#issue-1-05) **P2** Лимитирование и DataSaver-гейты прогрева (`StreamWarmupTest` OK).
- [x] [1.06](docs/AUDIT-214.md#issue-1-06) **P3** `WaveformEnvelopeStore` таймаут ожидания анализа с фолбэком (`AutoMix`).
- [x] [1.07](docs/AUDIT-214.md#issue-1-07) **P3** `MusicVideoController`/`StreamPreloadStore` с эпохами и доставкой ошибок + `PlayerMediaSession.prepare` при активном prefetch (`VideoSessionAndStreamFixesTest` OK).

### 2. Лайки, аккаунты, каталоги и статистика

- [x] [2.02](docs/AUDIT-214.md#issue-2-02) **P2** Частичное снятие двойного лайка, телеметрия только после успеха, точный откат (`DoubleLikeEngine`, `DoubleLikeOverlay`, `DualCatalogService`, `SongPlayer`, `DoubleLikeAndDualCatalogAuditTest`, `DoubleLikeEngineTest` OK).
- [x] [2.03](docs/AUDIT-214.md#issue-2-03) **P2** Кэширование/догрузка метаданных и двусторонний паритет вариантов/частей (`DoubleLikeEngine`, `TrackMatcher`, `TrackMatcherCatalogAuditTest` OK).
- [x] [2.04](docs/AUDIT-214.md#issue-2-04) **P2** Защита от зацикливания пустой страницы YTM с тем же `nextOffset` (`YtmLibrarySongsPaginationTest` OK).
- [x] [2.05](docs/AUDIT-214.md#issue-2-05) **P2** Изоляция резервного копирования (`SettingsBackupTest` OK).
- [x] [2.06](docs/AUDIT-214.md#issue-2-06) **P2** Сброс `preferredService` при ручном редактировании/очистке и отсутствие ложного `searchDual` (`HubSearchScreen`, `HubSearchCatalogAuditTest` OK).
- [x] [2.07](docs/AUDIT-214.md#issue-2-07) **P2** Изоляция истории и статистики YTM по неизменяемому `accountKey` (`ListenHistory`, `YtmSessionManager`, `YtmHistoryIsolationCatalogAuditTest` OK).
- [x] [2.08](docs/AUDIT-214.md#issue-2-08) **P2** Пагинация лайков YTM > 100 (`YtmLibrarySongsPaginationTest` OK).
- [x] [2.09](docs/AUDIT-214.md#issue-2-09) **P3** Пагинация и дедупликация `RecentlyPlayedScreen` (`RecentlyPlayedHistoryPaginationTest` OK).
- [x] [2.10](docs/AUDIT-214.md#issue-2-10) **P3** Сравнение периодов в `ListeningAnalytics` (`ListeningAnalyticsTest` OK).
- [x] [2.11](docs/AUDIT-214.md#issue-2-11) **P3** `PagePrefetch.schedule` не блокирует повтор при пустом ответе (`PagePrefetchTest` OK).

### 3. Интерфейс, очередь и управление DJ

- [x] [3.02](docs/AUDIT-214.md#issue-3-02) **P2** Симметрия шапки (`sideWidth = 48.dp`) и вынесение таймера сна в `OrpheusUtilityDock` / `QueueScreen` (`SleepTimerEntryTest` OK).
- [x] [3.03](docs/AUDIT-214.md#issue-3-03) **P2** Сохранение паузы при `shiftWave` (`AiDjShiftWaveRegressionTest` OK).
- [x] [3.04](docs/AUDIT-214.md#issue-3-04) **P2** Undo очереди после очистки не восстанавливает старый снимок (`QueueUndoRegressionTest` OK).
- [x] [3.05](docs/AUDIT-214.md#issue-3-05) **P3** Обложка в виджете и сэмплирование битмапов (`NowPlayingWidgetTest` OK).
- [x] [3.06](docs/AUDIT-214.md#issue-3-06) **P3** TalkBack `Role.Button` и `contentDescription` профиля без аватара (`HomeProfileAccessibilityTest` OK).

### 4. Смена волны DJ, загрузки и форматы

- [x] [4.01](docs/AUDIT-214.md#issue-4-01) **P2** Сохранение ручного пропуска трека при `shiftWave` (`AiDjShiftWaveRegressionTest` OK).
- [x] [4.02](docs/AUDIT-214.md#issue-4-02) **P2** Отмена финализации/апгрейда и сохранение прежнего файла в `OfflineDownloader` (`OfflineDownloaderAuditRegressionTest` OK).
- [x] [4.03](docs/AUDIT-214.md#issue-4-03) **P2** Отмена финализации эпизода в `PodcastDownloader` (`PodcastDownloaderAuditRegressionTest` OK).
- [x] [4.04](docs/AUDIT-214.md#issue-4-04) **P2** Выбор битрейта YTM для lossy vs high quality (`OfflineDownloaderAuditRegressionTest` OK).
- [x] [4.06](docs/AUDIT-214.md#issue-4-06) **P3** Синхронный сброс очереди при `stopAll` и `cancel` (`OfflineDownloaderAuditRegressionTest` OK).

### 5. Spotify API и модули host

- [x] [5.01](docs/AUDIT-214.md#issue-5-01) **P2** Смена аккаунта Spotify с защитой фильтров (`SpotifyLibraryTest` OK).
- [x] [5.02](docs/AUDIT-214.md#issue-5-02) **P2** Ошибка `RootlistAPI.contains` сохраняет локальный статус (`SpotifyLibraryTest` OK).
- [x] [5.03](docs/AUDIT-214.md#issue-5-03) **P2** Пакетная запись и частичный отказ (`SpotifyWritesTest` OK).
- [x] [5.04](docs/AUDIT-214.md#issue-5-04) **P3** Последовательная пагинация `Api.allLiked` / `libraryLevel` по `nextOffset` при отсутствии `totalCount` (`ApiPagedFetchCatalogAuditTest` OK).
- [x] [5.05](docs/AUDIT-214.md#issue-5-05) **P3** Повреждённые строки `likedTracks` без падения (`SpotifyLibraryTest` OK).

### 6. Хаб, поиск и остальные экраны

- [x] [6.01](docs/AUDIT-214.md#issue-6-01) **P2** Повтор поиска после ошибки отправляет свежий запрос (`SearchViewModelAuditTest` OK).
- [x] [6.02](docs/AUDIT-214.md#issue-6-02) **P2** Защита от устаревших подсказок при смене фильтра (`SearchViewModelAuditTest` OK).

### 7. AutoMix, трансляция, радио и офлайн

- [x] [7.02](docs/AUDIT-214.md#issue-7-02) **P2** Различие `Unavailable`/`Failed`, хранение retry и очистка `requests` в `PodcastDownloader` (`PodcastDownloaderAuditRegressionTest` OK).
- [x] [7.03](docs/AUDIT-214.md#issue-7-03) **P2** Сеть/пауза/повторное возобновление без дублей в `PodcastDownloader` (`PodcastDownloaderAuditRegressionTest` OK).
- [x] [7.04](docs/AUDIT-214.md#issue-7-04) **P2** `resumePending` и `retry` из сохранённых метаданных (`OfflineDownloaderAuditRegressionTest` OK).
- [x] [7.05](docs/AUDIT-214.md#issue-7-05) **P3** `DashLive.size()` и проверка `Content-Type` / диапазонов (`DashLiveTest` OK).
- [x] [7.06](docs/AUDIT-214.md#issue-7-06) **P3** Разбор нескольких `SegmentTemplate` и `$Number$` (`DashLiveTest` OK).
- [x] [7.07](docs/AUDIT-214.md#issue-7-07) **P3** Пропуск 0-байтовых сегментов DASH и границы `read()` (`DashLiveTest` OK).
- [x] [7.08](docs/AUDIT-214.md#issue-7-08) **P3** `StreamHead.fetch` и защита от записи при отмене (`LocalPlayer`, `StreamWarmupTest`).
- [x] [7.09](docs/AUDIT-214.md#issue-7-09) **P3** Учёт `album` и отбраковка неоднозначностей в `OfflineStore.findDownloaded`, сохранение `catalogKey` (`PlayerHybridAuditTest` OK).
- [x] [7.11](docs/AUDIT-214.md#issue-7-11) **P3** Проверка `ConnectMirror.onLocal` при `DownloadSyncPref`/`OfflineModePref` (`CrossServiceFeaturesTest` OK).

### 8. Расширения, сервер и сборка

- [x] [8.01](docs/AUDIT-214.md#issue-8-01) **P2** Кэшированный ответ не блокируется `503 busy` (`ConcurrentLookupTests`, `server/dj`: 41 OK).
- [x] [8.02](docs/AUDIT-214.md#issue-8-02) **P2** Ограничение параллелизма и single-flight в `server/dj/app.py` (41 OK).
- [x] [8.03](docs/AUDIT-214.md#issue-8-03) **P3** Диагностика обеих причин сбоя и статуса процесса при откате в `server/dj/account.py` (`AccountRollbackDiagnosticsTests`, 41 OK).

---

## Дополнительные гипотезы за пределами 51 пункта (закрыты)

- [x] `§1` Проверены отмены/таймауты прогрева, `DashLive.warm` и смена `CastPlayback` (`GAP-M1`).
- [x] `§2` Исправлена пагинация без `totalCount` (`Api.kt`), приватная сессия и кэши.
- [x] `§3` Безопасное сэмплирование обложки с `inSampleSize` + `recycle()` в `NowPlayingWidget` (`NowPlayingWidgetTest`).
- [x] `§4` Исключено двойное потребление волны (`consumePrefetchedWave` / `ensureAndAdvanceAtEnd`) и отмена prefetch при `setCharacterMode` (`AiDjWaveConsumeTest`).
- [x] `§6` Проверены ключи и сброс предпочтений в `HubSearchScreen` (`HubSearchCatalogAuditTest`).
- [x] `§8` Точный субсекундный дедлайн и `callTimeout = 1x` + `call.cancel()` в `Host.kt` / `ExtensionRuntime.kt` (`HttpDeadlineAndSourceRaceTest` 4/4 OK).

---

## Пропуски аудита (закрыты в коде и тестах)

- [x] **Группа A (`GAP-D1`..`GAP-D11`):** Исправлены `WebPlayerHost` (`allowTouch` при скрытии), сброс `enteredApp` в `MainActivity`, очистка Spotify-кэшей при активном YTM и порядок переключения профиля в `SessionActions`, гонки `loadMoreYtmHome`/`loadExplore`/слоты и обложки в `HomeFeed` (`HomeFeedGapRegressionTest`), `ProxyGate` в `LoginTransport`, освобождение `WakeLock`/`WifiLock`/`Handler` в `PlaybackService`, `shutdownOutput()` в `LocalProxy` (`LocalProxyTest`), `onClosing`/`onClosed` в `CdpHost` (`CdpHostListenerTest`).
- [x] **Группа B (`GAP-M1`..`GAP-M8`) + C (`GAP-U1`..`GAP-U6`):** Исправлены `CastPlayback`, `CastChannel` (`MediaTvGapsTest`), `LanDiscovery` (таймаут 8 с и сброс `resolving`), `RadioFavoritesStore` (синхронизация и `init`), `TrackDecoder` (`ByteSource` без двойного открытия), `AudioAlign` (`AtomicBoolean` + uninterruptible release), `SegueProcessor` (`armLock`), `DesktopConsent` (`useProfile`), `TvApp`/`TvNowPlaying`/`TvPlayerBridge` (YTM-артисты, ретраи, эпизоды подкастов, несинхронные тексты), смешанный lossless+lossy массив в `ExtensionRuntime.sourceRace` (`HttpDeadlineAndSourceRaceTest`), код возврата `tools/qa.py` и EOF в `tools/cdp.py`.

## Финальная сводка прогонов 0.5.5

- Kotlin/JVM unit-тесты (по свежим `TEST-*.xml`): `api-spotify` 42/271, `api-ytmusic` 2/54, `app` 201/1359, `automix` 10/171, `extensions` 29/239, `extensions-cli` 3/18, `host-android` 12/70, `host-cdp` 8/39 (2 выполнено, 37 live CDP пропущено по умолчанию) — **2 184 пройдено, 0 сбоев, 0 ошибок**.
- Python `server/dj`: `41` тест OK (`py -3.12 -B -m unittest discover`).
- Node `our-extensions/lossless`: `test-title.js` (`47` верно, `0` ошибок), `test-audio-source.js` (`10/10` OK), архив `dev.mark.lossless.zip` совпадает побайтово.
- Release-сборка: `:app:lintVitalRelease :app:assembleRelease` (`-Pabis=arm64-v8a -PdjGatewayUrl=https://hermes-srv.tailcf3090.ts.net:8443`) `BUILD SUCCESSFUL`.
- APK: `E:\Orpheus-0.5.5-arm64-v8a.apk` (`42 372 401` байт, `app.orpheus.music`, `versionCode=505`, `versionName=0.5.5`, `arm64-v8a`, `SHA256: 42AC2A3119D0DEED8E7323ACF5C85F8EDBF2C5EF2F2700F56546AE77E20226D8`, сертификат `a5de3b8fe97ab1b2fe4e38125e75b4ddb8c989169c6ba99cd517b39cb284aa39`).
- Установка на телефон `8PK7AAYTUKFYQSAE` и краткая проверка музыки после обновления **не проведены** из-за отключения устройства от ADB.

---
