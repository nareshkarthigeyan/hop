#!/usr/bin/env python3
"""Two-phone test for Continue in Jam (#116), on phones that are already friends (run
jam_live.py first).

Another app's "now playing" comes from the debug build's fake media session
(adb broadcast social.hop.debug.NOW_PLAYING, see jam/NowPlayingSource.kt), or, with
--youtube, from the YouTube app itself playing a video. The match is real: Hop searches
YouTube from the phone.

  A: card "Continue with friends" (light, dark, then a 320 dp screen at font scale 1.3),
     "Start a Jam with this song" starts a Jam playing it.
  B: card "<A>'s Jam is on", "Join and add to queue" joins A's Jam with the song queued.

Usage: scripts/e2e/continue_jam.py --shots DIR [--youtube]
"""
import argparse
import os
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
import two_phones as tp  # noqa: E402
import jam as jm  # noqa: E402,F401  (its Device.dump that answers "isn't responding")
from hopui import Device  # noqa: E402

LISTENER = "social.hop/social.hop.jam.NowPlayingListener"
SONG = dict(title="Get Lucky", artist="Daft Punk, Pharrell Williams, Nile Rodgers", duration=248413, position=60000)
LONG = dict(title="Bohemian Rhapsody - Remastered 2011", artist="Queen", duration=354320, position=30000)


def fake(dev, title, artist, duration, position, app="Spotify"):
    dev.shell(
        "am broadcast -a social.hop.debug.NOW_PLAYING -p social.hop "
        f"--es title '{title}' --es artist '{artist}' --el duration {duration} --el position {position} --es app '{app}'"
    )


def fresh(dev):
    """A new Hop session (the card shows once per session)."""
    dev.force_stop()
    dev.launch()
    dev.wait(tag="tab-home", timeout=60)
    tp.tab(dev, "home")


def card(dev, song=SONG, timeout=90):
    fresh(dev)
    fake(dev, **song)
    t0 = time.time()
    dev.wait(tag="continue-card", timeout=timeout)
    return time.time() - t0


@tp.step("A: the card, light")
def a_light(a):
    dt = card(a)
    tp.shot(a, "continue-start-light")
    return f"matched and shown {dt:.1f}s after the song started"


@tp.step("A: the card, dark")
def a_dark(a):
    a.shell("cmd uimode night yes")
    try:
        card(a)
        tp.shot(a, "continue-start-dark")
    finally:
        a.shell("cmd uimode night no")
    return "ok"


@tp.step("A: the card on a 320 dp screen at font scale 1.3, a long title")
def a_small(a):
    a.shell("wm density 540")
    a.shell("settings put system font_scale 1.3")
    try:
        card(a, LONG)
        tp.shot(a, "continue-start-small-large-text")
    finally:
        a.shell("wm density reset")
        a.shell("settings put system font_scale 1.0")
    return "ok"


@tp.step("A: Start a Jam with this song")
def a_start(a):
    card(a)
    a.tap(tag="continue-more")
    a.wait(tag="continue-start-song", timeout=10)
    tp.shot(a, "continue-start-sheet")
    a.tap(tag="continue-start-song")
    a.wait(tag="jam-screen", timeout=60)
    tp.wait_text(a, "Get Lucky", timeout=60)
    time.sleep(3)
    tp.shot(a, "continue-a-jam-started")
    return "playing"


@tp.step("B: the card offers A's Jam; Join and add to queue")
def b_join(b):
    card(b)
    b.wait(tag="continue-primary", timeout=10)
    tp.shot(b, "continue-join-light")
    b.shell("cmd uimode night yes")
    time.sleep(2)
    tp.shot(b, "continue-join-dark")
    b.shell("cmd uimode night no")
    time.sleep(2)
    b.tap(tag="continue-primary")  # "Join": join and add to queue
    b.wait(tag="jam-screen", timeout=90)
    time.sleep(5)
    tp.shot(b, "continue-b-joined")
    return "joined"


@tp.step("A: a real YouTube app session")
def a_youtube(a):
    fresh(a)
    a.shell("am start -a android.intent.action.VIEW -d 'https://www.youtube.com/watch?v=CCHdMIEGaaM' com.google.android.youtube")
    time.sleep(25)
    a.launch()
    tp.tab(a, "home")
    a.wait(tag="continue-card", timeout=90)
    tp.shot(a, "continue-youtube")
    return "ok"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--a", default="emulator-5554")
    ap.add_argument("--b", default="emulator-5556")
    ap.add_argument("--shots", required=True)
    ap.add_argument("--youtube", action="store_true")
    ap.add_argument("--only", default="")
    args = ap.parse_args()
    os.makedirs(args.shots, exist_ok=True)
    tp.SHOTS = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
        d.shell(f"cmd notification allow_listener {LISTENER}")
    ok = True
    steps = [("light", lambda: a_light(a)), ("dark", lambda: a_dark(a)), ("small", lambda: a_small(a)),
             ("start", lambda: a_start(a)), ("join", lambda: b_join(b))]
    if args.youtube:
        steps.append(("youtube", lambda: a_youtube(a)))
    try:
        for name, fn in steps:
            if not args.only or name in args.only.split(","):
                fn()
    except Exception:
        traceback.print_exc()
        ok = False
        for d in (a, b):
            try:
                d.screenshot(f"fail-{d.name}", args.shots)
                with open(os.path.join(args.shots, f"logcat-{d.name}.txt"), "w") as f:
                    f.write(d.logcat())
            except Exception:
                pass
    print("\n==== summary ====")
    for name, res, dt, note in tp.RESULTS:
        print(f"{res}  {dt:6.1f}s  {name}  {note}")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
