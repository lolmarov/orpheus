# Orpheus · Server Source Gateway (`orpheus-sources`)

Отдельная изолированная служба для серверного подключения источников загрузки и управления устройствами. Полностью отделена от панели Hermes и службы `orpheus-dj`. В одном процессе работают два HTTP-сервера на loopback. Порт 19188 предназначен для владельца и возврата OAuth, порт 19189 для устройств. Размещайте первый только за закрытым HTTPS-прокси. Публичный HTTPS-прокси должен вести исключительно на 19189. Оба адреса отвечают на `/health`.

## Границы и безопасность

- **Изоляция**: отдельный системный пользователь `orpheus-sources`, каталог `/opt/orpheus-sources`, конфигурация `/etc/orpheus-sources` (`0640`), отдельный systemd-юнит `orpheus-sources.service`.
- **Два раздельных контура авторизации**:
  - **Owner API (`/owner/...`)**: только для владельца (отдельный Bearer-токен, публикация только внутри Tailscale, никогда наружу).
  - **Device API (`/v1/...`)**: только для привязанных устройств (одноразовый код привязки `POST /v1/pair/claim` -> отзываемый токен устройства). Сессии `orpheus-dj` и токен владельца здесь не принимаются.
- **Никаких секретов в клиенте**: ключи и учётные записи провайдеров остаются на сервере. Клиент получает только краткоживущий доступ к одной записи (`/v1/grants/<id>`).
- **Никаких произвольных URL**: запросы с полями `url` / `target_url` / `fetch_url` отклоняются (`400 arbitrary_url_rejected`).
- **Обезличенная телеметрия**: `/owner/status` и `/owner/events` не содержат названий треков, исполнителей, URL, cookies или токенов — только агрегаты, коды ошибок и correlation ID.

## Адаптеры

- При запуске `python3 app.py` (Python 3.12, Waitress) загружаются серверная фонотека, Qobuz, TIDAL и Deezer. Синтетический адаптер используется только в тестах. Наличие записи аккаунта само по себе не означает авторизацию или доступность FLAC.
- В `/etc/orpheus-sources/owner-token-hash` хранится SHA-256 случайного токена владельца в hex. Для `/var/lib/orpheus-sources` нужен доступ на запись только у службы. Содержимое этого каталога, ключи и настройки провайдеров не включать в отчёты и Git.
- Для входа TIDAL и Deezer нужны зарегистрированные клиенты. В закрытом `/etc/orpheus-sources/providers.json` задайте объекты `tidal` и `deezer` с полями `client_id`, `scope`, `redirect_uri` и `client_secret` (обязателен для Deezer). Зарегистрированный адрес возврата должен точно совпадать с закрытым HTTPS-адресом владельца с путём `/oauth/callback`. После изменения конфигурации перезапустите службу. Успешный OAuth ещё не даёт возможности скачивать каталог по подписке. Адаптеры этих двух сервисов не выдают аудио.
- Для файлов, на выдачу которых есть разрешение, укажите список записей в `/srv/orpheus-library/index.json`. Для импортированных покупок Qobuz используйте `/srv/orpheus-library/qobuz/<id>/index.json`, где первый id равен `qobuz_account`. Прямой вход в Qobuz здесь не реализован. Прямой поиск в Android-расширении независим.
- Пример записи массива показан ниже. Путь относительный внутри каталога, длительность в мс, контрольную сумму нужно вычислить по исходному FLAC. Для файлов свыше 256 КиБ она обязательна. При замене публикуйте готовые файлы атомарно, не перезаписывайте открытые файлы. Службе нужен доступ только для чтения.

```json
[{"file":"recording.flac","catalog_id":"example-1","title":"Recording","artist":"Artist","isrc":"USABC1234567","version":"","duration_ms":180000,"allow_download":true,"sha256":"<64 hex>"}]
```

## Конечные точки

- `GET /health` — проверка живости процесса.
- Owner API (`/owner/...`, Bearer owner token):
  - `GET /owner/status`
  - `GET /owner/sources`
  - `POST /owner/accounts` принимает provider_id, label и priority (1–99, меньше означает раньше)
  - `POST /owner/sources/<id>/priority`
  - `POST /owner/sources/<id>/remove` для созданных владельцем записей
  - `POST /owner/sources/<id>/check`
  - `POST /owner/sources/<id>/connect/start`
  - `POST /owner/sources/<id>/connect/complete`
  - `POST /owner/sources/<id>/connect/cancel`
  - `POST /owner/sources/<id>/disconnect`
  - `GET /owner/devices`
  - `POST /owner/devices/pair`
  - `POST /owner/devices/<id>/revoke`
  - `GET /owner/events`
- Device API (`/v1/...`):
  - `POST /v1/pair/claim`
  - `GET /v1/status`
  - `POST /v1/resolve`
  - `GET /v1/grants/<grant_id>`

## Проверка

```sh
python3 -B -m unittest discover -s server/sources
```
