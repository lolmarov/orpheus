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
from deezer_account import DeezerAccount
from qobuz_account import QobuzAccount
from tidal_account import TidalAccount

PROVIDERS = {"qobuz": "Qobuz", "tidal": "TIDAL", "deezer": "Deezer"}
IMPORT_TOOLS = {"qobuz": "qobuz-dl", "tidal": "tidekeeper", "deezer": "deezer-downloader"}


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
            existing_providers = {r.get("provider_id") for r in data if isinstance(r, dict)}
            added_default = False
            for i, (k, v) in enumerate(PROVIDERS.items(), 1):
                if k not in existing_providers:
                    data.append(dict(id=k + "_account", provider_id=k, label=v, priority=i * 10))
                    added_default = True
            if added_default:
                self._rows_raw = data
            else:
                self._rows_raw = None
        else:
            data = [dict(id=k + "_account", provider_id=k, label=v, priority=i * 10)
                    for i, (k, v) in enumerate(PROVIDERS.items(), 1)]
            data.append(dict(id="library", provider_id="library", label="Фонотека сервера", priority=5))
            for key, tool in (self.config.get("imports") or {}).items():
                provider = next((p for p, t in IMPORT_TOOLS.items() if t == tool), None)
                if provider and key not in [r["id"] for r in data]:
                    data.append(dict(id=key, provider_id=provider, priority=50,
                                     label=PROVIDERS.get(provider, provider.title())))
            self._rows_raw = None
        for row in data:
            provider = row.get("provider_id")
            if provider not in PROVIDERS and provider != "library":
                continue
            self._insert(row)
        if self._rows_raw is not None:
            try:
                self._save()
            except OSError:
                pass

    def _insert(self, row):
        key, provider, label = row["id"], row["provider_id"], row["label"]
        if not re.fullmatch(r"[a-z0-9_]{1,64}", key):
            raise ValueError("invalid source id")
        tool = self.config.get("imports", {}).get(key)
        if tool is not None:
            if tool != IMPORT_TOOLS.get(provider):
                raise ValueError("invalid import tool for provider")
            # The gateway only reads completed exports. An Android request
            # cannot run a client or pass it a URL, credentials or a path.
            adapter = LibraryAdapter(key, label, self.library / "imports" / provider / key,
                                     state_path=self.path.parent / (key + ".import.json"))
        elif provider == "library":
            adapter = LibraryAdapter(key, label, self.library, state_path=self.path.parent / "library.json")
        elif provider == "tidal":
            adapter = TidalAccount(key, label, self.config.get("tidal", {}), self.path.parent)
        elif provider == "deezer":
            adapter = DeezerAccount(key, label, self.config.get("deezer", {}), self.path.parent)
        elif provider == "qobuz":
            adapter = QobuzAccount(key, label, self.config.get("qobuz", {}), self.path.parent)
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
            tool = self.config.get("imports", {}).get(adapter.id)
            if tool:
                result.update(import_tool=tool, can_connect=(adapter.root / "index.json").is_file(),
                              note=f"Импорт через {tool}. Доступны только проверенные файлы.")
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
