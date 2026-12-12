#!/usr/bin/env python3
"""Multi-device (#126): the desktop app linked to an Android phone (an emulator), live, both ways.

The phone (main) creates an account and joins a throwaway pub. Then each direction of linking
runs in turn, against the real core on both sides (the computer is the :desktop LiveLinkTest:
DesktopApp with no window):

  1. The phone shows a code (Settings → Devices → Link a device → Show a code) and the computer
     is given it.
  2. The computer shows a request code (`hopr1.…`) and waits to be dialed; the phone scans it
     (Link a device → Scan a code). A phone camera cannot read a laptop screen in a headless
     run, so the driver uses the paste field that screen offers for exactly that case.

Both end the same way: the digits match on both screens, the phone approves, a post from the
computer is published by the phone, the phone's post reaches the computer, and signing the
computer out from the phone wipes its data folder.

Usage: scripts/e2e/desktop_link.py --apk app-debug.apk [--phone emulator-5558] [--port 7791]
       [--work DIR] [--shots DIR]
Needs: hop-pub built (cargo build -p hop-pub), libhop_core for the desktop tests.
"""
import argparse
import os
import shutil
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(__file__))
from hopui import Device  # noqa: E402
import two_phones as tp  # noqa: E402

ROOT = tp.ROOT
RESULTS = []


def step(name, fn):
    t0 = time.time()
    try:
        r = fn()
        RESULTS.append((name, True))
        print(f"PASS {name} ({time.time() - t0:.1f}s){' ' + str(r) if r else ''}", flush=True)
    except Exception as e:  # noqa: BLE001
        RESULTS.append((name, False))
        print(f"FAIL {name}: {e!r}", flush=True)
        raise


def open_devices(dev):
    tp.tab(dev, "me")
    dev.tap(tag="open-settings")
    dev.wait(tag="settings")
    dev.type_into("settings-search", "Devices")
    dev.key("KEYCODE_BACK")
    dev.tap(tag="settings-result-devices")
    try:
        dev.wait(timeout=5, contains="Link a device")
    except TimeoutError:
        dev.tap(text="Devices")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--phone", default="emulator-5558")
    ap.add_argument("--port", type=int, default=7791)
    ap.add_argument("--work", default="/tmp/hop-desktop-link")
    ap.add_argument("--shots")
    ap.add_argument("--pub", default=os.path.join(os.environ.get("CARGO_TARGET_DIR", os.path.join(ROOT, "target")), "debug", "hop-pub"))
    a = ap.parse_args()
    tp.SHOTS = a.shots
    shutil.rmtree(a.work, ignore_errors=True)
    live = os.path.join(a.work, "live")
    os.makedirs(live)
    phone = Device(a.phone, "P")
    marker = str(int(time.time()) % 100000)
    st = {}
    procs = []
    logs = []

    def put(name, text):
        with open(os.path.join(live, name + ".tmp"), "w") as f:
            f.write(text)
        os.rename(os.path.join(live, name + ".tmp"), os.path.join(live, name))

    def get(name, timeout=600):
        p = os.path.join(live, name)
        end = time.time() + timeout
        while not os.path.exists(p):
            if os.path.exists(os.path.join(live, "error")):
                raise RuntimeError("computer: " + open(os.path.join(live, "error")).read())
            if procs and procs[-1].poll() is not None and not name.endswith("wiped"):
                raise RuntimeError(f"the desktop test ended before '{name}' (exit {procs[-1].returncode})")
            if time.time() > end:
                raise TimeoutError(f"computer never wrote '{name}'")
            time.sleep(0.5)
        time.sleep(0.2)
        return open(p).read().strip()

    def pub():
        # tp.PubNode, with the hop-pub binary from --pub (a separate CARGO_TARGET_DIR).
        real = os.path.join
        tp.os.path.join = lambda *p: a.pub if p[-1:] == ("hop-pub",) else real(*p)
        try:
            st["pub"] = tp.PubNode(os.path.join(a.work, "pub"), port=a.port, status_every=30)
        finally:
            tp.os.path.join = real
        put("pub", st["pub"].invite)
        put("marker", marker)

    def desktop(test):
        """One direction's computer: the LiveLinkTest method that drives it, its own log."""
        path = os.path.join(a.work, f"desktop-{test}.log")

        def go():
            logs.append(path)
            procs.append(subprocess.Popen(
                ["./gradlew", "--max-workers=4", "-q", ":desktop:test", "--tests", f"*LiveLinkTest.{test}", f"-Phop.live={live}"],
                cwd=os.path.join(ROOT, "android"), stdout=open(path, "w"), stderr=subprocess.STDOUT,
            ))
            return path
        return go

    def install():
        phone.uninstall()
        phone.install(a.apk)

    def onboard():
        st["name"] = tp.onboard(phone)
        # Join the throwaway pub, like adding one in Settings.
        tp.tab(phone, "home")
        joined = "pub not joined"
        try:
            phone.tap(text="Invite a friend", timeout=15)
            try:
                phone.wait(tag="invite-input", timeout=8)
            except TimeoutError:
                phone.tap(contains="Enter", timeout=8)  # "Enter a code" mode, if the screen opens on my code
            phone.type_into("invite-input", st["pub"].invite)
            phone.key("KEYCODE_BACK")
            phone.tap(tag="invite-connect")
            time.sleep(8)
            joined = "joined the pub"
        except Exception as e:  # noqa: BLE001
            joined += f" ({e!r})"
        phone.key("KEYCODE_BACK")
        tp.tab(phone, "home")
        return f"{st['name']}, {joined}"

    def code():
        open_devices(phone)
        phone.tap(tag="link-device")
        # "Link a device" asks which way round first: this is the direction where the phone shows.
        phone.tap(tag="link-show-code")
        c = phone.wait(tag="link-code", timeout=60).get("text").strip()
        tp.shot(phone, "dl-01-phone-link-code")
        put("code", c)
        return c[:16] + "…"

    def request():
        st["request"] = get("r-request", timeout=300)
        return st["request"][:16] + "…"

    def scanned():
        open_devices(phone)
        phone.tap(tag="link-device")
        phone.tap(tag="link-scan")
        # A phone has a camera, so "Scan a code" opens it; it cannot be pointed at this computer,
        # which is what the paste field on that same screen is for. Close the camera and use it.
        phone.key("KEYCODE_BACK")
        phone.wait(tag="link-scan-input", timeout=30)
        phone.type_into("link-scan-input", st["request"])
        phone.key("KEYCODE_BACK")  # hide the keyboard
        tp.shot(phone, "dl-r-01-phone-scan")
        phone.tap(tag="link-scan-go")

    def direction(p, who, phone_post, handshake):
        """The steps of one direction of linking, once the phone has an account.

        `p` prefixes the files the computer writes, `who` names the computer in the step names,
        `phone_post` is what the phone posts in this direction (each direction posts something
        of its own, so no step can be satisfied by the other direction's post), and `handshake`
        is the steps that carry a code from the side that shows it to the side that reads it.
        """
        def digits():
            on_computer = get(p + "digits", timeout=300)
            on_phone = phone.wait(tag="link-digits", timeout=120).get("text").replace(" ", "").strip()
            assert on_phone == on_computer, f"digits differ: phone {on_phone}, computer {on_computer}"
            tp.shot(phone, f"dl-{p}02-phone-approve")
            phone.tap(tag="link-approve")
            return on_computer

        def linked():
            return "computer is @" + get(p + "linked", timeout=300)

        def computer_posts():
            text = get(p + "posted", timeout=300)
            t0 = time.time()
            tp.wait_text(phone, text, timeout=180, refresh=lambda: (tp.tab(phone, "me"), tp.tab(phone, "home")))
            tp.shot(phone, f"dl-{p}03-phone-sees-computer-post")
            return f"on the phone after {time.time() - t0:.1f}s"

        def phone_posts():
            tp.tab(phone, "home")
            phone.tap(tag="compose-fab")
            phone.tap(tag="compose-field")
            phone.type(phone_post)
            phone.tap(tag="send-post")
            t0 = time.time()
            put(p + "expect", phone_post)
            get(p + "seen", timeout=320)
            return f"on the computer after {time.time() - t0:.1f}s"

        def revoke():
            get(p + "ready-for-revoke")
            open_devices(phone)
            phone.wait(tag="device-revoke", timeout=30)
            tp.shot(phone, f"dl-{p}04-phone-devices")
            phone.tap(tag="device-revoke")
            try:
                phone.tap(text="Sign out", timeout=5)
            except TimeoutError:
                pass
            return get(p + "wiped", timeout=320)

        def finished():
            rc = procs[-1].wait(timeout=300)
            assert rc == 0, f"desktop test exit {rc} (see {logs[-1]})"

        return [
            *handshake,
            (f"{who} and the phone show the same digits; the phone approves", digits),
            (f"{who} opens as the same account", linked),
            (f"a post from {who} is published by the phone", computer_posts),
            (f"a post from the phone reaches {who}", phone_posts),
            (f"signing {who} out from the phone wipes its data", revoke),
            (f"the desktop test for {who} passes", finished),
        ]

    steps = [
        ("throwaway pub", pub),
        ("the computer starts headless, to be given a code", desktop("linkToAnotherDeviceThenGetSignedOut")),
        ("phone: install", install),
        ("phone: create the account, join the pub", onboard),
        *direction("", "the computer", f"From the phone {marker}", [
            ("the phone shows a link code", code),
        ]),
        ("the computer starts headless, showing a code of its own", desktop("scannedByAnotherDeviceThenGetSignedOut")),
        *direction("r-", "the scanned computer", f"From the phone again {marker}", [
            ("the computer shows a request code", request),
            ("the phone reads the code off the computer", scanned),
        ]),
    ]

    try:
        for name, fn in steps:
            step(name, fn)
    except Exception:  # noqa: BLE001
        try:
            phone.screenshot("dl-fail-phone", a.shots or a.work)
        except Exception:  # noqa: BLE001
            pass
    finally:
        for p in procs:
            if p.poll() is None:
                p.terminate()
        if "pub" in st:
            st["pub"].stop()
    n = sum(1 for r in RESULTS if r[1])
    print(f"{n}/{len(steps)} passed", flush=True)
    sys.exit(0 if n == len(steps) else 1)


if __name__ == "__main__":
    main()
