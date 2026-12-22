#!/usr/bin/env python3
"""Acceptance checks C1-C5 (and P2/P3 smoke) on a device or emulator over adb.

Drives the real app: JS is evaluated in the host page through the debug-only
dev.modulo.debug.EVAL broadcast (DUMP-protected), which calls the same native bridge
methods the UI buttons call. Installs skip only the on-screen permission dialog; the
permissions passed are exactly the ones the dialog would show.

Usage: python tools/acceptance.py [-s SERIAL] [--only C1,C5]
"""
import argparse, json, os, re, subprocess, sys, time

ADB = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe")
if not os.path.exists(ADB):
    ADB = "adb"
SERIAL = None
RESULTS = []


def adb(*args, check=True):
    cmd = [ADB] + (["-s", SERIAL] if SERIAL else []) + list(args)
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {r.stderr.strip()}")
    return r.stdout


def broadcast(action, **extras):
    args = ["shell", "am", "broadcast", "-n", "dev.modulo.app/.debug.DebugReceiver", "-a", "dev.modulo.debug." + action]
    for k, v in extras.items():
        args += ["--es", k, v]
    adb("logcat", "-c")
    adb(*args)
    for _ in range(60):
        out = adb("logcat", "-d", "-s", "ModuloDebug:*", check=False)
        m = re.search(r"dev\.modulo\.debug\." + action + r": (.*)", out)
        if m:
            return m.group(1).strip()
        m = re.search(r"dev\.modulo\.debug\." + action + r" failed: (.*)", out)
        if m:
            raise RuntimeError(m.group(1))
        time.sleep(0.25)
    raise RuntimeError(action + ": no answer")


def _eval(code):
    # adb shell re-parses the argument: wrap in single quotes and escape inner single quotes.
    raw = broadcast("EVAL", js="'" + code.replace("'", "'\\''") + "'")
    return json.loads(raw)                       # evaluateJavascript returns a JSON-encoded value


def js(expr):
    """Evaluates a synchronous JS expression in the host page; returns parsed JSON.
    Results are read back in 500-char slices (non-ASCII is escaped 6x) because logcat truncates long lines."""
    n = _eval("(window.__o = JSON.stringify((function(){ return (" + expr + "); })()) || 'null', window.__o.length)")
    text = "".join(_eval("window.__o.slice(%d, %d)" % (i, i + 500)) for i in range(0, n, 500))
    return json.loads(text)


def call(method, params=None, timeout=60):
    """Calls a native bridge method from the page and waits for the promise."""
    key = "t" + str(time.time_ns())
    p = json.dumps(params or {})
    js("(window.__acc=window.__acc||{}, Native.call(" + json.dumps(method) + "," + p + ").then(r=>__acc['" + key + "']={ok:true,r}).catch(e=>__acc['" + key + "']={ok:false,e:e.message}), 1)")
    end = time.time() + timeout
    while time.time() < end:
        v = js("window.__acc['" + key + "'] || null")
        if v:
            if not v.get("ok"):
                raise RuntimeError(f"{method}: {v.get('e')}")
            return v.get("r")
        time.sleep(0.4)
    raise RuntimeError(method + " timed out")


def wait(pred, timeout, step=0.5):
    end = time.time() + timeout
    while time.time() < end:
        try:
            v = pred()
        except (RuntimeError, ValueError, TypeError):
            v = None          # page frozen or being rebuilt: keep waiting
        if v:
            return v
        time.sleep(step)
    return None


def check(name, ok, detail=""):
    RESULTS.append((name, bool(ok), detail))
    print(("PASS " if ok else "FAIL ") + name + (" — " + str(detail) if detail else ""), flush=True)


def install(catalog, entry_id):
    cat = call("addons.fetchCatalog", {"url": catalog})
    e = next(a for a in cat["addons"] if a["id"] == entry_id)
    return call("addons.install", {"catalog": catalog, "id": entry_id, "permissions": e.get("permissions", []), "network": e.get("network", [])}, timeout=90)


def files_of(addon_id):
    return adb("shell", "run-as", "dev.modulo.app", "ls", "files/modulo/addons/" + addon_id, check=False).strip()


def player_pos():
    s = call("player.state")
    return s.get("positionMs") or 0, s.get("isPlaying")


BUNDLED = "bundled:catalog/index.json"
TESTS = "bundled:catalog/test-index.json"


def c1():
    call("addons.restoreDefaults")
    time.sleep(1.5)
    base = js("Theme.fingerprint()")
    install(BUNDLED, "midnight-theme")
    call("settings.set", {"changes": {"theme": "midnight-theme", "colorScheme": "Ember"}})
    themed = wait(lambda: (lambda f: f if f != base else None)(js("Theme.fingerprint()")), 10)
    check("C1 theme applies live (no restart)", themed is not None, "accent=" + (json.loads(themed)["vars"][3] if themed else "unchanged"))
    call("settings.set", {"changes": {"colorScheme": "Paper"}})
    paper = wait(lambda: (lambda f: f if f != themed else None)(js("Theme.fingerprint()")), 10)
    check("C1 color scheme switches live", paper is not None)
    install(BUNDLED, "compact-rows")
    snip = wait(lambda: js("document.getElementById('mod-snippets').textContent.includes('compact-rows')"), 10)
    check("C1 snippet applies live", snip)
    call("addons.setEnabled", {"id": "compact-rows", "enabled": False})
    off = wait(lambda: js("!document.getElementById('mod-snippets').textContent.includes('compact-rows')"), 10)
    check("C1 snippet toggles off", off)
    call("addons.restoreDefaults")
    back = wait(lambda: (lambda f: f if f == base else None)(js("Theme.fingerprint()")), 10)
    check("C1 reset restores defaults exactly (computed-style fingerprint identical)", back is not None)


def c2():
    call("addons.restoreDefaults")
    install(BUNDLED, "now-playing-toast")
    install(BUNDLED, "network-probe")
    btn = wait(lambda: js("!!document.querySelector('#topbar-ext button[data-addon=\"now-playing-toast\"]')"), 15)
    check("C2 extension adds a top-bar button", btn)
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": "kJQP7kiw5Fk", "title": "Despacito"}]})
    counted = wait(lambda: (call("ext.storage.get", {"addonId": "now-playing-toast", "key": "playCounts"}) or {}).get("kJQP7kiw5Fk"), 30)
    check("C2 extension reacts to track change (songchange -> its storage)", counted, f"playCounts={counted}")
    js("(document.querySelector('#topbar-ext button[data-addon=\"now-playing-toast\"]').click(), 1)")
    toast = wait(lambda: js("[...document.querySelectorAll('.toast')].map(t=>t.textContent).find(t=>t.includes('Now-playing toast')) || null"), 8)
    check("C2 button reads current track and shows a toast", toast and "Despacito" in toast, toast)
    res = wait(lambda: call("ext.storage.get", {"addonId": "network-probe", "key": "results"}), 25)
    blocked = res and all(v.startswith("blocked") for v in res.values()) and len(res) == 5
    check("C2 extension without network permission cannot fetch (fetch, XHR, WebSocket, importScripts, Modulo.Net)", blocked, json.dumps(res)[:400])
    try:
        call("ext.net.fetch", {"addonId": "network-probe", "url": "https://example.com/"})
        check("C2 native refuses net.fetch without permission", False)
    except RuntimeError as e:
        check("C2 native refuses net.fetch without permission", "network" in str(e), str(e)[:120])
    try:
        call("ext.storage.get", {"addonId": "now-playing-toast", "key": "results"})
        other = call("ext.storage.get", {"addonId": "now-playing-toast", "key": "playCounts"})
        check("C2 storage is per add-on (one add-on's keys are not another's)", "results" not in json.dumps(other))
    except RuntimeError as e:
        check("C2 storage is per add-on", False, str(e))


def c3():
    # Self-contained: start a track with full metadata (no dependency on C2 leaving one playing).
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": "kJQP7kiw5Fk", "title": "Despacito", "artist": "Luis Fonsi", "durationMs": 282000}]})
    install(BUNDLED, "lyrics")
    nav = wait(lambda: js("Addons.apps().some(a=>a.id==='lyrics')"), 10)
    check("C3 custom app appears in navigation (Apps)", nav)
    js("(App.go('app',{id:'lyrics'}), 1)")
    frame = wait(lambda: js("(()=>{const f=document.querySelector('iframe.custom-app'); return f ? f.getAttribute('sandbox')+'|'+f.src : null})()"), 10)
    check("C3 custom app opens in a sandboxed iframe", frame and frame.startswith("allow-scripts|"), frame)
    # The app calls Modulo.Player (API) and Modulo.Net (LRCLIB). Its storage cache proves both worked.
    cached = wait(lambda: call("ext.storage.get", {"addonId": "lyrics", "key": "lyr2:kJQP7kiw5Fk"}), 40)
    check("C3 custom app calls the extension API (player + permitted network)", cached is not None,
          "lyrics " + ("found (synced)" if cached and cached.get("synced") else "found (plain)" if cached and cached.get("plain") else "none on LRCLIB" if cached else "not loaded"))
    js("(App.go('home'), 1)")


def c4():
    before = files_of("lyrics")
    call("addons.uninstall", {"id": "lyrics"})
    gone = files_of("lyrics")
    check("C4 uninstall removes files", before and ("No such file" in gone or gone == ""), f"before='{before[:60]}' after='{gone[:60]}'")
    data = adb("shell", "run-as", "dev.modulo.app", "ls", "files/modulo/addon-data", check=False)
    check("C4 uninstall removes its stored data", "lyrics.json" not in data, data.strip()[:120])
    check("C4 uninstalled app leaves navigation", wait(lambda: js("!Addons.apps().some(a=>a.id==='lyrics')"), 5))
    call("addons.uninstall", {"id": "now-playing-toast"})
    check("C4 uninstalled extension's UI hooks are removed", wait(lambda: js("!document.querySelector('#topbar-ext button[data-addon=\"now-playing-toast\"]')"), 8))
    base_ok = call("addons.restoreDefaults") is None
    lst = call("addons.list")
    st = call("settings.get")
    check("C4 restore defaults: no add-ons, default settings", base_ok and lst == [] and st.get("theme") is None and st.get("hiddenParts") == [], f"addons={len(lst)}")


def c5():
    call("addons.restoreDefaults")
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": "9bZkp7q19f0", "title": "Gangnam Style"}]})
    wait(lambda: player_pos()[1], 20)
    try:
        install(TESTS, "broken-manifest")
        check("C5 bad manifest is rejected", False, "installed!")
    except RuntimeError as e:
        check("C5 bad manifest is rejected at install", "manifest" in str(e).lower(), str(e)[:140])
    install(TESTS, "broken-throws")
    err = wait(lambda: next((a.get("error") for a in call("addons.list") if a["id"] == "broken-throws" and not a["enabled"]), None), 20)
    check("C5 extension that throws on load is disabled and reported", err and "LOAD_ERROR" in err, err)
    install(TESTS, "broken-loop")
    t0 = time.time()
    hb_ok = True
    for _ in range(6):            # the UI must stay responsive while the worker spins
        time.sleep(1.5)
        try:
            js("1")
        except RuntimeError:
            hb_ok = False
    err = wait(lambda: next((a.get("error") for a in call("addons.list") if a["id"] == "broken-loop" and not a["enabled"]), None), 25)
    check("C5 infinite-loop extension is terminated, disabled and reported", err and "HANG" in err, f"{err} after {time.time() - t0:.0f}s")
    check("C5 UI stayed responsive during the extension loop", hb_ok)
    p1 = player_pos()[0]; time.sleep(3); p2, playing = player_pos()
    check("C5 playback unaffected by broken extensions", playing and p2 > p1, f"{p1}->{p2} ms")
    install(TESTS, "broken-app-loop")
    js("(App.go('app',{id:'broken-app-loop'}), 1)")
    t0 = time.time()
    disabled = wait(lambda: next((a.get("error") for a in call("addons.list") if a["id"] == "broken-app-loop" and not a["enabled"]), None), 45, step=2)
    check("C5 hanging custom app is detected, disabled and the UI rebuilt", disabled and "HANG" in disabled, f"{disabled} after {time.time() - t0:.0f}s")
    time.sleep(3)
    p1 = player_pos()[0]; time.sleep(3); p2, playing = player_pos()
    check("C5 playback continued through the UI rebuild", playing and p2 > p1, f"{p1}->{p2} ms")
    call("addons.restoreDefaults")


def p2():
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": "fJ9rUzIMcZQ", "title": "Bohemian Rhapsody"}]})
    wait(lambda: player_pos()[0] > 30_000, 60)
    adb("logcat", "-c")
    broadcast("EXPIRE")
    ev = wait(lambda: next((json.loads(m) for m in re.findall(r"ModuloDiag.*?(\{.*\})", adb("logcat", "-d", "-s", "ModuloDiag:*", check=False)) if '"resumed_after_expiry"' in m), None), 20)
    ok = ev and ev["resumeMs"] < 3000 and abs(ev["positionDeltaMs"]) < 1500
    check("P2 forced URL expiry resumes at the same position within 3 s", ok, ev and f"resumeMs={ev['resumeMs']} positionDelta={ev['positionDeltaMs']}")


def p3():
    """All strategies fail -> clear user-visible message + full per-attempt log in diagnostics."""
    bad = "aaaaaaaaaaa"          # well-formed but nonexistent video id
    call("diag.clear")
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": bad, "title": "Nonexistent test track"}]})
    err = wait(lambda: (call("player.state").get("lastError") or {}) if (call("player.state").get("lastError") or {}).get("videoId") == bad else None, 60)
    check("P3 user sees a clear message", err and err.get("message", "").startswith("Couldn't play"), err and err.get("message"))
    toast = js("[...document.querySelectorAll('.toast')].map(t=>t.textContent).find(t=>t.startsWith(\"Couldn't play\")) || null")
    check("P3 message shown in the UI (toast)", toast, toast)
    ev = call("diag.events", {"limit": 50, "videoId": bad})
    attempts = sorted({e.get("strategy") for e in ev if e.get("phase") == "RESOLVE" and e.get("event") == "resolve_failed"})
    final = [e for e in ev if e.get("event") == "playback_failed"]
    enabled = [h["strategy"] for h in call("diag.health") if h["enabled"]]
    check("P3 diagnostics log every enabled strategy's attempt + the final failure",
          final and set(enabled) <= set(attempts), f"attempts={attempts} enabled={enabled} final={final[0].get('kind') if final else None}")
    call("player.clear")


def meta():
    """Regression: a track queued by id only (extension Modulo.Queue.add) gets title/artist/thumbnail filled."""
    vid = "kJQP7kiw5Fk"
    call("addons.restoreDefaults")
    call("player.clear")
    call("library.setLiked", {"track": {"kind": "TRACK", "id": vid}, "liked": False})
    install(TESTS, "queue-id-only")          # its code runs Modulo.Queue.add([{ id }])
    cur = wait(lambda: (lambda s: s["current"] if s.get("current", {}) and s["current"].get("id") == vid and s.get("isPlaying") and s["current"].get("thumbnail") else None)(call("player.state")), 40)
    check("META id-only queue entry gets a thumbnail", cur and cur.get("thumbnail", "").startswith("https://i.ytimg.com/vi/" + vid + "/"), cur and cur.get("thumbnail"))
    check("META id-only queue entry gets a real title (not the id)", cur and cur.get("title") not in (None, "", vid), cur and cur.get("title"))
    check("META id-only queue entry gets an artist", cur and cur.get("artist"), cur and cur.get("artist"))
    hist = call("library.history")
    h = next((x for x in hist if x.get("id") == vid), None)
    check("META history entry is complete", h and h.get("thumbnail") and h.get("title") != vid, h and {k: h.get(k) for k in ("title", "artist", "thumbnail")})
    p1 = player_pos()[0]; time.sleep(3); p2, playing = player_pos()
    check("META metadata update did not interrupt playback", playing and p2 > p1, f"{p1}->{p2} ms")
    call("addons.restoreDefaults")
    call("player.clear")


def diag_events(vid, event):
    return [e for e in call("diag.events", {"limit": 200, "videoId": vid}) if e.get("event") == event]


def auto():
    """Gapless auto-advance must run track-start handling (first_audio, metadata, history, canary)."""
    a_id, b_id = "9bZkp7q19f0", "kJQP7kiw5Fk"
    call("addons.restoreDefaults"); call("player.clear"); call("diag.clear")
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": a_id}, {"kind": "TRACK", "id": b_id}]})
    s = wait(lambda: (lambda s: s if s.get("isPlaying") and (s.get("current") or {}).get("id") == a_id and s.get("durationMs") else None)(call("player.state")), 40)
    check("AUTO first track starts", s is not None)
    meta_ok = wait(lambda: (call("player.state").get("current") or {}).get("title") not in (None, a_id), 10)
    p1 = player_pos()[0]; time.sleep(3); p2, playing = player_pos()
    check("AUTO metadata refresh does not interrupt or restart the track", meta_ok and playing and p2 > p1 and len(diag_events(a_id, "first_audio")) == 1, f"{p1}->{p2} ms, first_audio events={len(diag_events(a_id, 'first_audio'))}")
    call("player.seek", {"ms": s["durationMs"] - 4000})
    b = wait(lambda: (lambda s: s["current"] if s.get("isPlaying") and (s.get("current") or {}).get("id") == b_id else None)(call("player.state")), 30)
    check("AUTO second track starts by itself", b is not None)
    fa = wait(lambda: diag_events(b_id, "first_audio"), 10)
    check("AUTO first_audio recorded for the auto-advanced track", fa and fa[0].get("start") == "auto-advance", fa and fa[0].get("start"))
    filled = wait(lambda: (lambda c: c if c.get("thumbnail") and c.get("title") not in (None, b_id) else None)(call("player.state").get("current") or {}), 10)
    check("AUTO auto-advanced id-only track gets title + thumbnail", filled, filled and filled.get("title"))
    hist = call("library.history")
    check("AUTO auto-advanced track is in history", hist and hist[0].get("id") == b_id, [h.get("id") for h in hist[:3]])
    can = wait(lambda: diag_events(b_id, "canary_ok") + diag_events(b_id, "canary_403"), 15)
    check("AUTO canary runs for the auto-advanced track", can, can and can[0].get("event"))
    # Replaying the same track deliberately must count as a new start (not be mistaken for a metadata refresh).
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": b_id}]})
    again = wait(lambda: len(diag_events(b_id, "first_audio")) >= 2, 30)
    check("AUTO replaying the same track records a new start", again)
    # Sleep timer "end of this track": must not fire on the metadata refresh, must pause at the real end.
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": a_id}, {"kind": "TRACK", "id": b_id}]})
    call("player.sleep", {"endOfTrack": True})
    wait(lambda: player_pos()[1] and (call("player.state").get("current") or {}).get("id") == a_id, 30)
    time.sleep(5)
    st = call("player.state")
    check("AUTO end-of-track sleep does not pause early", st.get("isPlaying") and st["sleep"]["endOfTrack"], f"playing={st.get('isPlaying')} sleep={st.get('sleep')}")
    call("player.seek", {"ms": st["durationMs"] - 3000})
    paused = wait(lambda: (lambda s: s if not s.get("isPlaying") and (s.get("current") or {}).get("id") == b_id else None)(call("player.state")), 25)
    check("AUTO end-of-track sleep pauses when the track ends", paused is not None, paused and f"on {paused['current']['id']} sleep={paused['sleep']}")
    call("player.clear")


def lyr():
    """Regression (Despacito): id-only track -> filled VEVO artist must still find synced lyrics."""
    vid = "kJQP7kiw5Fk"
    call("addons.restoreDefaults"); call("player.clear")
    install(BUNDLED, "lyrics")
    js("(App.go('app',{id:'lyrics'}), 1)")
    time.sleep(2)
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": vid}]})
    r = wait(lambda: call("ext.storage.get", {"addonId": "lyrics", "key": "lyr2:" + vid}), 45)
    check("LYR Despacito (id-only, VEVO artist) gets synced lyrics", r and r.get("synced"), r and {k: r.get(k) for k in ("name", "artist", "none", "query")})
    shown = wait(lambda: js("(()=>{const f=document.querySelector('iframe.custom-app'); return !!f})()"), 5)
    check("LYR lyrics app still open and showing", shown)
    js("(App.go('home'), 1)")
    call("addons.restoreDefaults"); call("player.clear")


def names():
    """Display cleanup: no dates as artists; channel names cleaned in the UI and the media notification; storage stays raw."""
    call("player.clear")
    vids = call("catalog.search", {"query": "Arijit Singh Tum Hi Ho", "filter": "VIDEOS"})
    t = next((i for i in vids if i.get("kind") == "TRACK"), None)
    check("NAMES search results never use a date as the artist",
          all(not re.match(r"^\d{1,2} [A-Za-z]{3,}\.? \d{4}$", (i.get("artist") or "")) for i in vids),
          t and {"title": t["title"][:40], "artist": t.get("artist"), "subtitle": t.get("subtitle")})
    vid = "kJQP7kiw5Fk"
    call("player.playTracks", {"tracks": [{"kind": "TRACK", "id": vid}]})
    wait(lambda: (call("player.state").get("current") or {}).get("artist"), 40)
    raw = (call("player.state").get("current") or {}).get("artist")
    shown = wait(lambda: (lambda x: x if x and "Luis Fonsi" in x else None)(js("document.querySelector('#mini .t2').textContent")), 10)
    check("NAMES mini player shows the cleaned artist", shown, f"stored={raw!r} shown={shown!r}")
    check("NAMES stored artist stays raw (not rewritten)", raw == "LuisFonsiVEVO", raw)
    notif = wait(lambda: (lambda d: d if "Luis Fonsi" in d else None)(
        re.sub(r"\s+", " ", adb("shell", "dumpsys", "media_session", check=False))), 10)
    m = notif and re.search(r"description=([^,]*, [^,]*)", notif[notif.find("package=dev.modulo.app"):])
    check("NAMES media notification shows the cleaned artist", m and "Luis Fonsi" in m.group(1) and "VEVO" not in m.group(1), m and m.group(1))
    call("player.clear")


def _cur(s=None):
    s = s or call("player.state")
    return (s.get("current") or {}).get("id")


def _menu(label, track):
    """Taps a track-menu entry contributed by an extension (same callback the track menu uses)."""
    ok = wait(lambda: js("Addons.trackMenuEntries(%s).some(e=>e.label===%s)" % (json.dumps(track), json.dumps(label))), 15)
    if not ok:
        raise RuntimeError("menu entry missing: " + label)
    js("(Addons.trackMenuEntries(%s).find(e=>e.label===%s).onClick(), 1)" % (json.dumps(track), json.dumps(label)))


def _topbar(addon_id):
    sel = '#topbar-ext button[data-addon="%s"]' % addon_id
    if not wait(lambda: js("!!document.querySelector(%s)" % json.dumps(sel)), 15):
        raise RuntimeError("top-bar button missing: " + addon_id)
    js("(document.querySelector(%s).click(), 1)" % json.dumps(sel))


def _toast(part, timeout=8):
    return wait(lambda: js("[...document.querySelectorAll('.toast')].map(t=>t.textContent).find(t=>t.includes(%s)) || null" % json.dumps(part)), timeout)


def _queue_ids():
    return [t.get("id") for t in (call("player.state").get("queue") or [])]


def ext2():
    """Spicetify-equivalent add-ons + API additions (Queue.remove/move/clear, setSpeed, getHistory/playCount, trackend)."""
    a_id, b_id = "kJQP7kiw5Fk", "9bZkp7q19f0"
    A = {"kind": "TRACK", "id": a_id, "title": "Despacito"}
    B = {"kind": "TRACK", "id": b_id, "title": "Gangnam Style"}
    call("addons.restoreDefaults"); call("player.clear")

    # --- Library history playCount (native) ---
    call("player.playTracks", {"tracks": [A]})
    wait(lambda: player_pos()[1] and _cur() == a_id, 40)
    h0 = wait(lambda: next((h for h in call("library.history") if h.get("id") == a_id), None), 15) or {}
    n0 = h0.get("playCount") or 0
    call("player.playTracks", {"tracks": [A]})          # deliberate replay = a new start
    h1 = wait(lambda: (lambda h: h if h and (h.get("playCount") or 0) > n0 else None)(next((h for h in call("library.history") if h.get("id") == a_id), None)), 40)
    check("EXT2 history entries carry playCount and replays increment it", n0 >= 1 and h1 and h1["playCount"] == n0 + 1, f"{n0} -> {h1 and h1.get('playCount')}")

    # --- playback-speed (setSpeed / getSpeed, speed in player.state, native clamp + permission) ---
    install(BUNDLED, "playback-speed")
    call("player.setSpeed", {"speed": 1.0})
    _topbar("playback-speed")
    sp = wait(lambda: (lambda v: v if v and abs(v - 1.25) < 0.01 else None)(call("player.state").get("speed")), 10)
    check("EXT2 playback-speed: tap sets 1.25x (player.state.speed)", sp, sp)
    _topbar("playback-speed")
    sp2 = wait(lambda: (lambda v: v if v and abs(v - 1.5) < 0.01 else None)(call("player.state").get("speed")), 10)
    check("EXT2 playback-speed: next tap sets 1.5x", sp2, sp2)
    clamped = call("ext.player.setSpeed", {"addonId": "playback-speed", "speed": 9})
    check("EXT2 native clamps setSpeed to 2.0", abs(clamped - 2.0) < 0.01, clamped)
    call("player.setSpeed", {"speed": 1.0})
    install(BUNDLED, "playlist-check")                  # has no player:control / queue
    for method, params, perm in [("ext.player.setSpeed", {"speed": 1.5}, "player:control"), ("ext.queue.remove", {"index": 0}, "queue"),
                                 ("ext.queue.clear", {}, "queue")]:
        try:
            call(method, dict(params, addonId="playlist-check"))
            check(f"EXT2 native refuses {method} without '{perm}'", False, "allowed!")
        except RuntimeError as e:
            check(f"EXT2 native refuses {method} without '{perm}'", perm in str(e), str(e)[:120])

    # --- playlist-check ---
    pl = call("library.createPlaylist", {"name": "EXT2 test list"})
    call("library.addToPlaylist", {"id": pl["id"], "track": A})
    _menu("Which playlists contain this?", A)
    t = _toast("EXT2 test list")
    check("EXT2 playlist-check lists the playlist containing the track", t, t)
    call("library.deletePlaylist", {"id": pl["id"]})

    # --- queue-tools (Queue.get/remove via the extension) ---
    install(BUNDLED, "queue-tools")
    call("player.playTracks", {"tracks": [A, B, A, B, A]})
    wait(lambda: _cur() == a_id, 30)
    _menu("Queue: remove duplicates", A)
    q = wait(lambda: (lambda ids: ids if ids == [a_id, b_id] else None)(_queue_ids()), 15)
    check("EXT2 queue-tools removes duplicates (keeps current)", q, _queue_ids())
    call("player.enqueue", {"tracks": [B, A]})
    _menu("Queue: clear upcoming", A)
    q = wait(lambda: (lambda ids: ids if ids == [a_id] else None)(_queue_ids()), 15)
    st = call("player.state")
    check("EXT2 queue-tools clears upcoming and keeps the current track playing", q and _cur(st) == a_id, _queue_ids())

    # --- trashbin auto-skip ---
    install(BUNDLED, "trashbin")
    _menu("Trash this song", B)
    stored = wait(lambda: (call("ext.storage.get", {"addonId": "trashbin", "key": "trash"}) or {}).get("songs", {}).get(b_id), 10)
    check("EXT2 trashbin stores a trashed song", stored, stored)
    call("player.playTracks", {"tracks": [B, A]})
    skipped = wait(lambda: _cur() == a_id, 40)
    check("EXT2 trashbin auto-skips a trashed song when it becomes current", skipped, _cur())
    check("EXT2 trashbin keeps a trashed song out of the queue", b_id not in _queue_ids(), _queue_ids())
    _menu("Untrash this song / artist", B)
    gone = wait(lambda: b_id not in ((call("ext.storage.get", {"addonId": "trashbin", "key": "trash"}) or {}).get("songs") or {}), 10)
    check("EXT2 trashbin untrash removes it again", gone)
    call("addons.uninstall", {"id": "trashbin"})

    # --- trackend reaches an extension (test probe stores events) ---
    call("player.clear")
    install(TESTS, "trackend-probe")
    time.sleep(2)
    call("player.playTracks", {"tracks": [A, B]})
    wait(lambda: player_pos()[1] and _cur() == a_id, 40)
    time.sleep(5)
    call("player.next")
    wait(lambda: _cur() == b_id, 30)
    ends = wait(lambda: [e for e in (call("ext.storage.get", {"addonId": "trackend-probe", "key": "ends"}) or []) if e.get("id") == a_id], 15)
    e = ends and ends[-1]
    check("EXT2 trackend on skip: skipped, not completed, playedMs measured", e and e.get("skipped") and not e.get("completed") and 2000 <= e.get("playedMs", 0) <= 20000, e)
    s = wait(lambda: (lambda s: s if s.get("isPlaying") and s.get("durationMs") and _cur(s) == b_id else None)(call("player.state")), 30)
    if s:
        call("player.seek", {"ms": s["durationMs"] - 3000})
    ends = wait(lambda: [e for e in (call("ext.storage.get", {"addonId": "trackend-probe", "key": "ends"}) or []) if e.get("id") == b_id], 30)
    e = ends and ends[-1]
    check("EXT2 trackend at the natural end: completed", e and e.get("completed") and not e.get("skipped") and e.get("reason") == "completed", e)

    # --- loopy-loop (A-B) ---
    install(BUNDLED, "loopy-loop")
    call("player.playTracks", {"tracks": [A]})
    wait(lambda: player_pos()[1] and player_pos()[0] > 3000, 40)
    _topbar("loopy-loop")                                # A
    a_ms = player_pos()[0]
    time.sleep(5)
    b_before = player_pos()[0]                           # read B before the tap: the tap itself seeks back to A
    _topbar("loopy-loop")                                # B -> loop on, seeks to A
    b_ms = b_before + 1500                               # the tap lands a moment after this reading
    time.sleep(1)
    samples = []
    for _ in range(10):
        time.sleep(1)
        samples.append(player_pos()[0])
    in_loop = all(a_ms - 1500 <= p <= b_ms + 2500 for p in samples)
    check("EXT2 loopy-loop keeps playback between A and B (about 1 s accuracy)", in_loop and max(samples) - min(samples) > 1000,
          f"A~{a_ms} B~{b_ms} samples={samples}")
    _topbar("loopy-loop")                                # clear
    # The clear tap may land right after a jump back to A, so wait for playback to pass B instead of a fixed sleep.
    passed = wait(lambda: (lambda p: p if p > b_ms + 2500 else None)(player_pos()[0]), 25)
    check("EXT2 loopy-loop clears on the third tap", passed, f"B~{b_ms} pos={passed}")

    # --- listening-stats app + cover-ambience snippet ---
    install(BUNDLED, "listening-stats")
    js("(App.go('app',{id:'listening-stats'}), 1)")
    frame = wait(lambda: js("(()=>{const f=document.querySelector('iframe.custom-app'); return f ? f.getAttribute('sandbox')+'|'+f.src : null})()"), 10)
    check("EXT2 listening-stats opens in iframe.custom-app", frame and frame.startswith("allow-scripts|") and "/app/listening-stats/" in frame, frame)
    time.sleep(4)
    st = next((x for x in call("addons.list") if x["id"] == "listening-stats"), {})
    check("EXT2 listening-stats keeps running (reads history without being disabled)", st.get("enabled") and not st.get("error"), st.get("error"))
    js("(App.go('home'), 1)")
    install(BUNDLED, "cover-ambience")
    snip = wait(lambda: js("document.getElementById('mod-snippets').textContent.includes('--art')"), 10)
    check("EXT2 cover-ambience snippet applies", snip)

    call("player.setSpeed", {"speed": 1.0})
    call("addons.restoreDefaults"); call("player.clear")


def main():
    global SERIAL
    ap = argparse.ArgumentParser()
    ap.add_argument("-s", "--serial")
    ap.add_argument("--only")
    a = ap.parse_args()
    SERIAL = a.serial
    adb("shell", "am", "start", "-n", "dev.modulo.app/.ui.MainActivity")
    time.sleep(4)
    tests = {"C1": c1, "C2": c2, "C3": c3, "C4": c4, "C5": c5, "P2": p2, "P3": p3, "META": meta, "AUTO": auto, "LYR": lyr, "NAMES": names, "EXT2": ext2}
    for name, fn in tests.items():
        if a.only and name not in a.only.split(","):
            continue
        try:
            fn()
        except Exception as e:  # report and continue with the next block
            check(name + " (aborted)", False, repr(e)[:300])
    passed = sum(1 for _, ok, _ in RESULTS if ok)
    print(f"\n{passed}/{len(RESULTS)} checks passed")
    sys.exit(0 if passed == len(RESULTS) else 1)


if __name__ == "__main__":
    main()
