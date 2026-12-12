#!/usr/bin/env python3
"""Two-phone Jam with the host away (#129): real cores, driven through the UI.

  A starts a Jam in their chat with B with a short song and two removed videos (which Jam
  can't read the length of and no player can play) and Keep it going on, and B joins. A goes to the home screen for 75 s while it plays: B adds a song, the songs go on,
  and B turns shuffle on, which A shows when it comes back. Then A's app is killed: B stands
  in as host, pastes a short song twice in a row and plays it: the pasted song shows its
  length, both copies play, and the songs go on from them. All along B's player plays with
  the room (Pause shows while the room plays): never held back.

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
    bars = texts_under("jam-now-playing", root)
    return {
        "button": one("jam-play"), "song": one("jam-now-title"), "at": one("jam-elapsed"), "upnext": one("jam-peek-queue"),
        "host": one("jam-host-line"), "shuffle": shuffle, "rick": any("Rick" in (r or "") for r in rows),
        # The room plays (the queue's now-playing bars), if the queue shows.
        "room": bars[0] if bars else "?",
        # The current song's row in the queue: its artist and the length the room knows.
        "row": " ".join(texts_under("jam-track-current", root)),
        "screen": dev.find(tag="jam-screen") is not None,
    }


def show(dev):
    s = seen(dev)
    log(f"{dev.name}: {s['song'][:28]!r} {s['at']} | {s['upnext']} | {s['host']} | shuffle {s['shuffle']} | {s['button']} | room {s['room']}")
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
    # A loaded host drops taps now and then: the sheet is asked for again until it shows.
    dev.tap(tag="jam-add")
    for _ in range(30):
        root = dev.dump()
        field = dev.find_all(root, tag="jam-add-field")
        if field:
            dev.tap_xy(*dev.center(field[0]))
            break
        again = dev.find_all(root, tag="jam-add")
        if again:
            dev.tap_xy(*dev.center(again[0]))
        time.sleep(2)
    else:
        raise TimeoutError(f"{dev.name}: no field to add a song in")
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


def queue_open(dev):
    """Up next shows under the player (its rows say whether the room plays)."""
    n = dev.find(tag="jam-peek-queue")
    if n is not None and n.get("checked") != "true":
        dev.tap_xy(*dev.center(n))
        time.sleep(1)


def launched(dev):
    """Opens the app on its home tab. A loaded emulator can kill an app that starts too slowly:
    it is opened again."""
    for _ in range(4):
        dev.launch()
        try:
            dev.wait(tag="tab-home", timeout=60)
            return
        except TimeoutError:
            pass
    raise TimeoutError(f"{dev.name}: the app won't open")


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


def watch(b, seconds, every=4, on=None, after=25):
    """Samples B for [seconds]; [on] runs each at its second. A loaded host can take a minute over
    one, so the samples go on [after] seconds past the last."""
    end = time.time() + seconds
    start = time.time()
    done = set()
    out = []
    while time.time() < end:
        try:
            out.append(show(b))
        except subprocess.TimeoutExpired:
            log(f"{b.name}: its UI tree wouldn't dump (a loaded host): no sample")
        for at, fn in (on or {}).items():
            if at not in done and time.time() - start >= at:
                done.add(at)
                fn()
                end = max(end, time.time() + after)
        time.sleep(every)
    return out


def secs(s):
    return sum(int(x) * 60 ** i for i, x in enumerate(reversed(s["at"].split(":")))) if ":" in s["at"] else -1


def advanced(samples):
    """Did the song change: a new title, or the clock went back?"""
    return any(secs(y) + 2 < secs(x) or y["song"] != x["song"] for x, y in zip(samples, samples[1:]))


def held_back(samples):
    """Samples where the room plays and B shows Play: its player held back."""
    return [s for s in samples if s["room"] == "Playing" and s["button"] == "Play"]


def played_twice(samples, title):
    """[title] twice in a row: its clock went back to the start, then the second one played 8 s."""
    for i, (x, y) in enumerate(zip(samples, samples[1:])):
        if x["song"] == y["song"] == title and secs(y) + 2 < secs(x):
            run = []
            for s in samples[i + 1:]:
                if s["song"] != title:
                    break
                run.append(s)
            return max(secs(s) for s in run) >= 8
    return False


def went_on_from(samples, title):
    """After [title] played, another song plays."""
    seen_it = False
    for s in samples:
        seen_it |= s["song"] == title
        if seen_it and s["song"] not in (title, "-"):
            return True
    return False


def main():
    global SHOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--a", default="emulator-5562")
    ap.add_argument("--b", default="emulator-5564")
    ap.add_argument("--shots", required=True)
    ap.add_argument("--away", type=int, default=75)
    ap.add_argument("--reuse", default=None, help="NAME_A,NAME_B: phones set up and friends by an earlier run, in no Jam (faster)")
    args = ap.parse_args()
    os.makedirs(args.shots, exist_ok=True)
    SHOTS = tp.SHOTS = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
    s = tp.Scenario(a, b, args.apk)
    results = {}
    try:
        if args.reuse:
            s.name_a, s.name_b = args.reuse.split(",")
            for d in (a, b):
                d.force_stop()
                d.install(args.apk)
                d.logcat_clear()
                launched(d)
        else:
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
        queue_open(b)
        play_pause(a, True)
        show(a)
        show(b)
        wire("1-a-hosts-b-joined", [a, b])

        log("---- A goes to the home screen ----")
        a.key("KEYCODE_HOME")

        def b_adds():
            add(b, RICK)
            queue_open(b)
            log(f"B added Rick; B shows it: {seen(b)['rick']}")

        def b_shuffles():
            b.tap(tag="jam-shuffle")
            time.sleep(2)
            log(f"B pressed shuffle: B shows shuffle {seen(b)['shuffle']}")

        samples = watch(b, args.away, on={15: b_adds, 30: b_shuffles})
        away = samples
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
        # A short song, pasted twice in a row, so the room has an end to move on from while A
        # is gone, and the second copy has to play after the first.
        add(b, ZOO, next=True)
        add(b, ZOO, next=True)
        queue_open(b)
        b.tap(tag="jam-next")
        log("B put the zoo next twice and skipped to it")
        samples = watch(b, 75)
        sb = show(b)
        wire("4-a-killed", [a, b])
        zoo = [s for s in samples if s["song"] == "Me at the zoo"]
        log(f"the zoo's row: {zoo[0]['row'] if zoo else '-'!r}")
        results["killed: B hosts"] = "You're hosting" in sb["host"]
        results["killed: the pasted song shows its length"] = any("0:19" in s["row"] for s in zoo)
        results["killed: the same song twice plays twice"] = played_twice(samples, "Me at the zoo")
        results["killed: songs went on"] = went_on_from(samples, "Me at the zoo")
        held = held_back(away + samples)
        for s in held:
            log(f"B held back: {s['song'][:28]!r} {s['at']}")
        results["B's player plays with the room"] = not held and any(s["room"] == "Playing" for s in away + samples)
    except Exception:
        traceback.print_exc()
        # Rows the run never got to don't pass.
        results["the run got to its end"] = False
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
