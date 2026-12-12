#!/usr/bin/env python3
"""Multi-device (#126) on two emulators, driven through the UI.

  M (main) creates an account, opens Settings → Devices → Link a device.
  L (linked) taps "I already use Hop on another device", enters the code, M approves.
  Then: a post from M shows on L, a post from L (a request run by M) shows on M,
  and signing L out from M erases L.

Usage: scripts/e2e/multi_device.py --apk app-debug.apk [--main emulator-5558] [--linked emulator-5560] [--shots DIR]
"""
import argparse
import os
import sys
import time

sys.path.insert(0, os.path.dirname(__file__))
from hopui import Device  # noqa: E402
import two_phones as tp  # noqa: E402

RESULTS = []


def step(name, fn):
    t0 = time.time()
    try:
        r = fn()
        RESULTS.append((name, True, time.time() - t0, r))
        print(f"PASS {name} ({time.time() - t0:.1f}s){' ' + str(r) if r else ''}", flush=True)
    except Exception as e:  # noqa: BLE001
        RESULTS.append((name, False, time.time() - t0, repr(e)))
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
    ap.add_argument("--main", default="emulator-5558")
    ap.add_argument("--linked", default="emulator-5560")
    ap.add_argument("--shots")
    a = ap.parse_args()
    tp.SHOTS = a.shots
    m, l = Device(a.main, "M"), Device(a.linked, "L")
    marker = str(int(time.time()) % 100000)
    st = {}

    def install():
        for d in (m, l):
            d.uninstall()
            d.install(a.apk)

    def onboard_main():
        st["name"] = tp.onboard(m)
        return st["name"]

    def show_code():
        open_devices(m)
        m.tap(tag="link-device")
        # "Link a device" asks which way round first: this is the direction where main shows.
        m.tap(tag="link-show-code")
        st["code"] = m.wait(tag="link-code", timeout=60).get("text").strip()
        tp.shot(m, "md-01-main-link-code")
        return st["code"][:16] + "…"

    def enter_code():
        l.launch()
        l.tap(tag="link-this-device-open", timeout=60)
        l.agree_consent()
        # The new device shows its own code first; typing one in is behind "Paste a code instead".
        l.tap(tag="link-paste-instead")
        l.type_into("link-code-input", st["code"])
        l.key("KEYCODE_BACK")
        l.tap(tag="link-this-go")
        st["digits"] = l.wait(tag="link-this-digits", timeout=90).get("text").strip()
        tp.shot(l, "md-02-linked-digits")
        return st["digits"]

    def approve():
        shown = m.wait(tag="link-digits", timeout=90).get("text").strip()
        assert shown == st["digits"], f"digits differ: main {shown} vs linked {st['digits']}"
        tp.shot(m, "md-03-main-approve")
        m.tap(tag="link-approve")

    def linked_home():
        end = time.time() + 120
        while time.time() < end:
            root = l.dump()
            if l.find_all(root, tag="compose-fab"):
                break
            if l.find_all(root, tag="perm-notifications") or l.find_all(root, tag="guidelines-done") or l.find_all(root, tag="perm-battery"):
                tp.finish_onboarding(l)
                break
            if not l.pid():
                l.launch()
            time.sleep(2)
        l.wait(tag="compose-fab", timeout=30)
        tp.tab(l, "me")
        tp.wait_text(l, st["name"], timeout=60)
        tp.shot(l, "md-04-linked-me")

    def main_posts():
        text = f"From the main device {marker}"
        tp.tab(m, "home")
        m.tap(tag="compose-fab")
        m.tap(tag="compose-field")
        m.type(text)
        m.tap(tag="send-post")
        t0 = time.time()
        tp.wait_text(l, text, timeout=120, refresh=lambda: (tp.tab(l, "me"), tp.tab(l, "home")))
        return f"on linked after {time.time() - t0:.1f}s"

    def linked_posts():
        text = f"From the linked device {marker}"
        tp.tab(l, "home")
        l.tap(tag="compose-fab")
        l.tap(tag="compose-field")
        l.type(text)
        l.tap(tag="send-post")
        t0 = time.time()
        tp.wait_text(m, text, timeout=120, refresh=lambda: (tp.tab(m, "me"), tp.tab(m, "home")))
        tp.shot(m, "md-05-main-sees-linked-post")
        return f"on main after {time.time() - t0:.1f}s"

    def devices_list():
        open_devices(m)
        m.wait(tag="device-revoke", timeout=30)
        tp.shot(m, "md-06-main-devices")

    def revoke():
        m.tap(tag="device-revoke")
        try:
            m.tap(text="Sign out", timeout=5)  # confirmation, if shown
        except TimeoutError:
            pass
        t0 = time.time()
        l.wait(tag="create-identity", timeout=180)
        tp.shot(l, "md-07-linked-erased")
        return f"linked erased after {time.time() - t0:.1f}s"

    for name, fn in [
        ("install on both", install),
        ("main onboards", onboard_main),
        ("main shows a link code", show_code),
        ("linked enters the code and shows digits", enter_code),
        ("main sees the same digits and approves", approve),
        ("linked opens as the same account", linked_home),
        ("a post from main reaches linked", main_posts),
        ("a post from linked is published by main", linked_posts),
        ("main lists the linked device", devices_list),
        ("signing out from main erases linked", revoke),
    ]:
        try:
            step(name, fn)
        except Exception:  # noqa: BLE001
            for d in (m, l):
                try:
                    d.screenshot(f"md-fail-{d.name}", a.shots or "/tmp")
                except Exception:  # noqa: BLE001
                    pass
            break
    ok = all(r[1] for r in RESULTS) and len(RESULTS) == 10
    print(f"{sum(r[1] for r in RESULTS)}/10 passed", flush=True)
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
