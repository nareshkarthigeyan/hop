#!/usr/bin/env python3
"""Showcase screenshots of the profile work, on one emulator, on the demo network
(sample friends with real names, posts, links and birthdays).

Usage:
  scripts/e2e/showcase_profile.py --serial emulator-5558 --apk app-debug.apk --shots DIR [--dark]
"""
import argparse
import os
import sys
import time

sys.path.insert(0, os.path.dirname(__file__))
from hopui import Device  # noqa: E402
import two_phones as tp  # noqa: E402

SHOTS = "/tmp/hop-showcase"


def shot(dev, name):
    print("   ", dev.screenshot(name, SHOTS))


def scroll(dev, dy=700):
    dev.shell(f"input swipe 540 1700 540 {1700 - dy} 400")
    time.sleep(0.8)


def scroll_to(dev, tag, tries=10):
    for _ in range(tries):
        if dev.find(tag=tag) is not None:
            return
        scroll(dev)
    dev.wait(tag=tag, timeout=5)


def demo_on(dev):
    """Switches Hop to the demo network and onboards there."""
    dev.launch()
    for _ in range(40):
        root = dev.dump()
        if dev.find_all(root, tag="create-identity"):
            break
        if dev.find_all(root, tag="tab-me"):
            break
        time.sleep(1)
    if dev.find(tag="create-identity") is not None:
        tp.onboard(dev)
    tp.tab(dev, "me")
    dev.tap(tag="open-settings")
    dev.wait(tag="settings")
    dev.type_into("settings-search", "Demo network")
    dev.key("KEYCODE_BACK")
    dev.tap(tag="settings-result-demo")
    dev.tap(text="Demo network")
    time.sleep(5)
    tp.onboard(dev)


def open_person(dev, name):
    tp.tab(dev, "me")
    dev.tap(text="following", timeout=30) if dev.find(text="following") else dev.tap(contains="following")
    dev.tap(contains=name, timeout=30)
    dev.wait(tag="hops-chip", timeout=30)
    time.sleep(1.5)


def main():
    global SHOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", default="emulator-5558")
    ap.add_argument("--apk")
    ap.add_argument("--shots", default=SHOTS)
    ap.add_argument("--dark", action="store_true")
    ap.add_argument("--skip-setup", action="store_true")
    args = ap.parse_args()
    SHOTS = args.shots
    d = Device(args.serial, "S")
    sfx = "-dark" if args.dark else ""
    d.shell(f"cmd uimode night {'yes' if args.dark else 'no'}", check=False)
    if not args.skip_setup:
        if args.apk:
            d.uninstall()
            d.install(args.apk)
        demo_on(d)

    d.launch()
    time.sleep(3)
    # 102: Edit profile, top and scrolled.
    tp.tab(d, "me")
    d.tap(tag="edit-profile")
    d.wait(tag="edit-profile-screen")
    if d.find(text="Asha Menon") is None:
        d.type_into("name-field", "Asha Menon")
        d.type_into("bio-field", "Film photos, slow mornings, too much chai.")
        d.key("KEYCODE_BACK")
        d.tap(tag="save-profile")
        time.sleep(1.5)
        tp.tab(d, "me")
        d.tap(tag="edit-profile")
        d.wait(tag="edit-profile-screen")
    time.sleep(1)
    shot(d, f"102-edit-profile-top{sfx}")
    scroll(d, 900)
    shot(d, f"102-edit-profile-middle{sfx}")
    scroll(d, 1200)
    shot(d, f"102-edit-profile-bottom{sfx}")

    # 106: the link editor, with two links.
    for _ in range(4):
        d.shell("input swipe 540 700 540 1900 300")
        time.sleep(0.5)
    d.tap(tag="profile-links-row")
    d.wait(tag="links-screen")
    for url, title in (("instagram.com/asha.frames", ""), ("letterboxd.com/ashamenon", "Films I loved")):
        if d.find(tag="links-add") is not None:
            d.tap(tag="links-add")
        else:
            d.tap(text="Add a link")
        time.sleep(1)
        d.type(url)  # the address field has focus
        if title:
            d.tap_xy(540, 820)  # the title field (dialogs aren't in the UI dump)
            d.type(title)
            shot(d, f"106-link-dialog{sfx}")
        d.tap_xy(820, 1080)  # Add
        time.sleep(1)
    shot(d, f"106-link-editor{sfx}")
    d.tap(tag="links-save")
    d.wait(tag="edit-profile-screen")

    # 101: the birthday setting.
    for _ in range(6):
        if d.find(tag="profile-birthday-row") is not None:
            break
        scroll(d, 500)
    d.tap(tag="profile-birthday-row")
    d.wait(tag="birthday-sheet")
    time.sleep(1)
    shot(d, f"101-birthday-sheet{sfx}")
    d.back()
    time.sleep(0.5)
    if d.find(tag="edit-profile-screen") is not None:
        d.back()

    # 101: Home with a friend's birthday banner (Priya's is today in the demo).
    tp.tab(d, "home")
    try:
        d.wait(tag="birthday-banner", timeout=20)
    except TimeoutError:
        pass
    time.sleep(1)
    shot(d, f"101-home-birthday-banner{sfx}")

    # 106: a friend's profile with links; then the full list.
    open_person(d, "Maya")
    shot(d, f"106-profile-with-links{sfx}")
    if d.find(tag="profile-links-all") is not None:
        d.tap(tag="profile-links-all")
        d.wait(tag="profile-links-sheet")
        time.sleep(0.8)
        shot(d, f"106-links-sheet{sfx}")
        d.back()

    # 96: someone two hops away (Ama: Maya's and Ines's friend): the graph sheet with the way lit.
    d.tap(contains="friends", timeout=10)
    d.tap(contains="Ama", timeout=30)
    d.wait(tag="hops-chip", timeout=30)
    d.tap(tag="hops-chip")
    d.wait(tag="hops-sheet", timeout=30)
    time.sleep(3)
    shot(d, f"96-hops-sheet-half{sfx}")
    node = d.find(tag="hops-sheet")
    if node is not None:
        x1, y1, x2, y2 = map(int, __import__("re").findall(r"\d+", node.get("bounds")))
        d.shell(f"input swipe 540 {y1 - 20} 540 250 500")
        time.sleep(2)
        shot(d, f"96-hops-sheet-full{sfx}")
    d.back()
    time.sleep(0.5)

    # 76: Fern keeps her profile private; I follow her but we aren't friends.
    tp.tab(d, "me")
    open_person(d, "Fern")
    d.tap(text="Media", timeout=10)
    time.sleep(1.5)
    shot(d, f"76-locked-media{sfx}")
    # Mine: the switch in Edit profile, then my own Media tab.
    tp.tab(d, "me")
    d.tap(tag="edit-profile")
    d.wait(tag="edit-profile-screen")
    scroll_to(d, "profile-private")
    node = d.find(tag="profile-private")
    if node is not None and node.get("checked") != "true":
        d.tap(tag="profile-private")
    time.sleep(1)
    shot(d, f"76-private-switch{sfx}")
    d.tap(tag="profile-private")
    d.wait(tag="make-public", timeout=10)
    shot(d, f"76-make-public-dialog{sfx}")
    d.tap(tag="keep-private")
    d.back()
    tp.tab(d, "me")
    d.tap(text="Media", timeout=10)
    time.sleep(1.5)
    shot(d, f"76-own-media-private{sfx}")
    print("done")


if __name__ == "__main__":
    main()
