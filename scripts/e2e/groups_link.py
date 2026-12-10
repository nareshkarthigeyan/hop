#!/usr/bin/env python3
"""Two phones, real network: group invite links and public groups (#68, #97).

A and B become friends. A makes a group with B, B leaves it. A makes an invite link (an admin
lets people in) and shows the group in Discover. B finds it in Discover, opens A's link, asks to
join; A lets B in from the invite screen; B is back in the group and A's message reaches B.

Usage:
  scripts/e2e/groups_link.py --a emulator-5558 --b emulator-5560 --apk app-debug.apk --shots DIR
"""
import argparse
import os
import sys
import time

sys.path.insert(0, os.path.dirname(__file__))
from hopui import Device  # noqa: E402
import two_phones as tp  # noqa: E402

SHOTS = "/tmp/hop-groups"


def shot(dev, name):
    print("   ", dev.screenshot(name, SHOTS), flush=True)


def scroll_to(dev, tag, tries=12):
    for _ in range(tries):
        if dev.find(tag=tag) is not None:
            return dev.find(tag=tag)
        dev.shell("input swipe 540 1700 540 1000 400")
        time.sleep(0.8)
    return dev.wait(tag=tag, timeout=5)


def sheet_tap(dev, tag, xy=(130, 2232)):
    """Taps a button in a bottom sheet. Sheets are a window of their own that uiautomator's dump may
    miss: then tap where the sheet's first button sits (1080 x 2400 phone)."""
    time.sleep(1.5)
    if dev.find(tag=tag) is not None:
        dev.tap(tag=tag)
    else:
        dev.tap_xy(*xy)
    time.sleep(1.5)


def step(name):
    print(f"-- {name}", flush=True)


def main():
    global SHOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--a", default="emulator-5558")
    ap.add_argument("--b", default="emulator-5560")
    ap.add_argument("--apk", required=True)
    ap.add_argument("--shots", default=SHOTS)
    args = ap.parse_args()
    SHOTS = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    marker = str(int(time.time()))[-4:]
    gname = f"Allotment {marker}"
    t_start = time.time()

    step("install and become friends")
    for d in (a, b):
        d.shell("cmd uimode night no", check=False)
        d.uninstall()
        d.install(args.apk)
        d.airplane(False)
    name_a = tp.onboard(a, invite_instead=True)
    code = a.invite_code
    name_b = tp.onboard(b, accept_code=code)
    a.launch()
    tp.tab(a, "me")
    tp.wait_text(a, "1 friend", timeout=120, refresh=lambda: (tp.tab(a, "home"), tp.tab(a, "me")))
    print(f"   {name_a} and {name_b} are friends", flush=True)

    step("A makes a group with B; B leaves it")
    tp.tab(a, "messages")
    a.tap(tag="new-group")
    a.wait(tag="new-group-screen")
    a.tap(contains=name_b, timeout=60)
    a.tap(tag="group-next")
    a.type_into("group-name", gname)
    a.tap(tag="group-create")
    a.wait(tag="group-chat", timeout=60)
    tp.tab(b, "messages")
    b.tap(tag=f"group-row-{gname}", timeout=180)
    b.wait(tag="group-chat", timeout=30)
    b.tap(tag="group-info")
    b.wait(tag="group-info-screen")
    scroll_to(b, "leave-group")
    b.tap(tag="leave-group")
    sheet_tap(b, "leave-confirm")
    time.sleep(2)
    b.back()

    step("A makes an invite link and shows the group in Discover")
    a.tap(tag="group-info")
    a.wait(tag="group-info-screen")
    scroll_to(a, "group-invite-row")
    a.tap(tag="group-invite-row")
    a.wait(tag="group-invite-screen")
    a.tap(text="Make a link")
    url_node = a.wait(tag="invite-url", timeout=30)
    url = "https://" + url_node.get("text").strip()
    assert "/g#hopg1." in url, url
    time.sleep(1)
    shot(a, "68-a-invite-link")
    a.tap(tag="group-public")
    sheet_tap(a, "public-yes")
    time.sleep(2)
    shot(a, "97-a-invite-public")

    step("B finds it in Discover")
    t0 = time.time()
    found = False
    for _ in range(40):
        tp.tab(b, "discover")
        time.sleep(2)
        if scroll_to(b, "public-group", tries=10) is not None and b.find(contains=gname) is not None:
            found = True
            break
        b.shell("input swipe 540 600 540 1700 300")  # pull to refresh
        time.sleep(4)
    assert found, "the public group never showed in B's Discover"
    t_listed = time.time() - t0
    shot(b, "97-b-discover-public-group")

    step("B opens A's link and asks to join")
    b.shell(f"am start -W -a android.intent.action.VIEW -d '{url}' social.hop >/dev/null 2>&1", check=False)
    b.wait(tag="join-group-screen", timeout=30)
    b.wait(contains=gname, timeout=30)
    time.sleep(1)
    shot(b, "68-b-join-screen")
    b.tap(tag="join-button")
    tp.wait_text(b, "Requested", timeout=60)
    shot(b, "68-b-requested")

    step("A lets B in")
    t1 = time.time()
    a.wait(tag="join-approve", timeout=180)
    t_request = time.time() - t1
    shot(a, "68-a-waiting-to-join")
    a.tap(tag="join-approve")
    time.sleep(2)
    a.back()
    a.back()
    msg = f"Welcome back {marker}"
    a.wait(tag="group-chat", timeout=30)
    a.tap(tag="chat-field")
    a.type(msg)
    a.tap(tag="chat-send")

    step("B is in the group again")
    t2 = time.time()
    b.back()
    tp.tab(b, "messages")
    b.tap(tag=f"group-row-{gname}", timeout=60)
    b.wait(tag="group-chat", timeout=30)
    tp.wait_text(b, msg, timeout=180, refresh=lambda: None)
    t_in = time.time() - t2
    shot(b, "68-b-back-in-group")
    print(f"OK listed in {t_listed:.0f}s, request reached A in {t_request:.0f}s, B in and got A's message in {t_in:.0f}s; total {time.time() - t_start:.0f}s", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        for serial, n in (("emulator-5558", "A"), ("emulator-5560", "B")):
            try:
                print("   failure shot", Device(serial, n).screenshot(f"fail-{n}", SHOTS))
            except Exception:
                pass
        raise
