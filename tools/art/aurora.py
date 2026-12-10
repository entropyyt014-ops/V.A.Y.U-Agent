#!/usr/bin/env python3
"""
Aurora bot art: one set of shapes, written out as Android VectorDrawables (the app) and SVG (previews).

    python3 tools/art/aurora.py            # writes app/src/main/res/drawable/aurora_*.xml and docs/assets/*.svg
    python3 tools/art/aurora.py --svg DIR  # also writes SVG previews to DIR

Every pose shares the head, so one eyes layer (aurora_eyes) fits all of them: the app blinks and
turns the eyes by moving that one small layer, never by redrawing the bot.
Viewport is 120 x 120. The pointing pose's fingertip (the cursor hotspot) is at HOTSPOT.
"""
import os
import sys

INK, WHITE, SHADE, YELLOW, POD, GROUND = "#1A1A1A", "#FFFFFF", "#E6E1D6", "#FFD84D", "#EFEBE3", "#E9E4DA"
SW = 3.4  # outline width
HOTSPOT = (113, 113)


def rrect(x0, y0, x1, y1, r):
    return (f"M{x0 + r},{y0} H{x1 - r} A{r},{r} 0 0 1 {x1},{y0 + r} V{y1 - r} A{r},{r} 0 0 1 {x1 - r},{y1} "
            f"H{x0 + r} A{r},{r} 0 0 1 {x0},{y1 - r} V{y0 + r} A{r},{r} 0 0 1 {x0 + r},{y0} Z")


def ellipse(cx, cy, rx, ry):
    return f"M{cx - rx},{cy} A{rx},{ry} 0 1 0 {cx + rx},{cy} A{rx},{ry} 0 1 0 {cx - rx},{cy} Z"


HEAD = (27, 24, 93, 80, 24)
BODY = (41, 71, 79, 103, 13)
VISOR = (35, 37, 85, 67, 15)
EYES = [(50, 52.5), (70, 52.5)]
EYE_R = (5.4, 7.6)


# ---------------------------------------------------------------- primitives -> (svg, vector) pairs

class Art:
    def __init__(self):
        self.svg, self.vd = [], []

    def path(self, d, fill=None, stroke=None, width=SW, alpha=1.0):
        a = [f'd="{d}"', f'fill="{fill or "none"}"']
        v = [f'android:pathData="{d}"']
        if fill:
            v.append(f'android:fillColor="{fill}"')
        if stroke:
            a += [f'stroke="{stroke}"', f'stroke-width="{width}"', 'stroke-linecap="round"', 'stroke-linejoin="round"']
            v += [f'android:strokeColor="{stroke}"', f'android:strokeWidth="{width}"',
                  'android:strokeLineCap="round"', 'android:strokeLineJoin="round"']
        if alpha != 1.0:
            a.append(f'opacity="{alpha}"')
            v.append(f'android:fillAlpha="{alpha}"' if fill else f'android:strokeAlpha="{alpha}"')
        self.svg.append(f"<path {' '.join(a)}/>")
        self.vd.append(f"<path {' '.join(v)} />")

    def outlined(self, d, fill=WHITE):
        self.path(d, fill=fill, stroke=INK)

    def limb(self, d, width=10.5):
        """An outlined capsule along d: thick ink stroke under a thinner white one."""
        self.path(d, stroke=INK, width=width + 2 * SW)
        self.path(d, stroke=WHITE, width=width)

    def shaded(self, shape, dx=-4.5, dy=-5.5):
        """White shape with a soft crescent of shade on its lower right, then the outline."""
        self.svg.append(f'<clipPath id="c{len(self.svg)}"><path d="{shape}"/></clipPath>'
                        f'<g clip-path="url(#c{len(self.svg)})"><path d="{shape}" fill="{SHADE}"/>'
                        f'<path d="{shape}" fill="{WHITE}" transform="translate({dx},{dy})"/></g>')
        self.vd.append(f'<group><clip-path android:pathData="{shape}" />'
                       f'<path android:pathData="{shape}" android:fillColor="{SHADE}" />'
                       f'<group android:translateX="{dx}" android:translateY="{dy}">'
                       f'<path android:pathData="{shape}" android:fillColor="{WHITE}" /></group></group>')
        self.path(shape, stroke=INK)


def antenna(a):
    a.path("M60,24 C60.5,19 58.5,16 60,11.5", stroke=INK)
    a.path(ellipse(60, 8, 4.6, 4.6), fill=YELLOW, stroke=INK, width=2.8)


def head(a, eyes=False):
    for x0 in (19, 91):
        a.outlined(rrect(x0, 40, x0 + 10, 64, 5), fill=POD)
    a.shaded(rrect(*HEAD))
    a.path(rrect(*VISOR), fill=INK)
    a.path("M42,45.5 Q43.5,41.5 48.5,41.2", stroke=WHITE, width=2.2, alpha=0.45)
    if eyes:
        eyes_layer(a)


def eyes_layer(a):
    for cx, cy in EYES:
        a.path(ellipse(cx, cy, *EYE_R), fill=WHITE)


def legs(a):
    a.outlined(rrect(47, 96, 56.5, 110, 4.7))
    a.outlined(rrect(63.5, 96, 73, 110, 4.7))


def body(a):
    a.shaded(rrect(*BODY), dx=-3, dy=-4)


def pose_wave(a):
    a.path(ellipse(60, 114, 27, 3.6), fill=GROUND)
    legs(a)
    a.limb("M44,82 Q36,88 34,97")
    body(a)
    a.limb("M77,84 Q96,84 104,72")
    a.outlined(ellipse(106, 68, 6.6, 6.6))
    a.path("M110.5,56 Q114.5,59 115,64", stroke=INK, width=2.4)  # wave marks
    a.path("M112.5,51 Q117,55 117,61.5", stroke=INK, width=2.4, alpha=0.45)
    antenna(a)
    head(a)


def pose_work(a):
    a.path(ellipse(60, 114, 27, 3.6), fill=GROUND)
    legs(a)
    body(a)
    # A little tablet held in front, a pencil in the right hand.
    a.path("M41,104 L45,86 L79,86 L83,104 Z", fill=WHITE, stroke=INK)
    a.path("M51,93 H73", stroke="#BDB7AA", width=2.2)
    a.path("M50,98.5 H67", stroke="#BDB7AA", width=2.2)
    a.outlined(ellipse(43.5, 95, 5.6, 5.6))
    a.path("M78,96 L90,80", stroke=INK, width=7.2 + 2 * 2.2)
    a.path("M78,96 L90,80", stroke=YELLOW, width=7.2)
    a.path("M90,80 L93,75.8", stroke=INK, width=2.6)
    a.outlined(ellipse(79, 95, 5.6, 5.6))
    antenna(a)
    head(a)


def pose_point(a):
    legs(a)
    a.limb("M44,82 Q37,87 35,95")
    body(a)
    a.limb("M76,85 Q91,89 99,99")
    a.limb("M104,104 L110.5,110.5", width=5)
    a.outlined(ellipse(100.5, 100.5, 7, 7))  # index finger; its tip is the hotspot
    antenna(a)
    head(a)


def pose_logo(a):
    antenna(a)
    head(a, eyes=True)


# ---------------------------------------------------------------- output

def vector(a, size_dp=120, vw=120, vh=120, tx=0, ty=0):
    inner = "\n    ".join(a.vd)
    if tx or ty:
        inner = f'<group android:translateX="{tx}" android:translateY="{ty}">\n    {inner}\n    </group>'
    return (f'<?xml version="1.0" encoding="utf-8"?>\n'
            f'<!-- Generated by tools/art/aurora.py: edit the script, not this file. -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{size_dp}dp" android:height="{round(size_dp * vh / vw)}dp"\n'
            f'    android:viewportWidth="{vw}" android:viewportHeight="{vh}">\n    {inner}\n</vector>\n')


def svg(a, vw=120, vh=120, tx=0, ty=0, scale=1.0, size=None, bg=""):
    w, h = size or (vw * 3, vh * 3)
    zoom = f" scale({scale})" if scale != 1.0 else ""
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vw} {vh}" width="{w}" height="{h}">{bg}'
            f'<g transform="translate({tx},{ty}){zoom}">{"".join(a.svg)}</g></svg>')


def docs_assets():
    """Art for the README (docs/assets): the face on a sunflower tile, and the three poses on a card."""
    out = {}
    lg = Art(); pose_logo(lg)
    tile = (f'<rect x="5" y="5" width="150" height="150" rx="42" fill="{YELLOW}" stroke="{INK}" stroke-width="5"/>'
            f'<ellipse cx="80" cy="141" rx="40" ry="5" fill="{INK}" opacity="0.12"/>')
    # The face spans about x 17..103, y 3..82 in its own units; centre it on the tile at 1.35x.
    out["aurora-logo"] = svg(lg, 160, 160, tx=80 - 60 * 1.35, ty=86 - 43 * 1.35, scale=1.35, size=(320, 320), bg=tile)
    # The three poses on a paper card, so the ink outlines also read on GitHub's dark theme.
    groups = []
    for i, fn in enumerate((pose_wave, pose_point, pose_work)):
        a = Art(); fn(a); eyes_layer(a)
        body = "".join(a.svg).replace('id="c', f'id="p{i}c').replace('url(#c', f'url(#p{i}c')
        groups.append(f'<g transform="translate({22 + i * 126},14)">{body}</g>')
    card = f'<rect x="3" y="3" width="414" height="144" rx="30" fill="#FAF7F0" stroke="{INK}" stroke-width="3"/>'
    out["aurora-lineup"] = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 420 150" width="840" height="300">'
                            f'{card}{"".join(groups)}</svg>')
    return out


def launcher_fg():
    # 108 x 108 adaptive icon; keep the head inside the 66 dp safe circle.
    a = Art()
    pose_logo(a)
    return a


def stat_icon():
    # Notification icon: white silhouette, visor and eyes cut out (even-odd).
    head_d = rrect(4, 6, 20, 20, 6)
    visor = rrect(6.5, 9.5, 17.5, 16.5, 3.5)
    eyes = ellipse(10, 13, 1.3, 1.8) + " " + ellipse(14, 13, 1.3, 1.8)
    ant = rrect(11.2, 2.5, 12.8, 6.5, 0.8) + " " + ellipse(12, 2.2, 1.6, 1.6)
    return ('<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/art/aurora.py -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">\n'
            f'    <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd" android:pathData="{head_d} {visor} {ant}" />\n'
            f'    <path android:fillColor="#FFFFFFFF" android:pathData="{eyes}" />\n</vector>\n')


def main():
    root = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..")
    out = os.path.join(root, "app", "src", "main", "res", "drawable")
    svg_dir = sys.argv[sys.argv.index("--svg") + 1] if "--svg" in sys.argv else None
    poses = {"aurora_wave": pose_wave, "aurora_work": pose_work, "aurora_point": pose_point}
    files = {}
    previews = {}
    for name, fn in poses.items():
        a = Art(); fn(a)
        files[name] = vector(a)
        b = Art(); fn(b); eyes_layer(b)
        previews[name] = svg(b)
    e = Art(); eyes_layer(e)
    files["aurora_eyes"] = vector(e)
    lg = Art(); pose_logo(lg)
    files["aurora_logo"] = vector(lg, size_dp=46, vw=88, vh=84, tx=-16, ty=-1)
    previews["aurora_logo"] = svg(lg, 88, 84, -16, -1)
    files["ic_launcher_fg"] = vector(launcher_fg(), size_dp=108, vw=150, vh=150, tx=15, ty=32)
    previews["ic_launcher_fg"] = svg(launcher_fg(), 150, 150, 15, 32)
    files["ic_stat_vayu"] = stat_icon()
    for name, text in files.items():
        with open(os.path.join(out, name + ".xml"), "w") as f:
            f.write(text)
    docs = os.path.join(root, "docs", "assets")
    os.makedirs(docs, exist_ok=True)
    for name, text in docs_assets().items():
        with open(os.path.join(docs, name + ".svg"), "w") as f:
            f.write(text + "\n")
    if svg_dir:
        os.makedirs(svg_dir, exist_ok=True)
        for name, text in previews.items():
            with open(os.path.join(svg_dir, name + ".svg"), "w") as f:
                f.write(text)
    print("wrote", ", ".join(files))


if __name__ == "__main__":
    main()
