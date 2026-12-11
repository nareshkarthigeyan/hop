#!/usr/bin/env python3
"""End-to-end test of the Hop release APK on two emulators, driven through the UI.

  A (emulator-5554) and B (emulator-5556) reach each other through iroh's
  public relays and discovery, exactly like two phones on different networks.

Usage:
  scripts/e2e/two_phones.py --apk android/app/build/outputs/apk/release/app-release.apk \
      [--shots brand/screenshots/e2e] [--peers]   # --peers adds the CLI/pub phase

Each step prints PASS/FAIL with its duration; the process exits non-zero on the
first failure (after saving a screenshot of both devices).
"""
import argparse
import os
import subprocess
import sys
import threading
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
from hopui import Device  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
RESULTS = []
PROCS = []  # every CLI / pub process we start, killed on exit
SHOTS = None


def step(name):
    def deco(fn):
        def run(*a, **kw):
            t0 = time.time()
            print(f"--> {name}", flush=True)
            try:
                out = fn(*a, **kw)
            except Exception as e:
                dt = time.time() - t0
                RESULTS.append((name, "FAIL", dt, str(e)))
                print(f"FAIL {name} ({dt:.1f}s): {e}", flush=True)
                raise
            dt = time.time() - t0
            RESULTS.append((name, "PASS", dt, out if isinstance(out, str) else ""))
            print(f"PASS {name} ({dt:.1f}s) {out if isinstance(out, str) else ''}", flush=True)
            return out
        return run
    return deco


def shot(dev, name):
    if SHOTS:
        dev.screenshot(name, SHOTS)


# --------------------------------------------------------------------- helpers

def wait_text(dev, contains, timeout=60, refresh=None, every=8):
    """Waits for text on screen; optionally calls `refresh()` every `every` s."""
    end = time.time() + timeout
    last = time.time()
    while time.time() < end:
        if dev.find(contains=contains) is not None:
            return
        if refresh and time.time() - last > every:
            refresh()
            last = time.time()
        time.sleep(1)
    dev.screenshot(f"timeout-{dev.name}-{int(time.time())}")
    raise TimeoutError(f"{dev.name}: '{contains}' did not appear within {timeout}s")


def wait_any_text(dev, options, timeout=60, refresh=None, every=8):
    """Like wait_text, but any of `options` will do. Returns the one that appeared."""
    end = time.time() + timeout
    last = time.time()
    while time.time() < end:
        for o in options:
            if dev.find(contains=o) is not None:
                return o
        if refresh and time.time() - last > every:
            refresh()
            last = time.time()
        time.sleep(1)
    dev.screenshot(f"timeout-{dev.name}-{int(time.time())}")
    raise TimeoutError(f"{dev.name}: none of {options} appeared within {timeout}s")


def post_id_with_text(dev, text):
    root = dev.dump()
    for n in root.iter("node"):
        rid = n.get("resource-id", "")
        if rid.startswith("post-"):
            if any(text in (c.get("text") or "") for c in n.iter("node")):
                return rid[len("post-"):]
    return None


def tab(dev, name):
    # Pushed screens (profile, thread, chat) hide the tab bar: back out first.
    for _ in range(5):
        if dev.find(tag=f"tab-{name}") is not None:
            break
        dev.back()
    dev.tap(tag=f"tab-{name}")


def finish_onboarding(dev, shot=None):
    """After the friend step: allow notifications (and the system dialog), skip the battery
    prompt and Continue in Jam, then the guidelines card. Each permission step only shows
    while still needed."""
    for _ in range(5):
        root = dev.dump()
        if dev.find_all(root, tag="perm-notifications"):
            dev.tap(tag="perm-allow")
            # Android's own dialog (API 33+).
            try:
                dev.tap(tag="permission_allow_button", timeout=10)
            except TimeoutError:
                pass
        elif dev.find_all(root, tag="perm-battery") or dev.find_all(root, tag="perm-jam"):
            dev.tap(tag="perm-not-now")
        elif dev.find_all(root, tag="guidelines-done"):
            if shot:
                shot(dev, f"00-{dev.name.lower()}-guidelines")
            dev.tap(tag="guidelines-done")
            break
        else:
            time.sleep(1)
    dev.wait(tag="compose-fab", timeout=60)
    # The Home starter checklist would push posts down the screen: close it, as a person might.
    try:
        dev.wait(tag="starter-card", timeout=8)
    except TimeoutError:
        return
    if shot:
        shot(dev, f"00-{dev.name.lower()}-starter")
    dev.tap(tag="starter-dismiss")


def onboard(dev, accept_code=None, invite_instead=False, shot=None):
    """Onboarding: welcome → theme → consent → name and photo → first friend → permissions → guidelines.

    With invite_instead, "Show my code" is opened and the code is kept in dev.invite_code.
    Returns the generated name."""
    dev.launch()
    dev.tap(tag="create-identity", timeout=60)
    dev.pass_theme()
    dev.agree_consent()
    name = dev.wait(tag="reveal-name", timeout=30).get("text").strip()
    dev.tap(tag="onboard-profile-continue")
    dev.wait(tag="skip-invite", timeout=30)
    dev.invite_code = None
    if accept_code:
        dev.tap(tag="friend-paste")
        dev.type_into("invite-input", accept_code)
        dev.key("KEYCODE_BACK")  # hide the keyboard
        dev.tap(tag="invite-connect")
        dev.wait(tag="friend-made-title", timeout=60)
        if shot:
            shot(dev, f"00-{dev.name.lower()}-friend-made")
        dev.tap(tag="friend-made-continue")
    elif invite_instead:
        dev.tap(tag="friend-show-code")
        dev.invite_code = dev.wait(tag="invite-code", timeout=60).get("text")
        if shot:
            shot(dev, f"00-{dev.name.lower()}-my-code")
        dev.tap(tag="skip-invite")
    else:
        dev.tap(tag="skip-invite")
    finish_onboarding(dev, shot)
    return name


def open_profile_from_following(dev, name):
    tab(dev, "me")
    dev.tap(contains="friend")  # "1 friend" opens the friends list (0.6)
    dev.tap(contains=name, timeout=30)
    dev.wait(tag="message-button", timeout=30)


# ----------------------------------------------------------------------- steps

class Scenario:
    def __init__(self, a, b, apk):
        self.a, self.b, self.apk = a, b, apk
        self.code = None
        self.name_a = self.name_b = None
        self.marker = str(int(time.time()))[-5:]

    @step("install release APK on both emulators")
    def install(self):
        for d in (self.a, self.b):
            d.uninstall()
            d.install(self.apk)
            d.airplane(False)
            d.logcat_clear()
        return os.path.basename(self.apk)

    @step("A onboards and creates an invite")
    def a_onboards(self):
        self.name_a = onboard(self.a, invite_instead=True)
        code = self.a.invite_code or ""
        assert code.startswith("hop1."), code
        self.code = code
        shot(self.a, "01-a-invite")
        return f"{self.name_a}, invite {len(code)} chars"

    @step("B onboards and accepts the invite (pasted code) with no network, then goes online")
    def b_accepts(self):
        # A brand-new friend with no signal: onboarding and accepting must still work,
        # and the app should say it's offline; the handshake completes once online.
        self.b.airplane(True)
        time.sleep(2)
        self.name_b = onboard(self.b, accept_code=self.code)
        self.b.wait(tag="reach-offline", timeout=60)
        shot(self.b, "02-b-offline-after-accept")
        self.b.airplane(False)
        return self.name_b

    @step("both see each other in follow lists")
    def mutual_follow(self):
        for me, other in ((self.a, self.name_b), (self.b, self.name_a)):
            def refresh(me=me):
                tab(me, "home")
                tab(me, "me")
            if me.find(tag="tab-me") is None:
                me.back()  # leave the invite screen
            tab(me, "me")
            # 0.6: an invite makes you friends (mutual follows): "1 friend".
            wait_text(me, "1 friend", timeout=90, refresh=refresh)
            me.tap(contains="1 friend")
            wait_text(me, other, timeout=30)
            me.back()
        shot(self.a, "03-a-profile-follows")

    @step("A posts; B's Home shows it live")
    def a_posts(self):
        tab(self.b, "home")
        tab(self.a, "home")
        self.post_text = f"Hello from A over Hop {self.marker}"
        self.a.tap(tag="compose-fab")
        self.a.tap(tag="compose-field")
        self.a.type(self.post_text)
        self.a.tap(tag="send-post")
        t0 = time.time()
        wait_text(self.b, self.post_text, timeout=90)  # no manual refresh: live push
        dt = time.time() - t0
        shot(self.b, "04-b-home-live-post")
        return f"arrived in {dt:.1f}s"

    @step("B likes and replies")
    def b_likes_replies(self):
        pid = post_id_with_text(self.b, self.post_text)
        assert pid, "post row not found on B"
        self.b.tap(tag=f"like-{pid}")
        self.reply_text = f"Reply from B {self.marker}"
        self.b.tap(tag=f"reply-{pid}")
        self.b.tap(tag="compose-field")
        self.b.type(self.reply_text)
        self.b.tap(tag="send-post")
        self.b.wait(tag="compose-fab", timeout=30)
        self.pid = pid

    @step("A sees the like and reply notifications and the reply in the thread")
    def a_sees_activity(self):
        t0 = time.time()
        tab(self.a, "notifications")
        wait_text(self.a, "liked", timeout=90, refresh=lambda: (tab(self.a, "home"), tab(self.a, "notifications")))
        wait_text(self.a, self.reply_text, timeout=60, refresh=lambda: (tab(self.a, "home"), tab(self.a, "notifications")))
        shot(self.a, "05-a-notifications")
        tab(self.a, "home")
        self.a.tap(contains=self.post_text)
        wait_text(self.a, self.reply_text, timeout=30)
        shot(self.a, "06-a-thread")
        self.a.back()
        return f"{time.time() - t0:.1f}s"

    @step("A and B message each other")
    def dms(self):
        open_profile_from_following(self.a, self.name_b)
        self.a.tap(tag="message-button")
        dm1 = f"Hi B, private hello {self.marker}"
        self.a.tap(tag="chat-field")
        self.a.type(dm1)
        self.a.tap(tag="chat-send")
        t0 = time.time()
        tab(self.b, "messages")
        wait_text(self.b, dm1, timeout=90, refresh=lambda: (tab(self.b, "home"), tab(self.b, "messages")))
        t_ab = time.time() - t0
        self.b.tap(contains=dm1)
        self.b.wait(tag="chat-field", timeout=30)
        dm2 = f"Hi A, got it {self.marker}"
        self.b.tap(tag="chat-field")
        self.b.type(dm2)
        self.b.tap(tag="chat-send")
        t0 = time.time()
        wait_text(self.a, dm2, timeout=90)
        t_ba = time.time() - t0
        shot(self.a, "07-a-chat")
        shot(self.b, "08-b-chat")
        self.a.back()
        self.b.back()
        return f"A->B {t_ab:.1f}s, B->A {t_ba:.1f}s"

    @step("profile pages show the right counts")
    def counts(self):
        open_profile_from_following(self.a, self.name_b)
        wait_text(self.a, "1 friend", timeout=30)
        shot(self.a, "09-a-sees-b-profile")
        tab(self.a, "me")
        wait_text(self.a, self.post_text, timeout=30)
        shot(self.a, "10-a-own-profile")

    @step("B edits display name; A sees it")
    def rename(self):
        self.new_name = f"Bee {self.marker}"
        tab(self.b, "me")
        self.b.tap(tag="edit-profile")
        self.b.tap(tag="name-field")
        self.b.type(self.new_name)
        self.b.tap(tag="save-profile")
        t0 = time.time()
        tab(self.a, "home")
        # 0.2 folds replies after a few seconds; the folded summary carries only the first name
        # ("Bee replied"), which can only appear once the rename has arrived.
        seen = wait_any_text(self.a, [self.new_name, f"{self.new_name.split()[0]} replied"], timeout=90,
                             refresh=lambda: (tab(self.a, "notifications"), tab(self.a, "home")))
        shot(self.a, "11-a-sees-new-name")
        return f"{time.time() - t0:.1f}s ('{seen}')"

    @step("force-stop A, B posts meanwhile, A restarts: data persists and sync resumes")
    def restart(self):
        self.a.force_stop()
        text = f"Posted while A was stopped {self.marker}"
        tab(self.b, "home")
        self.b.tap(tag="compose-fab")
        self.b.tap(tag="compose-field")
        self.b.type(text)
        self.b.tap(tag="send-post")
        time.sleep(2)
        t0 = time.time()
        self.a.launch()
        self.a.wait(tag="compose-fab", timeout=60)
        wait_text(self.a, self.post_text, timeout=30)  # persisted
        wait_text(self.a, text, timeout=120, refresh=lambda: None)
        shot(self.a, "12-a-after-restart")
        return f"resynced {time.time() - t0:.1f}s after relaunch"

    @step("airplane mode on B: offline banner, queued post goes out on recovery")
    def airplane(self):
        self.b.airplane(True)
        text = f"Written in airplane mode {self.marker}"
        tab(self.b, "home")
        self.b.tap(tag="compose-fab")
        self.b.tap(tag="compose-field")
        self.b.type(text)
        self.b.tap(tag="send-post")
        self.b.wait(tag="compose-fab", timeout=30)
        self.b.wait(tag="reach-offline", timeout=60)
        shot(self.b, "13-b-offline-banner")
        banner = "offline banner shown"
        self.b.airplane(False)
        t0 = time.time()
        wait_text(self.a, text, timeout=180)
        return f"{banner}; delivered {time.time() - t0:.1f}s after reconnect"


# ------------------------------------------------------------------- CLI peers

class CliNode:
    """A `hop run --control` process on the Mac."""

    def __init__(self, name, data_dir, extra=()):
        self.name = name
        self.lines = []
        self.cond = threading.Condition()
        hop = os.path.join(ROOT, "target", "debug", "hop")
        self.p = subprocess.Popen(
            [hop, "--data-dir", data_dir, *extra, "run", "--control", "--every", "30"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1,
        )
        PROCS.append(self.p)
        threading.Thread(target=self._read, daemon=True).start()
        self.feed = self.expect("running as ", 30).split("running as ")[1].split()[0]

    def _read(self):
        for line in self.p.stdout:
            with self.cond:
                self.lines.append(line.rstrip("\n"))
                self.cond.notify_all()

    def expect(self, prefix, timeout=30, start=0):
        end = time.time() + timeout
        with self.cond:
            while True:
                for l in self.lines[start:]:
                    if l.startswith(prefix):
                        return l
                left = end - time.time()
                if left <= 0:
                    raise TimeoutError(f"{self.name}: no '{prefix}' in {timeout}s; last: {self.lines[-5:]}")
                self.cond.wait(left)

    def cmd(self, line, expect=None, timeout=60):
        with self.cond:
            start = len(self.lines)
        self.p.stdin.write(line + "\n")
        self.p.stdin.flush()
        if expect:
            return self.expect(expect, timeout, start)

    def query(self, line, end_marker, timeout=30):
        with self.cond:
            start = len(self.lines)
        self.cmd(line)
        self.expect(end_marker, timeout, start)
        with self.cond:
            out = self.lines[start:]
        return out[: next(i for i, l in enumerate(out) if l.startswith(end_marker))]

    def stop(self):
        try:
            self.cmd("quit")
            self.p.wait(timeout=15)
        except Exception:
            self.p.kill()


class PubNode:
    def __init__(self, data_dir, port=7788, status_every=15):
        pub = os.path.join(ROOT, "target", "debug", "hop-pub")
        self.log = open(os.path.join(data_dir + ".log"), "w")
        os.makedirs(data_dir, exist_ok=True)
        self.p = subprocess.Popen(
            [pub, "--data-dir", data_dir, "--listen", f"0.0.0.0:{port}", "--name", "E2E pub", "--status-every", str(status_every)],
            stdout=subprocess.PIPE, stderr=self.log, text=True, bufsize=1,
        )
        PROCS.append(self.p)
        self.invite = None
        end = time.time() + 60
        while time.time() < end:
            line = self.p.stdout.readline()
            self.log.write(line)
            if line.strip().startswith("hop1."):
                self.invite = line.strip()
                break
        if not self.invite:
            self.log.flush()
            tail = open(data_dir + ".log").read().strip().splitlines()[-3:]
            raise RuntimeError(f"hop-pub printed no invite: {' | '.join(tail)}")

        def drain():  # hop-pub logs (status lines with messages=…) go to stdout; keep them
            for line in self.p.stdout:
                self.log.write(line)
                self.log.flush()
        threading.Thread(target=drain, daemon=True).start()

    def stop(self):
        self.p.terminate()
        try:
            self.p.wait(timeout=15)
        except Exception:
            self.p.kill()


def network_has(dev, text):
    """Whether a post from the network (friends of friends) is on the phone: Home is friends only since
    #97, so search for it in Discover. Types the first half and looks for the whole text in the results."""
    tab(dev, "discover")
    if dev.find(tag="search-field") is None:
        dev.tap(tag="discover-search")  # #97: search opens from the header
    dev.tap(tag="search-field")
    dev.clear_field()
    dev.type(text[: max(4, len(text) // 2)])
    time.sleep(1.5)  # the search is debounced
    return dev.find(contains=text) is not None


class PeerScenario:
    def __init__(self, s, workdir):
        self.s = s
        self.a, self.b = s.a, s.b
        self.workdir = workdir

    def accept_on(self, dev, code):
        tab(dev, "home")
        dev.tap(desc="Invite a friend")
        dev.type_into("invite-input", code)
        dev.key("KEYCODE_BACK")
        dev.tap(tag="invite-connect")
        dev.wait(tag="follow-button", timeout=60)  # lands on the inviter's profile

    @step("CLI peers: C (followed by B) shows in A's Network; D (3 hops) never does")
    def two_hops(self):
        self.c = CliNode("C", os.path.join(self.workdir, "c"))
        self.d = CliNode("D", os.path.join(self.workdir, "d"))
        self.c.cmd("name Cli Carol", "ok name")
        self.d.cmd("name Cli Dave", "ok name")
        self.c.cmd(f"follow {self.d.feed}", "ok follow")
        self.d.cmd(f"post Dave is three hops from A {self.s.marker}", "posted")
        code_c = self.c.cmd("invite", "invite ").split(" ", 1)[1]
        self.accept_on(self.b, code_c)
        self.c_post = f"Carol from the CLI {self.s.marker}"
        self.c.cmd(f"post {self.c_post}", "posted")
        t0 = time.time()
        end = time.time() + 120
        while not network_has(self.a, self.c_post):
            if time.time() > end:
                raise TimeoutError("C's post never reached A's Network tab")
            time.sleep(4)
        dt = time.time() - t0
        shot(self.a, "14-a-network-tab")
        # B (2 hops from D) holds D's post; A (3 hops) must not.
        end = time.time() + 60
        while not network_has(self.b, "Dave is three hops"):
            if time.time() > end:
                raise TimeoutError("D's post never reached B's Network tab (sanity)")
            time.sleep(4)
        time.sleep(10)
        assert not network_has(self.a, "Dave is three hops"), "D's post leaked to A (3 hops)"
        tab(self.a, "home")
        return f"C on A's Network after {dt:.1f}s; D absent on A, present on B"

    @step("pub: C's post made while A and B are offline reaches A via the pub")
    def via_pub(self):
        self.pub = PubNode(os.path.join(self.workdir, "pub"))
        self.c.cmd(f"accept {self.pub.invite}", "accepted", timeout=60)
        self.accept_on(self.a, self.pub.invite)
        time.sleep(15)  # let the pub replicate A's set
        self.b.force_stop()
        self.a.airplane(True)
        time.sleep(3)
        text = f"Carol while you slept {self.s.marker}"
        self.c.cmd(f"post {text}", "posted")
        time.sleep(15)  # pub picks it up live
        self.c.stop()
        self.a.airplane(False)
        t0 = time.time()
        end = time.time() + 180
        while not network_has(self.a, text):
            if time.time() > end:
                raise TimeoutError("C's post did not arrive via the pub")
            time.sleep(5)
        shot(self.a, "15-a-via-pub")
        self.b.launch()
        return f"arrived {time.time() - t0:.1f}s after A came back (B stopped, C gone)"

    @step("block: A blocks C; C's posts disappear and stop arriving")
    def block(self):
        self.c = CliNode("C", os.path.join(self.workdir, "c"))
        assert network_has(self.a, self.c_post), "C's post is in A's search"
        self.a.tap(desc="Cli Carol", timeout=30)  # the avatar opens the profile
        self.a.tap(desc="More")
        self.a.tap(contains="Block")
        confirm = self.a.find(text="Block")
        if confirm is not None:
            self.a.tap_xy(*self.a.center(confirm))
        time.sleep(3)
        after = f"Carol after the block {self.s.marker}"
        self.c.cmd(f"post {after}", "posted")
        time.sleep(30)
        self.a.back()
        assert not network_has(self.a, self.c_post), "blocked feed still shown"
        assert not network_has(self.a, after), "blocked feed still replicating"
        shot(self.a, "16-a-after-block")
        self.c.stop()
        self.d.stop()
        self.pub.stop()


def main():
    global SHOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", default=os.path.join(ROOT, "android/app/build/outputs/apk/release/app-release.apk"))
    ap.add_argument("--a", default="emulator-5554")
    ap.add_argument("--b", default="emulator-5556")
    ap.add_argument("--shots", default=None)
    ap.add_argument("--peers", action="store_true", help="also run the CLI peer / pub / block phase")
    ap.add_argument("--workdir", default="/tmp/hop-e2e")
    args = ap.parse_args()
    SHOTS = args.shots
    os.environ.setdefault("HOP_E2E_SHOTS", os.path.join(args.workdir, "shots"))
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
    s = Scenario(a, b, args.apk)
    t0 = time.time()
    try:
        s.install()
        s.a_onboards()
        s.b_accepts()
        s.mutual_follow()
        s.a_posts()
        s.b_likes_replies()
        s.a_sees_activity()
        s.dms()
        s.counts()
        s.rename()
        s.restart()
        s.airplane()
        if args.peers:
            subprocess.run(["rm", "-rf", args.workdir + "/c", args.workdir + "/d", args.workdir + "/pub"])
            p = PeerScenario(s, args.workdir)
            p.two_hops()
            p.via_pub()
            p.block()
        ok = True
    except Exception:
        traceback.print_exc()
        for d in (a, b):
            try:
                d.screenshot(f"fail-{d.name}")
                with open(os.path.join(os.environ["HOP_E2E_SHOTS"], f"logcat-{d.name}.txt"), "w") as f:
                    f.write(d.logcat())
            except Exception:
                pass
        ok = False
    finally:
        for p in PROCS:
            if p.poll() is None:
                p.kill()
    print("\n==== summary ====")
    for name, res, dt, note in RESULTS:
        print(f"{res}  {dt:6.1f}s  {name}  {note}")
    print(f"total {time.time() - t0:.0f}s")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
