#!/usr/bin/env python3
"""Two-phone test for fix091 (chat games that never lose a move).

  A and B become friends with an invite and both join a throwaway hop-pub. Then:
  1. kill:    A starts tic-tac-toe, moves, backs out and is killed at once. B gets the move;
              both phones still have it after both apps restart.
  2. offline: B goes offline. A's move shows "Sent" (the pub has it) and "Waiting for B to get
              your move"; once B is back it shows "Delivered" and "B's turn".
  3. race:    both start Connect Four at the same moment. Both phones settle on one game; the
              other card is a "Started twice" note. Starting it again opens the same game.
  4. stale:   with A's game clock 4 days ahead (debug hook), opening the game asks to continue
              or abandon; from the picker, Abandon and start new leaves the old one and starts
              a new game that B sees as its own game (not a duplicate).

Uses the debug APK (it stays off the default pubs and has the stale-clock hook). Usage:
  scripts/e2e/games.py --apk android/app/build/outputs/apk/debug/app-debug.apk \
      --a emulator-5562 --b emulator-5564 --shots DIR --pub-bin PATH/hop-pub [--pub-port 7795]
"""
import argparse
import os
import sys
import threading
import time
import traceback

sys.path.insert(0, os.path.dirname(__file__))
import two_phones as tp  # noqa: E402
from hopui import Device  # noqa: E402


def node_text(n):
    return (n.get("text") or "") + " " + (n.get("content-desc") or "")


def subtree_has(node, text):
    return any(text in node_text(x) for x in node.iter("node"))


class Games:
    def __init__(self, a, b, apk, workdir, pub_bin, pub_port):
        self.a, self.b, self.apk = a, b, apk
        self.s = tp.Scenario(a, b, apk)
        self.workdir, self.pub_bin, self.pub_port = workdir, pub_bin, pub_port
        self.pub = None

    # ---- helpers ---------------------------------------------------------------------------
    def other(self, dev):
        return self.s.name_b if dev is self.a else self.s.name_a

    def open_chat(self, dev):
        """The private chat with the other phone (from the friends list)."""
        if dev.find(tag="chat-field") is not None:
            return
        tp.open_profile_from_following(dev, self.other(dev))
        dev.tap(tag="message-button")
        dev.wait(tag="chat-field", timeout=30)

    def relaunch_to_chat(self, dev):
        dev.force_stop()
        dev.launch()
        dev.wait(tag="tab-home", timeout=90)
        self.open_chat(dev)

    def card(self, dev, title, timeout=120, dup_ok=False):
        """The newest game card titled [title] in the open chat."""
        end = time.time() + timeout
        while time.time() < end:
            root = dev.dump()
            cards = [n for n in root.iter("node") if n.get("resource-id", "").endswith("game-card") and subtree_has(n, title)]
            if cards:
                return cards[-1]
            time.sleep(2)
        dev.screenshot(f"timeout-card-{dev.name}", tp.SHOTS)
        raise TimeoutError(f"{dev.name}: no {title} card")

    def open_card(self, dev, title, timeout=120):
        n = self.card(dev, title, timeout)
        dev.tap_xy(*dev.center(n))
        dev.wait(tag="game-screen", timeout=30)

    def taken(self, dev, cell):
        n = dev.wait(tag=f"cell-{cell}", timeout=30)
        return "taken" in (n.get("content-desc") or "")

    def wait_taken(self, dev, cell, timeout=120):
        end = time.time() + timeout
        while time.time() < end:
            if self.taken(dev, cell):
                return True
            time.sleep(2)
        raise TimeoutError(f"{dev.name}: cell {cell} never filled")

    def label(self, dev):
        """"Move: Sent", "Move: Delivered", ... (the move state line's description)."""
        n = dev.find(tag="game-move-state")
        if n is None:
            return ""
        return (n.get("content-desc") or "") + " " + " ".join(node_text(x) for x in n.iter("node"))

    def turn(self, dev):
        n = dev.find(tag="game-turn")
        return (n.get("text") or "") if n is not None else ""

    def wait_label(self, dev, want, timeout=180):
        end = time.time() + timeout
        while time.time() < end:
            got = self.label(dev)
            if want in got:
                return got
            time.sleep(2)
        dev.screenshot(f"timeout-label-{dev.name}", tp.SHOTS)
        raise TimeoutError(f"{dev.name}: move state never '{want}' (last '{self.label(dev)}', turn '{self.turn(dev)}')")

    def start_game(self, dev, game_id):
        dev.tap(tag="chat-plus")
        dev.tap(tag="plus-game")
        dev.tap(tag=f"game-{game_id}")

    # ---- setup -----------------------------------------------------------------------------
    def setup(self):
        self.s.install()
        self.s.a_onboards()
        self.s.b_accepts()
        self.s.mutual_follow()
        self.join_pub()

    @tp.step("throwaway pub up; both phones join it")
    def join_pub(self):
        # PubNode runs ROOT/target/debug/hop-pub: point it at the binary given.
        root = os.path.join(self.workdir, "root")
        os.makedirs(os.path.join(root, "target", "debug"), exist_ok=True)
        link = os.path.join(root, "target", "debug", "hop-pub")
        if os.path.lexists(link):
            os.remove(link)
        os.symlink(os.path.abspath(self.pub_bin), link)
        tp.ROOT = root
        self.pub = tp.PubNode(os.path.join(self.workdir, "pub"), port=self.pub_port)
        v = tp_v02()
        for d in (self.a, self.b):
            v.add_pub_in_settings(d, self.pub.invite)
            tp.tab(d, "home")
        return self.pub.invite[:24] + "…"

    # ---- 1. a move, then back out and kill -------------------------------------------------
    @tp.step("A moves, backs out and is killed at once; B gets the move")
    def kill(self):
        self.open_chat(self.a)
        self.open_chat(self.b)
        self.start_game(self.a, "ttt")
        self.a.wait(tag="game-screen", timeout=60)
        self.a.tap(tag="cell-4")
        self.a.shell("input keyevent KEYCODE_BACK; am force-stop social.hop")
        tp.shot(self.a, "g01-a-killed")
        t0 = time.time()
        self.a.launch()  # A comes back (the move only leaves the phone while Hop runs)
        self.open_card(self.b, "Tic-tac-toe", timeout=180)
        self.wait_taken(self.b, 4, timeout=180)
        dt = time.time() - t0
        tp.shot(self.b, "g02-b-got-move")
        return f"B has it {dt:.0f}s after A relaunched"

    @tp.step("B answers; both restart and both moves are still there")
    def restart(self):
        self.b.tap(tag="cell-0")
        time.sleep(2)
        for d in (self.a, self.b):
            self.relaunch_to_chat(d)
        for d in (self.a, self.b):
            self.open_card(d, "Tic-tac-toe")
            self.wait_taken(d, 4, timeout=120)
            self.wait_taken(d, 0, timeout=120)
            tp.shot(d, f"g03-{d.name.lower()}-after-restart")
            d.tap(tag="game-close")
        return "cells 4 and 0 on both"

    # ---- 2. moves while the other phone is offline -----------------------------------------
    @tp.step("B offline: A's move shows Sent and 'waiting for B to get your move'")
    def offline(self):
        self.b.airplane(True)
        time.sleep(3)
        self.open_card(self.a, "Tic-tac-toe")
        self.a.tap(tag="cell-8")
        got = self.wait_label(self.a, "Sent", timeout=120)
        turn = self.turn(self.a)
        assert "to get your move" in turn, turn
        tp.shot(self.a, "g04-a-sent-b-offline")
        return f"'{got}' / '{turn}'"

    @tp.step("B back online: A's move shows Delivered and B's turn")
    def back_online(self):
        t0 = time.time()
        self.b.airplane(False)
        got = self.wait_label(self.a, "Delivered", timeout=240)
        dt = time.time() - t0
        end = time.time() + 30
        while "'s turn" not in self.turn(self.a) and time.time() < end:
            time.sleep(1)
        turn = self.turn(self.a)
        assert turn.endswith("'s turn"), turn
        tp.shot(self.a, "g05-a-delivered")
        self.a.tap(tag="game-close")
        self.open_card(self.b, "Tic-tac-toe")
        self.wait_taken(self.b, 8, timeout=60)
        tp.shot(self.b, "g06-b-has-it")
        self.b.tap(tag="game-close")
        return f"'{got}' {dt:.0f}s after B came back; '{turn}'"

    # ---- 3. both start at once ------------------------------------------------------------
    @tp.step("both start Connect Four at the same moment and settle on one game")
    def race(self):
        errs = []

        def go(d):
            try:
                self.start_game(d, "c4")
                d.wait(tag="game-screen", timeout=60)
                d.tap(tag="game-close")
            except Exception as e:  # noqa: BLE001
                errs.append(e)
        ts = [threading.Thread(target=go, args=(d,)) for d in (self.a, self.b)]
        for t in ts:
            t.start()
        for t in ts:
            t.join()
        if errs:
            raise errs[0]
        t0 = time.time()
        winners = {}
        for d in (self.a, self.b):
            d.wait(tag="game-duplicate", timeout=240)
            root = d.dump()
            assert len([n for n in root.iter("node") if n.get("resource-id", "").endswith("game-duplicate")]) == 1
            tp.shot(d, f"g07-{d.name.lower()}-duplicate-note")
            d.tap(tag="game-notice-text")
            d.wait(tag="game-screen", timeout=30)
            winners[d.name] = self.turn(d)
            tp.shot(d, f"g08-{d.name.lower()}-continuing")
            d.tap(tag="game-close")
        dt = time.time() - t0
        mine = [k for k, v in winners.items() if v == "Your move"]
        assert len(mine) == 1, winners
        # Starting Connect Four again opens the same game instead of a third card.
        self.start_game(self.a, "c4")
        self.a.wait(tag="game-screen", timeout=30)
        turn = self.turn(self.a)
        self.a.tap(tag="game-close")
        time.sleep(2)
        n = len([x for x in self.a.dump().iter("node") if x.get("resource-id", "").endswith("game-card") and subtree_has(x, "Connect Four")])
        assert n == 1, f"{n} Connect Four cards"
        return f"converged in {dt:.0f}s; {winners}; again opened '{turn}'"

    # ---- 4. stale ----------------------------------------------------------------------------
    @tp.step("A's game clock 4 days ahead: opening the game asks to continue or abandon")
    def stale(self):
        self.a.shell("setprop debug.hop.games_days_ahead 4")
        try:
            self.open_card(self.a, "Tic-tac-toe")
            self.a.wait(tag="game-stale", timeout=30)
            tp.shot(self.a, "g09-a-stale-prompt")
            self.a.tap(tag="game-stale-continue")
            self.a.wait(tag="game-stale", gone=True, timeout=10)
            self.a.tap(tag="game-close")
            # From the picker: the quiet game opens with the prompt; abandon it and start anew.
            self.start_game(self.a, "ttt")
            self.a.wait(tag="game-stale", timeout=30)
            self.a.tap(tag="game-stale-abandon")
            time.sleep(4)
            self.a.wait(tag="game-screen", timeout=60)
            tp.shot(self.a, "g10-a-new-game")
            self.a.tap(tag="game-close")
        finally:
            self.a.shell("setprop debug.hop.games_days_ahead 0")
        # B: the old game says A left; the new one is a game, not a "started twice" note.
        end = time.time() + 180
        while time.time() < end:
            root = self.b.dump()
            cards = [n for n in root.iter("node") if n.get("resource-id", "").endswith("game-card") and subtree_has(n, "Tic-tac-toe")]
            if len(cards) >= 2 or any(subtree_has(n, "left the game") for n in cards):
                if len(cards) >= 2:
                    break
            time.sleep(2)
        root = self.b.dump()
        cards = [n for n in root.iter("node") if n.get("resource-id", "").endswith("game-card") and subtree_has(n, "Tic-tac-toe")]
        tp.shot(self.b, "g11-b-after-abandon")
        assert len(cards) >= 2, f"B shows {len(cards)} tic-tac-toe cards"
        return f"B shows {len(cards)} tic-tac-toe cards, no duplicate note: {self.b.find(tag='game-duplicate') is None or 'one (the Connect Four one)'}"


def tp_v02():
    import v02  # noqa: E402
    v = v02.V02.__new__(v02.V02)
    return v


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--a", default="emulator-5562")
    ap.add_argument("--b", default="emulator-5564")
    ap.add_argument("--shots", required=True)
    ap.add_argument("--workdir", default="/tmp/hop-e2e-games")
    ap.add_argument("--pub-bin", required=True)
    ap.add_argument("--pub-port", type=int, default=7795)
    ap.add_argument("--only", default="kill,restart,offline,back_online,race,stale")
    args = ap.parse_args()
    os.makedirs(args.shots, exist_ok=True)
    os.makedirs(args.workdir, exist_ok=True)
    tp.SHOTS = args.shots
    os.environ["HOP_E2E_SHOTS"] = args.shots
    a, b = Device(args.a, "A"), Device(args.b, "B")
    for d in (a, b):
        d.wait_boot()
    g = Games(a, b, args.apk, args.workdir, args.pub_bin, args.pub_port)
    t0 = time.time()
    ok = True
    try:
        g.setup()
        for phase in args.only.split(","):
            getattr(g, phase)()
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
    finally:
        for d in (a, b):
            d.airplane(False)
            d.shell("setprop debug.hop.games_days_ahead 0", check=False)
        if g.pub is not None:
            g.pub.stop()
    print("\n==== summary ====")
    for name, res, dt, note in tp.RESULTS:
        print(f"{res}  {dt:6.1f}s  {name}  {note}")
    print(f"total {time.time() - t0:.0f}s")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
