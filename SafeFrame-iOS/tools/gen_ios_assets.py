"""Generate SafeFrame-iOS/Resources/Assets.xcassets from the Figma export.

- Icons: every SVG in docs/design/figma-export/icons becomes `sf.<name>.<size>` image sets for the
  sizes SFIcon uses. Figma keeps a 2 pt stroke at every size, so each copy gets
  stroke-width = 2 * viewBox / size (stored as template images with vector data).
- AppIcon (1024 px, aurora + shield) and AccentColor.

    python SafeFrame-iOS/tools/gen_ios_assets.py
"""
import json
import pathlib
import re
import shutil

from PIL import Image, ImageDraw, ImageFilter

ROOT = pathlib.Path(__file__).resolve().parents[2]
ICONS = ROOT / "docs/design/figma-export/icons"
OUT = ROOT / "SafeFrame-iOS/Resources/Assets.xcassets"
SIZES = [13, 16, 18, 20, 22, 24, 26]
SKIP = {"ring_track", "ring_arc", "ios_ring_arc", "ios_slider_thumb", "ios_toggle"}
INFO = {"author": "xcode", "version": 1}


def icon_svg(svg: str, size: int) -> str:
    vb = [float(v) for v in re.search(r'viewBox="([^"]+)"', svg).group(1).split()]
    w = vb[2]

    def restroke(m):
        native = float(m.group(1))
        return f'stroke-width="{native * w / size:.4f}"'

    svg = re.sub(r'stroke-width="([\d.]+)"', restroke, svg)
    svg = re.sub(r'stroke="(?!none)[^"]*"', 'stroke="black"', svg)  # template: colour comes from tint
    svg = re.sub(r'\swidth="[\d.]+"', f' width="{size}"', svg, count=1)
    svg = re.sub(r'\sheight="[\d.]+"', f' height="{size}"', svg, count=1)
    svg = re.sub(r'\s(preserveAspectRatio|overflow|style)="[^"]*"', "", svg)
    return svg


def write_json(path: pathlib.Path, obj):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(obj, indent=2) + "\n", encoding="utf-8")


def icons():
    folder = OUT / "Icons"
    if folder.exists():
        shutil.rmtree(folder)
    write_json(folder / "Contents.json", {"info": INFO, "properties": {"provides-namespace": False}})
    names = []
    for src in sorted(ICONS.glob("*.svg")):
        name = src.stem.replace("nav_", "")
        if src.stem in SKIP or (src.stem == "hourglass" and (ICONS / "nav_hourglass.svg").exists()):
            continue
        svg = src.read_text(encoding="utf-8")
        for size in SIZES:
            iset = folder / f"sf.{name}.{size}.imageset"
            iset.mkdir(parents=True, exist_ok=True)
            (iset / f"{name}.svg").write_text(icon_svg(svg, size), encoding="utf-8")
            write_json(iset / "Contents.json", {
                "images": [{"filename": f"{name}.svg", "idiom": "universal"}],
                "info": INFO,
                "properties": {"preserves-vector-representation": True, "template-rendering-intent": "template"},
            })
        names.append(name)
    return names


def app_icon():
    size = 1024
    img = Image.new("RGB", (size, size), (7, 9, 20))
    glow = Image.new("RGB", (size, size), (0, 0, 0))
    d = ImageDraw.Draw(glow)
    for (x, y, r, c) in [(180, 200, 520, (59, 91, 255)), (900, 260, 420, (155, 92, 255)), (820, 980, 520, (20, 200, 168))]:
        d.ellipse([x - r, y - r, x + r, y + r], fill=c)
    glow = glow.filter(ImageFilter.GaussianBlur(190))
    img = Image.blend(img, glow, 0.85)
    d = ImageDraw.Draw(img)
    # Shield (Lucide proportions), white 2/24 stroke scaled to the canvas.
    s = size / 24
    pts = [(12, 2.4), (19.6, 5.2), (19.6, 13), (12, 21.6), (4.4, 13), (4.4, 5.2)]
    pts = [(x * s * 0.62 + size * 0.19, y * s * 0.62 + size * 0.19) for x, y in pts]
    d.line(pts + [pts[0]], fill=(255, 255, 255), width=int(2 * s * 0.62), joint="curve")
    # App icons live in per-target catalogs so the shared icon catalog can go into every target.
    for catalog, platform in [(ROOT / "SafeFrame-iOS/App/AppIcon.xcassets", "ios"),
                              (ROOT / "SafeFrame-iOS/Watch/WatchIcon.xcassets", "watchos")]:
        iset = catalog / "AppIcon.appiconset"
        iset.mkdir(parents=True, exist_ok=True)
        img.save(iset / "AppIcon-1024.png")
        write_json(iset / "Contents.json", {
            "images": [{"filename": "AppIcon-1024.png", "idiom": "universal", "platform": platform, "size": "1024x1024"}],
            "info": INFO,
        })
        write_json(catalog / "Contents.json", {"info": INFO})
    old = OUT / "AppIcon.appiconset"
    if old.exists():
        shutil.rmtree(old)
    write_json(OUT / "AccentColor.colorset/Contents.json", {
        "colors": [{"color": {"color-space": "srgb", "components": {"alpha": "1.000", "red": "0x4A", "green": "0x7D", "blue": "0xFF"}}, "idiom": "universal"}],
        "info": INFO,
    })
    write_json(OUT / "Contents.json", {"info": INFO})


if __name__ == "__main__":
    names = icons()
    app_icon()
    print(len(names), "icons ×", len(SIZES), "sizes:", ", ".join(names))
