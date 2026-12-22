#!/usr/bin/env python3
"""Lyrics coverage: plays a varied list of tracks with the Lyrics app open and reports how many
get synced lyrics, plain lyrics, or none. Each query is resolved through the app's own catalog
search (as a user would), once as a YouTube Music "song" and once as a "video" (channel-style
metadata), so the effect of channel names is visible.

Usage: python tools/lyrics_coverage.py -s SERIAL
"""
import argparse, json, sys, time, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import acceptance as A

QUERIES = [
    ("en", "old", "Queen Bohemian Rhapsody"), ("en", "old", "Michael Jackson Billie Jean"),
    ("en", "old", "Frank Sinatra My Way"), ("en", "old", "Nirvana Smells Like Teen Spirit"),
    ("en", "new", "The Weeknd Blinding Lights"), ("en", "new", "Billie Eilish bad guy"),
    ("en", "new", "Taylor Swift Anti-Hero"), ("en", "new", "Olivia Rodrigo drivers license"),
    ("es", "new", "Luis Fonsi Despacito"), ("es", "new", "Bad Bunny Tití Me Preguntó"),
    ("es", "new", "Rosalía Malamente"), ("es", "old", "Shakira La Tortura"),
    ("ro", "old", "O-Zone Dragostea Din Tei"), ("ro", "new", "Inna Hot"),
    ("ro", "new", "Carla's Dreams Sub Pielea Mea"), ("ro", "new", "Smiley Dor de tine"),
    ("hi", "new", "Arijit Singh Tum Hi Ho"), ("hi", "new", "Kesariya Arijit Singh"),
    ("hi", "old", "Chaiyya Chaiyya Sukhwinder Singh"), ("hi", "old", "Tujhe Dekha To Lata Mangeshkar"),
]


def main():
    ap = argparse.ArgumentParser(); ap.add_argument("-s", "--serial"); a = ap.parse_args()
    A.SERIAL = a.serial
    A.adb("shell", "am", "start", "-n", "dev.modulo.app/.ui.MainActivity"); time.sleep(4)
    A.call("addons.restoreDefaults"); A.call("player.clear")
    A.install(A.BUNDLED, "lyrics")
    A.js("(App.go('app',{id:'lyrics'}), 1)"); time.sleep(2)
    rows = []
    for lang, era, q in QUERIES:
        for flt in ("SONGS", "VIDEOS"):
            items = [i for i in A.call("catalog.search", {"query": q, "filter": flt}) if i.get("kind") == "TRACK"]
            if not items:
                rows.append((lang, era, q, flt, None, "no search result", "")); continue
            t = items[0]
            A.call("player.playTracks", {"tracks": [t]})
            r = A.wait(lambda: A.call("ext.storage.get", {"addonId": "lyrics", "key": "lyr2:" + t["id"]}), 40)
            kind = "timeout" if not r else "synced" if r.get("synced") else "plain" if r.get("plain") else "instrumental" if r.get("instrumental") else "none"
            detail = (r.get("name", "") + " / " + r.get("artist", "")) if r and not r.get("none") else json.dumps((r or {}).get("query"), ensure_ascii=False)
            rows.append((lang, era, q, flt, t, kind, detail))
            print(f"{lang} {era:3} {flt:6} {kind:8} | {t['title'][:45]:45} | {t.get('artist') or ''} -> {detail}", flush=True)
            time.sleep(0.5)   # LRCLIB asks for sequential, spaced requests
    A.call("player.clear"); A.js("(App.go('home'), 1)")
    for flt in ("SONGS", "VIDEOS"):
        sub = [r for r in rows if r[3] == flt]
        counts = {k: sum(1 for r in sub if r[5] == k) for k in ("synced", "plain", "instrumental", "none", "timeout", "no search result")}
        print(f"\n{flt}: {len(sub)} tracks -> " + ", ".join(f"{k} {v}" for k, v in counts.items() if v))


if __name__ == "__main__":
    main()
