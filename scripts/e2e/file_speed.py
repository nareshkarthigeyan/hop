#!/usr/bin/env python3
"""A file sent between two phones, timed: real cores, driven through the UI.

A and B become friends, A offers a file in their chat (from the system picker) and B accepts
it. Prints what B's card shows every few seconds (speed, time left, Direct or Through a relay)
and, at the end, one JSON line with the time from Accept to "Saved to". With --kbps, A's
emulator is asked to hold its network to that many kbit/s each way while the file moves
(restored after); on the API 35 images here it changed nothing measurable.

Phones use Hop's default relays, as real ones do. Uses the debug APK. Usage:
  scripts/e2e/file_speed.py --apk app-debug.apk --a emulator-5554 --b emulator-5556 \\
      --file report.pdf [--kbps 320] [--limit 600] [--build NAME] [--shots DIR]
With --names "A's name,B's name" the phones are already friends: nothing is installed.
"""
import argparse
import json
import os
import subprocess
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
import jam  # noqa: E402  (befriending, and answers "isn't responding" dialogs)
import two_phones as tp  # noqa: E402
from hopui import Device  # noqa: E402

T0 = time.time()


def log(msg):
    print(f"[{time.time() - T0:6.1f}s] {msg}", flush=True)


def emu(dev, *args):
    return subprocess.run(["adb", "-s", dev.serial, "emu", *args], capture_output=True, text=True, timeout=30).stdout.strip()


def card(dev):
    """B's newest file card (the lowest): its status line and its path mark."""
    root = dev.dump()
    status = [n.get("text") for n in root.iter("node") if (n.get("resource-id") or "").endswith("file-card-status")]
    path = "direct" if dev.find_all(root, tag="file-direct") else "relay" if dev.find_all(root, tag="file-relay") else "-"
    return (status[-1] if status else "-"), path


def pick(dev, name):
    """Picks `name` in the system file picker (Downloads)."""
    dev.tap(text="Any file", timeout=30)
    time.sleep(3)
    if dev.find(text=name) is None:
        dev.tap(desc="Show roots", timeout=20)
        dev.tap(text="Downloads", timeout=20)
    dev.tap(text=name, timeout=30)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--a", default="emulator-5554")
    ap.add_argument("--b", default="emulator-5556")
    ap.add_argument("--file", required=True)
    ap.add_argument("--kbps", type=int, default=0)
    ap.add_argument("--limit", type=float, default=600)
    ap.add_argument("--build", default="", help="a label for the JSON line")
    ap.add_argument("--names", help="A's name,B's name: already friends, skip setup")
    ap.add_argument("--shots", default=os.environ.get("HOP_E2E_SHOTS", "/tmp/hop-e2e-shots"))
    args = ap.parse_args()
    os.environ["HOP_E2E_SHOTS"] = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    name = os.path.basename(args.file)
    size = os.path.getsize(args.file)
    result = {"build": args.build, "kbps": args.kbps, "size": size, "ok": False}
    try:
        j = jam.Jam(a, b, args.apk)
        if args.names:
            j.name_a, j.name_b = args.names.split(",")
            for d in (a, b):
                d.adb("install", "-r", "-d", "-g", args.apk, timeout=300)  # keeps their data
                d.launch()
        else:
            j.setup()
        a.adb("push", args.file, f"/sdcard/Download/{name}", timeout=120)
        a.shell(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/{name}", check=False)

        tp.tab(a, "home")
        jam.open_chat(a, j.name_b)
        a.tap(tag="chat-plus")
        a.tap(tag="plus-file")
        pick(a, name)
        log(f"A offered {name} ({size} bytes)")

        tp.tab(b, "home")
        jam.open_chat(b, j.name_a)
        b.tap(tag="file-review", timeout=120)
        if args.kbps:
            log(f"A's network: {emu(a, 'network', 'speed', f'{args.kbps}:{args.kbps}')}")
        b.tap(tag="file-accept-button", timeout=60)
        start = time.time()
        log("B accepted")
        seen, last = [], None
        while time.time() - start < args.limit:
            status, path = card(b)
            now = (status, path)
            if now != last:
                log(f"B: {status} [{path}]")
                seen.append({"t": round(time.time() - start, 1), "status": status, "path": path})
                last = now
            if status.startswith("Saved to"):
                result.update(ok=True, secs=round(time.time() - start, 1))
                break
            time.sleep(2)
        result["path"] = sorted({s["path"] for s in seen if s["path"] != "-"})
        result["seen"] = seen
    except Exception:
        traceback.print_exc()
    finally:
        if args.kbps:
            emu(a, "network", "speed", "full")
    print(json.dumps(result), flush=True)
    return 0 if result["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
