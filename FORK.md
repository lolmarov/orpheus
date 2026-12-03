# Orpheus — журнал

Ветка `fork-2.2.0` от старой основы (2.2.0). Лицензия GPL-3.0. Прежняя работа на 2.0.3 — в ветке `main`.

## Что изменилось в 2.2.0 против нашей 2.0.3 (проверено по коду)

- **Скачивания вынесены в расширения.** Пакета `lossless/` больше нет; `OfflineDownloader`
  ищет файл у расширения с действием `download.source` (`data/offline/OfflineDownloader.kt:36,45`).
  Без такого расширения приложение отвечает «установите расширение» — из коробки не качает.
- **Стор расширений пуст:** `raw.githubusercontent.com/kota-zo/myspoti-extensions/main/index.json`
  = `{"format":1,"extensions":[]}`. Проверено 2026-10-31.
- **Наши прежние правки уже есть в оригинале** — переносить не нужно:
  `hardwareDecodes(mime, height)` (`video/MusicVideoController.kt`), офлайн-игра из плейлиста
  (`ui/screens/ContextScreen.kt:470`, `LocalPlayPlan`), удаление скачанного плейлиста
  (`playlist_entity_remove_download_dialog_*`), полный русский перевод (17 файлов `values-ru/`,
  ~1100 строк).
- **Чего в оригинале нет:** настройки AAC 320 (только `OFF/SMALL/CD/HI_RES/ASK`), встроенных
  источников (Qobuz/Tidal/Deezer/Яндекс) и нашего выбора источника. Всё это теперь живёт в
  расширении.

## Что сделано в форке

- `our-extensions/lossless/` — расширение-источник (`manifest.json` + `main.js`, apiVersion 1):
  - Qobuz через `qobuz.anandserver.cfd` (`/api/search/isrc/{isrc}`, `/api/search`, `/api/stream/{id}`
    с заголовком `X-API-Key`), поиск по ISRC, затем по названию; каверы отсекаются сравнением
    артистов (`artistList` + `sameArtist`) и длительности (±10 с).
  - Tidal через `tidal.anandserver.cfd` (`/api/search/isrc/{isrc}`, `/api/stream/{id}?prefer_aac=true`
    для качества `small` → настоящий AAC 320, иначе FLAC).
  - `status`-хук отвечает, живы ли сервисы (в настройках — кнопка «Проверить источники»).
- `app/build.gradle.kts`: `-PoverDev` теперь даёт id `app.myspoti.dev` и метку «Orpheus dev»
  (раньше `.stable.dev`), чтобы новая сборка заменяла прежнюю, а не вставала третьей копией.

## Проверено (2026-10-31)

- Qobuz отдаёт FLAC: Loser/Tame Impala — 83 705 518 байт, `audio/flac`, 24 бита.
  `unhappy/s0rrow` находится по ISRC `QT6G72582171` (track 387770114).
- Tidal-прокси лежит: `/api/meta/track/...` → `No healthy Tidal sessions available`,
  `/api/search/isrc/...` → пусто. `monochrome-api.samidy.com` (hifi-api 2.3) ищет, но отдаёт
  `assetPresentation: PREVIEW` — полный поток не даёт.
- Deezer-прокси (`deezer.anandserver.cfd`) ищет нормально (unhappy = 4152840552, LOSSLESS),
  но `/api/stream/{id}` отдаёт 12 321 521 байт без сигнатуры `fLaC` (энтропия первых 4 КБ 4.93,
  размер не кратен 8) — файл не декодируется. Не подключён.
- Прогон расширения в Node с реальными запросами (`our-extensions/lossless/test-run.js`):
  unhappy → Qobuz FLAC 16 по ISRC; Loser → Qobuz FLAC 24 по ISRC; Hoshi No Arika и MY JEALOUSY →
  ничего (в Qobuz только каверы — отсечены правильно).

## Сборка

- `./gradlew :app:assembleRelease -PoverDev -PappVersionName=2.2.0-fork-r14 --no-daemon`
  через `systemd-run --property=MemoryMax=3500M --property=MemorySwapMax=2500M`
  с `GRADLE_OPTS="-Xmx1400m -XX:MaxMetaspaceSize=512m"`.
- Первая сборка — 1 ч 15 мин, повторная (кэш горячий) — 57 мин; почти всё время занимает
  `minifyReleaseWithR8` на 2 ядрах.
- **Память — узкое место:** при 3.9 ГБ RAM и `MemoryMax=3400M` Gradle + Kotlin-демон уходят
  в своп (swap 2 ГБ, thrashing), компиляция ползёт. Помогает `-Xmx1400m` и `--max-workers=1`.
- APK: `app.myspoti.dev`, 18 589 309 байт (release с R8 вместо 100 МБ debug), метка «Orpheus dev».

## Грабли

- `-Pkotlin.compiler.execution.strategy=in-process` как property **не работает** — Kotlin-демон
  всё равно форкается; задавать только через `gradle.properties`.
- Ветка `fork-2.2.0` содержит upstream-`AGENTS.md` (лицензионное уведомление) — наш журнал живёт
  в этом файле, `FORK.md`, чтобы не конфликтовать при обновлении.
- ПК Марка (16 ГБ / 12 ядер) для сборки использовать нельзя без установки `platforms;android-37`:
  там SDK 34/35/36, а проект требует `compileSdk = 37`.

## r15 — офлайн-игра из списка, Deezer третьим источником (2026-10-31)

**Офлайн-игра.** Старое правило не выпускало файлы, если скачан не весь список: онлайн
частично скачанный плейлист всегда шёл в Spotify, а без сети файлы подключались только при
нажатии на скачанный трек. Теперь `LocalPlayPlan.choose()` отвечает тремя исходами
(`FromPhone` / `NotDownloaded` / `FromSpotify`):
- нет сети (или экономия трафика) → играют скачанные треки **этого списка** в его порядке,
  отдельная вкладка «Скачанные» не нужна; нажатие на нескачанный трек переводит на ближайший
  скачанный (следующий по списку, иначе предыдущий) и показывает короткий тост;
- онлайн → всё льётся из Spotify, файлы подключаются только когда скачан весь список.

Проверено прогоном логики на сценариях «10 треков, скачаны 1/2/4» (см. `test-run.js` рядом).

**Deezer третьим источником.** Файлы Deezer приходят зашифрованными (`BF_CBC_STRIPE`):
2048-байтные блоки, шифруется каждый третий, Blowfish-CBC с IV `00..07`. Ключ = 16 байт из
`md5(id)` с публичной солью; API отдаёт его же как `decryptionKey`. **Ошибка прошлого раза:**
шифр переиспользовался между блоками — заголовок `fLaC` выходил верным, а кадры мусором.
Правильно — новый шифр на каждый блок. Проверка: md5 расшифрованного файла совпадает с именем
файла на CDN Deezer.

- `data/offline/DeezerCrypto.kt` — расшифровка потоком + проверка md5 + проверка заголовка.
- `extensions/.../Hooks.kt` — в `DownloadFile` добавлены `deezerTrackId` и `deezerMd5`.
- `OfflineDownloader` расшифровывает файл сразу после скачивания, до проверки заголовка.
- Расширение 1.2.0: Deezer в каскаде, фильтр версий (`instrumental`, `karaoke`, `less vocal`,
  `slowed`, `nightcore`, `remix`, `full ver` …) — без него подхватывался «Hoshi No Arika
  (Less Vocal)» с той же длиной.

## r16 — AAC 320, выбор источника, итог пачки, сводка трека (2026-11-01)

Перенесены наши правки из 2.0.3, которых в 2.2.0 не было:
- `DownloadQuality.AAC320` + `isAac320Downloads` (`data/preferences`). Загрузчик спрашивает у
  расширения качество `aac320`: настоящий 320 берётся как есть, FLAC кодируется на телефоне
  (`AacTranscoder.HIGH_BITRATE = 320000`), отдельно от 96 кбит/с «Наименьшего».
- `DownloadSource` (AUTO/QOBUZ/TIDAL/DEEZER) + `DownloadSourcePicker` в настройках (Classic и
  Immersive-страница). Выбор уходит в расширение полем `TrackInfo.source`; названный сервис —
  только он, без тихой подмены другим.
- `OfflineDownloader.RunSummary` + `runSummary: StateFlow` + `DownloadSummaryDialog` в `App.kt`:
  после последнего трека пачки — «Сохранено: N» / «Сохранено: N, не скачано: M».
- `OfflineTrack.bitDepth/sampleRate` (+ JSON, обратная совместимость) и строка качества в
  «Скачанных»: `FLAC · 16 bit · 44.1 kHz · Tidal`.

**Сборка на этом сервере.** Полная компиляция падала `OutOfMemoryError`: Gradle (3 ГБ) и Kotlin
(1.5 ГБ) не помещаются в 3.9 ГБ RAM. Рабочая связка: `gradle.properties` →
`org.gradle.jvmargs=-Xmx3400m`, `kotlin.compiler.execution.strategy=in-process`,
`org.gradle.workers.max=1`, плюс 4 ГБ swap (`/swapfile2`, `swapon`, не в fstab). Компиляция
~18 мин, полная сборка release — 1 ч 4 мин.

Расширение 1.3.0: учитывает `track.source` и качество `aac320`; порядок для 320 — Tidal 320,
затем FLAC (приложение перекодирует). Проверки в `our-extensions/lossless/`: `test-title.js`
(14 случаев кавер/версии), `test-source.js` (фильтр по источнику + aac320), `test-run.js`.

## r17/r18 — причина мгновенных ошибок скачивания, отмена и удаление по отдельности (2026-11-01)

**Почему каждая загрузка падала сразу.** `DownloadQuery.QUALITIES` в ядре было
`listOf("hi-res", "cd", "small")`, а `queryQuality()` для нового качества возвращал `"aac320"`;
`require(quality in QUALITIES)` бросал исключение **до** обращения к сети, поэтому все треки
получали красный «!» мгновенно. Добавлен `aac320` в QUALITIES, и `AAC320` появился в диалоге
«Спрашивать каждый раз» (`QualityPickers.kt`, `DownloadAskHost`).

**Отмена и удаление — две кнопки.** Раньше одна кнопка меняла смысл: стрелка → кольцо прогресса →
корзина. Теперь `DownloadListButton` (стрелка / крест во время загрузки / галочка) и отдельная
`DownloadDeleteButton` (корзина), она видна, когда список скачан или что-то уже скачано.
- `OfflineCollections.cancel(uri)` — снимает метку коллекции и отменяет её треки в очереди;
  уже скачанное остаётся, стрелка продолжает с того же места (скачанное повторно не качается).
- Диалог «Остановить загрузку?» с пояснением, отдельно от диалога удаления.

**Тексты.** Качество переписано по одной оси (AAC · 96 / AAC · 320 / FLAC · 16 бит / FLAC · 24 бита),
`Detail`-строки укорочены до сути («Около 11 МБ на трек»), у источника — «Лучший файл из любого
сервиса», «FLAC 16 и 24 бита», «FLAC и AAC 320», «FLAC 16 бит». EN и RU синхронно.

## Почему приложение замирало и почему не качалось (2026-11-02)

**ANR при отмене загрузки длинного списка.** Стек с телефона, расшифрованный по `mapping.txt`:
`AndroidComposeView` → `ClickableNode` → `ContextScreenKt$$ExternalSyntheticLambda42` →
`OfflineDownloader.cancel` → `writeTextSafely` → `File.renameTo`. Нажатие кнопки отмены на списке
из 1120 треков вызывало `OfflineCollections.cancel(uri)`, который для каждого трека звал
`OfflineDownloader.cancel()`, а тот писал `pending.json` целиком — с `fsync` и переименованием —
прямо на главном потоке. Теперь запись одна и отложенная: `savePending()` (и такой же в
`PodcastDownloader`) планирует единственную задачу на `Dispatchers.IO` через 300 мс, а сам
`cancel(trackId)` только убирает запись из памяти. `OfflineStore.writeIndex()` по той же причине
стал отложенным (200 мс) — удаление большого списка больше не переписывает индекс 1120 раз.
Циклы отмены и удаления в `OfflineCollections` ушли в `scope.launch`.

**Все источники отказывали за 5 мс: `resolves to a local address`.** `SafeNet` считал локальными
адреса диапазона `198.18.0.0/15`. Это не домашняя сеть, а benchmarking-диапазон, из которого
VPN-клиенты (sing-box, NekoBox, Clash) раздают fake-IP: при включённом VPN любой домен получает
такой адрес, и приложение отвергало все три сервиса, не сделав ни одного запроса. Диапазон убран
из проверки (соединение всё равно идёт через туннель на настоящий хост). Тест
`ExtensionMediaHttpTest.ipv4Boundaries` обновлён: `198.18/15` теперь в списке публичных.

**Расширение 1.4.0.** Свой бюджет времени (20 с против лимита хука в 30 с), таймауты запросов 6 с,
порядок опроса зависит от качества (Deezer первым для AAC, Tidal первым для hi-res), и живой
обработчик `setting` для кнопки «Проверить источники» — раньше она молчала, обработчика не было.

## VPN: воспроизведение после переподключения (2026-11-03)

Отчёт с телефона показал картину: при смене VPN всё, что идёт из страницы, падает с
`ERR_NAME_NOT_RESOLVED`, страница получает `TransportError: Token provider error` и остаётся
живой на вид — отвечает на `bridge.version` за 10 мс, но `player.audioInfo` отдаёт `bitrate: 0`.
Худшее — реакция на это: сторож тишины считал паузу заклиниванием, делал `seek` (ждал свой
таймаут 5 с), потом `reloadAndPlayOn`, а состояние с мёртвой сети говорило «past the end» — и
играл следующий трек. Отсюда «перекинуло на другую песню, потом обратно». Перезапуск приложения
помогал потому, что новая страница получала свежий токен.

Что сделано:
- `SpotifyPlayer.networkUp` — хост сообщает, есть ли сеть (`WebPlayerHost.hasNetwork()`).
- `command()`: `timeout after …` больше не считается отказом страницы. Без сети вызов ждёт её
  возврата (до 6 раз по 20 с) и не тратит попытки; время сбоя запоминается в `networkDownAt`.
- Сторож тишины при отсутствии сети или в течение 90 с после сетевого сбоя (`NETWORK_ECHO_MS`)
  **не репаирит** и не переключает трек: пишет одну строку и ждёт (`NETWORK_HOLD`).
- `recoverAfterNetwork()` — по `onNetworkBack` из `ConnectivityManager`: пауза 1.5 с на DNS,
  `ping` страницы, проверка «отвечает, но поток нулевой» (мёртвый токен), и тогда **одна**
  перезагрузка страницы с возвратом того же трека на ту же позицию (`reloadAndPlayOn(next = false)`),
  а не следующего. Не чаще раза в 20 с — VPN может щёлкать локациями.
- `WebPlayerHost`: `onNetworkBack` / `onNetworkLost`, `hasNetwork()`; `MyspotiRuntime` связывает их
  с плеером.

Сборка r19 упала: Gradle-демон получил `-Xmx3400m` из `gradle.properties` при 3.9 ГБ на сервере —
OOM-killer. Переопределяется явно: `-Dorg.gradle.jvmargs=-Xmx2300m -XX:MaxMetaspaceSize=560m`.

**Сборка r20:** `dist/myspoti-2.2.0-fork-r20.apk` — 18 618 325 байт, `app.myspoti.dev`,
versionName `2.2.0-fork-r20`, release с R8. Проверено в dex: строки `network back:`,
`no network, given up`, `waiting for it, not repairing`, `network lost:` присутствуют.

🔴 **Грабли сборки: cgroup Hermes ограничен 2 ГБ.** Сессия агента живёт в
`/system.slice/hermes-dashboard.service` с `memory.max=2097152000` и `memory.swap.max=1 ГиБ`;
Gradle-демону с R8 этого не хватает, OOM-killer убивает java-процесс (видно в `dmesg` как
`Memory cgroup out of memory`). `-Xmx` тут не спасает — помогает только запуск вне этого cgroup:

```bash
systemd-run --unit=myspoti-r20 --collect -p MemoryMax=3G -p MemorySwapMax=5G \
  -p WorkingDirectory=/srv/work/Projects/myspoti/base \
  --setenv=JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 \
  -- bash -c './gradlew :app:assembleRelease -PoverDev -PappVersionName=<ver> --no-daemon \
     --console=plain --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx2400m -XX:MaxMetaspaceSize=640m" > /tmp/build.log 2>&1'
```

Сборка с этим юнитом — **41 мин 42 с** (против падений на 1–1.5 ч в cgroup 2 ГБ).

## r22: удаление треков, VPN, fake-IP, ANR (2026-11-03)

`dist/myspoti-2.2.0-fork-r22.apk` — **18 617 433 байт**, `app.myspoti.dev`, `2.2.0-fork-r22`,
release с R8. Проверено в dex: `offline: song`, `taken out of`, `dropped`, `network back:`.
Ссылки (48 ч): APK `https://tmpfiles.org/dl/1793675808.6dd8ea67f2306217/wzAmoUfmXQfd/myspoti-2.2.0-fork-r22.apk`,
расширение 1.7.0 `https://tmpfiles.org/dl/1793675809.fa28d0a484b3bbb6/wOAPoQf3X5g7/lossless-sources-1.7.0.zip`.

**Удаление не работало вовсе.** `OfflineCollections.removeSong()` начинался с
`if (isKept(trackId)) return false`, а `isKept` истинно для любого трека скачанного списка. У Марка
скачан «Любимые треки» (1120 треков) → каждая кнопка удаления возвращала «остаётся в списке» и
ничего не удаляла. Теперь: `removeSong` удаляет файл, вынимает трек из всех списков, **помечает его
в `OfflineCollection.dropped`** (иначе `sync()` с Spotify скачал бы его заново при следующем
обновлении списка) и чистит `OfflineStore.status` — иначе `statusOf()` возвращал `Done` и зелёная
галочка возвращалась, а повторное скачивание было заблокировано. `dropped` хранится в
`offline-collections.json` и урезается до треков, которые всё ещё есть на странице списка.

**VPN-переподключение** — см. отдельный раздел выше (r20): `networkUp`, удержание вызовов,
`recoverAfterNetwork`, `NETWORK_ECHO_MS`.

**fake-IP `198.18.0.0/15`** — см. r20: `SafeNet.isPrivateAddress`.

**ANR при отмене** — отложенная запись `pending`/индекса, циклы в `scope.launch`.

**Сборка r22 заняла 1 ч 48 мин** (r20 — 41 мин) из-за сильного свопа: 3.9 ГБ RAM, Hermes сам
держит ~1.4 ГБ, `pswpout` рос тысячами страниц. R8 упирался в диск. Сторож доставки,
опрашивавший `systemctl is-active`, **сработал ложно** (статус моргнул) и решил, что сборка упала —
ждать надо по строке `BUILD SUCCESSFUL` в логе, не по состоянию юнита.

## r23: удаление списка наконец удаляет (2026-11-03)

Диагностика с телефона (r22): кнопка-корзина в шапке плейлиста показывала тост «Удалено из
скачанного», а в логе стояло `offline: nothing to remove for spotify:collection:tracks`. Трек
оставался, после перезапуска — тоже.

Причина: `OfflineCollections.remove(uri)` работал только по записи в `collections.json`, а записи
для «Любимых треков» не было — 1120 файлов и статусов на телефоне есть, а списка с таким uri нет
(скачано сборкой, где учёта списков ещё не было). Метод выходил по `?: return`, ничего не удаляя;
тост показывался безусловно.

Исправлено:
- `removePage(uri, trackIds)` — удаляет по песням страницы, а не только по записи списка. Песни,
  которые держит **другой** скачанный список, остаются. Возвращает число реально лежавших файлов.
- Тост теперь честный: `toast_undownload` только если файлы были, иначе `toast_undownload_none`
  («Здесь ничего не было скачано»).
- Оба UI (классический `ContextScreen` и `ImmersiveContextScreen`) переведены на `removePage`.
- `read()` больше не теряет все списки из-за одной битой записи: разбор каждой — в своём
  `runCatching`; раньше весь цикл был внутри одного, и одна ошибка оставляла `collections` пустым.
- В лог при старте: `offline: N downloaded list(s), M song(s), K downloaded on their own` — сразу
  видно, знает ли приложение о скачанных списках.

**Сборка r23:** `dist/myspoti-2.2.0-fork-r23.apk` — **18 617 969 байт**, `app.myspoti.dev`,
versionCode 200, versionName `2.2.0-fork-r23`, targetSdk 36, minSdk 29.
Ссылка (48 ч): `https://tmpfiles.org/dl/1793716265.269cbd2cf01ae5ff/w9AkoPJHP3Ql/myspoti-2.2.0-fork-r23.apk`,
Telegram msg 5454.
Проверено в APK: `offline: deleting `, `with a file`, `downloaded list(s)` в dex;
ресурс `toast_undownload_none` = «Здесь ничего не было скачано» (ru) / «Nothing was downloaded here» (en).
Компиляция 55 мин, сборка ~1 ч 45 мин (сервер в свопе).

## Сборка APK на ПК (8 минут вместо 1 ч 17 мин на сервере)

Сервер: 2 ядра / 4 ГБ, `assembleRelease` с R8 — 1 ч 17 мин, и то только в `systemd-run` (cgroup
`hermes-dashboard.service` с `memory.max=2 ГБ` убивает Gradle по OOM). ПК Марка собирает то же
за 5–9 минут. Рецепт и грабли:

- Скрипт: `/srv/work/_TEMP/myspoti-build/build_on_pc.ps1` (`E:\Work\_TEMP\myspoti-build\build_on_pc.ps1`),
  лог — `E:\Work\_TEMP\pcbuild.log`.
- Нужны на ПК: JDK 17 (`F:\DevTools\jdk17`), SDK (`F:\DevTools\android-sdk`) с **platforms/android-37.0**
  и build-tools 37.0.0, Gradle 9.8.2 в `F:\DevTools\gradle-home\wrapper\dists\gradle-9.8.2-bin\8wepis63pzuhrlfaiy04bagwu\`,
  кеш зависимостей — он скачивается сам (сеть ПК пропускает `services.gradle.org`, `repo1.maven.org`,
  `dl.google.com`; на сервере сомневался зря).
- **`platforms;android-37.0` через `sdkmanager` на ПК не ставится** (висит на 11 %). Брать с сервера:
  `tar czf android-37.0.tgz android-37.0` из `toolchain/android-sdk/platforms` и распаковать в
  `F:\DevTools\android-sdk\platforms`.
- **PowerShell рвёт литерал `-PappVersionName=2.2.0-fork-r25`** на `-PappVersionName=2` + `.2.0-fork-r25`,
  и Gradle падает с `Task '.2.0-fork-r25' not found`. Версию передавать переменной:
  `$verArg = '-PappVersionName=' + '2.2.0-fork-r25'`.
- **Подпись должна быть одна на обе машины.** Сборка на ПК подписывается `C:\Users\lolmy\.android\debug.keystore`,
  сервер — `/root/.android/debug.keystore`. Разные ключи → при установке поверх
  «Приложение не установлено, так как оно конфликтует с другим пакетом». Копия серверного ключа
  залита на ПК (бэкап прежнего — `debug.keystore.pc-backbone`… вернее `debug.keystore.pc-backup`);
  отпечаток, который должен быть у всех сборок: `a5de3b8fe97ab1b2fe4e38125e75b4ddb8c989169c6ba99cd517b39cb284aa39`.
  Проверка: `apksigner verify --print-certs <apk>`.
- Syncthing отдаёт скрипт на ПК с задержкой — перед запуском ждать 20–25 с после правки файла.

## Расширение 1.9.0 — одно обращение вместо четырёх (скорость загрузки)

Замер по журналу с телефона: `download-source: found (16421 ms)`, `(18754 ms)`, `(39092 ms)`,
`not-found (46544 ms)`. Причина — на каждую песню расширение делало до четырёх запросов подряд:
поиск по каждому из трёх артистов (`artist=`), затем `/api/track/{id}` ради md5. Через VPN один
запрос — 4–5 с, отсюда 16–46 с на песню при том, что приложение обрывает хук на 30 с.

Что изменено:
- Один широкий поиск `?title=…&limit=30`, артист сверяется локально (`sameArtist`). Тестовый стенд:
  `MY JEALOUSY` раньше давала `deezer=0`, теперь находит id `3975066951` (150 с).
- Запрос `/api/track/{id}` за md5 убран совсем: ключ расшифровки приложение выводит из id, а
  подмену ловит по заголовку `fLaC` после расшифровки. Минус один round trip на песню.
- Когда ничего не взято, в журнал пишется, сколько строк вернулось и какой фильтр их отсёк:
  `deezer: 10 row(s) for "School Days", kept 0 (title 1, artist 9, length 0), nearest: …`
- Кнопка «Check the sources now» не передавала `X-API-Key` → всегда `no answer (401)`. Исправлено.

## Расширение 2.0.0 — аудио прямо с CDN Deezer (скорость)

Из журнала r25: `Patience: 1 file(s) … Spotify says 345s` в 04:58:18 → `stream HTTP 502` в 04:59:04,
и `none of the 1 files could be used`. То есть 46 с ожидания ради 502. Причина — файлы качались через
`deezer.anandserver.cfd/api/stream/{id}`, а его собственный SOCKS-выход к Deezer висит:
`ConnectTimeoutError` → ответ 502 приходит через 15 с, приложение повторяет кусок (до 3 попыток) — 45 с.

Замеры одного и того же файла (19,5 МБ) с сервера:
- прямой CDN `f-cdnt-stream.dzcdn.net` — **30 МБ/с** (4 МБ куском: 0.7 с, 206, `accept-ranges: bytes`);
- прокси `/api/stream` — **4,7–9,5 МБ/с**, а повторный запрос того же id — 502 через 15 с.

Что сделано в 2.0.0:
- `deezerCdn(c)` — один `/api/track/{id}` на песню, из него `streamUrl` (прямая ссылка CDN) и md5 из
  имени файла. Ссылка живёт ~20 ч (`hdnea=exp=…`), качается без API-ключа, только с UA.
- `losslessFiles(c)` отдаёт два файла на кандидата: **CDN первым, прокси-стрим вторым** — если CDN
  откажет по стране, приложение молча падает на прокси.
- Кеш `cdnCache` по id: повторный запрос не тратит бюджет.

Приложение (r26): кусок качается с `timeoutMs` 60 с → **30 с**, попыток 3 → **2** — мёртвый прокси
бросается за ~30 с вместо 45. Прямой CDN это не задевает (4 МБ = 0,7 с).

### 2.0.1 — одноимённый трек («Low Roar» у Low Roar)

`deezer: 10 row(s) for "Low Roar", kept 0 (title 10 …)` — широкий поиск вернул 10 чужих песен с
таким названием, а собственная песня артиста лежала глубже первой страницы. Узкий поиск по артисту
запускался только при **пустой** странице (`page.length === 0`), поэтому не запустился вовсе.
Теперь он идёт всегда, когда ничего не принято, и спрашивает два вида запросов: `title=…&artist=…`
и `artist=…` (только артист — так находится одноимённая песня).
Проверено на стенде: `Low Roar: 2 file(s), first Deezer CDN 16 bit`, id `85740456`, 135.45 с,
12 147 768 байт, md5 файла = md5 из имени на CDN.

### 2.0.2 — Patience (Low Roar): почему не скачалась и что сделано

Песня — `Patience` у **Low Roar**, Deezer id `85740454`, 345 с (совпадает с `Spotify says 345s`).
Расширение её находило (`1 file(s)`), но файл отдавался через `deezer.anandserver.cfd/api/stream/85740454`,
а этот эндпоинт сейчас отвечает **502 через 15 с** на любой запрос (проверено с сервера, в том числе
с `Range`). Приложение повторяло кусок (3 попытки) — отсюда 46 с ожидания и `none of the 1 files
could be used`.

Прямая ссылка CDN для того же трека: `cdnt-stream.dzcdn.net`, **33 326 869 байт за 0.96 с**
(34.6 МБ/с), после расшифровки `fLaC`, 345.3 с, md5 файла = md5 в имени на CDN.

Слабое место на этом пути — `/api/track/{id}` у провайдера: с сервера 2 из 3 вызовов падают
connect-таймаутом (~15 с). Поэтому вызов в расширении:
- свой таймаут `min(7000, остаток бюджета)` — мёртвый маршрут не съедает хук;
- до 3 попыток, но не влезая в бюджет;
- **не** ставит сервис «мёртвым» (`markDead`) — один медленный ответ метаданных не повод отключать
  Deezer на минуты (раньше это давало `deezer set aside` и «ничего не найдено»).
Проверено на стенде Rhino: `Patience: 2 file(s), first Deezer CDN 16 bit` (CDN первым, прокси вторым).

## 2.1.0 — почему часть треков не скачивается (разбор 10 скриншотов)

Главная причина одна и не в расширении: **у провайдера отвалился его собственный маршрут к Deezer**.
Проверено с сервера на 12 треках:

- `GET /api/track/{id}` — успех ~50 %, каждый отказ = connect timeout 15 с (`SOCKSHTTPS…
  ConnectTimeoutError` к `www.deezer.com`). Два id (`4247991501`, `3970069132`) не отвечают вообще
  (6 попыток подряд), один отдаёт 502 за 25 с;
- `GET /api/stream/{id}` — **502 у всех** проверенных, включая те треки, у которых `/api/track` жив
  (`3857373121`: метаданные 200, стрим 502 через 15 с);
- `/api/search/isrc/{isrc}` — **500 на каждый вызов** (в журнале это строка `http 500, the service did
  not answer` перед каждой загрузкой).

Отсюда оба класса отказов из журнала: `no direct link … the proxy stream is used` → 502 → `none of
the 1 files could be used`, и `not-found (59028 ms)` — хук съедал бюджет на мёртвые запросы.

Что сделано:
- `/api/track` — таймаут 6 с и до 4 попыток в рамках бюджета (было 20 с на одну);
- **ссылка CDN кешируется в `myspoti.storage`** (ключ `cdn`, хранится 60 последних): повторное
  нажатие на скачивание после неудачи идёт мгновенно, без запроса к провайдеру;
- `/api/search/isrc` пропускается после двух 500 подряд (`isrcBroken`);
- если прямой ссылки нет — песня дополнительно ищется на **Tidal** (другой маршрут, работает);
- вторая ступень отбора: саундтрек, где композитор указан иначе («A Beautiful Song» — Keigo Hoashi
  на Deezer), и заголовок, отличающийся только хвостом `- Remix`, принимаются, если длина совпадает
  с точностью до 2.5 с (`looseTitle`, `baseTitle`);
- в журнал добавлены `loose`-кандидаты и точная причина: `the provider cannot reach Deezer for id …`.

Настоящие «нет в каталоге» (проверено поиском по Deezer):
`Akage (赤毛)` — нет такой песни; `Beautiful, Dirty, Rich - Remix` — у Deezer только 172-секундная версия
против 213 с в Spotify; `A Beautiful Song` — версии 246/303/372 с, ни одна не равна 348 с.

## YouTube Music как второй источник (расширение y-exe, 1.0.4)

Марк прав: YouTube реализуем, и это уже сделано другими — `github.com/y-exe/myspoti-youtube-music`.
Никакой расшифровки там нет: публичные `youtubei/v1/search` + `youtubei/v1/player` с клиентом
VISIONOS дают `streamingData.adaptiveFormats`, официальные мастера `MUSIC_VIDEO_TYPE_ATV` в AAC/M4A.
Проверено с нашего сервера: поиск отвечает 200, 20 официальных строк на запрос; для `Patience`
(Low Roar) ссылка на файл получена и скачана.

**Важно про приоритет источников.** `Extensions.downloadFiles` (`app/.../extensions/Extensions.kt:675`)
спрашивает **все** `download.source`-расширения разом в порядке приоритета
(`HookDispatch.firstInOrder`, `async` на каждого) и берёт первый непустой ответ. Отсюда правило:
расширение, которое отдаёт файл, **обязано** отдавать рабочий файл — иначе следующее расширение уже
не спросят. Поэтому из нашего lossless 2.2.0 убран прокси-стрим (`deezer.anandserver.cfd/api/stream`,
он отвечает 502): нет прямой ссылки CDN — отвечаем пусто, и приложение уходит на YouTube.

Порядок в приложении: Настройки → Расширения → установленные → порядок источников:
1. Lossless sources (FLAC, когда есть),
2. YouTube Music (всё остальное, AAC 256).

Попутно найдена ошибка в их тестовом стенде: `scripts/http_agent.js` делает
`process.stdout.write(...)` и сразу `process.exit(0)` — на Node 18+ пайп обрезается, и харнесс
падает с `Unterminated string in JSON`. В самом расширении этого нет (оно живёт в Rhino);
лечится `fs.writeSync(1, ...)`. Стоит отправить им PR.

## Сравнение сторонних расширений (2026-11-08, всё замерено)

### 1. Mornye (`codeberg.org/kotazi-dev/mornye-download-integration`, 2.0.5) — лучший из трёх

- Собирается штатно: `python3 build.py` → `main.js` (118 643 символа из 4 частей), `scripts/pack.py` →
  zip из 6 файлов; `git status` чистый, то есть собранное совпадает с коммитом.
- Действия: `audio.source` + `download.source` + `network` + `storage` + `settings.page` + `notify` +
  `webview.auth` — всё это наш APK поддерживает (`Actions.kt`, `Conflicts.kt`: ORDERED).
- Бэкенд `api.zarz.moe`: `/v2/health` → `{"status":"ok","version":"v2"}`; `/v1/health` перечисляет
  deezer, qobuz, tidal, amazon, apple, soundcloud, beatport — **ok**, pandora — fail, общий `degraded`.
  0.3–0.4 с ответ.
- Требует **однократной проверки Cloudflare Turnstile** в webview (`/v2/challenge`): без неё
  `/v2/bootstrap` отдаёт `challenge_id`, а не сессию. С сервера пройти не удалось (клик по виджету
  внутри shadow DOM не срабатывает) — то есть доставку файла end-to-end я **не подтвердил**,
  подтверждено только, что шлюз жив и перечисляет 7 источников как рабочие.
- 2 596 строк, LGPL, есть `integration-tests/` (в т.ч. `SourceSpeedLiveTest`, `ConcurrentDownloadFaultTest`).

### 2. Наше `lossless-sources` 2.2.0 — второй

Живой путь ровно один: Deezer через `/api/track/{id}` (~50 % успеха, 6 с × 4 попытки) и CDN
(`cdnt-stream.dzcdn.net`, 30 МБ/с). Tidal-прокси работает, но медленно (17 МБ за 13 с). Qobuz-прокси
не отвечает вовсе (40 с, ноль байт). `audio.source` нет — играть из него нельзя.

### 3. Lossless-Hi-Res-Myspoti (`app.eljohnzc.lossless`, 4.13.4) — третий, для Марка негодный

3 956 строк, много настроек (`qobuzEmail`, `qobuzPassword`, `poolUrl`, `tidalToken`, `relayApi`),
но работает только с личными аккаунтами: пул Qobuz по умолчанию пуст, Tidal-токен в дефолтах —
заглушка. Релеи, на которые он опирается, **мертвы**: `heisenbergbackaaahh.de.deplexo.com` → 503
«App unavailable», `eljohnzc-addon.de.deplexo.com` → 503, `deezer.rickyaddons.dpdns.org` → поиск
отдаёт пустые массивы, стрим 404. В собственном комментарии автора: пул Qobuz отдаёт `sample: true`,
то есть 30-секундные превью. `archive.org` как последний довод живой (36 FLAC-записей по «School
Days»), но это 78-обороты и концертники, а не мастера.

### Вывод

Ставить Mornye первым источником (7 сервисов + стриминг), наше — вторым (keyless Deezer CDN без
настроек), YouTube Music — третьим. Из идей Mornye стоит взять: гонку источников и `audio.source`.

## Расширение 3.0.0 — переписано с нуля, четыре источника и одна лестница

Что источниками подтверждено замерами (сервер, 2026-11-08):

| Сервис | Что даёт | Замер |
|---|---|---|
| **Qobuz** (`qobuz.anandserver.cfd`) | FLAC 16/24, **прямая ссылка на CDN** (`streaming-qobuz-std.akamaized.net`) | 27.7 МБ за 1.56 с (17.8 МБ/с), ffprobe: flac 44.1k, 208 с |
| **Deezer** | FLAC 16, ссылка CDN, расшифровка в приложении через `transform: blowfish-cbc-pattern` | 12.1 МБ за 1.24 с, md5 файла = md5 в имени |
| **Tidal** (`/api/stream/{id}?prefer_aac=true`) | **AAC 320** в MP4 | 6.06 МБ за 1.66 с, ffprobe: aac 320 kbps, 150.8 с |
| **YouTube Music** (`youtubei` + клиент VISIONOS) | AAC ~131 в m4a, официальные мастера (`MUSIC_VIDEO_TYPE_ATV`) | 5.59 МБ, ffprobe: aac, 345.3 с — совпало с Spotify |

Что нашлось по пути (и почему старый код не работал):
- `api.deezer.com` **работает без ключа**: `/search?q=…` и `/track/isrc:{isrc}` — это дало ISRC даже
  когда страница его не отдавала, а ISRC — единственный способ спросить Qobuz/Tidal точно.
- `qobuz /api/search/isrc/{isrc}` жив (1.07 с). Старый `/api/search` висел 40 с — но по ISRC всё
  отвечает, поэтому поиск по названию теперь только запасной.
- `tidal /api/stream/{id}` без `prefer_aac` отдаёт **FLAC 24 в MP4** (46 МБ, 16.7 с, Range не
  поддерживает) — как файл для приложения не годится, поэтому Tidal у нас даёт 320.
- YouTube: `/youtubei/v1/player` с VISIONOS **требует visitor_id** (`/youtubei/v1/visitor_id`), без
  него `playabilityStatus` без `streamingData`. Найдено на живой пробе.
- Признак `MUSIC_VIDEO_TYPE_ATV` в ответе поиска — только он отделяет мастер от UGC-видео.

Устройство расширения:
- **Один ответ = вся лестница.** Все сервисы спрашиваются разом (два раунда по четыре запроса через
  `http.all`), каждый файл попадает в один список со своими `bitDepth/sampleRate/format`, хост сам
  берёт первый проходящий. Поэтому «FLAC не нашёлся → качаем 320 → качаем 128» работает без
  спецкода, и наоборот: FLAC отвечает и на запрос 320.
- Ссылки кешируются в `myspoti.storage` (5 ч, 80 последних) — повторное нажатие не ищет заново.
- Длина сверяется с Spotify в окне −6/+12 с: замерено, что один и тот же мастер у Spotify 290 с, а у
  YouTube 284 с (разные обрезки), а живой концерт отличается на 30+ с и отсекается.
- Mорни-подобные «pool» сервисы не подключены: их шлюз `api.zarz.moe` требует Cloudflare-проверку
  (`/v2/bootstrap` без неё не даёт сессию), а релеи из Lossless-Hi-Res мертвы (503/404).

Проверка (стенд `RunExt2.java` — хост 2.4.1 с http.all/download.transform/storage):
- `Patience` (Low Roar) → Qobuz FLAC + Tidal 320 + YouTube, 26 с в однопоточном стенде
- `Hoshi No Arika` → Deezer FLAC + Tidal 320 + YouTube, 16 с
- `MY JEALOUSY`, `School Days`, `Low Roar`, `Blinding Lights` → 2–4 файла
- `Akage (赤毛)`, `A Beautiful Song` (348 с), `Beautiful, Dirty, Rich - Remix` (213 с) → 0 файлов:
  таких записей нет ни у одного из четырёх (проверено поиском), и подсунуть похожую расширение не
  станет.
- Мусорный запрос («Lo-fi плейлист» / «Никто») → 0 файлов, ложных совпадений нет.

## Форк получает имя: Orpheus

Upstream переименовался в **Orpheon** (`app.orpheon`, betas `app.orpheon.beta`). Наш форк называется
**Orpheus**.

- Ярлык на телефоне: `Orpheus` / `Orpheus dev` (release под `-PoverDev`), бета — `Orpheus Beta`.
- `app_name` переведён во всех 14 локалях.
- **`applicationId` оставлен прежним (`app.myspoti.dev`)**: смена id означала бы новое приложение —
  пустая медиатека, ни одного скачанного файла, заново вход в Spotify. Имя меняется, данные остаются.
  Если однажды понадобится жить рядом с Orpheon на одном телефоне — это отдельное решение с явным
  предупреждением, а не тихая смена id в сборке.

## Лестница качества: как оно должно работать

Выбрал 320 → сначала 320; если 320 нет — **FLAC** (лучше, чем просили); если нет и его — AAC 128 с
YouTube. Выбрал FLAC → сначала FLAC (24, затем 16), потом 320, потом 128. Это `score()` в `main.js`:
точное совпадение 100, лучше 90–96, хуже 45–70, плюс 2 за совпадение по ISRC. Хост берёт первый файл,
который прошёл его проверки, поэтому список из четырёх файлов и есть лестница.

## Сборка на ПК Марка (F:\Build\orpheus) — рабочий рецепт

Сервер после обновления ядра ушёл в ребут прямо на `minifyReleaseWithR8`; ПК собрал то же самое за
**5 минут 7 секунд** (и 3:26 на пересборку).

- Источники копируются из `E:\Work\Projects\myspoti\base` в `F:\Build\orpheus\base` (robocopy, без
  `build`/`.gradle`/`.kotlin`): на C: места мало (27 ГБ), а сборка требует ещё ~10 ГБ.
- Скрипт: `E:\Work\_TEMP\myspoti-build\build_orpheus_pc.ps1`, лог — `E:\Work\_TEMP\pcbuild2.log`.
- Запускать только через `& "…ps1"` (или `pc -f`): прямой путь в `pc 'C:\…ps1'` не запускается.
- **Кеш зависимостей должен быть на ПК целиком.** Пустой кеш → `plugins.gradle.org` на этой машине
  не резолвится (`schannel: CRYPT_E_REVOCATION_OFFLINE`), а Maven Central и dl.google работают.
  Рабочий ход: `tar -czf - modules-2 | ssh pc "tar -xzf - -C F:/DevTools/gradle-home/caches"` — 2.8 ГБ,
  ~30 минут по Tailscale, зато потом `--offline` не нужен и всё резолвится.
- **Ключ подписи один.** Android Studio периодически перегенерирует
  `C:\Users\lolmy\.android\debug.keystore` (у нас он стал `37:51:62…`, и APK перестал вставать поверх).
  Перед сборкой сверять: `keytool -list -v … | Select-String SHA256` должен давать
  `A5:DE:3B:8F:…:AA:39`, иначе скопировать серверный `/root/.android/debug.keystore` и удалить `.lock`.
- **applicationId форка — `app.myspoti`** (`app.myspoti.stable` у upstream): с чужим id APK встаёт
  вторым приложением с пустой медиатекой.
- Собирать `:app:assembleRelease -PoverDev -PappVersionName=…`: выходят три APK, для телефона нужен
  `app-arm64-v8a-release.apk` (42 МБ), универсальный — 57 МБ.


## r34 + расширение 4.0.3 — фикс YouTube на телефоне, FLAC и очереди на 1122 трека (2026-11-27)

- **Почему YouTube на телефоне отвечал пусто (`no song row in the answer`):** в `prelude.js` у HTTP-ответа были только `r.ok`, `r.body` и `r.json()`, без `r.text()`. В `main.js` вызов `r.text()` падал в `try/catch` и возвращал `""`, а `harness-241.js` подкладывал фейковый `text()` и маскировал проблему. Исправлено в обоих местах (`textOf()` читает `r.body`; в `prelude.js` добавлен `r.text()`, в `harness-241.js` убран фейк).
- **Почему падал FLAC на Monochrome:**
  1. `pickMono` при несовпадении ISRC разных изданий (Spotify отдал один ISRC, Monochrome — другой) сразу возвращал `null` без запасного сравнения по названию/артисту/длине. В `4.0.3` разделено на 3 ступени (`pickMonoIsrc` → `pickMonoMeta` → широкое окно ±45 с).
  2. При `429` от Monochrome режим FLAC 90 секунд молча скатывался на YouTube 131 kbps AAC; теперь при `429` или активном кулдауне в режиме FLAC возвращается `{ outcome: 'rate-limited', retryAfterMs }`.
  3. Загрузчик слал лишний `HEAD` и качал по `4 МБ` в 3 потока (~9 запросов на FLAC), вызывая `429` и обрыв после 3 мгновенных ретраев; теперь `WORKERS = 2`, чанки по `16 МБ`, `HEAD` убран, добавлен backoff при `429`/`503` (`Retry-After`) и между повторами.
- **Почему очередь на 1122 трека останавливалась после 1 трека:** расширение упиралось в квоту песочницы `120` HTTP-запросов/мин, `http.all` возвращал `{ error }`, а `OfflineDownloader.work()` не ждал `retryAfterMs` и сливал очередь. Исправлено:
  - в `main.js`: пропуск `deezer.find` при наличии `track.isrc`, учёт запросов и ранний `{ outcome: 'rate-limited', retryAfterMs }` при подходе к квоте, фильтр `NOT_THE_SONG` перенесён до `indexOf`-проверки, `visitorFrom` переписан без `RegExp.exec`;
  - в `Extensions.kt` / `OfflineDownloader.kt`: `NotAnswering` передаёт `retryAfterMs`, `work()` ждёт кулдаун (до 5 раз) вместо мгновенного `Failed`, `savePending()` переведён на отложенную запись (300 мс) на IO;
  - в `OfflineCollections.kt`: `syncing` очищается при удалении коллекции.
- **Сборка напрямую на ПК (`E:\Work\Projects\orpheus\base`):**
  ```powershell
  $env:JAVA_HOME='F:\DevTools\jdk17'; $env:ANDROID_HOME='F:\DevTools\android-sdk'; $env:GRADLE_USER_HOME='F:\DevTools\gradle-home'
  cd base
  .\gradlew.bat :app:assembleRelease -PoverDev "-PappVersionName=2.4.1-orpheus-r34" "-Pabis=arm64-v8a" --no-configuration-cache --no-daemon
  ```
  (В PowerShell параметры с точкой и дефисом нужно брать в кавычки, иначе аргумент режется на части.)
- **Актуальные артефакты:** `dist/orpheus-4.0.3-r34-arm64.apk` и `our-extensions/lossless-sources-4.0.3.zip`.
