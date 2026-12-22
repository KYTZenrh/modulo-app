#!/usr/bin/env python3
"""Builds a Modulo marketplace catalog (index.json) from add-on folders.

Each add-on folder contains modulo.json plus the files it lists. The catalog records every
file's SHA-256; the app refuses to install a file whose hash does not match.

Usage:
  python tools/build_catalog.py                       # bundled catalogs inside the app (offline)
  python tools/build_catalog.py --base-url https://raw.githubusercontent.com/<you>/<repo>/main/app/src/main/assets/catalog/ --out catalog-remote.json
      -> a catalog to host on GitHub; installs then download from GitHub raw URLs.
"""
import argparse
import hashlib
import json
import os
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "catalog")
FIELDS = ["id", "name", "version", "type", "description", "author", "permissions", "network"]


def build(folder, name, base_url):
    entries = []
    src = os.path.join(ROOT, folder)
    for addon in sorted(os.listdir(src)):
        d = os.path.join(src, addon)
        manifest_path = os.path.join(d, "modulo.json")
        if not os.path.isfile(manifest_path):
            continue
        with open(manifest_path, "rb") as f:
            raw = f.read()
        try:
            m = json.loads(raw)
        except ValueError as e:
            sys.exit(f"{manifest_path}: not JSON ({e})")
        files = m.get("files") or ["modulo.json"]
        listed = []
        for rel in files:
            p = os.path.join(d, *rel.split("/"))
            if not os.path.isfile(p):
                sys.exit(f"{addon}: listed file {rel} is missing")
            with open(p, "rb") as f:
                listed.append({"path": rel, "sha256": hashlib.sha256(f.read()).hexdigest(), "size": os.path.getsize(p)})
        entry = {k: m[k] for k in FIELDS if k in m}
        entry.setdefault("permissions", [])
        entry.setdefault("network", [])
        entry["baseUrl"] = (base_url + f"{folder}/{addon}/") if base_url else f"bundled:{folder}/{addon}/"
        entry["files"] = listed
        entries.append(entry)
    return {"schemaVersion": 1, "name": name, "addons": entries}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", help="https URL of the folder that contains addons/ (GitHub raw)")
    ap.add_argument("--out", help="output file for --base-url mode")
    a = ap.parse_args()
    if a.base_url:
        if not a.base_url.startswith("https://") or not a.base_url.endswith("/"):
            sys.exit("--base-url must be an https URL ending with /")
        cat = build("addons", "Modulo catalog", a.base_url)
        with open(a.out or "catalog-remote.json", "w", encoding="utf-8") as f:
            json.dump(cat, f, indent=1, ensure_ascii=False)
        print(f"wrote {a.out or 'catalog-remote.json'} with {len(cat['addons'])} add-ons")
        return
    for folder, out, name in [("addons", "index.json", "Bundled catalog"), ("test-addons", "test-index.json", "Test add-ons (debug builds)")]:
        cat = build(folder, name, None)
        with open(os.path.join(ROOT, out), "w", encoding="utf-8", newline="\n") as f:
            json.dump(cat, f, indent=1, ensure_ascii=False)
        print(f"{out}: {len(cat['addons'])} add-ons")


if __name__ == "__main__":
    main()
