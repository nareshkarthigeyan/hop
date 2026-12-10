"""Build every Hop brand asset from hopgeo.py + Inter.

Usage:  HOP_FONTS=/path/to/inter/ttf python tools/build.py
Needs:  fonttools, uharfbuzz, pillow (pip) and rsvg-convert (brew install librsvg).
Text is converted to outlines, so no output depends on Inter being installed.
"""
import math, os, subprocess, sys
import uharfbuzz as hb
from fontTools.ttLib import TTFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.boundsPen import BoundsPen
from PIL import Image, ImageDraw
sys.path.insert(0, os.path.dirname(__file__))
from hopgeo import mark_paths, wordmark_paths, circle_path, f, W as MW, H as MH

BRAND = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
ROOT = os.path.dirname(BRAND)
RES = os.path.join(ROOT, "android/app/src/main/res")
FONTS = os.environ.get("HOP_FONTS", ".")

# ---- tokens (fixed by product) ----
LIGHT = dict(bg="#FAF8F5", fg="#111214", sec="#6B6B70", hair="#E7E4DE", acc="#FF5B2E")
DARK = dict(bg="#0B0B0C", surface="#161618", fg="#F2F1EE", sec="#8E8E93", hair="#232326", acc="#FF6A3D")

# ---- text to outlines ----
class Font:
    def __init__(self, file):
        path = os.path.join(FONTS, file)
        self.tt = TTFont(path); self.gs = self.tt.getGlyphSet()
        self.upm = self.tt["head"].unitsPerEm
        self.hb = hb.Font(hb.Face(hb.Blob.from_file_path(path)))
    def shape(self, text):
        buf = hb.Buffer(); buf.add_str(text); buf.guess_segment_properties()
        hb.shape(self.hb, buf, {"kern": True, "liga": True})
        return buf.glyph_infos, buf.glyph_positions
    def path(self, text, size, x, y, tracking=0.0):
        """Outline path for text with baseline at y. Returns (d, advance_width, ink_bounds)."""
        s = size / self.upm; infos, pos = self.shape(text)
        pen = SVGPathPen(self.gs, ntos=f_num); cur = 0.0; bounds = None
        for i, (inf, p) in enumerate(zip(infos, pos)):
            name = self.tt.getGlyphName(inf.codepoint)
            ox = x + (cur + p.x_offset) * s; oy = y - p.y_offset * s
            self.gs[name].draw(TransformPen(pen, (s, 0, 0, -s, ox, oy)))
            bp = BoundsPen(self.gs); self.gs[name].draw(bp)
            if bp.bounds:
                b = (ox + bp.bounds[0] * s, oy - bp.bounds[3] * s, ox + bp.bounds[2] * s, oy - bp.bounds[1] * s)
                bounds = b if bounds is None else (min(bounds[0], b[0]), min(bounds[1], b[1]), max(bounds[2], b[2]), max(bounds[3], b[3]))
            cur += p.x_advance + (tracking * self.upm if i < len(infos) - 1 else 0)
        return pen.getCommands(), cur * s, bounds

def f_num(v): return f(v)

DISPLAY_BOLD = Font("InterDisplay-Bold.ttf")
TEXT_REG = Font("Inter-Regular.ttf")
TEXT_MED = Font("Inter-Medium.ttf")
TEXT_SEMI = Font("Inter-SemiBold.ttf")
WORD_TRACK = -0.02          # wordmark tracking, em

# ---- svg helpers ----
def svg_doc(w, h, body, bg=None):
    r = f'<rect width="{f(w)}" height="{f(h)}" fill="{bg}"/>' if bg else ""
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{f(w)}" height="{f(h)}" '
            f'viewBox="0 0 {f(w)} {f(h)}">{r}{body}</svg>\n')
def P(d, fill, extra=""): return f'<path d="{d}" fill="{fill}"{extra}/>'

def write(path, text):
    full = os.path.join(ROOT, path); os.makedirs(os.path.dirname(full), exist_ok=True)
    open(full, "w").write(text); return full
def render(svg_path, png_path, w, h=None):
    full = os.path.join(ROOT, png_path); os.makedirs(os.path.dirname(full), exist_ok=True)
    args = ["rsvg-convert", "-w", str(w)] + (["-h", str(h)] if h else []) + [os.path.join(ROOT, svg_path), "-o", full]
    subprocess.run(args, check=True)

def mark(x, y, s, ink, dot):
    h, d = mark_paths(x, y, s)
    return P(h, ink) + P(d, dot)

# ---- wordmark & lockups ----
# The wordmark is custom-drawn from the mark's own geometry (hopgeo.wordmark_paths):
# weight 1/5 of the ascender, true-circle rounds, x-height 0.75.
WM_W = wordmark_paths()[1]       # width in units; height: 0..26 (baseline 20)

def wordmark(x, top, asc, ink):
    """'hop' with ascender `asc` tall, ascender top at y=top. Returns (svg, width)."""
    s = asc / 20; d, w = wordmark_paths(x, top, s)
    return P(d, ink), w * s

def lockup_h(unit, ink, dot):
    """Horizontal lockup. `unit` = wordmark ascender height. The mark spans the wordmark's
    full height (ascender top to descender) so it reads as a symbol, not a fourth letter.
    Gap = 2 mark weights. Margin = clear space = one mark-height/2."""
    ws = unit / 20; mh = 26 * ws; ms = mh / 20.2
    pad = mh * 0.5
    body = mark(pad, pad, ms, ink, dot)
    gx = pad + MW * ms + 8 * ms
    wd, ww = wordmark(gx, pad, unit, ink)
    return body + wd, gx + ww + pad, pad * 2 + mh

def lockup_v(unit, ink, dot):
    """Stacked lockup: mark centred over the wordmark; mark height = 2 x wordmark ascender."""
    ws = unit / 20; ms = 2 * unit / 20
    mw, ww = MW * ms, WM_W * ws
    pad = 20 * ms * 0.5
    w = max(mw, ww) + 2 * pad
    body = mark((w - mw) / 2 + 0.5 * ms, pad, ms, ink, dot)   # +0.5u: optical centring of the h
    top = pad + 20.2 * ms + 6 * ms
    wd, _ = wordmark((w - ww) / 2, top, unit, ink)
    return body + wd, w, top + 26 * ws + pad

def build_logo():
    out = {}
    # mark on a 24 grid, tight 24x24 artboard
    for name, ink, dot in [("hop-mark", LIGHT["fg"], LIGHT["acc"]), ("hop-mark-dark", DARK["fg"], DARK["acc"]),
                           ("hop-mark-mono-ink", LIGHT["fg"], LIGHT["fg"]), ("hop-mark-mono-paper", DARK["fg"], DARK["fg"])]:
        write(f"brand/logo/{name}.svg", svg_doc(24, 24, mark(4, 2, 1, ink, dot)))
        render(f"brand/logo/{name}.svg", f"brand/logo/{name}.png", 1024)
    for name, ink in [("hop-wordmark-ink", LIGHT["fg"]), ("hop-wordmark-paper", DARK["fg"])]:
        wd, w = wordmark(0, 0, 100, ink); h = 130
        write(f"brand/logo/{name}.svg", svg_doc(w, h, wd)); render(f"brand/logo/{name}.svg", f"brand/logo/{name}.png", 1200)
    for kind, fn in [("horizontal", lockup_h), ("stacked", lockup_v)]:
        for theme, T in [("light", LIGHT), ("dark", DARK)]:
            body, w, h = fn(100, T["fg"], T["acc"])
            write(f"brand/logo/hop-lockup-{kind}-{theme}.svg", svg_doc(w, h, body))
            write(f"brand/logo/hop-lockup-{kind}-{theme}-bg.svg", svg_doc(w, h, body, T["bg"]))
            render(f"brand/logo/hop-lockup-{kind}-{theme}-bg.svg", f"brand/logo/hop-lockup-{kind}-{theme}.png", 1600 if kind == "horizontal" else 1000)

# ---- app icon (108dp adaptive canvas, 66dp safe zone) ----
ICON_S = 2.0                          # dp per mark unit: mark is 32 x 40.4 dp
ICON_DX = 0.5                         # optical shift right (units): the stem carries the weight
def icon_mark_origin(canvas=108.0, s=ICON_S):
    k = canvas / 108.0
    x0 = canvas / 2 - (MW / 2 - ICON_DX) * s * k
    y0 = canvas / 2 - (20.2 / 2) * s * k
    return x0, y0, s * k

def icon_svg(size, bg, ink, dot, shape="square", inset=0.0):
    """Full adaptive composition seen through a mask (the inner 72dp of the 108dp canvas)."""
    k = size / 72.0
    x0, y0, s = icon_mark_origin(108 * k)
    x0 -= 18 * k; y0 -= 18 * k
    h, d = mark_paths(x0, y0, s)
    if inset:
        return svg_doc(size, size, f'<g transform="translate({f(size*inset)},{f(size*inset)}) scale({f(1-2*inset)})">'
                       + icon_svg(size, bg, ink, dot, shape).split(">", 1)[1].rsplit("</svg>", 1)[0] + "</g>")
    if shape == "square":
        clip = f'<rect width="{f(size)}" height="{f(size)}" fill="{bg}"/>'
    elif shape == "round":
        clip = P(circle_path(size / 2, size / 2, size / 2), bg)
    else:  # rounded square (legacy launcher)
        r = size * 0.22
        clip = f'<rect width="{f(size)}" height="{f(size)}" rx="{f(r)}" fill="{bg}"/>'
    return svg_doc(size, size, clip + P(h, ink) + P(d, dot))

ICON_BG, ICON_INK, ICON_DOT = LIGHT["fg"], DARK["fg"], DARK["acc"]

def vector(w_dp, h_dp, vw, vh, paths, comment):
    body = "".join(f'\n    <path\n        android:name="{n}"\n        android:fillColor="{c}"\n        android:pathData="{d}" />' for n, c, d in paths)
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {comment} Generated by brand/tools/build.py; do not edit by hand. -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{f(w_dp)}dp"\n    android:height="{f(h_dp)}dp"\n'
            f'    android:viewportWidth="{f(vw)}"\n    android:viewportHeight="{f(vh)}">{body}\n</vector>\n')

def argb(hexc): return "#FF" + hexc[1:].upper()

def build_icons():
    """hop_mark and hop_wordmark only: the launcher, notification, Play, fastlane and
    favicon icons are the mascot now (tools/mascot_icon.py)."""
    dr = "android/app/src/main/res/drawable/"
    mh, md = mark_paths(4, 2, 1)
    write(dr + "hop_mark.xml", vector(24, 24, 24, 24, [("h", argb(LIGHT["fg"]), mh), ("dot", argb(LIGHT["fg"]), md)],
          "Hop mark, single colour, 24dp grid. Tint it (Icon tint / ColorFilter); the dot may be recoloured by path name."))
    wd, ww = wordmark_paths(0, 0, 1)
    write(dr + "hop_wordmark.xml", vector(ww * 24 / 26, 24, ww, 26, [("hop", argb(LIGHT["fg"]), wd)],
          "Hop wordmark, single colour; ascender top at 0, baseline at 20, descender at 26. Tint it."))
    import mascot_icon
    mascot_icon.build()

# ---- README hero, social preview, Play feature graphic ----
COPY = "Your posts travel phone to phone, through friends."

def text(font, t, size, x, y, fill, anchor="start", tracking=0.0):
    d, adv, _ = font.path(t, size, 0, 0, tracking)
    if anchor == "middle": x -= adv / 2
    elif anchor == "end": x -= adv
    d, adv, _ = font.path(t, size, x, y, tracking)
    return P(d, fill)

def stroke_arc(x1, x2, y, color, w):
    r = (x2 - x1) / 2
    return f'<path d="M{f(x1)},{f(y)}A{f(r)},{f(r)} 0 0 1 {f(x2)},{f(y)}" fill="none" stroke="{color}" stroke-width="{f(w)}"/>'

def diagram(x0, y, gap, T, k=1.0, labels=True):
    """you -> friend -> friend of a friend. Same semicircle as the mark's shoulder; the
    persimmon dot is the post, mid-way through its second hop."""
    xs = [x0, x0 + gap, x0 + 2 * gap]; r = gap / 2; nr = 22 * k
    b = stroke_arc(xs[0], xs[1], y, T["fg"], 2.5 * k) + stroke_arc(xs[1], xs[2], y, T["sec"], 2.5 * k)
    b += P(circle_path(xs[0], y, nr), T["fg"]) + P(circle_path(xs[1], y, nr), T["fg"])
    b += P(circle_path(xs[2], y, nr), T["bg"]) + f'<path d="{circle_path(xs[2], y, nr - 1.25 * k)}" fill="none" stroke="{T["sec"]}" stroke-width="{f(2.5 * k)}"/>'
    # the post: on the second arc, 45 degrees past its apex... at the apex reads calmest
    b += P(circle_path(xs[1] + r, y - r, 9 * k), T["acc"])
    if labels:
        for x, t in zip(xs, ["you", "friend", "friend of a friend"]):
            b += text(TEXT_MED, t, 20 * k, x, y + nr + 40 * k, T["fg"] if t != "friend of a friend" else T["sec"], "middle")
        b += text(TEXT_REG, "1 hop", 18 * k, xs[0] + r, y - r - 26 * k, T["sec"], "middle")
        b += text(TEXT_REG, "2 hops", 18 * k, xs[1] + r, y - r - 26 * k, T["sec"], "middle")
    return b

def place_lockup(x, y, unit, T):
    body, w, h = lockup_h(unit, T["fg"], T["acc"])
    pad = 26 * unit / 20 * 0.5
    return f'<g transform="translate({f(x - pad)},{f(y - pad)})">{body}</g>', w - 2 * pad, h - 2 * pad

def build_art():
    for theme, T in [("light", LIGHT), ("dark", DARK)]:
        W_, H_ = 1600, 640
        lk, lw, lh = place_lockup(136, 222, 62, T)
        b = lk + text(TEXT_REG, COPY, 28, 136, 222 + lh + 72, T["sec"], tracking=-0.005)
        b += diagram(906, 404, 250, T)
        write(f"brand/readme-hero-{theme}.svg", svg_doc(W_, H_, b, T["bg"]))
        render(f"brand/readme-hero-{theme}.svg", f"brand/readme-hero-{theme}.png", W_)
    T = LIGHT; W_, H_ = 1280, 640
    body, w, h = lockup_h(84, T["fg"], T["acc"])
    b = f'<g transform="translate({f((W_ - w) / 2)},{f(250 - h / 2)})">{body}</g>'
    b += text(TEXT_REG, COPY, 32, W_ / 2, 400, T["sec"], "middle", -0.005)
    b += diagram(W_ / 2 - 150, 540, 150, T, 0.6, labels=False)
    write("brand/social-preview.svg", svg_doc(W_, H_, b, T["bg"]))
    render("brand/social-preview.svg", "brand/social-preview-1280x640.png", W_)
    T = DARK; W_, H_ = 1024, 500
    body, w, h = lockup_h(64, T["fg"], T["acc"])
    b = f'<g transform="translate({f((W_ - w) / 2)},{f(205 - h / 2)})">{body}</g>'
    b += text(TEXT_REG, COPY, 26, W_ / 2, 330, T["sec"], "middle", -0.005)
    write("brand/play/feature.svg", svg_doc(W_, H_, b, T["bg"]))
    render("brand/play/feature.svg", "brand/play/feature-1024x500.png", W_)

if __name__ == "__main__":
    steps = sys.argv[1:] or ["logo", "icons", "art"]
    for st in steps: globals()["build_" + st]()
    print("built", steps)
