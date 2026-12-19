"""Owner's account slots. Credentials stay in individual adapters."""
from __future__ import annotations

import json
import os
from pathlib import Path
import re
import secrets
import tempfile
import threading

from adapters import LibraryAdapter
from oauth_accounts import OAuthAccount

PROVIDERS = {"qobuz": "Qobuz", "tidal": "TIDAL", "deezer": "Deezer"}


class Accounts:
    def __init__(self, state: Path, config: Path, library: Path):
        self.lock = threading.RLock()
        self.path = state / "accounts.json"
        self.config = json.loads(config.read_text("utf-8")) if config.exists() else {}
        self.library = library
        self.items = {}
        self.rows = {}
        if self.path.exists():
            data = json.loads(self.path.read_text("utf-8"))
        else:
            data = [dict(id=k + "_account", provider_id=k, label=v, priority=i * 10)
                    for i, (k, v) in enumerate(PROVIDERS.items(), 1)]
            data.append(dict(id="library", provider_id="library", label="Фонотека сервера", priority=5))
        for row in data:
            self._insert(row)

    def _insert(self, row):
        key, provider, label = row["id"], row["provider_id"], row["label"]
        if not re.fullmatch(r"[a-z0-9_]{1,64}", key):
            raise ValueError("invalid source id")
        if provider == "library":
            adapter = LibraryAdapter(key, label, self.library, state_path=self.path.parent / "library.json")
        elif provider in ("tidal", "deezer"):
            adapter = OAuthAccount(key, provider, label, self.config.get(provider, {}), self.path.parent)
        elif provider == "qobuz":
            # Optional export of authorised purchases, isolated per account.
            # This is not a streaming subscription login.
            adapter = LibraryAdapter(key, label, self.library / "qobuz" / key,
                                     state_path=self.path.parent / (key + ".json"))
        else:
            raise ValueError("unknown provider")
        self.items[key], self.rows[key] = adapter, row

    def _save(self):
        with tempfile.NamedTemporaryFile("w", encoding="utf-8", dir=self.path.parent, delete=False) as f:
            json.dump(list(self.rows.values()), f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(f.name, self.path)

    def snapshot(self):
        with self.lock:
            return [self.items[r["id"]] for r in sorted(self.rows.values(), key=lambda r: r["priority"])]

    def describe(self, adapter):
        with self.lock:
            row = self.rows[adapter.id]
            diag = adapter.diagnostics() if hasattr(adapter, "diagnostics") else {}
            result = {**adapter.status(), **diag, **row, "removable": adapter.id.startswith("acc_"), "is_test": False}
            if row["provider_id"] == "qobuz":
                result.update(can_connect=(adapter.root / "index.json").is_file(),
                              note="Импорт покупок Qobuz. Прямой вход требует доступа партнёра. Внешний поиск FLAC работает отдельно.")
            elif row["provider_id"] == "library":
                result.update(can_connect=True, note="Только разрешённые к скачиванию файлы из каталога владельца.")
            return result

    def change(self, action, key, body):
        with self.lock:
            priority = body.get("priority", 50)
            if type(priority) is not int or not 1 <= priority <= 99:
                return {"error": "invalid_priority"}, 400
            if action == "add":
                provider = body.get("provider_id")
                label = body.get("label")
                if (not isinstance(provider, str) or provider not in PROVIDERS or
                        not isinstance(label, str) or not 1 <= len(label.strip()) <= 48 or
                        not label.isprintable() or len(self.items) >= 32):
                    return {"error": "invalid_account"}, 400
                key = "acc_" + secrets.token_hex(8)
                self._insert(dict(id=key, provider_id=provider, label=label.strip(), priority=priority))
            elif key not in self.rows:
                return {"error": "source_not_found"}, 404
            elif action == "priority":
                self.rows[key]["priority"] = priority
            elif action == "remove" and key.startswith("acc_"):
                self.items[key].disconnect()
                del self.rows[key], self.items[key]
                self._save()
                return {"ok": True}, 200
            else:
                return {"error": "protected_source"}, 409
            self._save()
            return {"source": self.describe(self.items[key])}, 200
