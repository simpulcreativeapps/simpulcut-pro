#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes SimpulCut's own animated title templates as Lottie JSON.

The templates are ours (AGPL-3.0-or-later, like the app), drawn here in code
rather than exported from an animation tool, so every one follows the same
rules the engine relies on:

- 1080 x 1080, 30 fps, 3 s (90 frames): in by 0.6 s, held, out from 2.4 s.
  The engine stretches the hold, never the in and out, to the clip's length.
- the words live in text layers named `TITLE` and (where there is one)
  `SUBTITLE`, set in the font family `Title` / `Subtitle`; the engine
  replaces the words, the font and the colour before it loads the JSON;
- the coloured shapes are fills named `ACCENT`, recoloured the same way;
- nothing outside the 0..1080 square, transparent everywhere else.

Usage: make_templates.py <out dir>   (writes <id>.json and templates.json)
"""

import json
import sys
from pathlib import Path

FPS = 30
W = H = 1080
OUT = 90  # frames
IN_END = 18  # 0.6 s
OUT_START = 72  # 2.4 s
CX, CY = W / 2, H / 2

WHITE = [1, 1, 1]
ACCENT = [1.0, 0.82, 0.18]  # warm yellow
DARK = [0.08, 0.08, 0.1]

EASE_OUT = {"o": {"x": [0.2], "y": [0.0]}, "i": {"x": [0.1], "y": [1.0]}}
EASE_IN = {"o": {"x": [0.7], "y": [0.0]}, "i": {"x": [0.8], "y": [1.0]}}
LINEAR = {"o": {"x": [0.0], "y": [0.0]}, "i": {"x": [1.0], "y": [1.0]}}
HOLD = {"h": 1}


def static(v):
    return {"a": 0, "k": v}


def anim(*frames):
    """frames: (t, value, ease) ... ; the last one's ease is ignored."""
    ks = []
    for n, (t, v, ease) in enumerate(frames):
        k = {"t": t, "s": v if isinstance(v, list) else [v]}
        if n + 1 < len(frames):
            k.update(ease)
        ks.append(k)
    return {"a": 1, "k": ks}


def transform(p=None, a=None, s=None, r=None, o=None):
    return {
        "o": o or static(100),
        "r": r or static(0),
        "p": p or static([CX, CY, 0]),
        "a": a or static([0, 0, 0]),
        "s": s or static([100, 100, 100]),
    }


def text_layer(ind, name, words, size, family, colour, ks, parent=None, tracking=0):
    layer = {
        "ddd": 0,
        "ind": ind,
        "ty": 5,
        "nm": name,
        "sr": 1,
        "ks": ks,
        "ao": 0,
        "ip": 0,
        "op": OUT,
        "st": 0,
        "bm": 0,
        "t": {
            "d": {
                "k": [
                    {
                        "s": {
                            "s": size,
                            "f": family,
                            "t": words,
                            "j": 2,
                            "tr": tracking,
                            "lh": round(size * 1.2, 1),
                            "ls": 0,
                            "fc": colour,
                        },
                        "t": 0,
                    }
                ]
            },
            "p": {},
            "m": {"g": 1, "a": static([0, 0])},
            "a": [],
        },
    }
    if parent is not None:
        layer["parent"] = parent
    return layer


def rect(name, size, colour, radius=0, position=(0, 0), tr=None, opacity=100):
    return {
        "ty": "gr",
        "nm": name,
        "it": [
            {"ty": "rc", "d": 1, "s": size if isinstance(size, dict) else static(list(size)), "p": static(list(position)), "r": static(radius)},
            {"ty": "fl", "nm": name, "c": static(colour + [1.0]), "o": static(opacity), "r": 1},
            tr or {"ty": "tr", "p": static([0, 0]), "a": static([0, 0]), "s": static([100, 100]), "r": static(0), "o": static(100)},
        ],
    }


def shape_layer(ind, name, shapes, ks, parent=None):
    layer = {"ddd": 0, "ind": ind, "ty": 4, "nm": name, "sr": 1, "ks": ks, "ao": 0, "shapes": shapes, "ip": 0, "op": OUT, "st": 0, "bm": 0}
    if parent is not None:
        layer["parent"] = parent
    return layer


def fade_in_out():
    return anim((0, 0, EASE_OUT), (IN_END, 100, HOLD), (OUT_START, 100, EASE_IN), (OUT, 0, LINEAR))


def doc(name, layers, fonts):
    return {
        "v": "5.7.4",
        "fr": FPS,
        "ip": 0,
        "op": OUT,
        "w": W,
        "h": H,
        "nm": name,
        "ddd": 0,
        "assets": [],
        "fonts": {"list": [{"fName": f, "fFamily": f, "fStyle": "Bold", "ascent": 75} for f in fonts]},
        "layers": layers,
        "markers": [],
    }


# ── the templates ───────────────────────────────────────────────────────


def pop_in():
    s = anim((0, [0, 0, 100], EASE_OUT), (12, [112, 112, 100], EASE_OUT), (IN_END, [100, 100, 100], HOLD), (OUT_START, [100, 100, 100], EASE_IN), (OUT, [0, 0, 100], LINEAR))
    return doc("Pop In", [text_layer(1, "TITLE", "Your title", 120, "Title", WHITE, transform(s=s))], ["Title"])


def slide_up():
    p = anim((0, [CX, CY + 220, 0], EASE_OUT), (IN_END, [CX, CY, 0], HOLD), (OUT_START, [CX, CY, 0], EASE_IN), (OUT, [CX, CY - 220, 0], LINEAR))
    return doc("Slide Up", [text_layer(1, "TITLE", "Your title", 110, "Title", WHITE, transform(p=p, o=fade_in_out()))], ["Title"])


def zoom_out():
    s = anim((0, [170, 170, 100], EASE_OUT), (IN_END, [100, 100, 100], HOLD), (OUT_START, [100, 100, 100], EASE_IN), (OUT, [85, 85, 100], LINEAR))
    return doc("Zoom Out", [text_layer(1, "TITLE", "Your title", 120, "Title", WHITE, transform(s=s, o=fade_in_out()))], ["Title"])


def bounce():
    p = anim(
        (0, [CX, -120, 0], EASE_IN),
        (10, [CX, CY, 0], EASE_OUT),
        (15, [CX, CY - 70, 0], EASE_IN),
        (20, [CX, CY, 0], EASE_OUT),
        (24, [CX, CY - 20, 0], EASE_IN),
        (28, [CX, CY, 0], HOLD),
        (OUT_START, [CX, CY, 0], EASE_IN),
        (OUT, [CX, H + 150, 0], LINEAR),
    )
    return doc("Bounce", [text_layer(1, "TITLE", "Your title", 120, "Title", WHITE, transform(p=p))], ["Title"])


def highlight_bar():
    bar_scale = anim((0, [0, 100, 100], EASE_OUT), (12, [100, 100, 100], HOLD), (OUT_START + 6, [100, 100, 100], EASE_IN), (OUT, [0, 100, 100], LINEAR))
    bar = shape_layer(2, "BAR", [rect("ACCENT", (760, 150), ACCENT, radius=12)], transform(p=static([CX, CY - 36, 0]), s=bar_scale))
    text_o = anim((0, 0, HOLD), (8, 0, EASE_OUT), (IN_END, 100, HOLD), (OUT_START, 100, EASE_IN), (OUT_START + 8, 0, LINEAR))
    title = text_layer(1, "TITLE", "Your title", 100, "Title", DARK, transform(o=text_o))
    return doc("Highlight Bar", [title, bar], ["Title"])


def lower_third():
    bar_p = anim((0, [-420, 820, 0], EASE_OUT), (14, [330, 820, 0], HOLD), (OUT_START, [330, 820, 0], EASE_IN), (OUT, [-420, 820, 0], LINEAR))
    bar = shape_layer(4, "BAR", [rect("ACCENT", (620, 12), ACCENT, radius=6)], transform(p=bar_p))
    plate_p = anim((0, [-420, 880, 0], EASE_OUT), (16, [330, 880, 0], HOLD), (OUT_START, [330, 880, 0], EASE_IN), (OUT, [-420, 880, 0], LINEAR))
    plate = shape_layer(3, "PLATE", [rect("PLATE", (620, 130), DARK, radius=8, opacity=82)], transform(p=plate_p))
    t_o = anim((0, 0, HOLD), (10, 0, EASE_OUT), (20, 100, HOLD), (OUT_START - 4, 100, EASE_IN), (OUT_START + 6, 0, LINEAR))
    title = text_layer(2, "TITLE", "Your name", 56, "Title", WHITE, transform(p=static([330, 878, 0]), o=t_o))
    sub_o = anim((0, 0, HOLD), (14, 0, EASE_OUT), (24, 100, HOLD), (OUT_START - 8, 100, EASE_IN), (OUT_START + 2, 0, LINEAR))
    subtitle = text_layer(1, "SUBTITLE", "What you do", 34, "Subtitle", [0.85, 0.85, 0.88], transform(p=static([330, 924, 0]), o=sub_o))
    return doc("Lower Third", [subtitle, title, plate, bar], ["Title", "Subtitle"])


def follow_button():
    s = anim((0, [0, 0, 100], EASE_OUT), (10, [115, 115, 100], EASE_OUT), (16, [100, 100, 100], HOLD), (40, [100, 100, 100], EASE_OUT), (44, [92, 92, 100], EASE_OUT), (48, [100, 100, 100], HOLD), (OUT_START, [100, 100, 100], EASE_IN), (OUT, [0, 0, 100], LINEAR))
    button = shape_layer(2, "BUTTON", [rect("ACCENT", (520, 150), [0.92, 0.16, 0.2], radius=75)], transform(p=static([CX, CY, 0]), s=s))
    title = text_layer(1, "TITLE", "FOLLOW", 72, "Title", WHITE, transform(p=static([0, 26, 0])), parent=2, tracking=60)
    return doc("Follow Button", [title, button], ["Title"])


def typewriter():
    # A mask on the words grows a letter's width at a time: a typewriter
    # without depending on per-character text animators.
    steps = 12
    frames = []
    for n in range(steps + 1):
        frames.append((int(n * IN_END / steps), [-480 + n * (960 / steps), 0], HOLD))
    frames.append((OUT_START, [480, 0], EASE_IN))
    frames.append((OUT, [-480, 0], LINEAR))
    mask_shape = {
        "a": 0,
        "k": {"i": [[0, 0], [0, 0], [0, 0], [0, 0]], "o": [[0, 0], [0, 0], [0, 0], [0, 0]], "v": [[-480, -150], [480, -150], [480, 150], [-480, 150]], "c": True},
    }
    title = text_layer(1, "TITLE", "Your title", 110, "Title", WHITE, transform())
    # the matte: a rectangle whose right edge walks across, parented to the words
    edge = anim(*[(t, [x + 480, 0], e) for (t, (x, _), e) in frames])
    matte = shape_layer(2, "MATTE", [rect("MATTE", (960, 300), WHITE, position=(0, -30), tr={"ty": "tr", "p": edge, "a": static([480, 0]), "s": static([100, 100]), "r": static(0), "o": static(100)})], transform())
    matte["td"] = 1
    title["tt"] = 1
    del mask_shape
    return doc("Typewriter", [matte, title], ["Title"])


def split_reveal():
    top_p = anim((0, [CX, CY - 2, 0], EASE_OUT), (IN_END, [CX, CY - 160, 0], HOLD), (OUT_START, [CX, CY - 160, 0], EASE_IN), (OUT, [CX, CY - 2, 0], LINEAR))
    bot_p = anim((0, [CX, CY + 2, 0], EASE_OUT), (IN_END, [CX, CY + 160, 0], HOLD), (OUT_START, [CX, CY + 160, 0], EASE_IN), (OUT, [CX, CY + 2, 0], LINEAR))
    line_s = anim((0, [0, 100, 100], EASE_OUT), (10, [100, 100, 100], HOLD), (OUT_START + 8, [100, 100, 100], EASE_IN), (OUT, [0, 100, 100], LINEAR))
    top = shape_layer(3, "TOP", [rect("ACCENT", (820, 6), ACCENT)], transform(p=top_p, s=line_s))
    bottom = shape_layer(4, "BOTTOM", [rect("ACCENT", (820, 6), ACCENT)], transform(p=bot_p, s=line_s))
    t_s = anim((0, [100, 0, 100], EASE_OUT), (IN_END, [100, 100, 100], HOLD), (OUT_START, [100, 100, 100], EASE_IN), (OUT, [100, 0, 100], LINEAR))
    title = text_layer(1, "TITLE", "Your title", 120, "Title", WHITE, transform(s=t_s))
    sub = text_layer(2, "SUBTITLE", "a short line under it", 40, "Subtitle", [0.9, 0.9, 0.92], transform(p=static([CX, CY + 110, 0]), o=fade_in_out()))
    return doc("Split Reveal", [title, sub, top, bottom], ["Title", "Subtitle"])


def underline():
    # the line draws itself under the words with a trim path
    trim = {
        "ty": "tm",
        "s": static(0),
        "e": anim((0, 0, HOLD), (6, 0, EASE_OUT), (22, 100, HOLD), (OUT_START, 100, EASE_IN), (OUT, 0, LINEAR)),
        "o": static(0),
        "m": 1,
    }
    path = {
        "ty": "gr",
        "nm": "LINE",
        "it": [
            {"ty": "sh", "ks": static({"i": [[0, 0], [0, 0]], "o": [[0, 0], [0, 0]], "v": [[-380, 0], [380, 0]], "c": False})},
            trim,
            {"ty": "st", "nm": "ACCENT", "c": static(ACCENT + [1.0]), "o": static(100), "w": static(14), "lc": 2, "lj": 2},
            {"ty": "tr", "p": static([0, 0]), "a": static([0, 0]), "s": static([100, 100]), "r": static(0), "o": static(100)},
        ],
    }
    line = shape_layer(2, "UNDERLINE", [path], transform(p=static([CX, CY + 40, 0])))
    title = text_layer(1, "TITLE", "Your title", 110, "Title", WHITE, transform(o=fade_in_out()))
    return doc("Underline", [title, line], ["Title"])


TEMPLATES = [
    ("pop-in", pop_in, "Pops in, holds, pops out.", False),
    ("slide-up", slide_up, "Rises in from below and leaves upward.", False),
    ("zoom-out", zoom_out, "Settles from big to its size.", False),
    ("bounce", bounce, "Drops in and bounces to rest.", False),
    ("typewriter", typewriter, "Typed out a letter at a time.", False),
    ("highlight-bar", highlight_bar, "A marker bar sweeps behind the words.", False),
    ("underline", underline, "A line draws itself under the words.", False),
    ("split-reveal", split_reveal, "Two lines part to reveal the title.", True),
    ("lower-third", lower_third, "A name and a line, bottom left.", True),
    ("follow-button", follow_button, "A round button that pops and taps.", False),
]


def main():
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    index = []
    for slug, make, description, subtitle in TEMPLATES:
        d = make()
        (out / f"{slug}.json").write_text(json.dumps(d, separators=(",", ":")), encoding="utf-8", newline="\n")
        index.append(
            {
                "id": f"capcraft.title-{slug}",
                "file": f"{slug}.json",
                "name": d["nm"],
                "description": description,
                "subtitle": subtitle,
                "seconds": OUT / FPS,
                "in_end": IN_END / FPS,
                "out_start": OUT_START / FPS,
            }
        )
    (out / "templates.json").write_text(json.dumps(index, indent=2), encoding="utf-8", newline="\n")
    print(f"{len(index)} templates")


if __name__ == "__main__":
    main()
