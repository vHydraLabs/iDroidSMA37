# SPDX-License-Identifier: GPL-3.0-or-later

# /// script
# requires-python = ">=3.11"
# ///
"""Writes Hydra 18's picture, an original drawing of a three-headed hydra with "18" on its
body, in the forms it is used in:

  app/res/drawable/ic_launcher_foreground.xml   the launcher icon
  app/res/drawable/ic_launcher_monochrome.xml   one colour for themed icons: the eyes are holes
  assets/hydra18-logo.svg                       the same picture for the web, and the source of
                                                the icon of the app's assistant inside iOS
                                                (scripts/build-installer.sh splits its colours)

The shapes and numbers are those of app/src/dev/idroid/panel/BootAnimation.java, in its
units (x = 0 the hydra's middle, y down); change them there and here together.

usage: python3 tools/gen_logo.py      (from anywhere; writes into the repository)
"""
import os

TEAL, WHITE, BLACK = "#2EC4B6", "#F5F5F7", "#000000"

NECK_WIDTH, HEAD, EYE = 30, 26, 6
EYE_DX, EYE_DY = 10, -3
HEADS = ((-78, -86), (0, -118), (78, -86))
# Each neck is one cubic from inside the body to the middle of its head.
NECKS = (
    "M-36,30C-80,10 -92,-30 -78,-86",
    "M0,10C-18,-30 18,-70 0,-118",
    "M36,30C80,10 92,-30 78,-86",
)
BODY = "M-72,74C-72,28 -40,-4 0,-4C40,-4 72,28 72,74Z"
# "18", as strokes on the body.
DIGITS = "M-22,30L-12,22L-12,60M13,22A9,9 0 1 0 13,40A9,9 0 1 0 13,22M13,40A10,10 0 1 0 13,60A10,10 0 1 0 13,40"
DIGIT_WIDTH = 7

# In the icon's 108 x 108 canvas (the launcher shows its middle 72 x 72, masked): the
# picture's middle (it reaches from -144 to 74) at the canvas's, 0.25 dp to a unit.
UNIT, MIDDLE_Y = 0.25, -35


def circle(x, y, r):
    return f"M{x - r},{y}A{r},{r} 0 1 0 {x + r},{y}A{r},{r} 0 1 0 {x - r},{y}Z"


HEAD_PATHS = [circle(x, y, HEAD) for x, y in HEADS]
EYES = [circle(x + side * EYE_DX, y + EYE_DY, EYE) for x, y in HEADS for side in (-1, 1)]


def fill(colour, data, even_odd=False):
    rule = ' android:fillType="evenOdd"' if even_odd else ""
    return f'<path android:fillColor="{colour}"{rule} android:pathData="{data}" />'


def stroke(colour, width, data):
    return (f'<path android:strokeColor="{colour}" android:strokeWidth="{width}"'
            f' android:strokeLineCap="round" android:strokeLineJoin="round" android:pathData="{data}" />')


def drawable(what, lines):
    body = "\n".join("        " + line for line in lines)
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Written by tools/gen_logo.py: Hydra 18's picture, {what}. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group
        android:translateX="54"
        android:translateY="{54 - MIDDLE_Y * UNIT:g}"
        android:scaleX="{UNIT}"
        android:scaleY="{UNIT}">
{body}
    </group>
</vector>
"""


def foreground():
    return drawable("in its colours",
                    [stroke(TEAL, NECK_WIDTH, d) for d in NECKS]
                    + [fill(TEAL, d) for d in HEAD_PATHS] + [fill(TEAL, BODY)]
                    + [fill(WHITE, "".join(EYES)), stroke(WHITE, DIGIT_WIDTH, DIGITS)])


def monochrome():
    # One path a head, its eyes holes in it.
    return drawable("in one colour",
                    [stroke(WHITE, NECK_WIDTH, d) for d in NECKS]
                    + [fill(WHITE, head + EYES[2 * i] + EYES[2 * i + 1], True) for i, head in enumerate(HEAD_PATHS)]
                    + [fill(WHITE, BODY)])


def logo_svg():
    """One element a line, each in one colour: build-installer.sh splits the layers by line."""
    def line(colour, width, data):
        return (f'<path fill="none" stroke="{colour}" stroke-width="{width}" stroke-linecap="round"'
                f' stroke-linejoin="round" d="{data}"/>')

    def solid(colour, data):
        return f'<path fill="{colour}" d="{data}"/>'

    parts = ([line(TEAL, NECK_WIDTH, d) for d in NECKS]
             + [solid(TEAL, d) for d in HEAD_PATHS] + [solid(TEAL, BODY)]
             + [solid(WHITE, "".join(EYES)), line(WHITE, DIGIT_WIDTH, DIGITS)])
    body = "\n".join(parts)
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="-200 -200 400 400" width="400" height="400" role="img" aria-label="Hydra 18">
<title>Hydra 18</title>
<rect x="-200" y="-200" width="400" height="400" rx="44" fill="{BLACK}"/>
<g transform="translate(0 35)">
{body}
</g>
</svg>
"""


def outputs():
    return {
        "app/res/drawable/ic_launcher_foreground.xml": foreground(),
        "app/res/drawable/ic_launcher_monochrome.xml": monochrome(),
        "assets/hydra18-logo.svg": logo_svg(),
    }


def main():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    for path, text in outputs().items():
        os.makedirs(os.path.dirname(os.path.join(root, path)), exist_ok=True)
        with open(os.path.join(root, path), "w") as f:
            f.write(text)


if __name__ == "__main__":
    main()
