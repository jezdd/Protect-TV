"""Regenerates the TV launcher banner (logo option B) and the matching square app icon.

Writes:
  art/banner.svg                                 - editable master copy
  app/src/main/res/drawable-xhdpi/banner.png     - 640x360 PNG used by the app
  app/src/main/res/drawable-*dpi/ic_launcher.png - square app icon at 96/144/192 px

Fire TV's launcher handles a PNG banner more reliably than a vector drawable, so the app ships PNG.

Usage (from the project root):
  pip install fonttools pillow skia-pathops
  python art/make_banner.py path/to/Inter-Bold.ttf

Inter (https://rsms.me/inter) is licensed under the SIL Open Font License 1.1. Only the outlines
of the words "Protect TV" end up in the banner; the font file itself is not part of this repository.
"""
import sys
from pathlib import Path

from fontTools.pens.basePen import BasePen
from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.svgLib.path import parse_path
from fontTools.ttLib import TTFont
from fontTools.ttLib.removeOverlaps import removeOverlaps
from PIL import Image, ImageChops, ImageDraw

W, H = 320, 180            # banner size in dp
PNG_SCALE = 2              # xhdpi -> 640x360
SUPERSAMPLE = 4            # draw 4x larger, then downscale for smooth edges
BG, BLUE, WHITE = "#0B0E14", "#1F8FFF", "#FFFFFF"

# Material "videocam" glyph (Apache 2.0), 24x24 units, drawn at 2x centred above the text.
CAMERA = "M17,10.5V7c0,-0.55 -0.45,-1 -1,-1H4c-0.55,0 -1,0.45 -1,1v10c0,0.55 0.45,1 1,1h12c0.55,0 1,-0.45 1,-1v-3.5l4,4v-11l-4,4z"
CAMERA_TRANSFORM = (2, 0, 0, 2, 136, 30)
TEXT, TEXT_SIZE, TEXT_CENTER_X, TEXT_BASELINE = "Protect TV", 38, 160, 124
UNDERLINE = (110, 140, 210, 144)  # x0, y0, x1, y1; fully rounded ends


def load_font(font_path: str) -> TTFont:
    font = TTFont(font_path)
    # Inter draws some letters (e.g. "t") with outlines that cross over themselves. Merge those
    # overlaps first so the outlines are clean, simple shapes for any renderer.
    removeOverlaps(font)
    return font


def wordmark_svg_path(font: TTFont, text=TEXT, size=TEXT_SIZE, center_x=TEXT_CENTER_X, baseline=TEXT_BASELINE) -> str:
    """Text as SVG path data, centred on its ink at center_x with its baseline at baseline."""
    TEXT_SIZE, TEXT_CENTER_X, TEXT_BASELINE = size, center_x, baseline
    glyphs, cmap, hmtx = font.getGlyphSet(), font.getBestCmap(), font["hmtx"]
    scale = TEXT_SIZE / font["head"].unitsPerEm
    placed, x = [], 0
    for ch in text:
        name = cmap[ord(ch)]
        placed.append((name, x))
        x += hmtx[name][0]
    bp = BoundsPen(glyphs)
    for name, gx in placed:
        glyphs[name].draw(TransformPen(bp, (1, 0, 0, 1, gx, 0)))
    xmin, _, xmax, _ = bp.bounds
    dx = TEXT_CENTER_X - (xmin + xmax) / 2 * scale
    pen = SVGPathPen(glyphs, ntos=lambda v: f"{v:.2f}".rstrip("0").rstrip("."))
    for name, gx in placed:
        glyphs[name].draw(TransformPen(pen, (scale, 0, 0, -scale, dx + gx * scale, TEXT_BASELINE)))
    return pen.getCommands()


class PolygonPen(BasePen):
    """Flattens curves into polygons (one list of points per contour)."""

    def __init__(self, steps=16):
        super().__init__(None)
        self.contours, self.steps = [], steps

    def _moveTo(self, p):
        self.contours.append([p])

    def _lineTo(self, p):
        self.contours[-1].append(p)

    def _curveToOne(self, p1, p2, p3):
        p0 = self._getCurrentPoint()
        for i in range(1, self.steps + 1):
            t = i / self.steps
            mt = 1 - t
            self.contours[-1].append((
                mt**3 * p0[0] + 3 * mt**2 * t * p1[0] + 3 * mt * t**2 * p2[0] + t**3 * p3[0],
                mt**3 * p0[1] + 3 * mt**2 * t * p1[1] + 3 * mt * t**2 * p2[1] + t**3 * p3[1],
            ))

    def _qCurveToOne(self, p1, p2):
        p0 = self._getCurrentPoint()
        for i in range(1, self.steps + 1):
            t = i / self.steps
            mt = 1 - t
            self.contours[-1].append((
                mt**2 * p0[0] + 2 * mt * t * p1[0] + t**2 * p2[0],
                mt**2 * p0[1] + 2 * mt * t * p1[1] + t**2 * p2[1],
            ))


def signed_area(points) -> float:
    return sum(x0 * y1 - x1 * y0 for (x0, y0), (x1, y1) in zip(points, points[1:] + points[:1])) / 2


def fill_path(img: Image.Image, svg_d: str, color: str, transform=(1, 0, 0, 1, 0, 0), k=PNG_SCALE * SUPERSAMPLE):
    """Fills SVG path data onto img using the non-zero rule, as fonts expect.

    Fonts often draw strokes as overlapping shapes (e.g. the crossbar of "t"), so an even-odd fill
    would punch holes where they cross. Instead we keep a per-pixel winding count: each contour adds
    +1 or -1 inside itself depending on its direction, and any pixel whose count isn't 0 is filled.
    `k` scales design units to image pixels.
    """
    a, b, c, d, e, f = transform
    pen = PolygonPen()
    parse_path(svg_d, TransformPen(pen, (a * k, b * k, c * k, d * k, e * k, f * k)))
    zero = 128  # winding counts stored in an 8-bit image, offset so negatives fit
    winding = Image.new("L", img.size, zero)
    for contour in pen.contours:
        if len(contour) < 3:
            continue
        inside = Image.new("L", img.size, 0)
        ImageDraw.Draw(inside).polygon(contour, fill=1)
        op = ImageChops.add if signed_area(contour) > 0 else ImageChops.subtract
        winding = op(winding, inside)
    img.paste(color, mask=winding.point(lambda v: 0 if v == zero else 255))


# Square app icon, designed on a 192x192 grid: white camera with "TV" underneath on a blue tile.
# Fire TV shows this icon (not the banner) for apps installed outside the Amazon Appstore.
ICON = 192
ICON_RADIUS = 40
ICON_CAMERA_TRANSFORM = (4.5, 0, 0, 4.5, 42, 9)   # camera spans roughly y 36..90
ICON_TEXT, ICON_TEXT_SIZE, ICON_TEXT_BASELINE = "TV", 62, 160
ICON_SIZES = {"xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def make_icon(font: TTFont, root: Path) -> None:
    k = SUPERSAMPLE
    img = Image.new("RGBA", (ICON * k, ICON * k), (0, 0, 0, 0))
    ImageDraw.Draw(img).rounded_rectangle((0, 0, ICON * k - 1, ICON * k - 1), radius=ICON_RADIUS * k, fill=BLUE)
    fill_path(img, CAMERA, WHITE, ICON_CAMERA_TRANSFORM, k=k)
    fill_path(img, wordmark_svg_path(font, ICON_TEXT, ICON_TEXT_SIZE, ICON / 2, ICON_TEXT_BASELINE), WHITE, k=k)
    for density, px in ICON_SIZES.items():
        out = root / "app" / "src" / "main" / "res" / f"drawable-{density}" / "ic_launcher.png"
        out.parent.mkdir(parents=True, exist_ok=True)
        img.resize((px, px), Image.LANCZOS).save(out, optimize=True)
        print(f"wrote {out.relative_to(root)} ({px}x{px})")


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = Path(__file__).resolve().parent.parent
    font = load_font(sys.argv[1])
    make_icon(font, root)
    text_d = wordmark_svg_path(font)

    # Master SVG, handy for previews or future edits.
    x0, y0, x1, y1 = UNDERLINE
    r = (y1 - y0) / 2
    svg = (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">\n'
        f'  <rect width="{W}" height="{H}" fill="{BG}"/>\n'
        f'  <path transform="matrix{CAMERA_TRANSFORM}" fill="{BLUE}" d="{CAMERA}"/>\n'
        f'  <path fill="{WHITE}" d="{text_d}"/>\n'
        f'  <rect x="{x0}" y="{y0}" width="{x1 - x0}" height="{y1 - y0}" rx="{r}" fill="{BLUE}"/>\n'
        f"</svg>\n"
    )
    (root / "art" / "banner.svg").write_text(svg, encoding="utf-8")

    k = PNG_SCALE * SUPERSAMPLE
    img = Image.new("RGB", (W * k, H * k), BG)
    fill_path(img, CAMERA, BLUE, CAMERA_TRANSFORM)
    fill_path(img, text_d, WHITE)
    ImageDraw.Draw(img).rounded_rectangle((x0 * k, y0 * k, x1 * k, y1 * k), radius=r * k, fill=BLUE)
    img = img.resize((W * PNG_SCALE, H * PNG_SCALE), Image.LANCZOS)

    out = root / "app" / "src" / "main" / "res" / "drawable-xhdpi" / "banner.png"
    out.parent.mkdir(parents=True, exist_ok=True)
    img.save(out, optimize=True)
    print(f"wrote {out.relative_to(root)} ({img.size[0]}x{img.size[1]}) and art/banner.svg")


if __name__ == "__main__":
    main()
