"""Generate the launcher icon for tf-html-reader.

Design: ink-blue gradient field, an open cream-coloured book, a vermilion
</> glyph, a thin gold rule, and the "松朗制造" maker's mark.
Re-run: python make_icon.py
"""
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFont

S = 512
ROOT = os.path.dirname(os.path.abspath(__file__))
FONT = "C:/Windows/Fonts/msyh.ttc"

# --- ink-blue vertical gradient, fully opaque (launchers crop their own shape) ---
top = np.array([0x16, 0x28, 0x3F], dtype=float)
bot = np.array([0x35, 0x55, 0x75], dtype=float)
arr = np.zeros((S, S, 3), dtype=np.uint8)
for y in range(S):
    arr[y, :, :] = np.clip(top + (bot - top) * (y / (S - 1)), 0, 255).astype(np.uint8)
img = Image.fromarray(arr, "RGB").convert("RGBA")
d = ImageDraw.Draw(img, "RGBA")

# subtle outer gold frame
d.rounded_rectangle([22, 22, S - 23, S - 23], radius=96,
                    outline=(201, 169, 97, 150), width=3)

# --- open book ---
cream = (246, 241, 230, 255)
edge = (205, 190, 160, 255)
shade = (223, 213, 193, 255)
d.polygon([(92, 146), (250, 168), (250, 374), (92, 352)], fill=cream, outline=edge)
d.polygon([(262, 168), (420, 146), (420, 352), (262, 374)], fill=cream, outline=edge)
# lower page edges for depth
d.polygon([(92, 352), (250, 374), (250, 382), (92, 360)], fill=shade)
d.polygon([(262, 374), (420, 352), (420, 360), (262, 382)], fill=shade)
# spine
d.line([(256, 168), (256, 376)], fill=(190, 172, 140, 255), width=5)

# faint text rules, kept clear of the glyph band
rule = (203, 194, 175, 255)
for y in (190, 208):
    d.line([(116, y), (226, y + 7)], fill=rule, width=4)
    d.line([(286, y + 7), (396, y)], fill=rule, width=4)
for y in (330, 348):
    d.line([(116, y), (226, y + 7)], fill=rule, width=4)
    d.line([(286, y + 7), (396, y)], fill=rule, width=4)

# --- vermilion </> glyph: three clearly separated strokes ---
red = (180, 64, 47, 255)
w = 14
d.line([(216, 238), (186, 270), (216, 302)], fill=red, width=w, joint="curve")
d.line([(272, 234), (240, 306)], fill=red, width=w)
d.line([(296, 238), (326, 270), (296, 302)], fill=red, width=w, joint="curve")

# --- gold divider + maker's mark ---
d.line([(176, 412), (336, 412)], fill=(201, 169, 97, 190), width=2)
try:
    font = ImageFont.truetype(FONT, 25)
except Exception:
    font = ImageFont.load_default()
text = "松朗制造"
box = d.textbbox((0, 0), text, font=font)
tw = box[2] - box[0]
d.text(((S - tw) / 2 - box[0], 424), text, font=font, fill=(222, 198, 150, 255))

# --- outputs ---
img.save(os.path.join(ROOT, "icon-preview.png"))
for density, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                      ("xxhdpi", 144), ("xxxhdpi", 192)):
    folder = os.path.join(ROOT, "res", "mipmap-" + density)
    os.makedirs(folder, exist_ok=True)
    img.resize((size, size), Image.LANCZOS).save(
        os.path.join(folder, "ic_launcher.png"))
    print("mipmap-%s/ic_launcher.png  %dx%d" % (density, size, size))
print("icon-preview.png  %dx%d" % (S, S))
