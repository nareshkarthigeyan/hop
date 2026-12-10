#!/usr/bin/env python3
"""End-to-end checks of the profile work on two emulators, through the UI.

  A (emulator-5554) and B (emulator-5556) are friends (made here with an invite
  when either phone is fresh). Each phase runs on its own:

  102  Edit profile holds every setting: A turns on "Show media first"; B sees
       A's profile open on Media.
  106  Links: A adds two links; B sees the chips and the list, and opens one in
       Hop's browser.
  101  Birthdays: A shares a birthday of today; B gets the reminder and the
       Home banner, A gets confetti.
  96   The hops pill opens the people graph in a sheet with the way lit: B on
       A's profile, then A on their own.

Usage:
  scripts/e2e/profile.py --apk android/app/build/outputs/apk/debug/app-debug.apk \
      --shots /path/to/shots 102 106 101 [--dark]
"""
import argparse
import datetime
import os
import sys
import time

sys.path.insert(0, os.path.dirname(__file__))
from hopui import Device  # noqa: E402
import two_phones as tp  # noqa: E402

SHOTS = "/tmp/hop-e2e-shots"


def shot(dev, name):
    path = dev.screenshot(name, SHOTS)
    print(f"    shot {path}")


def tab(dev, name):
    tp.tab(dev, name)


def ready(dev):
    """Launches Hop and returns True if it has an identity."""
    dev.launch()
    for _ in range(30):
        root = dev.dump()
        if dev.find_all(root, tag="tab-me") or dev.find_all(root, tag="compose-fab"):
            return True
        if dev.find_all(root, tag="create-identity"):
            return False
        time.sleep(1)
    raise TimeoutError(f"{dev.name}: Hop did not open")


def my_name(dev):
    tab(dev, "me")
    dev.wait(tag="edit-profile", timeout=30)
    root = dev.dump()
    # The name is the first large text under the avatar; the handle starts with @.
    for n in root.iter("node"):
        t = n.get("text", "")
        if t.startswith("@"):
            return t
    raise RuntimeError("no handle on my profile")


def befriend(a, b):
    """Fresh phones: A shows a code, B accepts it (they're friends after)."""
    tp.onboard(a, invite_instead=True)
    tp.onboard(b, accept_code=a.invite_code)


def open_friend(dev, handle):
    """Opens the friend with [handle] from my friends list."""
    tab(dev, "me")
    dev.tap(contains="friend", timeout=30)
    dev.tap(contains=handle.lstrip("@"), timeout=60)
    dev.wait(tag="hops-chip", timeout=30)


def edit_profile(dev):
    tab(dev, "me")
    dev.tap(tag="edit-profile")
    dev.wait(tag="edit-profile-screen")


def scroll_to(dev, tag, tries=8):
    for _ in range(tries):
        if dev.find(tag=tag) is not None:
            return
        dev.shell("input swipe 540 1600 540 900 300")
        time.sleep(0.6)
    dev.wait(tag=tag, timeout=5)


def phase_102(a, b, handle_a, dark):
    sfx = "-dark" if dark else ""
    edit_profile(a)
    shot(a, f"102-a-edit-profile{sfx}")
    scroll_to(a, "profile-media-first")
    if a.find(tag="profile-media-first") is not None:
        a.tap(tag="profile-media-first")
    shot(a, f"102-a-edit-profile-layout{sfx}")
    scroll_to(a, "profile-archive")
    shot(a, f"102-a-edit-profile-bottom{sfx}")
    a.back()
    # B: A's profile now opens on Media (the first tab).
    end = time.time() + 120
    while True:
        open_friend(b, handle_a)
        root = b.dump()
        tabs = [n.get("text") for n in root.iter("node") if n.get("text") in ("Posts", "Media", "Replies", "Likes")]
        if tabs and tabs[0] == "Media":
            break
        if time.time() > end:
            shot(b, f"102-b-fail{sfx}")
            raise AssertionError(f"B sees tabs {tabs}")
        b.back()
        time.sleep(5)
    shot(b, f"102-b-sees-media-first{sfx}")
    b.back()


def phase_106(a, b, handle_a, dark):
    sfx = "-dark" if dark else ""
    edit_profile(a)
    a.tap(tag="profile-links-row")
    a.wait(tag="links-screen")
    if a.find(tag="link-row-0") is None:
        shot(a, f"106-a-links-empty{sfx}")
        for url, title in (("github.com/hopdemo", ""), ("letterboxd.com/hopdemo", "Films")):
            a.tap(tag="links-add") if a.find(tag="links-add") else a.tap(text="Add a link")
            a.type_into("link-url-field", url)
            if title:
                a.type_into("link-title-field", title)
            shot(a, f"106-a-add-link{sfx}")
            a.tap(tag="link-ok")
        # A refused scheme stays out.
        a.tap(tag="links-add")
        a.type_into("link-url-field", "javascript:alert(1)")
        a.tap(tag="link-ok")
        a.wait(tag="link-problem", timeout=10)
        shot(a, f"106-a-refused{sfx}")
        a.back()  # close the dialog
        time.sleep(0.5)
        if a.find(tag="link-url-field") is not None:
            a.back()
    shot(a, f"106-a-links{sfx}")
    a.tap(tag="links-save")
    a.wait(tag="edit-profile-screen")
    a.back()
    end = time.time() + 120
    while True:
        open_friend(b, handle_a)
        if b.find(tag="profile-links") is not None:
            break
        if time.time() > end:
            shot(b, f"106-b-fail{sfx}")
            raise AssertionError("B never saw A's links")
        b.back()
        time.sleep(5)
    shot(b, f"106-b-profile-links{sfx}")
    b.tap(tag="profile-links-all")
    b.wait(tag="profile-links-sheet")
    shot(b, f"106-b-links-sheet{sfx}")
    b.tap(tag="links-sheet-0")
    time.sleep(4)
    shot(b, f"106-b-opens-in-browser{sfx}")
    b.back()
    b.back()


def wheel_pick(dev, tag, value):
    """Scrolls a birthday wheel until [value] shows, then taps it."""
    target = f"{tag}-{value}"
    node = dev.wait(tag=tag)
    x1, y1, x2, y2 = map(int, __import__("re").findall(r"\d+", node.get("bounds")))
    x, mid = (x1 + x2) // 2, (y1 + y2) // 2
    for _ in range(20):
        if dev.find(tag=target) is not None:
            dev.tap(tag=target)
            time.sleep(1)
            return
        dev.shell(f"input swipe {x} {y2 - 10} {x} {y1 + 10} 400")
        time.sleep(0.8)
    raise TimeoutError(f"{dev.name}: {target} never showed")


def phase_101(a, b, handle_a, dark):
    sfx = "-dark" if dark else ""
    today = datetime.date.fromisoformat(a.shell("date +%F").strip())
    edit_profile(a)
    scroll_to(a, "profile-birthday-row")
    a.tap(tag="profile-birthday-row")
    a.wait(tag="birthday-sheet")
    wheel_pick(a, "birthday-month", today.month)
    wheel_pick(a, "birthday-day", today.day)
    a.tap(tag="birthday-shown")
    shot(a, f"101-a-birthday-sheet{sfx}")
    a.tap(tag="birthday-save")
    time.sleep(1)
    shot(a, f"101-a-edit-profile-birthday{sfx}")
    a.back()
    # B: the profile line, then the banner and the reminder.
    end = time.time() + 120
    while True:
        open_friend(b, handle_a)
        if b.find(tag="profile-birthday") is not None:
            break
        if time.time() > end:
            shot(b, f"101-b-fail{sfx}")
            raise AssertionError("B never saw A's birthday")
        b.back()
        time.sleep(5)
    shot(b, f"101-b-profile-birthday{sfx}")
    b.back()
    tab(b, "home")
    b.wait(tag="birthday-banner", timeout=60)
    shot(b, f"101-b-home-banner{sfx}")
    b.shell("cmd statusbar expand-notifications", check=False)
    time.sleep(2)
    shot(b, f"101-b-notification{sfx}")
    b.shell("cmd statusbar collapse", check=False)
    b.tap(tag="birthday-wish")
    time.sleep(2)
    shot(b, f"101-b-send-wishes{sfx}")
    b.back()
    # A: confetti once, on Home.
    a.force_stop()
    a.launch()
    tab(a, "home")
    time.sleep(0.8)
    shot(a, f"101-a-confetti{sfx}")


def phase_96(a, b, handle_a, dark):
    sfx = "-dark" if dark else ""
    open_friend(b, handle_a)
    b.tap(tag="hops-chip")
    b.wait(tag="hops-sheet", timeout=30)
    time.sleep(2.5)  # the graph settles
    shot(b, f"96-b-hops-sheet-half{sfx}")
    # Drag the sheet up to full height by its title.
    node = b.wait(tag="hops-sheet")
    x1, y1, x2, y2 = map(int, __import__("re").findall(r"\d+", node.get("bounds")))
    b.shell(f"input swipe {(x1 + x2) // 2} {y1 + 30} {(x1 + x2) // 2} 200 400")
    time.sleep(1.5)
    shot(b, f"96-b-hops-sheet-full{sfx}")
    b.back()
    b.back()
    tab(a, "me")
    a.tap(tag="hops-chip")
    a.wait(tag="hops-sheet", timeout=30)
    time.sleep(2.5)
    shot(a, f"96-a-own-network{sfx}")
    a.back()


def main():
    global SHOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk")
    ap.add_argument("--shots", default=SHOTS)
    ap.add_argument("--dark", action="store_true")
    ap.add_argument("phases", nargs="+")
    args = ap.parse_args()
    SHOTS = args.shots
    a, b = Device("emulator-5554", "A"), Device("emulator-5556", "B")
    for d in (a, b):
        if args.apk:
            d.install(args.apk)
        d.shell(f"cmd uimode night {'yes' if args.dark else 'no'}", check=False)
    if not (ready(a) and ready(b)):
        for d in (a, b):
            d.uninstall()
            d.install(args.apk)
        befriend(a, b)
    handle_a = my_name(a)
    print(f"A is {handle_a}")
    for p in args.phases:
        t = time.time()
        globals()[f"phase_{p}"](a, b, handle_a, args.dark)
        print(f"PASS {p} ({time.time() - t:.0f}s)")


if __name__ == "__main__":
    main()
