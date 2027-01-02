#!/usr/bin/env python3
"""Sign version.json with the publisher's local ECDSA P-256 private key.

Usage: sign-version.py <private-key.pem> [version.json]
The private key must never be committed or included in backups.
Canonical payload must match versionCanonical() in index.html.
"""
import base64
import json
import subprocess
import sys
import tempfile
import os

FIELDS = ["versionCode", "versionName", "apkUrl", "mirrors", "size",
          "sha256", "notes", "signerSha256"]


def canonical(v):
    obj = {
        "versionCode": int(v["versionCode"]),
        "versionName": str(v.get("versionName", "")),
        "apkUrl": str(v.get("apkUrl", "")),
        "mirrors": [str(m) for m in v.get("mirrors", [])],
        "size": int(v["size"]),
        "sha256": str(v.get("sha256", "")),
        "notes": str(v.get("notes", "")),
        "signerSha256": str(v.get("signerSha256", "")),
    }
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def main():
    key = sys.argv[1]
    path = sys.argv[2] if len(sys.argv) > 2 else "version.json"
    with open(path, encoding="utf-8") as f:
        v = json.load(f)
    # apkUrl/mirrors must pin the version tag, never releases/latest:
    # a newer release flipping "latest" mid-download makes the pinned
    # sha256 mismatch forever (all APKs share one size). 2027-01-02.
    for u in [v.get("apkUrl", "")] + list(v.get("mirrors", [])):
        if "/releases/latest/" in u:
            sys.exit(f"refusing to sign: unpinned latest URL {u}")
    payload = canonical(v).encode("utf-8")
    with tempfile.NamedTemporaryFile(delete=False) as t:
        t.write(payload)
        tmp = t.name
    try:
        sig = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", key, tmp],
            check=True, capture_output=True).stdout
    finally:
        os.unlink(tmp)
    v["signature"] = base64.b64encode(sig).decode()
    ordered = {k: v[k] for k in FIELDS if k in v}
    ordered["signature"] = v["signature"]
    with open(path, "w", encoding="utf-8") as f:
        json.dump(ordered, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print("signed", path, ordered["versionName"])


if __name__ == "__main__":
    main()
