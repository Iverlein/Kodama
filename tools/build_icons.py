#!/usr/bin/env python3
"""Build Kodama's icons from the painted originals in art/icon/.

  tools/build_icons.py [--keyed art/icon/kodama-foreground-keyed.png]

Inputs: art/icon/kodama-foreground.png (pine on a flat #FF00FF key; keyed to
alpha first with `gemini-paint key`, or any keyer, into the --keyed file) and
art/icon/kodama-store.png (pine on gold leaf). Outputs:

- res/drawable-nodpi/ic_launcher_foreground.png: the pine scaled into the
  adaptive icon's safe circle (66 of 108 dp) on a 432 px canvas;
- res/drawable-nodpi/ic_launcher_monochrome.png: its alpha as one colour, for
  themed icons;
- res/values/ic_launcher_background.xml: the gold leaf's median colour, sampled
  from the store painting's border;
- res/drawable-nodpi/ic_stat_kodama.png: the notification icon, the pine's
  silhouette at 96 px (24 dp at xxxhdpi);
- fastlane/metadata/android/en-US/images/icon.png: the store painting at 512 px.

Nothing is drawn: every pixel comes from the paintings. Needs Pillow and numpy.
"""
import argparse
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/main/res"
ART = ROOT / "art/icon"
CANVAS = 432          # 108 dp at xxxhdpi
SAFE = 0.62           # share of the canvas the pine's bounding box may take (safe circle is 66/108)


def bbox(alpha: np.ndarray, floor: int = 24):
    ys, xs = np.nonzero(alpha > floor)
    return xs.min(), ys.min(), xs.max() + 1, ys.max() + 1


def fit(img: Image.Image, size: int, share: float) -> Image.Image:
    a = np.asarray(img)[..., 3]
    x0, y0, x1, y1 = bbox(a)
    crop = img.crop((x0, y0, x1, y1))
    scale = share * size / max(crop.width, crop.height)
    crop = crop.resize((max(1, round(crop.width * scale)), max(1, round(crop.height * scale))), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.alpha_composite(crop, ((size - crop.width) // 2, (size - crop.height) // 2))
    return out


def silhouette(img: Image.Image) -> Image.Image:
    a = np.asarray(img)[..., 3]
    rgba = np.zeros((*a.shape, 4), dtype=np.uint8)
    rgba[..., :3] = 255
    rgba[..., 3] = a
    return Image.fromarray(rgba, "RGBA")


def gold(store: Image.Image) -> str:
    px = np.asarray(store.convert("RGB")).astype(int)
    h = px.shape[0]
    band = max(8, h // 20)
    border = np.concatenate([px[:band].reshape(-1, 3), px[-band:].reshape(-1, 3),
                             px[:, :band].reshape(-1, 3), px[:, -band:].reshape(-1, 3)])
    r, g, b = np.median(border, axis=0).astype(int)
    return f"#{r:02X}{g:02X}{b:02X}"


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--keyed", type=Path, default=ART / "kodama-foreground-keyed.png")
    a = ap.parse_args()
    fg = Image.open(a.keyed).convert("RGBA")
    store = Image.open(ART / "kodama-store.png")
    nodpi = RES / "drawable-nodpi"
    nodpi.mkdir(parents=True, exist_ok=True)

    launcher = fit(fg, CANVAS, SAFE)
    launcher.save(nodpi / "ic_launcher_foreground.png", optimize=True)
    silhouette(launcher).save(nodpi / "ic_launcher_monochrome.png", optimize=True)
    stat = fit(silhouette(fg), 96, 0.92)
    stat.save(nodpi / "ic_stat_kodama.png", optimize=True)

    colour = gold(store)
    (RES / "values/ic_launcher_background.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
        f'    <!-- The gold leaf of art/icon/kodama-store.png, its border median (tools/build_icons.py). -->\n'
        f'    <color name="ic_launcher_background">{colour}</color>\n</resources>\n')
    anydpi = RES / "mipmap-anydpi"
    anydpi.mkdir(parents=True, exist_ok=True)
    (anydpi / "ic_launcher.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@color/ic_launcher_background" />\n'
        '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
        '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
        '</adaptive-icon>\n')

    shot = ROOT / "fastlane/metadata/android/en-US/images"
    shot.mkdir(parents=True, exist_ok=True)
    store.convert("RGB").resize((512, 512), Image.LANCZOS).save(shot / "icon.png", optimize=True)
    print(f"background {colour}; foreground, monochrome, notification and store icons written")


if __name__ == "__main__":
    main()
