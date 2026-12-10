"""The Hop app icon: two friends (#114). Direction B, chosen by the user: two bold
mascot heads filling a black icon, no headband.

  black #141414 background; left head paper #F7F3EC; right head persimmon #FF5B2E,
  overlapping the left by a quarter and set off by a thin black gap; each head has
  two dot eyes and a smile 40% of the head wide, and each face sits wholly inside the
  visible part of its own head (check() refuses a geometry where anything crosses).

One geometry for every output:

  android/app/src/main/res/drawable/ic_launcher_{foreground,background,monochrome}.xml
  android/app/src/main/res/drawable/ic_stat_hop.xml           (notification: one-colour silhouette)
  android/app/src/main/res/drawable/splash_icon_animated.xml  (Android 12+ splash, 960 ms)
  android/app/src/main/res/mipmap-*/ic_launcher{,_round}.png  (legacy launchers, 48..192 px)
  brand/icon/hop-icon{,-round}.svg + -1024.png, favicon.svg + favicon-{16,32,48}.png
  brand/logo/hop-mascot.svg, hop-mascot-animated.svg           (website, README, docs)
  brand/play/icon-512.png, fastlane/metadata/android/en-US/images/icon.png, site/favicon.svg

Usage:  python3 brand/tools/mascot_icon.py            build everything
        python3 brand/tools/mascot_icon.py variants   comparison sheet into $OUT (default /tmp)
        python3 brand/tools/mascot_icon.py sheet      icon sheet + splash frames into $OUT
Needs rsvg-convert (brew install librsvg).
"""
import math, os, subprocess, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
RES = "android/app/src/main/res"

BLACK, PAPER, PERSIMMON = "#141414", "#F7F3EC", "#FF5B2E"

# ---- geometry, in head radii; origin midway between the two head centres --------
P = dict(
    spacing=1.5,      # centres 1.5 r apart: the heads overlap by a quarter of their width
    gap=0.09,         # the black cut round the front (right) head
    face_shift=0.22,  # the left face moves left, toward the middle of its visible crescent
    face_shift_r=0.1, # the right face moves a little right, away from the overlap
    tilt=7.0,         # degrees each face leans toward the other head (variant D)
    eye_r=0.145, eye_x=0.29, eye_y=-0.2,   # eyes at 40% of the head height
    smile_w=0.8,      # chord: 40% of the head's width
    smile_h=0.44, smile_top=0.2, stroke=0.155,  # smile centred at ~67%
)
# The small cut (favicons, 48/72 px legacy PNGs): bigger eyes, thicker smile.
SMALL = dict(P, eye_r=0.17, eye_x=0.3, stroke=0.2, smile_w=0.78, smile_h=0.42)


def f(v):
    s = f"{v:.3f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


class T:
    """Maps head-radius units to output units: x' = cx + x * k."""
    def __init__(self, cx, cy, k):
        self.cx, self.cy, self.k = cx, cy, k

    def p(self, x, y):
        return f"{f(self.cx + x * self.k)},{f(self.cy + y * self.k)}"


def circle(t, c, r):
    x, y = c
    k = f(r * t.k)
    return f"M{t.p(x - r, y)}A{k},{k} 0 1 0 {t.p(x + r, y)}A{k},{k} 0 1 0 {t.p(x - r, y)}Z"


def polygon(t, pts):
    return "M" + "L".join(t.p(x, y) for x, y in pts) + "Z"


def rotate(pt, centre, deg):
    a = math.radians(deg)
    x, y = pt[0] - centre[0], pt[1] - centre[1]
    return (centre[0] + x * math.cos(a) - y * math.sin(a), centre[1] + x * math.sin(a) + y * math.cos(a))


def stroke_outline(pts, w):
    """A polyline thickened to width w with round caps, as one closed polygon."""
    left, right = [], []
    n = len(pts)
    for i, (x, y) in enumerate(pts):
        x0, y0 = pts[max(i - 1, 0)]
        x1, y1 = pts[min(i + 1, n - 1)]
        dx, dy = x1 - x0, y1 - y0
        d = math.hypot(dx, dy) or 1
        nx, ny = -dy / d * w / 2, dx / d * w / 2
        left.append((x + nx, y + ny))
        right.append((x - nx, y - ny))

    def cap(c, a0):
        return [(c[0] + math.cos(a0 - math.pi * j / 12) * w / 2, c[1] + math.sin(a0 - math.pi * j / 12) * w / 2) for j in range(1, 12)]

    ex, ey = pts[-1][0] - pts[-2][0], pts[-1][1] - pts[-2][1]
    sx, sy = pts[1][0] - pts[0][0], pts[1][1] - pts[0][1]
    end = cap(pts[-1], math.atan2(ey, ex) + math.pi / 2)
    start = cap(pts[0], math.atan2(sy, sx) - math.pi / 2)
    return left + end + right[::-1] + start


def heads(p):
    s = p["spacing"] / 2
    return (-s, 0.0), (s, 0.0)


def face(p, centre, side, widen=1.0, blink=1.0):
    """Eye centres and the smile polyline for the head at `centre`; side -1 left, +1 right."""
    fx, fy = centre[0] + side * (p["face_shift"] if side < 0 else p["face_shift_r"]), centre[1]
    tilt = -side * p["tilt"]
    eyes = [rotate((fx + dx * p["eye_x"], fy + p["eye_y"]), centre, tilt) for dx in (-1, 1)]
    w0 = p["smile_w"] * widen / math.cos(math.radians(20))
    cy = fy + p["smile_top"]
    arc = [(fx + math.cos(math.radians(a)) * w0 / 2, cy + math.sin(math.radians(a)) * p["smile_h"] / 2) for a in range(20, 161, 5)]
    return eyes, [rotate(q, centre, tilt) for q in arc]


def ellipse(t, c, rx, ry):
    x, y = c
    kx, ky = f(rx * t.k), f(ry * t.k)
    return f"M{t.p(x - rx, y)}A{kx},{ky} 0 1 0 {t.p(x + rx, y)}A{kx},{ky} 0 1 0 {t.p(x - rx, y)}Z"


def face_paths(t, p, centre, side, widen=1.0, blink=1.0):
    eyes, arc = face(p, centre, side, widen)
    return "".join(ellipse(t, e, p["eye_r"], p["eye_r"] * blink) for e in eyes) + polygon(t, stroke_outline(arc, p["stroke"]))


def crescent(t, a, ra, b, rb):
    """Circle (a, ra) minus circle (b, rb): the back head with the cut round the front one."""
    dx, dy = b[0] - a[0], b[1] - a[1]
    d = math.hypot(dx, dy)
    x = (d * d + ra * ra - rb * rb) / (2 * d)
    h = math.sqrt(ra * ra - x * x)
    ux, uy = dx / d, dy / d
    p1 = (a[0] + ux * x - uy * h, a[1] + uy * x + ux * h)
    p2 = (a[0] + ux * x + uy * h, a[1] + uy * x - ux * h)
    ka, kb = f(ra * t.k), f(rb * t.k)
    return f"M{t.p(*p1)}A{ka},{ka} 0 1 1 {t.p(*p2)}A{kb},{kb} 0 0 0 {t.p(*p1)}Z"


def check(p, name="geometry"):
    """Every face feature stays inside its own head's visible area, with a margin."""
    a, b = heads(p)
    margin = 0.04
    for centre, side in ((a, -1), (b, 1)):
        eyes, arc = face(p, centre, side, widen=1.1)
        pts = [(e, p["eye_r"]) for e in eyes] + [(q, p["stroke"] / 2) for q in arc]
        for q, rad in pts:
            inside = math.hypot(q[0] - centre[0], q[1] - centre[1]) + rad <= 1 - margin
            clear = side > 0 or math.hypot(q[0] - b[0], q[1] - b[1]) - rad >= 1 + p["gap"] + margin
            if not (inside and clear):
                raise ValueError(f"{name}: a face feature at ({q[0]:.2f}, {q[1]:.2f}) crosses its head's visible edge")


def shapes(t, p=P, faces=True, holes=False, widen=1.0, blink=1.0):
    """[(name, colour, path)]. With holes (monochrome, notification) the faces are cut out."""
    a, b = heads(p)
    back = crescent(t, a, 1.0, b, 1.0 + p["gap"])
    front = circle(t, b, 1.0)
    fa = face_paths(t, p, a, -1, widen, blink) if faces else ""
    fb = face_paths(t, p, b, 1, widen, blink) if faces else ""
    if holes:
        return [("left", "#FFFFFFFF", back + fa), ("right", "#FFFFFFFF", front + fb)]
    out = [("left", PAPER, back), ("right", PERSIMMON, front)]
    if faces:
        out += [("left_face", BLACK, fa), ("right_face", BLACK, fb)]
    return out


def transform(canvas, radius, p=P):
    """Centres the pair on the canvas, its outer edges `radius` from the centre."""
    far = p["spacing"] / 2 + 1
    return T(canvas / 2, canvas / 2, radius / far)


# Adaptive canvas 108 dp; launchers show the middle 72 dp (circle masks: r 36). Filling
# the icon boldly, the outer edges sit 32 dp out: inside the 33 dp safe circle.
ADAPTIVE_R = 32.0


def argb(h):
    return h if len(h) == 9 else "#FF" + h[1:].upper()


def vector(size, vw, paths, comment, even_odd=True):
    body = "".join(
        f'\n    <path\n        android:name="{n}"\n        android:fillColor="{argb(c)}"\n'
        + ('        android:fillType="evenOdd"\n' if even_odd else "")
        + f'        android:pathData="{d}" />' for n, c, d in paths)
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {comment} Generated by brand/tools/mascot_icon.py; do not edit by hand. -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{f(size)}dp"\n    android:height="{f(size)}dp"\n'
            f'    android:viewportWidth="{f(vw)}"\n    android:viewportHeight="{f(vw)}">{body}\n</vector>\n')


def icon_body(size, p=P, radius=None, **kw):
    """The two friends as SVG paths, laid out as a launcher shows the 72 dp middle."""
    k = size / 72.0
    t = transform(108 * k, (radius or ADAPTIVE_R) * k, p)
    t.cx -= 18 * k
    t.cy -= 18 * k
    return "".join(f'<path d="{d}" fill="{c}" fill-rule="evenodd"/>' for _, c, d in shapes(t, p, **kw))


def mask(size, shape):
    if shape == "circle":
        return f'<circle cx="{f(size / 2)}" cy="{f(size / 2)}" r="{f(size / 2)}"/>'
    if shape == "squircle":
        pts = []
        for i in range(96):
            a = 2 * math.pi * i / 96
            c, s = math.cos(a), math.sin(a)
            pts.append((size / 2 + size / 2 * math.copysign(abs(c) ** 0.5, c), size / 2 + size / 2 * math.copysign(abs(s) ** 0.5, s)))
        return '<path d="M' + "L".join(f"{f(x)},{f(y)}" for x, y in pts) + 'Z"/>'
    if shape == "square":
        return f'<rect width="{f(size)}" height="{f(size)}"/>'
    return f'<rect width="{f(size)}" height="{f(size)}" rx="{f(size * 0.22)}"/>'


def svg(size, shape="rounded", p=P, inset=0.0, radius=None, **kw):
    bg = mask(size, shape).replace("/>", f' fill="{BLACK}"/>')
    inner = bg + icon_body(size, p, radius, **kw)
    if inset:
        inner = f'<g transform="translate({f(size * inset)},{f(size * inset)}) scale({f(1 - 2 * inset)})">{inner}</g>'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{f(size)}" height="{f(size)}" viewBox="0 0 {f(size)} {f(size)}">'
            f'{inner}</svg>\n')


def write(rel, text):
    full = rel if os.path.isabs(rel) else os.path.join(ROOT, rel)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, "w") as fh:
        fh.write(text)
    return full


def render(svg_path, png_path, px=None):
    svg_path = svg_path if os.path.isabs(svg_path) else os.path.join(ROOT, svg_path)
    png_path = png_path if os.path.isabs(png_path) else os.path.join(ROOT, png_path)
    os.makedirs(os.path.dirname(png_path), exist_ok=True)
    size = ["-w", str(px), "-h", str(px)] if px else []
    subprocess.run(["rsvg-convert", *size, svg_path, "-o", png_path], check=True)


# ---- animation -------------------------------------------------------------------
# One timeline (ms) for the splash AVD, the frame strip and the website SVG's intro:
POP_MS, POP_GAP_MS = 380, 160        # left head pops 0-380, right head 160-540 (overshoot)
BLINK_AT, BLINK_MS = 600, 80         # both blink 600-760
SMILE_AT, SMILE_MS = 720, 240        # smiles widen 720-960, settling at 1.1
TOTAL_MS = 960
SMILE_PEAK, SMILE_REST = 1.16, 1.1


def overshoot(x, tension=2.0):
    """Android's OvershootInterpolator."""
    x -= 1
    return x * x * ((tension + 1) * x + tension) + 1


def state_at(ms):
    """(left scale, right scale, eye openness, smile widen) at time ms."""
    def pop(start):
        u = min(max((ms - start) / POP_MS, 0), 1)
        return overshoot(u) if u > 0 else 0.0
    if BLINK_AT <= ms < BLINK_AT + BLINK_MS:
        eye = 1 - 0.9 * (ms - BLINK_AT) / BLINK_MS
    elif BLINK_AT + BLINK_MS <= ms < BLINK_AT + 2 * BLINK_MS:
        eye = 0.1 + 0.9 * (ms - BLINK_AT - BLINK_MS) / BLINK_MS
    else:
        eye = 1.0
    if ms < SMILE_AT:
        widen = 1.0
    elif ms < SMILE_AT + 140:
        widen = 1 + (SMILE_PEAK - 1) * math.sin((ms - SMILE_AT) / 140 * math.pi / 2)
    else:
        u = min((ms - SMILE_AT - 140) / 100, 1)
        widen = SMILE_PEAK + (SMILE_REST - SMILE_PEAK) * u
    return pop(0), pop(POP_GAP_MS), eye, widen


SPLASH = 288.0       # Android 12 splash icon canvas (dp); the icon shows in the middle 192 dp circle
SPLASH_R = 76.0      # outer edges, from the centre


def splash_avd():
    t = transform(SPLASH, SPLASH_R)
    a, b = heads(P)

    def group(name, centre, side, colour):
        cx, cy = t.cx + centre[0] * t.k, t.cy + centre[1] * t.k
        eyes, arc = face(P, centre, side)
        ey = t.cy + eyes[0][1] * t.k
        sx = t.cx + (centre[0] + side * (P["face_shift"] if side < 0 else P["face_shift_r"])) * t.k
        sy = t.cy + (P["smile_top"] + P["smile_h"] / 2) * t.k
        gap = (f'\n                <path android:fillColor="{argb(BLACK)}" android:pathData="{circle(t, centre, 1 + P["gap"])}" />'
               if side > 0 else "")
        return f'''
            <group android:name="{name}" android:pivotX="{f(cx)}" android:pivotY="{f(cy)}" android:scaleX="0" android:scaleY="0">{gap}
                <path android:fillColor="{argb(colour)}" android:pathData="{circle(t, centre, 1.0)}" />
                <group android:name="{name}_eyes" android:pivotX="{f(cx)}" android:pivotY="{f(ey)}">
                    <path android:fillColor="{argb(BLACK)}" android:pathData="{''.join(circle(t, e, P['eye_r']) for e in eyes)}" />
                </group>
                <group android:name="{name}_smile" android:pivotX="{f(sx)}" android:pivotY="{f(sy)}">
                    <path android:fillColor="{argb(BLACK)}" android:pathData="{polygon(t, stroke_outline(arc, P['stroke']))}" />
                </group>
            </group>'''

    def pop(name, delay):
        return f'''
    <target android:name="{name}">
        <aapt:attr name="android:animation">
            <set>
                <objectAnimator android:propertyName="scaleX" android:valueFrom="0" android:valueTo="1" android:startOffset="{delay}" android:duration="{POP_MS}" android:interpolator="@android:anim/overshoot_interpolator" />
                <objectAnimator android:propertyName="scaleY" android:valueFrom="0" android:valueTo="1" android:startOffset="{delay}" android:duration="{POP_MS}" android:interpolator="@android:anim/overshoot_interpolator" />
            </set>
        </aapt:attr>
    </target>'''

    def blink_and_smile(name):
        return f'''
    <target android:name="{name}_eyes">
        <aapt:attr name="android:animation">
            <set android:ordering="sequentially">
                <objectAnimator android:propertyName="scaleY" android:valueFrom="1" android:valueTo="0.1" android:startOffset="{BLINK_AT}" android:duration="{BLINK_MS}" android:interpolator="@android:anim/linear_interpolator" />
                <objectAnimator android:propertyName="scaleY" android:valueFrom="0.1" android:valueTo="1" android:duration="{BLINK_MS}" android:interpolator="@android:anim/linear_interpolator" />
            </set>
        </aapt:attr>
    </target>
    <target android:name="{name}_smile">
        <aapt:attr name="android:animation">
            <set android:ordering="sequentially">
                <objectAnimator android:propertyName="scaleX" android:valueFrom="1" android:valueTo="{SMILE_PEAK}" android:startOffset="{SMILE_AT}" android:duration="140" android:interpolator="@android:anim/decelerate_interpolator" />
                <objectAnimator android:propertyName="scaleX" android:valueFrom="{SMILE_PEAK}" android:valueTo="{SMILE_REST}" android:duration="100" android:interpolator="@android:anim/accelerate_decelerate_interpolator" />
            </set>
        </aapt:attr>
    </target>'''

    body = group("left", a, -1, PAPER) + group("right", b, 1, PERSIMMON)
    targets = pop("left", 0) + pop("right", POP_GAP_MS) + blink_and_smile("left") + blink_and_smile("right")
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Android 12+ splash icon ({TOTAL_MS} ms): the two friends pop in one after the other, blink, and smile wider.
     Generated by brand/tools/mascot_icon.py; do not edit by hand. -->
<animated-vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt">
    <aapt:attr name="android:drawable">
        <vector android:width="{f(SPLASH)}dp" android:height="{f(SPLASH)}dp" android:viewportWidth="{f(SPLASH)}" android:viewportHeight="{f(SPLASH)}">{body}
        </vector>
    </aapt:attr>{targets}
</animated-vector>
'''


def splash_frame(ms, px=288):
    """One frame of the splash as a static SVG (black square), for the frame strip."""
    t = transform(px, SPLASH_R * px / SPLASH)
    a, b = heads(P)
    ls, rs, eye, widen = state_at(ms)
    out = []
    for centre, side, colour, s in ((a, -1, PAPER, ls), (b, 1, PERSIMMON, rs)):
        if s <= 0:
            continue
        cx, cy = t.cx + centre[0] * t.k, t.cy + centre[1] * t.k
        gap = f'<path fill="{BLACK}" d="{circle(t, centre, 1 + P["gap"])}"/>' if side > 0 else ""
        out.append(f'<g transform="translate({f(cx)},{f(cy)}) scale({f(s)}) translate({f(-cx)},{f(-cy)})">{gap}'
                   f'<path fill="{colour}" d="{circle(t, centre, 1.0)}"/>'
                   f'<path fill="{BLACK}" d="{face_paths(t, P, centre, side, widen, eye)}"/></g>')
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{px}" height="{px}"><rect width="{px}" height="{px}" fill="{BLACK}"/>'
            + "".join(out) + "</svg>")


def mascot_svg(animated):
    """brand/logo/hop-mascot(-animated).svg: the two friends on transparent, 512 viewBox.
    Animated: pops in once (same timing as the splash), then idles with a blink every 4 s
    and a tiny bob. Respects prefers-reduced-motion."""
    size = 512.0
    t = transform(size, 236.0)
    a, b = heads(P)

    def group(centre, side, colour, i):
        cx, cy = t.cx + centre[0] * t.k, t.cy + centre[1] * t.k
        eyes, arc = face(P, centre, side)
        ey = t.cy + eyes[0][1] * t.k
        gap = f'<path fill="{BLACK}" d="{circle(t, centre, 1 + P["gap"])}"/>' if side > 0 else ""
        eyes_d = "".join(circle(t, e, P["eye_r"]) for e in eyes)
        smile_d = polygon(t, stroke_outline(arc, P["stroke"]))
        head = f'<path fill="{colour}" d="{circle(t, centre, 1.0)}"/>'
        if not animated:
            return f'<g>{gap}{head}<path fill="{BLACK}" d="{eyes_d}{smile_d}"/></g>'
        d = POP_GAP_MS / 1000 * i
        return (f'<g class="bob" style="animation-delay:{f(0.4 * i)}s"><g class="pop" style="transform-origin:{f(cx)}px {f(cy)}px;animation-delay:{f(d)}s">{gap}{head}'
                f'<path class="eyes" style="transform-origin:{f(cx)}px {f(ey)}px" fill="{BLACK}" d="{eyes_d}"/>'
                f'<path fill="{BLACK}" d="{smile_d}"/></g></g>')

    style = ""
    if animated:
        style = ('<style>'
                 '.pop{transform:scale(0);animation:pop .38s cubic-bezier(.34,1.56,.64,1) forwards}'
                 '@keyframes pop{to{transform:scale(1)}}'
                 '.bob{animation:bob 3.2s ease-in-out .9s infinite}'
                 '@keyframes bob{0%,100%{transform:translateY(0)}50%{transform:translateY(-6px)}}'
                 '.eyes{animation:blink 4s .6s infinite}'
                 '@keyframes blink{0%,100%{transform:scaleY(1)}2%{transform:scaleY(.1)}4%{transform:scaleY(1)}}'
                 '@media (prefers-reduced-motion:reduce){.pop,.bob,.eyes{animation:none;transform:none}}'
                 '</style>')
    body = group(a, -1, PAPER, 0) + group(b, 1, PERSIMMON, 1)
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {f(size)} {f(size)}" width="{f(size)}" height="{f(size)}" role="img">'
            f'<title>Hop: two friends</title>{style}{body}</svg>\n')


def build():
    check(P, "P")
    check(SMALL, "SMALL")
    dr = RES + "/drawable/"
    t = transform(108, ADAPTIVE_R)
    write(dr + "ic_launcher_background.xml", vector(108, 108, [("black", BLACK, "M0,0h108v108h-108z")],
          "Adaptive icon background: black #141414.", even_odd=False))
    write(dr + "ic_launcher_foreground.xml", vector(108, 108, shapes(t),
          "Adaptive icon foreground: two friends, paper and persimmon, inside the 66dp safe circle."))
    write(dr + "ic_launcher_monochrome.xml", vector(108, 108, shapes(t, holes=True),
          "Themed (monochrome) icon: two head silhouettes with the faces cut out; the system tints it."))
    ts = transform(24, 11.0, SMALL)
    write(dr + "ic_stat_hop.xml", vector(24, 24, shapes(ts, SMALL, faces=False, holes=True),
          "Status bar glyph: the two heads as one silhouette with the gap between them; the system tints it."))
    write(dr + "splash_icon_animated.xml", splash_avd())
    tmp = os.path.join(ROOT, "brand/icon/_tmp.svg")
    for dens, px in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]:
        p = SMALL if px < 96 else P
        for name, shape in [("ic_launcher", "rounded"), ("ic_launcher_round", "circle")]:
            write(tmp, svg(px, shape, p, inset=1 / 24))
            render(tmp, f"{RES}/mipmap-{dens}/{name}.png", px)
    os.remove(tmp)
    write("brand/icon/hop-icon.svg", svg(1024, "square"))
    render("brand/icon/hop-icon.svg", "brand/icon/hop-icon-1024.png", 1024)
    render("brand/icon/hop-icon.svg", "brand/play/icon-512.png", 512)
    render("brand/icon/hop-icon.svg", "fastlane/metadata/android/en-US/images/icon.png", 512)
    write("brand/icon/hop-icon-round.svg", svg(1024, "circle"))
    render("brand/icon/hop-icon-round.svg", "brand/icon/hop-icon-round-1024.png", 1024)
    fav = svg(48, "rounded", SMALL, radius=34.0)
    write("brand/icon/favicon.svg", fav)
    write("site/favicon.svg", fav)
    for px in (16, 32, 48):
        render("brand/icon/favicon.svg", f"brand/icon/favicon-{px}.png", px)
    write("brand/logo/hop-mascot.svg", mascot_svg(False))
    write("brand/logo/hop-mascot-animated.svg", mascot_svg(True))
    print(f"icon built: head radius {f(t.k)} dp, outer edges {f(ADAPTIVE_R)} dp from the centre (safe circle 33)")


def variants(out):
    """Candidate geometries side by side, 192 px over 48 px, with the rule check."""
    before = dict(P, eye_r=0.135, stroke=0.15, eye_y=-0.16, smile_top=0.0)
    cands = {
        "D before": before,
        "D eyes -.16, smile +.12": dict(P, eye_y=-0.16, smile_top=0.12),
        "D eyes -.17, smile +.18": dict(P, eye_y=-0.17, smile_top=0.18),
        "D eyes -.2, smile +.2": dict(P, eye_y=-0.2, smile_top=0.2),
        "D eyes -.22, smile +.24": dict(P, eye_y=-0.22, smile_top=0.24),
    }
    cells = []
    for i, (name, p) in enumerate(cands.items()):
        try:
            check(p, name)
            ok = True
        except ValueError:
            ok = False
        x = 20 + i * 220
        cells.append(f'<g transform="translate({x},40)">{svg(192, "rounded", p).split(">", 1)[1].rsplit("</svg>", 1)[0]}</g>')
        small = dict(SMALL, face_shift=p["face_shift"], face_shift_r=p["face_shift_r"], tilt=p["tilt"], gap=p["gap"], eye_y=p["eye_y"], smile_top=p["smile_top"])
        cells.append(f'<g transform="translate({x + 72},252)">{svg(48, "rounded", small).split(">", 1)[1].rsplit("</svg>", 1)[0]}</g>')
        cells.append(f'<text x="{x}" y="26" font-family="Helvetica" font-size="15" fill="{"#111" if ok else "#c00"}">{name}{"" if ok else " (crosses)"}</text>')
    doc = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{20 + len(cands) * 220}" height="320">'
           f'<rect width="100%" height="100%" fill="#DDE3EA"/>{"".join(cells)}</svg>')
    render(write(os.path.join(out, "icon-variants.svg"), doc), os.path.join(out, "icon-variants.png"))
    print("wrote", os.path.join(out, "icon-variants.png"))


def sheet(out):
    """Every size in every mask on light and dark wallpaper, the themed icon, the
    notification glyph, and an 8-frame strip of the splash."""
    sizes = [24, 48, 96, 192, 512]
    rows = []
    y = 20
    for wall, ink, label in (("#E9E4DA", "#111", "light wallpaper"), ("#1E2733", "#EEE", "dark wallpaper")):
        h = 3 * 560 + 60
        rows.append(f'<rect x="0" y="{y}" width="100%" height="{h}" fill="{wall}"/>'
                    f'<text x="20" y="{y + 34}" font-family="Helvetica" font-size="22" fill="{ink}">{label}</text>')
        yy = y + 60
        for shape in ("circle", "squircle", "rounded"):
            x = 140
            rows.append(f'<text x="20" y="{yy + 40}" font-family="Helvetica" font-size="18" fill="{ink}">{shape}</text>')
            for px in sizes:
                p = SMALL if px < 96 else P
                s = svg(px, shape, p)
                rows.append(f'<g transform="translate({x},{yy})">{s.split(">", 1)[1].rsplit("</svg>", 1)[0]}</g>')
                x += px + 40
            yy += 560
        y += h + 20
    # themed (monochrome) + notification glyph
    themed = []
    for i, (bg, fg) in enumerate((("#D7E3F4", "#2B4A73"), ("#2B3442", "#C9D6EA"))):
        k = 192 / 72
        t = transform(108 * k, ADAPTIVE_R * k)
        t.cx -= 18 * k
        t.cy -= 18 * k
        paths = "".join(f'<path d="{d}" fill="{fg}" fill-rule="evenodd"/>' for _, _, d in shapes(t, holes=True))
        themed.append(f'<g transform="translate({140 + i * 260},{y + 60})"><circle cx="96" cy="96" r="96" fill="{bg}"/>{paths}</g>')
    ts = transform(96, 44.0, SMALL)
    glyph = "".join(f'<path d="{d}" fill="#111" fill-rule="evenodd"/>' for _, _, d in shapes(ts, SMALL, faces=False, holes=True))
    themed.append(f'<g transform="translate(700,{y + 108})"><rect width="96" height="96" fill="#fff"/>{glyph}</g>')
    ts24 = transform(24, 11.0, SMALL)
    glyph24 = "".join(f'<path d="{d}" fill="#111" fill-rule="evenodd"/>' for _, _, d in shapes(ts24, SMALL, faces=False, holes=True))
    themed.append(f'<g transform="translate(830,{y + 144})"><rect width="24" height="24" fill="#fff"/>{glyph24}</g>')
    rows.append(f'<rect x="0" y="{y}" width="100%" height="300" fill="#F4F4F4"/>'
                f'<text x="20" y="{y + 34}" font-family="Helvetica" font-size="22" fill="#111">themed icon (Android 13), notification glyph 96 + 24 px</text>'
                + "".join(themed))
    y += 320
    width = 140 + sum(px + 40 for px in sizes) + 20
    doc = f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{y}"><rect width="100%" height="100%" fill="#fff"/>{"".join(rows)}</svg>'
    render(write(os.path.join(out, "icon-b-sheet.svg"), doc), os.path.join(out, "icon-b-sheet.png"))
    # splash frames
    frames = [0, 120, 240, 380, 540, 680, 840, 960]
    cells = []
    for i, ms in enumerate(frames):
        fr = splash_frame(ms, 200)
        cells.append(f'<g transform="translate({10 + i * 210},10)">{fr.split(">", 1)[1].rsplit("</svg>", 1)[0]}</g>'
                     f'<text x="{10 + i * 210}" y="236" font-family="Helvetica" font-size="16" fill="#111">{ms} ms</text>')
    doc = f'<svg xmlns="http://www.w3.org/2000/svg" width="{10 + len(frames) * 210}" height="250"><rect width="100%" height="100%" fill="#fff"/>{"".join(cells)}</svg>'
    render(write(os.path.join(out, "splash-frames.svg"), doc), os.path.join(out, "splash-frames.png"))
    for px in (48, 96, 192):
        render(write(os.path.join(out, f"_b{px}.svg"), svg(px, "circle", SMALL if px < 96 else P)), os.path.join(out, f"icon-b-{px}.png"))
        os.remove(os.path.join(out, f"_b{px}.svg"))
    print("wrote", os.path.join(out, "icon-b-sheet.png"), "and splash-frames.png")


if __name__ == "__main__":
    cmd = sys.argv[1:] or ["build"]
    out = os.environ.get("OUT", "/tmp")
    {"build": lambda: build(), "variants": lambda: variants(out), "sheet": lambda: sheet(out)}[cmd[0]]()
