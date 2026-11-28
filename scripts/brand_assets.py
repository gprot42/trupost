#!/usr/bin/env python3
"""Writes the Trupost icon and logo files from one description of the mark.

    python3 scripts/brand_assets.py [path/to/Inter-SemiBold.otf]

Out come the launcher icon (Android vector drawables), and under docs/brand the icon and logo as SVG. The
wordmark is drawn as outlines of Inter SemiBold (SIL Open Font License), so the SVGs need no font installed.
Needs: fontTools (pip install fonttools). PNGs are rendered from the SVGs with rsvg-convert; see docs/brand.

The mark: an envelope seen from the front, as three paper triangles, with a green tick laid across the fold.
The idea came from a Grok Imagine sketch (docs/brand/concept.jpg) and was redrawn here on a grid.
"""
import sys
from pathlib import Path

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
BRAND = ROOT / "docs/brand"
DEFAULT_FONT = "/Applications/Android Studio.app/Contents/jbr/Contents/Home/lib/fonts/Inter-SemiBold.otf"

PAPER = "#FBFAF7"
TICK = "#3DDC97"
TICK_ON_LIGHT = "#12A56B"
NIGHT_TOP = "#2B3078"
NIGHT_BOTTOM = "#14173F"
INK = "#1B1F4B"

# The mark on Android's 108-unit adaptive icon canvas; it stays inside the 66-unit safe circle around (54, 54).
# The right-hand triangle is cut back so a strip of background, as wide as the other gaps, runs along the tick.
FLAP = "M28,34H80L54,60Z"
LEFT = "M28,37L46.5,55.5L28,74Z"
RIGHT = "M80,50.8V74L68.4,62.4Z"
TICK_LINE = "M45,63L53,71L78,46"
TICK_WIDTH = 5.6
PAPER_PATHS = (FLAP, LEFT, RIGHT)


def vector(body: str, comment: str, aapt: bool = False) -> str:
    ns = '\n    xmlns:aapt="http://schemas.android.com/aapt"' if aapt else ""
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- {comment}\n     Written by scripts/brand_assets.py; change the mark there. -->\n"
        f'<vector xmlns:android="http://schemas.android.com/apk/res/android"{ns}\n'
        '    android:width="108dp"\n    android:height="108dp"\n'
        '    android:viewportWidth="108"\n    android:viewportHeight="108">\n'
        f"{body}</vector>\n"
    )


def android_mark(paper: str, tick: str) -> str:
    fills = "".join(f'    <path android:fillColor="{paper}" android:pathData="{d}" />\n' for d in PAPER_PATHS)
    stroke = (
        f'    <path\n        android:fillColor="#00000000"\n        android:strokeColor="{tick}"\n'
        f'        android:strokeWidth="{TICK_WIDTH}"\n        android:strokeLineCap="butt"\n'
        f'        android:strokeLineJoin="miter"\n        android:pathData="{TICK_LINE}" />\n'
    )
    return fills + stroke


def android_background() -> str:
    return (
        '    <path android:pathData="M0,0H108V108H0Z">\n'
        '        <aapt:attr name="android:fillColor">\n'
        '            <gradient\n                android:type="linear"\n'
        '                android:startX="14"\n                android:startY="10"\n'
        '                android:endX="94"\n                android:endY="98">\n'
        f'                <item android:offset="0" android:color="{NIGHT_TOP}" />\n'
        f'                <item android:offset="1" android:color="{NIGHT_BOTTOM}" />\n'
        "            </gradient>\n        </aapt:attr>\n    </path>\n"
    )


def svg_mark(paper: str, tick: str) -> str:
    fills = "".join(f'<path fill="{paper}" d="{d}"/>' for d in PAPER_PATHS)
    return (
        f'{fills}<path fill="none" stroke="{tick}" stroke-width="{TICK_WIDTH}" '
        f'stroke-linejoin="miter" stroke-miterlimit="4" d="{TICK_LINE}"/>'
    )


GRADIENT = (
    '<defs><linearGradient id="night" gradientUnits="userSpaceOnUse" x1="14" y1="10" x2="94" y2="98">'
    f'<stop offset="0" stop-color="{NIGHT_TOP}"/><stop offset="1" stop-color="{NIGHT_BOTTOM}"/>'
    "</linearGradient></defs>"
)


def icon_svg(radius: float) -> str:
    """The full icon on a square (radius 0, for the Play listing) or a rounded tile (for the logo and docs).

    The launcher shows the middle 72 of the 108 units, so that is the view here as well.
    """
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72" width="512" height="512">'
        f'{GRADIENT}<rect x="18" y="18" width="72" height="72" rx="{radius}" fill="url(#night)"/>'
        f"{svg_mark(PAPER, TICK)}</svg>\n"
    )


def word(font: TTFont, text: str, x: float, baseline: float, size: float, tracking: float) -> tuple[str, float]:
    """The outline of [text] as SVG path data, and the x where it ends."""
    glyphs = font.getGlyphSet()
    cmap = font.getBestCmap()
    scale = size / font["head"].unitsPerEm
    parts = []
    for char in text:
        name = cmap[ord(char)]
        pen = SVGPathPen(glyphs, ntos=lambda v: f"{v:.2f}".rstrip("0").rstrip("."))
        glyphs[name].draw(TransformPen(pen, (scale, 0, 0, -scale, x, baseline)))
        parts.append(pen.getCommands())
        x += glyphs[name].width * scale + tracking
    return "".join(parts), x - tracking


def logo_svg(font: TTFont, on_dark: bool) -> str:
    """The mark on its tile, then the name: "tru" in green, "post" in ink (or paper on dark)."""
    size, baseline, start = 46.0, 52.5, 88.0
    tru, mid = word(font, "tru", start, baseline, size, -0.9)
    post, end = word(font, "post", mid - 0.9, baseline, size, -0.9)
    width = round(end + 8)
    tile = (
        '<g transform="translate(-10 -18)">'
        f'<rect x="18" y="18" width="72" height="72" rx="17" fill="url(#night)"/>{svg_mark(PAPER, TICK)}</g>'
    )
    ring = f'<rect x="8.5" y="0.5" width="71" height="71" rx="16.5" fill="none" stroke="{PAPER}" stroke-opacity=".18"/>'
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} 72" width="{width * 4}" height="288" '
        'role="img" aria-label="Trupost">'
        f"{GRADIENT}{tile}{ring if on_dark else ''}"
        f'<path fill="{TICK if on_dark else TICK_ON_LIGHT}" d="{tru}"/>'
        f'<path fill="{PAPER if on_dark else INK}" d="{post}"/></svg>\n'
    )


def main() -> None:
    font = TTFont(sys.argv[1] if len(sys.argv) > 1 else DEFAULT_FONT)
    drawable = RES / "drawable"
    (drawable / "ic_launcher_foreground.xml").write_text(vector(
        android_mark(PAPER, TICK),
        "App icon: an envelope as three paper triangles, with a green tick across the fold.\n"
        "     Everything stays inside the 66dp adaptive-icon safe zone (a circle of radius 33 around 54,54).",
    ))
    (drawable / "ic_launcher_background.xml").write_text(vector(
        android_background(), "Night indigo, lighter at the top-left, so the icon has some depth.", aapt=True,
    ))
    (drawable / "ic_launcher_monochrome.xml").write_text(vector(
        android_mark("#FFFFFF", "#FFFFFF"),
        "One-colour version for Android's themed icons: the system tints every opaque pixel.\n"
        "     The gaps between the pieces are real gaps, so the shape survives in one colour.",
    ))
    BRAND.mkdir(parents=True, exist_ok=True)
    (BRAND / "icon.svg").write_text(icon_svg(17))
    (BRAND / "icon-square.svg").write_text(icon_svg(0))
    (BRAND / "logo.svg").write_text(logo_svg(font, on_dark=False))
    (BRAND / "logo-on-dark.svg").write_text(logo_svg(font, on_dark=True))


if __name__ == "__main__":
    main()
