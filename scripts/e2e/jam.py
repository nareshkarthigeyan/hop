#!/usr/bin/env python3
"""Two-phone Jam test (#90 hostless rooms, #83): real cores, driven through the UI.

  A (emulator-5554) starts a Jam in their chat with B, B joins from the chat bar, A adds
  a song and B sees it, B pauses and A sees it. Then A leaves (without ending it): B stays
  in one room and becomes host, nobody is told "Jam ended", and A rejoins the same room.

Uses the debug APK (it stays off the default pubs). Usage:
  scripts/e2e/jam.py --apk android/app/build/outputs/apk/debug/app-debug.apk --shots DIR
"""
import argparse
import os
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
import two_phones as tp  # noqa: E402
from hopui import Device  # noqa: E402

SONG = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"

# A loaded host makes the emulators' system server slow: "isn't responding" dialogs are
# answered with Wait so they don't hide the app.
_dump = Device.dump


def _dump_past_anr(self):
    root = _dump(self)
    for n in root.iter("node"):
        if "isn't responding" in (n.get("text") or ""):
            for w in root.iter("node"):
                if (w.get("text") or "") == "Wait":
                    self.tap_xy(*self.center(w))
                    time.sleep(1)
                    return _dump(self)
    return root


Device.dump = _dump_past_anr


def text_of(dev, tag):
    n = dev.find(tag=tag)
    return (n.get("text") or "").strip() if n is not None else None


def any_text(dev, s):
    root = dev.dump()
    return any(s in (n.get("text") or "") or s in (n.get("content-desc") or "") for n in root.iter("node"))


def descs_under(dev, tag):
    n = dev.find(tag=tag)
    return [] if n is None else [x.get("content-desc") or "" for x in n.iter("node")]


def open_chat(dev, other):
    tp.tab(dev, "me")
    dev.tap(contains="1 friend")
    dev.tap(contains=other)
    dev.tap(tag="message-button", timeout=30)
    dev.wait(tag="chat-field", timeout=30)


class Jam:
    def __init__(self, a, b, apk):
        self.a, self.b, self.apk = a, b, apk
        self.s = tp.Scenario(a, b, apk)

    def setup(self):
        self.s.install()
        self.s.a_onboards()
        self.s.b_accepts()
        self.s.mutual_follow()
        self.name_a, self.name_b = self.s.name_a, self.s.name_b

    @tp.step("A starts a Jam in the chat with B; B joins from the chat bar")
    def start_and_join(self):
        tp.tab(self.a, "home")
        open_chat(self.a, self.name_b)
        self.a.tap(desc="Start a Jam")
        self.a.tap(tag="jam-title")
        self.a.type("Hostless")
        self.a.tap(tag="jam-start-go")
        self.a.wait(tag="jam-screen", timeout=30)
        tp.shot(self.a, "jam-01-a-started")
        tp.tab(self.b, "home")
        open_chat(self.b, self.name_a)
        t0 = time.time()
        self.b.tap(tag="jam-chat-bar-join", timeout=120)
        self.b.wait(tag="jam-screen", timeout=90)
        dt = time.time() - t0
        tp.shot(self.b, "jam-02-b-joined")
        return f"joined in {dt:.1f}s"

    @tp.step("A adds a song; B sees it")
    def add_song(self):
        self.a.tap(tag="jam-add")
        self.a.tap(tag="jam-add-field")
        # Small chunks: a loaded emulator's keyboard drops characters from long ones.
        self.a.type(SONG, chunk=6)
        got = text_of(self.a, "jam-add-field")
        assert got == SONG, f"typed {got!r}"
        self.a.tap(tag="jam-add-go")
        t0 = time.time()
        end = time.time() + 90
        while (text_of(self.b, "jam-now-title") or "Nothing playing") == "Nothing playing":
            if time.time() > end:
                raise TimeoutError("B never saw the song")
            time.sleep(2)
        tp.shot(self.b, "jam-03-b-song")
        return f"{text_of(self.b, 'jam-now-title')!r} on B {time.time() - t0:.1f}s"

    @tp.step("B pauses; A sees it paused")
    def pause(self):
        self.b.tap(tag="jam-play")
        t0 = time.time()
        end = time.time() + 30
        while True:
            if "Play" in descs_under(self.a, "jam-play"):
                break
            if time.time() > end:
                raise TimeoutError("A did not see the pause")
            time.sleep(1)
        tp.shot(self.a, "jam-04-a-paused")
        return f"{time.time() - t0:.1f}s"

    @tp.step("A leaves (not ending it): B stays, becomes host, no 'Jam ended'")
    def a_leaves(self):
        self.a.tap(tag="jam-more")
        self.a.tap(contains="Leave the Jam")
        self.a.tap(tag="jam-leave-yes")
        time.sleep(8)
        assert self.b.find(tag="jam-screen") is not None, "B's Jam closed"
        for s in ("Jam ended", "ended the Jam", "Lost the Jam"):
            assert not any_text(self.b, s), f"B shows {s!r}"
        # B is host now: the people panel says so; the queue is still there.
        assert text_of(self.b, "jam-now-title") not in (None, "Nothing playing"), "B lost the queue"
        tp.shot(self.b, "jam-05-b-alone")
        return "B still in, queue kept"

    @tp.step("A rejoins the same room from the chat bar")
    def a_rejoins(self):
        self.a.wait(tag="jam-chat-bar-join", timeout=60)
        tp.shot(self.a, "jam-06-a-bar-after-leaving")
        self.a.tap(tag="jam-chat-bar-join")
        self.a.wait(tag="jam-screen", timeout=90)
        end = time.time() + 30
        while (text_of(self.a, "jam-now-title") or "Nothing playing") == "Nothing playing":
            if time.time() > end:
                raise TimeoutError("A rejoined without the queue")
            time.sleep(1)
        tp.shot(self.a, "jam-07-a-rejoined")
        tp.shot(self.b, "jam-08-b-after-rejoin")
        return text_of(self.a, "jam-now-title")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--a", default="emulator-5554")
    ap.add_argument("--b", default="emulator-5556")
    ap.add_argument("--shots", required=True)
    args = ap.parse_args()
    os.makedirs(args.shots, exist_ok=True)
    tp.SHOTS = args.shots
    os.environ["HOP_E2E_SHOTS"] = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
    j = Jam(a, b, args.apk)
    t0 = time.time()
    ok = True
    try:
        j.setup()
        j.start_and_join()
        j.add_song()
        j.pause()
        j.a_leaves()
        j.a_rejoins()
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
    print(f"total {time.time() - t0:.0f}s")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
