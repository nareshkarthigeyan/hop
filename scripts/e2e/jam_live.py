#!/usr/bin/env python3
"""Two-phone test for #124: a Jam started from Discover shows in a friend's Discover.

  A (emulator-5554) and B (emulator-5556) become friends with an invite. A starts a Jam from
  Discover ("Start a Jam", just me). B's Discover shows it under Live now within seconds, B's
  Home shows it in the friends' Jams bar and on A's profile, and B joins it from Discover.

Uses the debug APK (it stays off the default pubs). Usage:
  scripts/e2e/jam_live.py --apk android/app/build/outputs/apk/debug/app-debug.apk --shots DIR
  [--reuse]   phones already onboarded and friends (skips install and onboarding)
"""
import argparse
import os
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
import two_phones as tp  # noqa: E402
import jam as jm  # noqa: E402  (its Device.dump that answers "isn't responding")
from hopui import Device  # noqa: E402


def start(dev):
    """Taps Start until the Jam opens (a tap can land while the keyboard is still moving the sheet)."""
    for _ in range(3):
        if dev.find(tag="discover-jam-start") is not None:
            dev.tap(tag="discover-jam-start")
        try:
            dev.wait(tag="jam-screen", timeout=30)
            return
        except TimeoutError:
            pass
    dev.wait(tag="jam-screen", timeout=5)


class JamLive:
    def __init__(self, a, b, apk):
        self.a, self.b, self.apk = a, b, apk
        self.s = tp.Scenario(a, b, apk)

    def setup(self):
        self.s.install()
        self.s.a_onboards()
        self.s.b_accepts()
        self.s.mutual_follow()

    @tp.step("A starts a Jam from Discover")
    def a_starts(self):
        tp.tab(self.b, "discover")
        tp.tab(self.a, "discover")
        self.a.tap(tag="discover-start-jam", timeout=30)
        self.a.tap(tag="jam-just-me")
        self.a.tap(tag="discover-jam-title")
        self.a.type("Friday")
        start(self.a)
        self.t0 = time.time()
        tp.shot(self.a, "live-01-a-started")
        return "started"

    @tp.step("B sees it in Discover, Live now")
    def b_sees(self):
        # No pull to refresh: it has to arrive by itself.
        self.b.wait(tag="live-jam", timeout=120)
        dt = time.time() - self.t0
        tp.shot(self.b, "live-02-b-discover")
        return f"shown {dt:.1f}s after A started"

    @tp.step("B sees it on Home and on A's profile")
    def b_home_profile(self):
        tp.tab(self.b, "home")
        self.b.wait(tag="friend-jams", timeout=60)
        tp.shot(self.b, "live-03-b-home")
        # Me > "1 friend" > A (open_profile_from_following's "friend" also hits "Invite a friend").
        tp.tab(self.b, "me")
        self.b.tap(text="1 friend")
        self.b.tap(contains=self.s.name_a or "", timeout=30)
        self.b.wait(tag="message-button", timeout=30)
        self.b.wait(tag="friend-jam-bar", timeout=30)
        tp.shot(self.b, "live-04-b-profile")
        return "ok"

    @tp.step("B joins from Discover")
    def b_joins(self):
        tp.tab(self.b, "discover")
        t0 = time.time()
        self.b.tap(tag="live-jam-join", timeout=60)
        self.b.wait(tag="jam-screen", timeout=90)
        dt = time.time() - t0
        tp.shot(self.b, "live-05-b-joined")
        return f"joined in {dt:.1f}s"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--a", default="emulator-5554")
    ap.add_argument("--b", default="emulator-5556")
    ap.add_argument("--shots", required=True)
    ap.add_argument("--reuse", action="store_true")
    ap.add_argument("--name-a", default=None)
    args = ap.parse_args()
    os.makedirs(args.shots, exist_ok=True)
    tp.SHOTS = args.shots
    os.environ["HOP_E2E_SHOTS"] = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
    j = JamLive(a, b, args.apk)
    t0 = time.time()
    ok = True
    try:
        if args.reuse:
            j.s.name_a = args.name_a
            for d in (a, b):
                d.force_stop()
                d.launch()
                d.wait(tag="tab-home", timeout=60)
        else:
            j.setup()
        j.a_starts()
        j.b_sees()
        j.b_home_profile()
        j.b_joins()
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
