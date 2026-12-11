#!/usr/bin/env python3
"""One-phone test for 0.9.1: my own personal Jam shows in my Discover and on Home.

  1. Start a personal Jam from Home: Discover's Live now shows it as "Your Jam" ("You're in it",
     Open), and Home's Jam row as "Your Jam · you're in it".
  2. Leave it (alone, so it ends): it drops off.
  3. Start another, then kill the app (the phone drops out without a word, nobody else in it):
     after a relaunch it isn't listed (no Rejoin that can't work).

Leaving a Jam others are still in, and rejoining it, needs a second phone; the core's integration
test (crates/hop-core/tests/jam_personal.rs) covers it with two real nodes.

Uses the debug APK. Usage:
  scripts/e2e/my_jam.py --apk android/app/build/outputs/apk/debug/app-debug.apk --shots DIR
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


def card_text(dev):
    """Every text on Live now's Jam cards."""
    out = []
    for n in dev.dump().iter("node"):
        if (n.get("resource-id") or "").endswith("live-jam"):
            out += [(x.get("text") or "") for x in n.iter("node") if x.get("text")]
    return out


def wait_card(dev, want, timeout=90, gone=False):
    end = time.time() + timeout
    while time.time() < end:
        tp.tab(dev, "discover")
        time.sleep(2)
        texts = card_text(dev)
        if gone and not texts:
            return texts
        if not gone and texts and all(any(w in t for t in texts) for w in want):
            return texts
        time.sleep(3)
    raise TimeoutError(f"Live now never showed {'nothing' if gone else want}; last {card_text(dev)}")


def start(dev, title):
    tp.tab(dev, "home")
    dev.tap(tag="home-jam", timeout=30)
    dev.tap(tag="jam-personal-title")
    dev.type(title)
    dev.key("KEYCODE_BACK")
    dev.tap(tag="jam-personal-go")
    dev.wait(tag="jam-screen", timeout=60)
    time.sleep(3)  # its events reach my feed
    dev.tap(tag="jam-minimize", timeout=15)
    time.sleep(1)


@tp.step("start a personal Jam: Live now and Home show it as mine")
def listed(dev):
    start(dev, "Mine")
    texts = wait_card(dev, ["Your Jam", "You're in it", "Open"])
    tp.shot(dev, "myjam-01-discover-your-jam")
    tp.tab(dev, "home")
    dev.wait(tag="friend-jams", timeout=30)
    tp.wait_text(dev, "Your Jam", timeout=30)
    tp.shot(dev, "myjam-02-home-your-jam")
    # Tapping the card opens the Jam I'm in.
    tp.tab(dev, "discover")
    dev.tap(tag="live-jam-open", timeout=30)
    dev.wait(tag="jam-screen", timeout=30)
    tp.shot(dev, "myjam-03-open-from-card")
    return f"card: {texts}"


@tp.step("leave it (alone: it ends): it drops off")
def leave_alone(dev):
    dev.tap(tag="jam-leave-button", timeout=30)
    time.sleep(1.5)
    if dev.find(tag="jam-leave-yes") is not None:
        dev.tap(tag="jam-leave-yes")
    dev.wait(tag="jam-screen", gone=True, timeout=30)
    t0 = time.time()
    wait_card(dev, [], gone=True)
    tp.shot(dev, "myjam-04-ended-gone")
    return f"gone {time.time() - t0:.1f}s after leaving"


@tp.step("start another, kill the app, relaunch: not listed (nobody's in it)")
def killed(dev):
    start(dev, "Killed")
    wait_card(dev, ["Your Jam", "You're in it"])
    tp.shot(dev, "myjam-05-before-kill")
    dev.force_stop()
    time.sleep(2)
    dev.launch()
    dev.wait(tag="tab-home", timeout=60)
    wait_card(dev, [], gone=True, timeout=60)
    tp.shot(dev, "myjam-06-after-relaunch-gone")
    return "not listed after relaunch"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--a", default="emulator-5554")
    ap.add_argument("--shots", required=True)
    args = ap.parse_args()
    os.makedirs(args.shots, exist_ok=True)
    tp.SHOTS = args.shots
    os.environ["HOP_E2E_SHOTS"] = args.shots
    dev = Device(args.a, "A")
    dev.wait_boot()
    t0 = time.time()
    ok = True
    try:
        dev.uninstall()
        dev.install(args.apk)
        dev.airplane(False)
        dev.logcat_clear()
        tp.onboard(dev)
        listed(dev)
        leave_alone(dev)
        killed(dev)
    except Exception:
        traceback.print_exc()
        ok = False
        try:
            dev.screenshot("fail-A", args.shots)
            with open(os.path.join(args.shots, "logcat-A.txt"), "w") as f:
                f.write(dev.logcat())
        except Exception:
            pass
    print("\n==== summary ====")
    for name, res, dt, note in tp.RESULTS:
        print(f"{res}  {dt:6.1f}s  {name}  {note}")
    print(f"total {time.time() - t0:.0f}s")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
