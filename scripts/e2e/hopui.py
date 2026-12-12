"""Tiny adb + uiautomator driver for the Hop app (no dependencies).

Compose test tags are exported as resource ids (HopRoot sets
testTagsAsResourceId), so elements are found by tag, text or content
description in `uiautomator dump` output.
"""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = "social.hop"


def sh(*args, check=True, timeout=120):
    r = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"{' '.join(args)} failed: {r.stderr.strip() or r.stdout.strip()}")
    return r.stdout


class Device:
    def __init__(self, serial, name):
        self.serial = serial
        self.name = name

    # ---- adb -------------------------------------------------------------
    def adb(self, *args, check=True, timeout=120):
        return sh("adb", "-s", self.serial, *args, check=check, timeout=timeout)

    def shell(self, cmd, check=True, timeout=60):
        return self.adb("shell", cmd, check=check, timeout=timeout)

    def wait_boot(self, timeout=240):
        self.adb("wait-for-device", timeout=timeout)
        end = time.time() + timeout
        while time.time() < end:
            if self.shell("getprop sys.boot_completed", check=False).strip() == "1":
                return
            time.sleep(2)
        raise TimeoutError(f"{self.name} did not boot")

    # ---- ui --------------------------------------------------------------
    def dump(self):
        for _ in range(5):
            out = self.shell("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml", check=False)
            if out.strip().startswith("<?xml"):
                try:
                    return ET.fromstring(out[out.index("<hierarchy"):] if "<hierarchy" in out else out)
                except ET.ParseError:
                    pass
            time.sleep(0.5)
        raise RuntimeError(f"{self.name}: uiautomator dump failed")

    @staticmethod
    def _match(node, tag=None, text=None, desc=None, contains=None):
        rid = node.get("resource-id", "")
        if tag is not None and rid != tag and not rid.endswith("/" + tag):
            return False
        if text is not None and node.get("text") != text:
            return False
        if desc is not None and node.get("content-desc") != desc:
            return False
        if contains is not None and contains not in (node.get("text", "") + " " + node.get("content-desc", "")):
            return False
        return True

    def find_all(self, root=None, **kw):
        root = root if root is not None else self.dump()
        return [n for n in root.iter("node") if self._match(n, **kw)]

    def find(self, **kw):
        found = self.find_all(**kw)
        return found[0] if found else None

    def wait(self, timeout=30, gone=False, **kw):
        end = time.time() + timeout
        while True:
            n = self.find(**kw)
            if (n is None) == gone:
                return n
            if time.time() > end:
                self.screenshot(f"timeout-{self.name}-{int(time.time())}")
                raise TimeoutError(f"{self.name}: waited {timeout}s for {'absence of ' if gone else ''}{kw}")
            time.sleep(1)

    @staticmethod
    def center(node):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        return (x1 + x2) // 2, (y1 + y2) // 2

    def tap_xy(self, x, y):
        self.shell(f"input tap {x} {y}")

    def tap(self, timeout=30, **kw):
        n = self.wait(timeout=timeout, **kw)
        self.tap_xy(*self.center(n))
        time.sleep(0.6)
        return n

    def type(self, text, chunk=24):
        # `input text` needs spaces as %s and shell metacharacters escaped. Long
        # strings typed in one go lose characters, so send short chunks.
        for i in range(0, len(text), chunk):
            part = text[i:i + chunk]
            esc = re.sub(r"([\\'\"`$&|;<>()!?*#~])", r"\\\1", part).replace(" ", "%s")
            self.shell(f"input text {esc}")
            time.sleep(0.15)
        time.sleep(0.4)

    def clear_field(self):
        self.shell("input keycombination 113 29", check=False)  # Ctrl+A
        self.key("KEYCODE_DEL")

    def type_into(self, tag, text, attempts=3):
        """Types into a field and verifies it, retrying when injected keys get dropped."""
        for _ in range(attempts):
            self.tap(tag=tag)
            self.clear_field()
            self.type(text)
            node = self.find(tag=tag)
            if node is not None and node.get("text") == text:
                return
        raise RuntimeError(f"{self.name}: could not type {len(text)} chars into {tag}")

    def key(self, code):
        self.shell(f"input keyevent {code}")
        time.sleep(0.3)

    def back(self):
        self.key("KEYCODE_BACK")

    def swipe_up(self):
        self.shell("input swipe 540 1700 540 700 300")
        time.sleep(1)

    CONSENT_TAGS = ["consent-responsible", "consent-decent", "consent-deleting", "consent-words", "consent-warranty"]

    def pass_theme(self, timeout=30, palette=None, mode=None):
        """The theme step after "Get started": skip the tour (it plays by itself for about ten
        seconds, so it may have reached the pick already), then keep the theme as it is (or tap
        palette-<palette> and theme-<mode> first) and continue."""
        end = time.time() + timeout
        while True:
            root = self.dump()
            if self.find_all(root, tag="theme-pick"):
                break
            choose = self.find_all(root, tag="theme-tour-choose")
            if choose:
                self.tap_xy(*self.center(choose[0]))
                self.wait(tag="theme-pick", timeout=timeout)
                break
            if time.time() > end:
                raise TimeoutError(f"{self.name}: no theme tour or pick in {timeout}s")
            time.sleep(1)
        if palette:
            self.tap(tag=f"palette-{palette}")
        if mode:
            self.tap(tag=f"theme-{mode}")
        self.tap(tag="theme-continue")

    def agree_consent(self, timeout=10):
        """The consent step after the theme (or the interstitial): tick all five, agree.
        Does nothing if this phone already agreed to the current version."""
        try:
            self.wait(tag="consent-agree", timeout=timeout)
        except TimeoutError:
            return False
        for tag in self.CONSENT_TAGS:
            if self.find(tag=tag) is None:
                self.swipe_up()
            self.tap(tag=tag)
        self.tap(tag="consent-agree")
        return True

    def swipe_down(self):
        self.shell("input swipe 540 700 540 1700 300")
        time.sleep(1)

    def screenshot(self, name, outdir=None):
        outdir = outdir or os.environ.get("HOP_E2E_SHOTS", "/tmp/hop-e2e-shots")
        os.makedirs(outdir, exist_ok=True)
        path = os.path.join(outdir, f"{name}.png")
        with open(path, "wb") as f:
            f.write(subprocess.run(["adb", "-s", self.serial, "exec-out", "screencap", "-p"],
                                   capture_output=True, timeout=60).stdout)
        return path

    # ---- app -------------------------------------------------------------
    def install(self, apk):
        self.adb("install", "-r", "-g", apk, timeout=300)

    def uninstall(self):
        self.adb("uninstall", PKG, check=False)

    def launch(self):
        self.shell(f"am start -W -n {PKG}/.MainActivity >/dev/null 2>&1", check=False)
        time.sleep(1.5)

    def force_stop(self):
        self.shell(f"am force-stop {PKG}")

    def pid(self):
        return self.shell(f"pidof {PKG}", check=False).strip()

    def airplane(self, on):
        v = "enable" if on else "disable"
        self.shell(f"cmd connectivity airplane-mode {v}", check=False)

    def logcat_clear(self):
        self.adb("logcat", "-c", check=False)

    def logcat(self, filt="hop:V AndroidRuntime:E *:S"):
        return self.adb("logcat", "-d", *filt.split(), check=False)
