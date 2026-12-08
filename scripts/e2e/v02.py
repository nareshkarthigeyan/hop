#!/usr/bin/env python3
"""End-to-end test of the Hop 0.2 release APK on two emulators, driven through the UI.

  A and B are two emulators (default emulator-5560 / emulator-5562) that reach
  each other through iroh's public relays, like two phones on different networks.
  CLI nodes (`hop run --control`) and a private `hop-pub` play extra people.

Usage:
  scripts/e2e/v02.py --apk android/app/build/outputs/apk/release/app-release.apk \
      --shots brand/screenshots/e2e-v02 [--only onboarding,avatar,...]

Phases (in order): onboarding avatar images folding notifications groups
voice video regression. Each step prints PASS/FAIL with its duration. A failing
step saves screenshots and logcats to $HOP_E2E_SHOTS and the run continues with
the next phase when it can.
"""
import argparse
import hashlib
import os
import re
import subprocess
import sys
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
from hopui import Device  # noqa: E402
import two_phones as tp  # noqa: E402
from two_phones import CliNode, PubNode, wait_text, post_id_with_text  # noqa: E402


def tab(dev, name):
    """Like two_phones.tab, but brings Hop back to the front first (after a crash or HOME)."""
    root = dev.dump()
    if not any(n.get("package") == "social.hop" for n in root.iter("node")):
        if dev.pid() == "":
            print(f"!! {dev.name}: Hop is not running (crashed?)", flush=True)
        dev.launch()
    tp.tab(dev, name)


tp.tab_orig = tp.tab

ROOT = tp.ROOT
RESULTS = tp.RESULTS
SHOTS = None
PUB_PORT = 7790


def shot(dev, name):
    if SHOTS:
        dev.screenshot(name, SHOTS)


step = tp.step


# --------------------------------------------------------------------- helpers

def onboard(dev, accept_code=None, invite_instead=False):
    """0.2 onboarding: welcome → name reveal → guidelines (4 beats) → invite."""
    dev.launch()
    dev.tap(tag="create-identity", timeout=60)
    dev.wait(tag="reveal-name", timeout=30)
    time.sleep(2.5)
    name = dev.find(tag="reveal-name").get("text").replace(" |", "").strip()
    dev.tap(tag="reveal-continue")
    dev.wait(tag="guidelines", timeout=30)
    pages = 0
    while dev.find(tag="guidelines-done") is None:
        dev.tap(tag="guidelines-next")
        pages += 1
        time.sleep(0.8)
        assert pages < 10, "guidelines never ended"
    shot(dev, f"00-{dev.name.lower()}-guidelines-last")
    dev.tap(tag="guidelines-done")
    dev.wait(tag="skip-invite", timeout=30)
    if accept_code:
        dev.type_into("invite-input", accept_code)
        dev.key("KEYCODE_BACK")
        dev.tap(tag="invite-connect")
        dev.wait(tag="compose-fab", timeout=60)
    elif invite_instead:
        dev.tap(tag="invite-instead")
    else:
        dev.tap(tag="skip-invite")
    return name, pages + 1


def go_home(dev):
    tab(dev, "home")


def compose_post(dev, text, images=0, skip=0):
    go_home(dev)
    dev.tap(tag="compose-fab")
    dev.tap(tag="compose-field")
    dev.type(text)
    if images:
        dev.key("KEYCODE_BACK")  # keyboard away so the toolbar is reachable
        if dev.find(tag="compose-field") is None:  # BACK closed the composer
            raise RuntimeError("compose closed on BACK")
        dev.tap(tag="add-images")
        pick_photos(dev, images, skip)
        dev.wait(tag="attachment", timeout=30)
        end = time.time() + 30
        while len(dev.find_all(tag="attachment")) < images and time.time() < end:
            time.sleep(1)
        assert len(dev.find_all(tag="attachment")) == images, "attachments missing"
    dev.tap(tag="send-post")
    dev.wait(tag="compose-fab", timeout=60)


def pick_photos(dev, n, skip=0):
    """Drives the system photo picker: taps n photos (after the first `skip`), then Add/Done."""
    end = time.time() + 30
    items = []
    while time.time() < end:
        root = dev.dump()
        items = [x for x in root.iter("node") if re.match(r"(Photo|Image) taken", x.get("content-desc", "") or "")]
        if len(items) >= n + skip:
            break
        time.sleep(1)
    assert len(items) >= n + skip, f"photo picker shows {len(items)} photos"
    items = items[skip:]
    if n == 1:
        dev.tap_xy(*dev.center(items[0]))
        return
    for it in items[:n]:
        dev.tap_xy(*dev.center(it))
        time.sleep(0.5)
    for label in ("Add", "Done", "Add (2)", "Add (3)"):
        b = dev.find(text=label) or dev.find(contains=f"Add ({n})")
        if b is not None:
            dev.tap_xy(*dev.center(b))
            return
    raise RuntimeError("no Add button in the photo picker")


def has_in_subtree(node, **kw):
    return any(Device._match(c, **kw) for c in node.iter("node"))


def post_node(dev, text, root=None):
    root = root if root is not None else dev.dump()
    for n in root.iter("node"):
        if n.get("resource-id", "").startswith("post-") and any(text in (c.get("text") or "") for c in n.iter("node")):
            return n
    return None


def scroll_up(dev):
    dev.shell("input swipe 540 900 540 1900 200")
    time.sleep(0.8)


def double_tap(dev, x, y):
    # Two `input` processes ~120 ms apart: back-to-back calls are too slow for a double tap.
    dev.shell(f"input tap {x} {y} & sleep 0.12; input tap {x} {y}; wait")


def wake(dev):
    dev.shell("svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard", check=False)


def net_speed(dev, preset):
    """Emulator link speed (gsm, gprs, edge, umts, hsdpa, lte, full). The emulator only
    throttles its cellular link, so a slow preset also turns Wi-Fi off (and back on for full)."""
    dev.adb("emu", "network", "speed", preset, check=False)
    dev.shell("svc wifi enable" if preset == "full" else "svc wifi disable", check=False)
    time.sleep(3)


def make_png(path, w, h, pixel):
    """Writes an RGB PNG; pixel(x, y) -> (r, g, b). Pure Python, for test images."""
    import struct
    import zlib
    raw = b"".join(b"\x00" + bytes(v for x in range(w) for v in pixel(x, y)) for y in range(h))

    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
                + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))
    return path


def stripes(w, h):
    """Bold diagonal stripes at any size, so the preview is the same picture as the full image."""
    def px(x, y):
        k = ((x * 8 // w) + (y * 6 // h)) % 3
        return [(230, 90, 40), (30, 70, 90), (240, 230, 210)][k]
    return px


def png_region_hash(path, box):
    """sha256 of the RGB(A) pixels inside box=(x1, y1, x2, y2) of a PNG screenshot (pure Python)."""
    import struct
    import zlib
    data = open(path, "rb").read()
    i, idat, w, h, ct = 8, b"", 0, 0, 6
    while i < len(data):
        n = struct.unpack(">I", data[i:i + 4])[0]
        t, c = data[i + 4:i + 8], data[i + 8:i + 8 + n]
        if t == b"IHDR":
            w, h, _, ct = struct.unpack(">IIBB", c[:10])
        elif t == b"IDAT":
            idat += c
        i += 12 + n
    bpp = 4 if ct == 6 else 3
    raw = zlib.decompress(idat)
    stride = w * bpp
    x1, y1, x2, y2 = box
    out = hashlib.sha256()
    prev = bytearray(stride)
    pos = 0
    for y in range(h):
        f = raw[pos]
        line = bytearray(raw[pos + 1:pos + 1 + stride])
        pos += 1 + stride
        if f == 1:
            for k in range(bpp, stride):
                line[k] = (line[k] + line[k - bpp]) & 255
        elif f == 2:
            for k in range(stride):
                line[k] = (line[k] + prev[k]) & 255
        elif f == 3:
            for k in range(stride):
                left = line[k - bpp] if k >= bpp else 0
                line[k] = (line[k] + ((left + prev[k]) >> 1)) & 255
        elif f == 4:
            for k in range(stride):
                a = line[k - bpp] if k >= bpp else 0
                b = prev[k]
                c = prev[k - bpp] if k >= bpp else 0
                p_ = a + b - c
                pa, pb, pc = abs(p_ - a), abs(p_ - b), abs(p_ - c)
                line[k] = (line[k] + (a if pa <= pb and pa <= pc else (b if pb <= pc else c))) & 255
        if y1 <= y < y2:
            out.update(bytes(line[x1 * bpp:x2 * bpp]))
        prev = line
        if y >= y2:
            break
    return out.hexdigest()


def png_hash(path):
    return hashlib.sha256(open(path, "rb").read()).hexdigest()


# ------------------------------------------------------------------- scenario

class V02:
    def __init__(self, a, b, apk, workdir):
        self.a, self.b, self.apk, self.workdir = a, b, apk, workdir
        self.marker = str(int(time.time()))[-5:]
        self.c = self.d = self.pub = None
        self.state_file = os.path.join(workdir, "state.json")
        if os.path.exists(self.state_file):
            import json
            for k, v in json.load(open(self.state_file)).items():
                setattr(self, k, v)

    def save(self):
        import json
        keys = ("name_a", "name_b", "first_post", "img_post", "code")
        json.dump({k: getattr(self, k) for k in keys if hasattr(self, k)}, open(self.state_file, "w"))

    # ---------------------------------------------------------- 1 onboarding
    @step("1a install release APK on both emulators")
    def install(self):
        for d in (self.a, self.b):
            d.uninstall()
            d.install(self.apk)
            d.airplane(False)
            d.logcat_clear()
        v = self.a.shell("dumpsys package social.hop | grep versionName").strip()
        return v

    @step("1b A onboards (incl. guidelines) and makes an invite")
    def a_onboards(self):
        self.name_a, pages = onboard(self.a, invite_instead=True)
        code = self.a.wait(tag="invite-code", timeout=60).get("text")
        assert code.startswith("hop1."), code
        self.code = code
        shot(self.a, "01-a-invite")
        return f"{self.name_a}; {pages} guideline pages; invite {len(code)} chars"

    @step("1c B onboards and accepts A's invite")
    def b_accepts(self):
        self.name_b, _ = onboard(self.b, accept_code=self.code)
        return self.name_b

    @step("1d both follow each other")
    def mutual(self):
        t0 = time.time()
        for me, other in ((self.a, self.name_b), (self.b, self.name_a)):
            def refresh(me=me):
                tab(me, "home")
                tab(me, "me")
            if me.find(tag="tab-me") is None:
                me.back()
            tab(me, "me")
            wait_text(me, "1 Following", timeout=120, refresh=refresh)
            wait_text(me, "1 Follower", timeout=120, refresh=refresh)
        shot(self.b, "02-b-profile-follows")
        return f"{time.time() - t0:.1f}s"

    # ------------------------------------------------------------ 2 avatar
    @step("2 A sets a profile photo; B sees it on A's post and profile")
    def avatar(self):
        self.first_post = f"First post from A {self.marker}"
        compose_post(self.a, self.first_post)
        go_home(self.b)
        wait_text(self.b, self.first_post, timeout=90)
        tab(self.a, "me")
        self.a.tap(tag="edit-profile")
        self.a.tap(tag="choose-photo")
        pick_photos(self.a, 1)
        self.a.wait(tag="crop-use", timeout=30)
        shot(self.a, "03-a-avatar-crop")
        self.a.tap(tag="crop-use")
        self.a.wait(tag="avatar-photo", timeout=30)
        self.a.tap(tag="save-profile")
        t0 = time.time()
        # B: no navigation, the home row must update live.
        end = time.time() + 120
        while time.time() < end:
            n = post_node(self.b, self.first_post)
            if n is not None and has_in_subtree(n, tag="avatar-photo"):
                break
            time.sleep(1)
        else:
            raise TimeoutError("A's photo never showed on B's home row")
        dt = time.time() - t0
        shot(self.b, "04-b-sees-a-photo-on-post")
        # Profile page.
        n = post_node(self.b, self.first_post)
        av = [c for c in n.iter("node") if Device._match(c, tag="avatar-photo")][0]
        self.b.tap_xy(*self.b.center(av))
        self.b.wait(tag="avatar-photo", timeout=20)
        self.b.wait(tag="follow-button", timeout=20)
        shot(self.b, "05-b-a-profile-with-photo")
        self.b.back()
        return f"photo on B's home row {dt:.1f}s after save"

    # ------------------------------------------------------------ 3 images
    def wait_images(self, dev, text, n, timeout, full=True):
        """Waits until the post with `text` shows n image tiles (and n full images if `full`).
        Returns (t_tiles, t_full, saw_preview_first)."""
        t0 = time.time()
        t_tiles = None
        saw_preview = False
        end = time.time() + timeout
        while time.time() < end:
            root = dev.dump()
            node = post_node(dev, text, root)
            if node is not None:
                tiles = [c for c in node.iter("node") if re.fullmatch(r"image-[0-9a-f]{64}", c.get("resource-id", "").split("/")[-1])]
                fulls = [c for c in node.iter("node") if c.get("resource-id", "").split("/")[-1].startswith("image-full-")]
                if len(tiles) >= n and t_tiles is None:
                    t_tiles = time.time() - t0
                if tiles and len(fulls) < len(tiles):
                    if not saw_preview:
                        shot(dev, f"06a-{dev.name.lower()}-image-preview")
                    saw_preview = True
                if len(tiles) >= n and (not full or len(fulls) >= n):
                    return t_tiles, time.time() - t0, saw_preview
            time.sleep(0.5)
        raise TimeoutError(f"{dev.name}: images of '{text}' not ready in {timeout}s")

    @step("3a A posts text + 2 images; B gets the post and both full images live")
    def images_live(self):
        # A is one hop from B, so B downloads A's images on its own. On the emulator link they land
        # within a couple of seconds, usually before a screen dump can catch the blurred preview;
        # 3a2 covers the preview with a two-hop author, whose images wait for a tap. (The emulator
        # only throttles its cellular link, and with Wi-Fi off it has no data at all.)
        self.img_post = f"Two pictures from A {self.marker}"
        go_home(self.b)
        compose_post(self.a, self.img_post, images=2)
        t0 = time.time()
        wait_text(self.b, self.img_post, timeout=90)
        t_text = time.time() - t0
        t_tiles, t_full, saw_preview = self.wait_images(self.b, self.img_post, 2, timeout=180)
        shot(self.b, "06-b-post-with-images")
        return (f"post {t_text:.1f}s after send, tiles +{t_tiles:.1f}s, both full images +{t_full:.1f}s"
                + ("; blurred preview caught first" if saw_preview else ""))

    @step("3a2 two-hop image: B sees the blurred preview and tap-to-load, taps, gets the full image")
    def images_preview(self):
        self.c = self.c or self.cli("C", "Cora Cli")
        self.join_cli(self.c)
        d = os.path.join(self.workdir, "img")
        os.makedirs(d, exist_ok=True)
        full = make_png(os.path.join(d, "stripes.png"), 480, 360, stripes(480, 360))
        prev = make_png(os.path.join(d, "stripes-preview.png"), 24, 18, stripes(24, 18))
        assert os.path.getsize(prev) <= 1200, os.path.getsize(prev)
        text = f"Stripes from Cora {self.marker}"
        self.c.cmd(f"postimg {full} {prev} 480 360 {text}", "posted")
        t0 = time.time()
        end = time.time() + 120
        while not tp.network_has(self.b, text):
            if time.time() > end:
                raise TimeoutError("C's image post never reached B's Network tab")
            time.sleep(4)
        t_post = time.time() - t0
        self.b.wait(tag="image-tap-to-load", timeout=60)
        root = self.b.dump()
        post = post_node(self.b, text, root)
        assert post is not None
        fulls = [c for c in post.iter("node") if c.get("resource-id", "").split("/")[-1].startswith("image-full-")]
        assert not fulls, "two-hop image downloaded on its own (auto-download should be off)"
        shot(self.b, "06a-b-image-preview")
        tile = [c for c in post.iter("node") if re.fullmatch(r"image-[0-9a-f]{64}", c.get("resource-id", "").split("/")[-1])][0]
        self.b.tap_xy(*self.b.center(tile))
        t1 = time.time()
        _, t_full, _ = self.wait_images(self.b, text, 1, timeout=120)
        shot(self.b, "06b-b-image-loaded")
        tab(self.b, "home")
        self.b.tap(contains="Following")
        return f"C's post on B's Network {t_post:.1f}s; blurred preview + tap-to-load; full image {time.time() - t1:.1f}s after the tap"

    @step("3b image viewer opens and double-tap zooms")
    def viewer(self):
        node = post_node(self.b, self.img_post)
        tile = [c for c in node.iter("node") if re.fullmatch(r"image-[0-9a-f]{64}", c.get("resource-id", "").split("/")[-1])][0]
        self.b.tap_xy(*self.b.center(tile))
        self.b.wait(tag="image-viewer", timeout=15)
        time.sleep(1.5)
        p1 = self.b.screenshot("07-b-viewer", SHOTS)
        double_tap(self.b, 540, 1200)
        time.sleep(1.5)
        p2 = self.b.screenshot("08-b-viewer-zoomed", SHOTS)
        changed = png_hash(p1) != png_hash(p2)
        double_tap(self.b, 540, 1200)
        time.sleep(1)
        self.b.tap(tag="viewer-close")
        assert changed, "double tap did not change the picture (zoom)"
        return "zoom changes the frame"

    def push_fresh_photos(self, dev, n):
        """Puts n never-seen photos in the gallery; the picker lists them first."""
        d = os.path.join(self.workdir, "img")
        os.makedirs(d, exist_ok=True)
        for i in range(n):
            seed = int(time.time() * 1000) % 251 + i * 67
            name = f"fresh-{int(time.time())}-{i}.png"
            path = make_png(os.path.join(d, name), 800, 600,
                            lambda x, y, s=seed: ((s + x // 7) % 256, (s * 3 + y // 5) % 256, (s * 7 + (x * y) // 900) % 256))
            dev.adb("push", path, f"/sdcard/Pictures/{name}")
            dev.shell(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/{name}", check=False)
            time.sleep(1.1)
        time.sleep(2)

    @step("3c offline delivery via pub: B offline, A posts 2 images, A offline, B online")
    def images_via_pub(self):
        self.ensure_pub()
        try:
            self.b.airplane(True)
            time.sleep(3)
            text = f"Pictures while B was away {self.marker}"
            m0, b0 = self.pub_messages(), self.pub_blob_count()
            self.push_fresh_photos(self.a, 2)  # new bytes, so the pub must take new blobs
            compose_post(self.a, text, images=2)
            # Let the pub take the post and both blobs, then take A away.
            t_up = time.time()
            if not self.wait_pub(m0, b0, 2, 120):
                raise TimeoutError(f"pub never got A's post and images (messages {m0}->{self.pub_messages()}, blobs {b0}->{self.pub_blob_count()})")
            t_up = time.time() - t_up
            self.a.airplane(True)
            time.sleep(3)
            self.b.airplane(False)
            t0 = time.time()
            go_home(self.b)
            wait_text(self.b, text, timeout=240)
            t_text = time.time() - t0
            _, t_full, _ = self.wait_images(self.b, text, 2, timeout=240)
            shot(self.b, "09-b-images-via-pub")
        finally:  # never leave a phone offline for the next step
            self.a.airplane(False)
            self.b.airplane(False)
        return f"pub had post+images {t_up:.1f}s after send; B got post {t_text:.1f}s, full images {t_full:.1f}s after coming back (A offline)"

    # ----------------------------------------------------------- pub / CLI
    def ensure_pub(self):
        if self.pub is not None:
            return
        pubdir = os.path.join(self.workdir, "pub")
        subprocess.run(["rm", "-rf", pubdir, pubdir + ".log"])
        self.pub = PubNode(pubdir, port=PUB_PORT, status_every=3)
        for dev in (self.a, self.b):
            self.add_pub_in_settings(dev, self.pub.invite)
        time.sleep(10)

    def pub_blob_count(self):
        d = os.path.join(self.workdir, "pub", "blobs")
        return sum(len(f) for _, _, f in os.walk(d)) if os.path.isdir(d) else 0

    def pub_messages(self):
        with open(self.pub.log.name) as f:
            # tracing colours its fields: strip the ANSI escapes before matching.
            found = re.findall(r"messages=(\d+)", re.sub(r"\x1b\[[0-9;]*m", "", f.read()))
        return int(found[-1]) if found else 0

    def wait_pub(self, msgs_before, blobs_before, blobs, timeout):
        """Waits until the pub holds a new message and `blobs` more image blobs."""
        end = time.time() + timeout
        while time.time() < end:
            if self.pub_messages() > msgs_before and self.pub_blob_count() >= blobs_before + blobs:
                return True
            time.sleep(2)
        return False

    def open_settings(self, dev, section=None):
        """Me → Settings, then the category [section] (account, privacy, notifications,
        appearance, network, about, advanced) when given."""
        tab(dev, "me")
        dev.tap(tag="open-settings")
        if section:
            dev.tap(tag=f"settings-section-{section}")

    def scroll_to(self, dev, timeout=40, **kw):
        end = time.time() + timeout
        while time.time() < end:
            n = dev.find(**kw)
            if n is not None:
                return n
            dev.shell("input swipe 540 1800 540 900 300")
            time.sleep(0.6)
        raise TimeoutError(f"{dev.name}: {kw} not found while scrolling")

    def add_pub_in_settings(self, dev, invite):
        """Settings → Network & data → Pubs → paste the invite → Add; waits until it shows connected."""
        self.open_settings(dev, "network")
        self.scroll_to(dev, tag="add-pub-field")
        dev.type_into("add-pub-field", invite)
        dev.key("KEYCODE_BACK")
        dev.tap(tag="add-pub")
        t0 = time.time()
        end = time.time() + 90
        while time.time() < end:
            root = dev.dump()
            labels = [n.get("text") or "" for n in root.iter("node") if n.get("resource-id", "").split("/")[-1].startswith("pub-label-")]
            if sum("connected" in l for l in labels) >= 1 and len(labels) >= 1:
                break
            time.sleep(2)
        shot(dev, f"09a-{dev.name.lower()}-settings-pubs")
        dev.back()
        dev.back()
        return time.time() - t0

    def accept_on(self, dev, code):
        tab(dev, "home")
        dev.tap(desc="Invite a friend")
        dev.type_into("invite-input", code)
        dev.key("KEYCODE_BACK")
        dev.tap(tag="invite-connect")
        dev.wait(tag="follow-button", timeout=90)
        dev.back()

    def cli(self, name, display):
        node = CliNode(name, os.path.join(self.workdir, name.lower()))
        node.cmd(f"name {display}", "ok name")
        return node

    # ----------------------------------------------------------- 4 folding
    @step("4 B replies; on A the reply shows expanded, then folds after ~6 s")
    def folding(self):
        go_home(self.a)
        # Bring A's first post to the top of the feed area.
        for _ in range(6):
            scroll_up(self.a)
        go_home(self.b)
        pid = None
        end = time.time() + 30
        while pid is None and time.time() < end:
            pid = post_id_with_text(self.b, self.img_post) or post_id_with_text(self.b, self.first_post)
            if pid is None:
                scroll_up(self.b)
        assert pid, "A's post not found on B"
        self.fold_parent = pid
        self.reply_text = f"Lovely, from B {self.marker}"
        self.b.tap(tag=f"reply-{pid}")
        self.b.tap(tag="compose-field")
        self.b.type(self.reply_text)
        self.b.tap(tag="send-post")
        self.b.wait(tag="compose-fab", timeout=30)
        t0 = time.time()
        # Expanded: the reply row is visible under the parent.
        t_exp = None
        while time.time() - t0 < 90:
            root = self.a.dump()
            rows = [n for n in root.iter("node") if n.get("resource-id", "").split("/")[-1].startswith("reply-row-")]
            if any(any(self.reply_text in (c.get("text") or "") for c in r.iter("node")) for r in rows):
                t_exp = time.time() - t0
                shot(self.a, "10-a-reply-expanded")
                break
            time.sleep(0.4)
        assert t_exp is not None, "reply never appeared expanded on A"
        t_shown = time.time()
        while time.time() - t_shown < 20:
            root = self.a.dump()
            still = any(self.reply_text in (n.get("text") or "") for n in root.iter("node"))
            fold = [n for n in root.iter("node") if n.get("resource-id", "").split("/")[-1] == f"fold-{pid}"]
            if not still and fold:
                t_fold = time.time() - t_shown
                time.sleep(1)
                shot(self.a, "11-a-reply-folded")
                txt = self.a.find(tag="fold-text")
                return (f"reply on A {t_exp:.1f}s after send; folded {t_fold:.1f}s after it appeared; "
                        f"summary '{txt.get('text') if txt is not None else '?'}'")
            time.sleep(0.4)
        raise TimeoutError("reply never folded")

    # ------------------------------------------------------ 5 notifications
    @step("5 notifications: reply/mention cards, grouped likes from CLI nodes")
    def notifications(self):
        # C and D join A's network through invites, then like, reply and mention.
        self.c = self.c or self.cli("C", "Cora Cli")
        self.d = self.d or self.cli("D", "Dino Cli")
        for node in (self.c, self.d):
            self.join_cli(node)
        handle = self.a_handle()
        # Wait until C and D hold A's first post.
        pid = self.wait_cli_post(self.c, self.first_post, 120)
        self.wait_cli_post(self.d, self.first_post, 120)
        self.c.cmd(f"like {pid}", "ok like")
        self.d.cmd(f"like {pid}", "ok like")
        self.c.cmd(f"reply {pid} Cora replying from the CLI {self.marker}", "posted")
        self.d.cmd(f"post Hey @{handle} look at this {self.marker}", "posted")
        t0 = time.time()
        tab(self.a, "notifications")
        refresh = lambda: (tab(self.a, "home"), tab(self.a, "notifications"))
        wait_text(self.a, "Cora replying from the CLI", timeout=120, refresh=refresh)
        wait_text(self.a, "look at this", timeout=120, refresh=refresh)
        wait_text(self.a, "Dino Cli", timeout=120, refresh=refresh)
        dt = time.time() - t0
        root = self.a.dump()
        tags = sorted({n.get("resource-id", "").split("/")[-1] for n in root.iter("node") if "notification-" in n.get("resource-id", "") or "section-" in n.get("resource-id", "")})
        shot(self.a, "12-a-notifications")
        like_text = " ".join((n.get("text") or "") for n in root.iter("node") if "liked" in (n.get("text") or ""))
        assert any(t.startswith("notification-card-Reply") for t in tags), f"no reply card: {tags}"
        assert any(t.startswith("notification-card-Mention") for t in tags), f"no mention card: {tags}"
        return f"all in {dt:.1f}s; tags {tags}; likes: '{like_text[:80]}'"

    def join_cli(self, node):
        """The CLI node accepts a fresh invite from A (so it is A's friend, two hops from B)."""
        if getattr(node, "joined", False):
            return
        tab(self.a, "home")
        self.a.tap(desc="Invite a friend")
        code = self.a.wait(tag="invite-code", timeout=60).get("text")
        node.cmd(f"accept {code}", "accepted", timeout=90)
        node.joined = True
        self.a.back()

    def a_handle(self):
        tab(self.a, "me")
        root = self.a.dump()
        for n in root.iter("node"):
            t = n.get("text") or ""
            if re.fullmatch(r"@[\w.-]+", t):
                return t[1:]
        raise RuntimeError("A's handle not on the profile")

    def wait_cli_post(self, node, text, timeout):
        end = time.time() + timeout
        while time.time() < end:
            for l in node.query("network", "end network") + node.query("timeline", "end timeline"):
                if l.startswith("post ") and text in l:
                    return l.split()[1]
            time.sleep(3)
        raise TimeoutError(f"{node.name} never got '{text}'")

    # ------------------------------------------------------------ 6 groups
    def open_group(self, dev, name, timeout=120):
        tab(dev, "messages")
        refresh = lambda: (tab(dev, "home"), tab(dev, "messages"))
        wait_text(dev, name, timeout=timeout, refresh=refresh)
        dev.tap(tag=f"group-row-{name}")
        dev.wait(tag="group-chat", timeout=20)

    def group_send(self, dev, text):
        dev.tap(tag="chat-field")
        dev.type(text)
        dev.tap(tag="chat-send")

    def cli_group(self, node, name, timeout=120):
        end = time.time() + timeout
        while time.time() < end:
            for l in node.query("groups", "end groups"):
                m = re.match(r"group (\S+) member=\S+ unread=\S+ name=(.*) members=", l)
                if m and m.group(2) == name:
                    return m.group(1)
            time.sleep(3)
        raise TimeoutError(f"{node.name} never saw group {name}")

    def cli_wait_gmsg(self, node, gid, text, timeout=120):
        end = time.time() + timeout
        while time.time() < end:
            if any(text in l for l in node.query(f"gmsgs {gid}", "end gmsgs")):
                return True
            time.sleep(3)
        return False

    @step("6 group chat: A creates with B and CLI C; messages all ways; rename; remove C")
    def groups(self):
        self.c = self.c or self.cli("C", "Cora Cli")
        self.join_cli(self.c)
        gname = f"Trio {self.marker}"
        tab(self.a, "messages")
        self.a.tap(tag="new-group")
        self.a.wait(tag="new-group-screen")
        self.a.tap(contains=self.name_b, timeout=60)
        self.a.tap(contains="Cora Cli", timeout=60)
        self.a.tap(tag="group-next")
        self.a.type_into("group-name", gname)
        self.a.tap(tag="group-create")
        self.a.wait(tag="group-chat", timeout=60)
        t0 = time.time()
        m1 = f"Hello trio from A {self.marker}"
        self.group_send(self.a, m1)
        self.open_group(self.b, gname)
        wait_text(self.b, m1, timeout=120)
        t_b = time.time() - t0
        gid = self.cli_group(self.c, gname)
        assert self.cli_wait_gmsg(self.c, gid, m1), "C never got A's group message"
        t_c = time.time() - t0
        m2 = f"B says hi to the trio {self.marker}"
        t1 = time.time()
        self.group_send(self.b, m2)
        wait_text(self.a, m2, timeout=120)
        t_ba = time.time() - t1
        m3 = f"Cora from the CLI in the group {self.marker}"
        t1 = time.time()
        self.c.cmd(f"gsend {gid} {m3}", "sent")
        wait_text(self.a, m3, timeout=120)
        wait_text(self.b, m3, timeout=120)
        t_c_ab = time.time() - t1
        shot(self.a, "13-a-group-chat")
        shot(self.b, "14-b-group-chat")
        # Rename (admin = A).
        new = f"Duo {self.marker}"
        self.a.tap(tag="group-info")
        self.a.wait(tag="group-info-screen")
        self.a.tap(tag="rename-group")
        self.a.tap(tag="rename-field")
        self.a.clear_field()
        self.a.type(new)
        self.a.tap(tag="rename-save")
        t1 = time.time()
        wait_text(self.b, new, timeout=120)
        t_rename = time.time() - t1
        # Remove C.
        carol = [n for n in self.a.find_all() if n.get("resource-id", "").split("/")[-1].startswith("member-")
                 and any("Cora Cli" in (c.get("text") or "") for c in n.iter("node"))]
        assert carol, "C not in the member list"
        handle = carol[0].get("resource-id").split("/")[-1][len("member-"):]
        self.a.tap(tag=f"remove-{handle}")
        time.sleep(1.5)
        # A confirmation dialog, if any, has a plain "Remove" button (row buttons carry remove-<handle> tags).
        if self.a.find(tag=f"member-{handle}") is not None:
            confirm = [n for n in self.a.find_all(text="Remove") if not n.get("resource-id")]
            if confirm:
                self.a.tap_xy(*self.a.center(confirm[0]))
        self.a.wait(tag=f"member-{handle}", gone=True, timeout=20)
        assert any(n.get("resource-id", "").split("/")[-1].startswith("member-") for n in self.a.find_all()), "no members left"
        shot(self.a, "15-a-group-info-after-remove")
        self.a.back()
        m4 = f"After Cora left the room {self.marker}"
        t1 = time.time()
        self.group_send(self.a, m4)
        wait_text(self.b, m4, timeout=120)
        t_after = time.time() - t1
        time.sleep(20)
        leaked = self.cli_wait_gmsg(self.c, gid, m4, timeout=20)
        lines = self.c.query("groups", "end groups")
        assert not leaked, "removed member C can read later messages"
        shot(self.b, "16-b-group-after-remove")
        return (f"A->B {t_b:.1f}s, A->C {t_c:.1f}s, B->A {t_ba:.1f}s, C->A+B {t_c_ab:.1f}s, rename on B {t_rename:.1f}s, "
                f"post-removal msg on B {t_after:.1f}s, C cannot read it; C sees: {[l for l in lines if gid in l]}")

    # ------------------------------------------------------------- calls
    def open_chat_with_b(self):
        tp.open_profile_from_following(self.a, self.name_b)
        self.a.tap(tag="message-button")
        self.a.wait(tag="chat-field", timeout=30)

    def call_logs(self, dev):
        out = dev.adb("logcat", "-d", "-s", "hop:I", "HopCall:I", check=False)
        stats = [l for l in out.splitlines() if "call stats" in l or "call totals" in l]
        audio = [l for l in out.splitlines() if "HopCall" in l and "audio mic=" in l]
        return stats, audio

    @staticmethod
    def kv(line, key):
        m = re.search(rf"{key}=([\w.]+)", line)
        return m.group(1) if m else None

    def wait_status_active(self, dev, timeout=60):
        end = time.time() + timeout
        while time.time() < end:
            n = dev.find(tag="call-status")
            if n is not None and re.fullmatch(r"\d\d:\d\d", n.get("text") or ""):
                return n.get("text")
            time.sleep(0.5)
        raise TimeoutError(f"{dev.name}: call never became active")

    def start_call(self, video, screen_off_b=True):
        for d in (self.a, self.b):
            d.logcat_clear()
        if screen_off_b:
            self.b.key("KEYCODE_HOME")
            self.b.key("KEYCODE_SLEEP")
            time.sleep(1)
        self.open_chat_with_b()
        self.a.tap(tag="chat-video" if video else "chat-call")
        t0 = time.time()
        # Incoming full-screen UI on B (screen was off: the full-screen intent must wake it).
        end = time.time() + 60
        while time.time() < end:
            try:
                if self.b.find(tag="call-accept") is not None:
                    break
            except RuntimeError:
                pass
            time.sleep(0.5)
        else:
            raise TimeoutError("B never showed the incoming call screen")
        return time.time() - t0

    @step("7 voice call A->B: full-screen incoming, accept, active 20 s+, mute, speaker, end")
    def voice_call(self):
        t_ring = self.start_call(video=False)
        shot(self.b, "17-b-incoming-voice-call")
        self.b.tap(tag="call-accept")
        t0 = time.time()
        wake(self.b)
        self.wait_status_active(self.a, 30)
        self.wait_status_active(self.b, 30)
        t_active = time.time() - t0
        shot(self.a, "18-a-voice-call-active")
        # Mute on A -> B sees "… is muted"; unmute -> gone.
        time.sleep(5)
        self.a.tap(tag="call-mute")
        t1 = time.time()
        wait_text(self.b, "is muted", timeout=20)
        t_mute = time.time() - t1
        shot(self.b, "19-b-sees-a-muted")
        self.a.tap(tag="call-mute")
        t1 = time.time()
        self.b.wait(contains="is muted", gone=True, timeout=20)
        t_unmute = time.time() - t1
        # Speaker toggle on B.
        before = self.b.find(tag="call-speaker")
        label0 = before.get("content-desc") if before is not None else None
        self.b.tap(tag="call-speaker")
        time.sleep(1)
        after = self.b.find(tag="call-speaker")
        label1 = after.get("content-desc") if after is not None else None
        # Keep the call up past 20 s of Active.
        left = 25 - (time.time() - t0)
        if left > 0:
            time.sleep(left)
        dur = self.a.find(tag="call-status").get("text")
        stats_q = self.a.find(tag="call-quality")
        self.a.tap(tag="call-end")
        t1 = time.time()
        wait_text(self.b, "Call ended", timeout=20)
        t_end = time.time() - t1
        time.sleep(2)
        sa, aa = self.call_logs(self.a)
        sb, ab = self.call_logs(self.b)
        self.voice_logs = (sa, aa, sb, ab)
        assert sa and sb, "no call stats lines in logcat"
        last_a, last_b = sa[-1], sb[-1]
        sent_a, played_b = int(self.kv(last_a, "audio_sent") or 0), int(self.kv(last_b, "audio_played") or 0)
        sent_b, played_a = int(self.kv(last_b, "audio_sent") or 0), int(self.kv(last_a, "audio_played") or 0)
        assert sent_a > 500 and sent_b > 500, f"too few audio frames sent: A {sent_a}, B {sent_b}"
        self.voice_summary = {
            "A": {k: self.kv(last_a, k) for k in ("rtt_ms", "loss_pct", "jitter_ms", "direct", "audio_sent", "audio_received", "audio_played", "audio_fec", "audio_concealed")},
            "B": {k: self.kv(last_b, k) for k in ("rtt_ms", "loss_pct", "jitter_ms", "direct", "audio_sent", "audio_received", "audio_played", "audio_fec", "audio_concealed")},
            "A_app": aa[-1].split("HopCall")[-1] if aa else None,
            "B_app": ab[-1].split("HopCall")[-1] if ab else None,
            "A_stats_lines": sa[-4:],
            "B_stats_lines": sb[-4:],
        }
        return (f"incoming UI on B {t_ring:.1f}s after dial; active on both {t_active:.1f}s after accept; ran {dur}; "
                f"mute seen {t_mute:.1f}s, unmute {t_unmute:.1f}s; speaker '{label0}'->'{label1}'; end seen {t_end:.1f}s; "
                f"UI quality '{stats_q.get('text') if stats_q is not None else '?'}'; "
                f"A: {self.voice_summary['A']}; B: {self.voice_summary['B']}; A app: {self.voice_summary['A_app']}; B app: {self.voice_summary['B_app']}")

    def region_hash(self, dev, name, bounds_node):
        """sha of a screenshot crop (raw RGBA rows of the node's bounds)."""
        path = dev.screenshot(name, os.environ["HOP_E2E_SHOTS"])
        return png_hash(path)

    def frames_change(self, dev, tag, tries=3):
        """True if the screen changes over time while `tag` is shown (live video)."""
        hashes = set()
        # A band across the middle of the remote picture, away from the timer, buttons and PiP.
        box = (0, 900, 1080, 1300)
        for i in range(tries):
            if dev.find(tag=tag) is None:
                return False
            hashes.add(png_region_hash(dev.screenshot(f"vid-{dev.name}-{i}", os.environ["HOP_E2E_SHOTS"]), box))
            time.sleep(1.2)
        return len(hashes) > 1

    @step("8a video call: frames both ways, flip camera, camera off/on, PiP self-view, end")
    def video_call(self):
        t_ring = self.start_call(video=True, screen_off_b=False)
        shot(self.b, "20-b-incoming-video-call")
        self.b.tap(tag="call-accept")
        t0 = time.time()
        # Remote video on both sides.
        for d in (self.a, self.b):
            d.wait(tag="remote-video", timeout=40)
        t_video = time.time() - t0
        time.sleep(4)
        shot(self.a, "21-a-video-call")
        shot(self.b, "22-b-video-call")
        live_a = self.frames_change(self.a, "remote-video")
        live_b = self.frames_change(self.b, "remote-video")
        pip_a = self.a.find(tag="local-pip") is not None
        pip_b = self.b.find(tag="local-pip") is not None
        # Controls can auto-hide during video: tap the middle to bring them back.
        def ctl(dev, tag):
            if dev.find(tag=tag) is None:
                dev.tap_xy(540, 1200)
                time.sleep(0.8)
            dev.tap(tag=tag, timeout=10)
        ctl(self.a, "call-flip")
        time.sleep(3)
        shot(self.b, "23-b-after-a-flips")
        ctl(self.a, "call-camera")  # off
        t1 = time.time()
        self.b.wait(tag="remote-video", gone=True, timeout=20)
        t_off = time.time() - t1
        shot(self.b, "24-b-a-camera-off")
        ctl(self.a, "call-camera")  # on
        t1 = time.time()
        self.b.wait(tag="remote-video", timeout=20)
        t_on = time.time() - t1
        time.sleep(8)
        ctl(self.a, "call-end")
        time.sleep(3)
        sa, aa = self.call_logs(self.a)
        sb, ab = self.call_logs(self.b)
        assert sa and sb, "no call stats in logcat"
        va = {k: self.kv(sa[-1], k) for k in ("rtt_ms", "loss_pct", "video_kbps", "direct", "video_sent", "video_delivered", "video_dropped_send", "kf_req_sent", "kf_req_recv")}
        vb = {k: self.kv(sb[-1], k) for k in ("rtt_ms", "loss_pct", "video_kbps", "direct", "video_sent", "video_delivered", "video_dropped_send", "kf_req_sent", "kf_req_recv")}
        self.video_summary = {"A": va, "B": vb, "A_lines": sa[-3:], "B_lines": sb[-3:]}
        assert int(va["video_delivered"] or 0) > 50 and int(vb["video_delivered"] or 0) > 50, f"few video frames: A {va}, B {vb}"
        assert live_a and live_b, f"remote video not moving (A {live_a}, B {live_b})"
        assert pip_a and pip_b, f"no PiP self-view (A {pip_a}, B {pip_b})"
        return (f"incoming {t_ring:.1f}s; remote video on both {t_video:.1f}s after accept; frames moving A {live_a} B {live_b}; "
                f"PiP A {pip_a} B {pip_b}; camera off seen {t_off:.1f}s, on {t_on:.1f}s; A: {va}; B: {vb}")

    def ended_text(self, dev, text, timeout=60):
        wait_text(dev, text, timeout=timeout)

    def dismiss_call(self, dev):
        for _ in range(10):
            if dev.find(tag="call-screen") is None:
                return
            time.sleep(1)
        dev.back()

    @step("8b call paths: decline, busy (B in a call with CLI C), missed")
    def call_paths(self):
        notes = []
        # Decline.
        self.start_call(video=False, screen_off_b=False)
        self.b.tap(tag="call-decline")
        t0 = time.time()
        wait_text(self.a, "Declined", timeout=30)
        notes.append(f"decline: A shows 'Declined' {time.time() - t0:.1f}s after B declined")
        shot(self.a, "25-a-declined")
        self.dismiss_call(self.a)
        self.dismiss_call(self.b)
        self.a.back()
        # Busy: B is in a call with C; A calls B.
        self.c = self.c or self.cli("C", "Cora Cli")
        self.join_cli(self.c)
        # 0.4: one-to-one calls need a mutual follow, so B accepts an invite from C first.
        if not getattr(self.c, "mutual_b", False):
            code_c = self.c.cmd("invite", "invite ").split(" ", 1)[1]
            tab(self.b, "home")
            self.b.tap(desc="Invite a friend")
            self.b.type_into("invite-input", code_c)
            self.b.key("KEYCODE_BACK")
            self.b.tap(tag="invite-connect")
            self.b.wait(tag="follow-button", timeout=90)
            self.b.back()
            self.c.mutual_b = True
        time.sleep(10)
        feed_b = self.feed_of(self.b)
        line = self.c.cmd(f"call {feed_b}", "call ", timeout=30)
        cid = line.split()[1]
        self.b.wait(tag="call-accept", timeout=60)
        self.b.tap(tag="call-accept")
        self.c.expect(f"callstate {cid}", 60)
        t_act = time.time()
        while time.time() - t_act < 30 and not any(l.startswith(f"callstate {cid}") and l.endswith("active") for l in self.c.lines):
            time.sleep(0.5)
        self.open_chat_with_b()
        self.a.tap(tag="chat-call")
        t0 = time.time()
        wait_text(self.a, "Busy", timeout=40)
        notes.append(f"busy: A shows 'Busy' {time.time() - t0:.1f}s after dialing")
        shot(self.a, "26-a-busy")
        self.c.cmd(f"hangup {cid}", "ok hangup")
        self.dismiss_call(self.a)
        self.dismiss_call(self.b)
        self.a.back()
        # Missed: A rings B, then gives up before B answers.
        self.start_call(video=False, screen_off_b=False)
        time.sleep(4)
        self.a.tap(tag="call-end")
        t0 = time.time()
        wait_text(self.b, "Missed call", timeout=30)
        notes.append(f"missed: B shows 'Missed call' {time.time() - t0:.1f}s after A hung up")
        shot(self.b, "27-b-missed")
        self.dismiss_call(self.b)
        self.dismiss_call(self.a)
        self.a.back()
        return "; ".join(notes)

    def feed_of(self, dev):
        """The node id from Settings → Advanced → Identity."""
        self.open_settings(dev, "advanced")
        self.scroll_to(dev, text="Node id")
        root = dev.dump()
        texts = [n.get("text") or "" for n in root.iter("node")]
        i = texts.index("Node id")
        feed = next(t for t in texts[i + 1:] if t).strip()
        dev.back()
        dev.back()
        return feed.lstrip("@")
    # -------------------------------------------------------- 10 regression
    def regression(self):
        """0.1 scenario steps on the 0.2 build (same A and B, already onboarded and following)."""
        r = tp.Scenario(self.a, self.b, self.apk)
        r.name_a, r.name_b, r.marker = self.name_a, self.name_b, self.marker + "r"
        failed = []

        def go(fn):  # each step records its own PASS/FAIL; keep going so one miss doesn't hide the rest
            try:
                fn()
            except Exception as e:  # noqa: BLE001
                failed.append(f"{fn.__name__}: {e}")

        for fn in (r.a_posts, r.b_likes_replies, r.a_sees_activity, r.dms, r.rename):
            go(fn)
        if getattr(r, "new_name", None):
            self.name_b = r.new_name
        for fn in (r.restart, r.airplane):
            go(fn)
        # CLI peers, pub and block, with their own data and the pub on our port.
        if self.pub is not None:
            self.pub.stop()
            self.pub = None
        for node in (self.c, self.d):
            if node is not None:
                node.stop()
        self.c = self.d = None
        peers = os.path.join(self.workdir, "peers")
        subprocess.run(["rm", "-rf", peers])
        os.makedirs(peers)
        orig = tp.PubNode
        tp.PubNode = lambda d, port=PUB_PORT, **kw: orig(d, port=PUB_PORT, **kw)
        try:
            p = tp.PeerScenario(r, peers)
            for fn in (p.two_hops, p.via_pub, p.block):
                go(fn)
        finally:
            tp.PubNode = orig
        if failed:
            raise RuntimeError("; ".join(failed))

    # ---------------------------------------------------------- 9 update
    def serve_update(self, upd_dir, apk_file, tag="v0.2.1-test"):
        """Fake GitHub 'latest release' JSON + APK + SHA256SUMS on http://10.0.2.2:8765 (host loopback)."""
        import http.server
        import json
        import shutil
        import socketserver
        import threading
        www = os.path.join(upd_dir, "www")
        shutil.rmtree(www, ignore_errors=True)
        os.makedirs(www)
        name = "hop-0.2.1-test.apk"
        shutil.copy(apk_file, os.path.join(www, name))
        digest = hashlib.sha256(open(os.path.join(www, name), "rb").read()).hexdigest()
        open(os.path.join(www, "SHA256SUMS"), "w").write(f"{digest}  {name}\n")
        base = f"http://10.0.2.2:{UPDATE_PORT}"
        json.dump({
            "tag_name": tag, "name": "Hop 0.2.1 (test)", "body": "Test release served by the e2e driver.",
            "draft": False, "prerelease": False, "html_url": base + "/",
            "assets": [
                {"name": name, "size": os.path.getsize(os.path.join(www, name)), "browser_download_url": f"{base}/{name}"},
                {"name": "SHA256SUMS", "size": 100, "browser_download_url": f"{base}/SHA256SUMS"},
            ],
        }, open(os.path.join(www, "latest.json"), "w"))
        if getattr(self, "httpd", None) is None:
            handler = lambda *a, **kw: http.server.SimpleHTTPRequestHandler(*a, directory=www, **kw)
            socketserver.TCPServer.allow_reuse_address = True
            self.httpd = socketserver.TCPServer(("127.0.0.1", UPDATE_PORT), handler)
            threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        return digest

    def version_of(self, dev):
        out = dev.shell("dumpsys package social.hop | grep -E 'versionName|versionCode'")
        return " ".join(out.split())

    def run_update(self, dev):
        """Settings → About & support → Check for updates → Update; returns the update status/error texts seen."""
        dev.launch()
        tab(dev, "home")  # the app may resume on another tab (e.g. Me, after Settings)
        dev.wait(tag="compose-fab", timeout=60)
        self.open_settings(dev, "about")
        try:
            self.scroll_to(dev, tag="check-updates")
            dev.tap(tag="check-updates")
        except Exception:  # an update is already on offer: About shows Update instead
            self.scroll_to(dev, tag="update-now")
        dev.wait(tag="update-now", timeout=30)
        shot(dev, "28-a-update-offered")
        dev.tap(tag="update-now")
        seen = set()
        end = time.time() + 120
        while time.time() < end:
            root = dev.dump()
            pkgs = {n.get("package") for n in root.iter("node")}
            if any(p and "packageinstaller" in p for p in pkgs):
                return "installer", root
            err = [n.get("text") for n in root.iter("node") if n.get("resource-id", "").endswith("update-error")]
            if err:
                return "error:" + err[0], root
            for n in root.iter("node"):
                if n.get("resource-id", "").endswith("update-progress"):
                    seen.add(n.get("text"))
            time.sleep(0.5)
        raise TimeoutError(f"no installer and no error; progress seen {seen}")

    @step("9 in-app update: offered, downloaded, checksum + signer checked, installer; wrong key refused")
    def update(self, upd_dir):
        a = self.a
        a.adb("install", "-r", "-d", os.path.join(upd_dir, "hop-0.2.0-updatetest.apk"), timeout=300)
        a.shell("appops set social.hop REQUEST_INSTALL_PACKAGES allow", check=False)
        v0 = self.version_of(a)
        # 1. Wrongly signed APK (checksum matches, signer doesn't): refused, nothing installed.
        self.serve_update(upd_dir, os.path.join(upd_dir, "hop-0.2.1-test-wrongkey.apk"))
        what, _ = self.run_update(a)
        shot(a, "29-a-update-wrong-key-refused")
        assert what.startswith("error:") and "signed" in what, f"wrong key not refused: {what}"
        assert self.version_of(a) == v0
        wrong = what[len("error:"):]
        a.back()
        # 2. The real one: system installer prompt, then the new version runs.
        digest = self.serve_update(upd_dir, os.path.join(upd_dir, "hop-0.2.1-test.apk"))
        t0 = time.time()
        what, root = self.run_update(a)
        t_prompt = time.time() - t0
        shot(a, "30-a-update-installer-prompt")
        assert what == "installer", what
        btn = None
        for label in ("Update", "UPDATE", "Install", "INSTALL"):
            btn = a.find(text=label)
            if btn is not None:
                break
        assert btn is not None, "installer has no Update button"
        a.tap_xy(*a.center(btn))
        end = time.time() + 120
        while time.time() < end and "0.2.1-test" not in self.version_of(a):
            time.sleep(2)
        v1 = self.version_of(a)
        assert "0.2.1-test" in v1, v1
        time.sleep(3)
        a.launch()
        a.wait(tag="compose-fab", timeout=60)
        shot(a, "31-a-after-update")
        return (f"{v0} -> {v1}; wrong key: '{wrong}'; installer prompt {t_prompt:.1f}s after Update "
                f"(download + sha256 {digest[:12]}… + signer check)")


# Must match the updateTest build's feed (-Phop.updateFeed=http://10.0.2.2:<port>/latest.json).
UPDATE_PORT = int(os.environ.get("HOP_E2E_UPDATE_PORT", "8765"))

PHASES = ["onboarding", "avatar", "images", "folding", "notifications", "groups", "voice", "video", "regression", "update"]


def run_phase(s, name):
    fns = {
        "onboarding": [s.install, s.a_onboards, s.b_accepts, s.mutual],
        "avatar": [s.avatar],
        "images": [s.images_live, s.images_preview, s.viewer, s.images_via_pub],
        "images_pub": [s.images_via_pub],
        "folding": [s.folding],
        "notifications": [s.notifications],
        "groups": [s.groups],
        "voice": [getattr(s, "voice_call", None)],
        "video": [getattr(s, "video_call", None), getattr(s, "call_paths", None)],
        "regression": [s.regression],
        "update": [lambda: s.update(s.upd_dir)],
    }[name]
    for f in fns:
        if f is not None:
            f()


def dump_failure(devs, tagname):
    out = os.environ["HOP_E2E_SHOTS"]
    for d in devs:
        wake(d)
        try:
            d.screenshot(f"fail-{tagname}-{d.name}", out)
            with open(os.path.join(out, f"logcat-{tagname}-{d.name}.txt"), "w") as f:
                f.write(d.logcat("hop:V HopCall:V AndroidRuntime:E *:S"))
        except Exception:
            pass


def main():
    global SHOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", default=os.path.join(ROOT, "android/app/build/outputs/apk/release/app-release.apk"))
    ap.add_argument("--a", default="emulator-5560")
    ap.add_argument("--b", default="emulator-5562")
    ap.add_argument("--shots", default=None)
    ap.add_argument("--only", default=",".join(PHASES))
    ap.add_argument("--workdir", default="/tmp/hop-e2e-v02")
    ap.add_argument("--keep-going", action="store_true")
    ap.add_argument("--update-dir", default=None, help="dir with hop-0.2.0-updatetest.apk, hop-0.2.1-test.apk, hop-0.2.1-test-wrongkey.apk")
    args = ap.parse_args()
    SHOTS = args.shots
    tp.SHOTS = args.shots
    os.environ.setdefault("HOP_E2E_SHOTS", os.path.join(args.workdir, "shots"))
    os.makedirs(args.workdir, exist_ok=True)
    for sub in ("c", "d", "e", "pub"):
        subprocess.run(["rm", "-rf", os.path.join(args.workdir, sub), os.path.join(args.workdir, sub + ".log")])
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
        wake(d)
    if args.only.split(",")[0] == "onboarding":
        subprocess.run(["rm", "-f", os.path.join(args.workdir, "state.json")])
    s = V02(a, b, args.apk, args.workdir)
    s.upd_dir = args.update_dir
    t0 = time.time()
    ok = True
    try:
        for ph in args.only.split(","):
            try:
                run_phase(s, ph)
                s.save()
            except Exception:
                traceback.print_exc()
                dump_failure((a, b), ph)
                ok = False
                if not args.keep_going or ph == "onboarding":
                    break
    finally:
        for node in (s.c, s.d):
            if node is not None:
                try:
                    node.stop()
                except Exception:
                    pass
        for p in tp.PROCS:
            if p.poll() is None:
                p.kill()
    print("\n==== summary ====")
    for name, res, dt, note in RESULTS:
        print(f"{res}  {dt:6.1f}s  {name}  {note}")
    print(f"total {time.time() - t0:.0f}s")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
