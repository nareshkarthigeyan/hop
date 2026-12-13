"""Desktop app icons from brand/icon/hop-icon-1024.png.

macOS: Apple's grid (an 824 px rounded square on a 1024 canvas, so it sits with the other Dock
icons) as hop.icns. Windows: hop.ico, every size Explorer asks for. Linux: hop.png (512, square).
Needs Pillow and, for .icns, macOS's iconutil. Run from the repo root:
    python3 brand/tools/desktop_icons.py
"""
import shutil
import subprocess
import tempfile
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "brand/icon/hop-icon-1024.png"
OUT = ROOT / "android/desktop/icons"


def mac_tile(src: Image.Image) -> Image.Image:
    canvas, side, radius = 1024, 824, 185
    scale = 4  # draw the mask big for smooth edges
    mask = Image.new("L", (side * scale, side * scale), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, side * scale - 1, side * scale - 1), radius * scale, fill=255)
    mask = mask.resize((side, side), Image.LANCZOS)
    tile = src.resize((side, side), Image.LANCZOS)
    out = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    off = (canvas - side) // 2
    out.paste(tile, (off, off), mask)
    return out


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    src = Image.open(SRC).convert("RGBA")

    tile = mac_tile(src)
    with tempfile.TemporaryDirectory() as tmp:
        iconset = Path(tmp) / "hop.iconset"
        iconset.mkdir()
        for size in (16, 32, 128, 256, 512):
            tile.resize((size, size), Image.LANCZOS).save(iconset / f"icon_{size}x{size}.png")
            tile.resize((size * 2, size * 2), Image.LANCZOS).save(iconset / f"icon_{size}x{size}@2x.png")
        if shutil.which("iconutil"):
            subprocess.run(["iconutil", "-c", "icns", str(iconset), "-o", str(OUT / "hop.icns")], check=True)

    src.save(OUT / "hop.ico", sizes=[(s, s) for s in (16, 20, 24, 32, 40, 48, 64, 128, 256)])
    src.resize((512, 512), Image.LANCZOS).save(OUT / "hop.png")


if __name__ == "__main__":
    main()
