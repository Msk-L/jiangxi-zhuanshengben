#!/usr/bin/env python3
"""Sign nodes.json with the publisher's local ECDSA P-256 private key.

Usage: sign-nodes.py <private-key.pem> [nodes.json]
Canonical payload: stable JSON (sorted keys, no signature field),
must match nodesCanonical() in index.html. Private key never committed.
Update nodes.json only from Jiangxi education/exam authority notices:
official dates official=true, everything else official=false (预估).
"""
import base64
import json
import os
import subprocess
import sys
import tempfile


def canonical(d):
    obj = {k: v for k, v in d.items() if k != "signature"}
    return json.dumps(obj, ensure_ascii=False, sort_keys=True,
                      separators=(",", ":"))


def main():
    key = sys.argv[1]
    path = sys.argv[2] if len(sys.argv) > 2 else "nodes.json"
    with open(path, encoding="utf-8") as f:
        d = json.load(f)
    payload = canonical(d).encode("utf-8")
    with tempfile.NamedTemporaryFile(delete=False) as t:
        t.write(payload)
        tmp = t.name
    try:
        sig = subprocess.run(["openssl", "dgst", "-sha256", "-sign", key, tmp],
                             check=True, capture_output=True).stdout
    finally:
        os.unlink(tmp)
    d["signature"] = base64.b64encode(sig).decode()
    with open(path, "w", encoding="utf-8") as f:
        json.dump(d, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print("signed", path, d.get("updatedAt"))


if __name__ == "__main__":
    main()
