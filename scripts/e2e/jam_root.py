#!/usr/bin/env python3
"""Two-phone Jam with the host away (#129): real cores, driven through the UI.

  A starts a Jam in their chat with B with a short song and two removed videos (which Jam
  can't read the length of and no player can play) and Keep it going on, and B joins. A goes to the home screen for 75 s while it plays: B adds a song, the songs go on,
  and B turns shuffle on, which A shows when it comes back. Then A's app is killed: B stands
  in as host, puts a short song on, and the songs go on from it.

Prints what each phone shows every few seconds. At each step it also draws what both
phones show from their UI trees (DIR/wire-*.png): headless test images (ATD) render black
screenshots. Uses the debug APK. Usage:
  scripts/e2e/jam_root.py --apk app-debug.apk --a emulator-5562 --b emulator-5564 --shots DIR
"""
import argparse
import html
import os
import re
import subprocess
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
import jam  # noqa: E402  (answers "isn't responding" dialogs)
import two_phones as tp  # noqa: E402
from hopui import Device  # noqa: E402

ZOO = "https://youtu.be/jNQXAC9IVRw"  # 19 s
# Removed from YouTube (oEmbed answers 404): added as "YouTube video" of unknown length.
GONE_1 = "https://youtu.be/a1Y73sPHKxw"
GONE_2 = "https://youtu.be/FzRH3iTQPrk"
RICK = "https://youtu.be/dQw4w9WgXcQ"
# Not the same video twice in a row: a player that just ended it reports the second as ended
# at once.
T0 = time.time()
SHOTS = "."


def log(msg):
    print(f"[{time.time() - T0:6.1f}s] {msg}", flush=True)


def texts_under(tag, root):
    for n in root.iter("node"):
        rid = n.get("resource-id", "")
        if rid == tag or rid.endswith("/" + tag):
            return [x.get("text") or x.get("content-desc") or "" for x in n.iter("node") if x.get("text") or x.get("content-desc")]
    return []


def seen(dev, root=None):
    """What the Jam screen shows: song, elapsed, Up next, host line, shuffle, the queue."""
    root = root if root is not None else dev.dump()
    one = lambda t: " ".join(texts_under(t, root)) or "-"  # noqa: E731
    shuffle = "on" if any("Shuffle on" in s for s in texts_under("jam-shuffle", root)) else "off"
    rows = [n.get("text") for n in root.iter("node") if (n.get("text") or "").startswith(("Me at the zoo", "Rick Astley"))]
    return {
        "button": one("jam-play"), "song": one("jam-now-title"), "at": one("jam-elapsed"), "upnext": one("jam-peek-queue"),
        "host": one("jam-host-line"), "shuffle": shuffle, "rick": any("Rick" in (r or "") for r in rows),
        "screen": dev.find(tag="jam-screen") is not None,
    }


def show(dev):
    s = seen(dev)
    log(f"{dev.name}: {s['song'][:28]!r} {s['at']} | {s['upnext']} | {s['host']} | shuffle {s['shuffle']} | {s['button']}")
    return s


def wire(name, phones):
    """Draws what [phones] show, side by side, from their UI trees (text and bounds)."""
    out = ['<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="1200">',
           '<rect width="1200" height="1200" fill="#ffffff"/>']
    for i, dev in enumerate(phones):
        ox = 40 + i * 580
        out.append(f'<rect x="{ox}" y="40" width="540" height="1120" rx="24" fill="#f8f6f2" stroke="#999"/>')
        out.append(f'<text x="{ox}" y="28" font-family="Helvetica" font-size="20" font-weight="bold">{dev.name} {html.escape(name)}</text>')
        try:
            root = dev.dump()
        except Exception as e:  # noqa: BLE001
            out.append(f'<text x="{ox + 20}" y="80" font-family="Helvetica" font-size="16">{html.escape(str(e))}</text>')
            continue
        for n in root.iter("node"):
            label = n.get("text") or n.get("content-desc") or ""
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
            if not label or not m:
                continue
            x1, y1, x2, y2 = (int(v) / 2 for v in m.groups())
            y1, y2 = y1 * 0.933 + 40, y2 * 0.933 + 40
            h = max(10.0, min(22.0, (y2 - y1) * 0.6))
            on = n.get("checked") == "true" or "Shuffle on" in label
            out.append(f'<rect x="{ox + x1:.0f}" y="{y1:.0f}" width="{x2 - x1:.0f}" height="{y2 - y1:.0f}" fill="{"#ffd9c9" if on else "none"}" stroke="#ccc"/>')
            out.append(f'<text x="{ox + x1 + 4:.0f}" y="{y1 + h:.0f}" font-family="Helvetica" font-size="{h:.0f}">{html.escape(label[:48])}</text>')
    out.append("</svg>")
    path = os.path.join(SHOTS, f"wire-{name}.svg")
    with open(path, "w") as f:
        f.write("\n".join(out))
    subprocess.run(["qlmanage", "-t", "-s", "1200", "-o", SHOTS, path], capture_output=True)
    png = path + ".png"
    if os.path.exists(png):
        os.replace(png, os.path.join(SHOTS, f"wire-{name}.png"))


def add(dev, url, next=False):
    dev.tap(tag="jam-add")
    dev.tap(tag="jam-add-field")
    dev.type(url, chunk=6)
    dev.tap(tag="jam-add-next" if next else "jam-add-go")
    time.sleep(3)


def play_pause(dev, want_playing):
    descs = texts_under("jam-play", dev.dump())
    playing = any("Pause" in d for d in descs)
    if playing != want_playing:
        dev.tap(tag="jam-play")
        time.sleep(1)


def to_front(dev):
    dev.launch()
    for _ in range(20):
        if dev.find(tag="jam-screen") is not None:
            return
        for tag in ("jam-mini-video", "jam-mini-art"):
            n = dev.find(tag=tag)
            if n is not None:
                dev.tap_xy(*dev.center(n))
                break
        time.sleep(2)
    raise TimeoutError(f"{dev.name}: no Jam screen")


def keep_going_on(dev):
    dev.tap(tag="jam-peek-queue")
    for _ in range(8):
        n = dev.find(tag="jam-keep-going")
        if n is not None:
            if n.get("checked") != "true":
                dev.tap_xy(*dev.center(n))
            return
        dev.swipe_up()
    raise TimeoutError("no Keep it going switch")


def watch(b, seconds, every=4, on=None):
    """Samples B for [seconds]; [on] runs each at its second."""
    end = time.time() + seconds
    start = time.time()
    done = set()
    out = []
    while time.time() < end:
        out.append(show(b))
        for at, fn in (on or {}).items():
            if at not in done and time.time() - start >= at:
                done.add(at)
                fn()
        time.sleep(every)
    return out


def advanced(samples):
    """Did the song change: a new title, or the clock went back?"""
    secs = lambda s: sum(int(x) * 60 ** i for i, x in enumerate(reversed(s["at"].split(":")))) if ":" in s["at"] else -1  # noqa: E731
    return any(secs(y) + 2 < secs(x) or y["song"] != x["song"] for x, y in zip(samples, samples[1:]))


def main():
    global SHOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--a", default="emulator-5562")
    ap.add_argument("--b", default="emulator-5564")
    ap.add_argument("--shots", required=True)
    ap.add_argument("--away", type=int, default=75)
    args = ap.parse_args()
    os.makedirs(args.shots, exist_ok=True)
    SHOTS = tp.SHOTS = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
    s = tp.Scenario(a, b, args.apk)
    results = {}
    try:
        s.install()
        s.a_onboards()
        s.b_accepts()
        s.mutual_follow()
        tp.tab(a, "home")
        jam.open_chat(a, s.name_b)
        a.tap(desc="Start a Jam")
        a.tap(tag="jam-start-go")
        a.wait(tag="jam-screen", timeout=30)
        # Paused while it is set up, so the short songs play while A is away.
        add(a, ZOO)
        play_pause(a, False)
        add(a, GONE_1)
        add(a, GONE_2)
        keep_going_on(a)
        tp.tab(b, "home")
        jam.open_chat(b, s.name_a)
        b.tap(tag="jam-chat-bar-join", timeout=120)
        b.wait(tag="jam-screen", timeout=90)
        time.sleep(3)
        play_pause(a, True)
        show(a)
        show(b)
        wire("1-a-hosts-b-joined", [a, b])

        log("---- A goes to the home screen ----")
        a.key("KEYCODE_HOME")

        def b_adds():
            add(b, RICK)
            log(f"B added Rick; B shows it: {seen(b)['rick']}")

        def b_shuffles():
            b.tap(tag="jam-shuffle")
            time.sleep(2)
            log(f"B pressed shuffle: B shows shuffle {seen(b)['shuffle']}")

        samples = watch(b, args.away, on={15: b_adds, 30: b_shuffles})
        wire("2-while-a-away", [a, b])
        results["away: songs went on"] = advanced(samples)
        results["away: B's add landed"] = any(x["rick"] for x in samples)
        to_front(a)
        time.sleep(4)
        a.tap(tag="jam-peek-queue")
        sa, sb = show(a), show(b)
        wire("3-a-back", [a, b])
        results["away: B's add shows on A"] = sa["rick"]
        results["away: B's shuffle shows on A"] = sa["shuffle"] == "on"
        results["away: A and B on the same song"] = sa["song"] == sb["song"]

        log("---- A's app is killed ----")
        a.force_stop()
        # A short song now, so the room has an end to move on from while A is gone.
        add(b, ZOO, next=True)
        b.tap(tag="jam-next")
        log("B put the zoo next and skipped to it")
        samples = watch(b, 60)
        sb = show(b)
        wire("4-a-killed", [a, b])
        results["killed: B hosts"] = "You're hosting" in sb["host"]
        results["killed: songs went on"] = advanced(samples)
    except Exception:
        traceback.print_exc()
        try:
            wire("fail", [a, b])
        except Exception:  # noqa: BLE001
            pass
    for d in (a, b):
        try:
            with open(os.path.join(args.shots, f"logcat-{d.name}.txt"), "w") as f:
                f.write(d.logcat())
        except Exception:  # noqa: BLE001
            pass
    print("\n==== result ====")
    for k, v in results.items():
        print(f"{'PASS' if v else 'FAIL'}  {k}")
    sys.exit(0 if results and all(results.values()) else 1)


if __name__ == "__main__":
    main()
