#!/usr/bin/env python3
"""Проверка manifest.json расширения по правилам установщика Orpheus.

Правила взяты из base/extensions/src/main/kotlin/app/myspoti/extensions/Manifest.kt
(problems() и actionProblems()) на 2.2.0 — чтобы ошибку ловить здесь, а не на телефоне.
"""
import json
import re
import sys

API_VERSION = 1
WHY_MAX = 80

ACTIONS = {
    "attest", "audio.source", "download.source", "home.sections", "library.read", "library.write",
    "lyrics.provide", "lyrics.romanize", "menu.album", "menu.artist", "menu.items", "menu.playlist",
    "menu.track", "network", "notify", "playback.control", "playback.events", "playback.mirror",
    "playback.queue", "player.buttons", "player.control", "player.read", "playlists.write",
    "search.provide", "settings.page", "spotify.catalog", "spotify.raw", "storage",
    "trackinfo.provide", "ui.style", "webview.auth", "webview.page",
}
# действия, которым можно перечислять hosts / writes
NETWORK = "network"
SPOTIFY_RAW = "spotify.raw"

ID = re.compile(r"^[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)+$")
KEY = re.compile(r"^[A-Za-z0-9_]+$")
HOST = re.compile(r"^(\*|\*\.[a-z0-9.-]+|[a-z0-9.-]+)$")
TAG = re.compile(r"^[a-z0-9 -]{1,24}$")
SETTING_TYPES = {"text", "secret", "toggle", "number", "choice", "button"}


def problems(m: dict) -> list:
    out = []
    if not ID.match(m.get("id", "")):
        out.append('id "%s": lower case, reverse-domain, at least two parts' % m.get("id"))
    name = m.get("name", "")
    if not name or len(name) > 40:
        out.append("name: 1 to 40 characters")
    if not m.get("version") or len(m["version"]) > 20:
        out.append("version: 1 to 20 characters")
    if m.get("versionCode", 1) < 1:
        out.append("versionCode: 1 or more")
    if not (1 <= m.get("apiVersion", 1) <= API_VERSION):
        out.append("apiVersion: this Orpheus speaks %d" % API_VERSION)
    if not m.get("author") or len(m["author"]) > 60:
        out.append("author: 1 to 60 characters")
    if len(m.get("description", "")) > 500:
        out.append("description: %d characters, 500 at most" % len(m["description"]))
    main = m.get("main", "")
    if not main.endswith(".js") or "/" in main or "\\" in main:
        out.append('main "%s": a .js file at the root of the package' % main)

    actions = m.get("actions", [])
    if not actions:
        out.append("actions: at least one (known: %s)" % ", ".join(sorted(ACTIONS)))
    seen = set()
    for r in actions:
        n = r.get("name", "")
        if n not in ACTIONS:
            out.append('action "%s": unknown (known: %s)' % (n, ", ".join(sorted(ACTIONS))))
        why = r.get("why", "") or ""
        if not why.strip():
            out.append('action "%s": say why the extension needs it in "why" (1 to %d characters)' % (n, WHY_MAX))
        elif len(why) > WHY_MAX:
            out.append('action "%s": "why" is %d characters, %d at most' % (n, len(why), WHY_MAX))
        if n == NETWORK:
            if not r.get("hosts"):
                out.append('network: list the hosts it calls')
            for h in r.get("hosts", []):
                if not HOST.match(h):
                    out.append('network host "%s": a host name, *.domain, or *' % h)
        elif r.get("hosts"):
            out.append('action "%s": only network takes hosts' % n)
        if n in seen:
            out.append("actions: an action listed twice (%s)" % n)
        seen.add(n)

    settings = m.get("settings", [])
    for s in settings:
        if not KEY.match(s.get("key", "")):
            out.append('setting "%s": letters, digits and _ only' % s.get("key"))
        if s.get("type", "text") not in SETTING_TYPES:
            out.append('setting "%s": type %s unknown' % (s.get("key"), s.get("type")))
        if s.get("type") == "choice" and not s.get("options"):
            out.append('setting "%s": a choice needs options' % s.get("key"))
        if s.get("type") == "button" and s.get("default") is not None:
            out.append('setting "%s": a button has no default' % s.get("key"))
        if not (s.get("label") or "").strip():
            out.append('setting "%s": a label' % s.get("key"))
    keys = [s.get("key") for s in settings]
    if len(keys) != len(set(keys)):
        out.append("settings: a key listed twice")
    if settings and "settings.page" not in seen:
        out.append("settings: add the settings.page action (with its why) to have a settings page")

    if len(m.get("tags", [])) > 8:
        out.append("tags: 8 at most")
    for t in m.get("tags", []):
        if not TAG.match(t):
            out.append('tag "%s": 1 to 24 characters, lower case letters, digits, spaces and -' % t)
    return out


def main() -> int:
    path = sys.argv[1] if len(sys.argv) > 1 else "manifest.json"
    m = json.load(open(path, encoding="utf-8"))
    found = problems(m)
    if not found:
        print("манифест годен: %d действий, %d настроек" % (len(m.get("actions", [])), len(m.get("settings", []))))
        return 0
    print("НЕ УСТАНОВИТСЯ, причин: %d" % len(found))
    for p in found:
        print("  - " + p)
    return 1


if __name__ == "__main__":
    sys.exit(main())
