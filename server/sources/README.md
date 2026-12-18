# Orpheus · Server Source Gateway (`orpheus-sources`)

Отдельная изолированная служба для серверного подключения источников загрузки и управления устройствами. Полностью отделена от панели Hermes и службы `orpheus-dj`. Слушает `127.0.0.1:19188`.

## Границы и безопасность

- **Изоляция**: отдельный системный пользователь `orpheus-sources`, каталог `/opt/orpheus-sources`, конфигурация `/etc/orpheus-sources` (`0640`), отдельный systemd-юнит `orpheus-sources.service`.
- **Два раздельных контура авторизации**:
  - **Owner API (`/owner/...`)**: только для владельца (отдельный Bearer-токен, публикация только внутри Tailscale, никогда наружу).
  - **Device API (`/v1/...`)**: только для привязанных устройств (одноразовый код привязки `POST /v1/pair/claim` -> отзываемый токен устройства). Сессии `orpheus-dj` и токен владельца здесь не принимаются.
- **Никаких секретов в клиенте**: ключи и учётные записи провайдеров остаются на сервере. Клиент получает только краткоживущий доступ к одной записи (`/v1/grants/<id>`).
- **Никаких произвольных URL**: запросы с полями `url` / `target_url` / `fetch_url` отклоняются (`400 arbitrary_url_rejected`).
- **Обезличенная телеметрия**: `/owner/status` и `/owner/events` не содержат названий треков, исполнителей, URL, cookies или токенов — только агрегаты, коды ошибок и correlation ID.

## Адаптеры

- `TestSourceAdapter` (`test_source`): синтетический тестовый каталог с разными версиями, возможностями `flac`/`aac`, однопоточным обновлением истёкшей сессии и инъекцией сбоев (`401`, `403`, `429 + Retry-After`, `download_forbidden`, `version_mismatch`, `timeout`) для автоматических и сквозных проверок. Включается только при наличии флага `/etc/orpheus-sources/enable-test-source` или переменной `ORPHEUS_SOURCES_TEST_ADAPTER=1`.
- `qobuz_account`, `tidal_account`: явные неподключённые заглушки (`not_connected` / «Аккаунт не подключён») до выбора реального аккаунта и проверки лицензионных условий.

## Конечные точки

- `GET /health` — проверка живости процесса.
- Owner API (`/owner/...`, Bearer owner token):
  - `GET /owner/status`
  - `GET /owner/sources`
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
