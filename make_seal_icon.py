# -*- coding: utf-8 -*-
"""博雅阅读器 · 四字印章图标生成器

汉字用字体精确绘制，不用 AI 生图（避免错字/糊字）。
原 make_icon.py 生成的是旧版"书本+</>"图标，与本印章不是一版，故另建此脚本。

用法：
  python make_seal_icon.py                 # 生成候选对比图 output/icon-candidates.png
  python make_seal_icon.py build <方案>     # 按方案重出 res/mipmap-*/ic_launcher.png
"""
import os
import sys
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.abspath(__file__))
FONTS = {
    "hei": ("C:/Windows/Fonts/simhei.ttf", 0),
    "song": ("C:/Windows/Fonts/simsun.ttc", 0),
    "kai": ("C:/Windows/Fonts/simkai.ttf", 0),
}
# 方案: (说明, 布局, 字体)
PLANS = {
    "A": ("田字格·现代序 博雅/阅读·黑体", "grid-ltr", "hei"),
    "B": ("田字格·传统序 右起·黑体",       "grid-trad", "hei"),
    "C": ("两行横排 博雅/阅读·黑体",        "two-rows", "hei"),
    "D": ("田字格·现代序·宋体粗",           "grid-ltr", "song"),
}
RED = (180, 64, 47, 255)
WHITE = (255, 252, 245, 255)


def font(size, key):
    path, idx = FONTS[key]
    return ImageFont.truetype(path, size, index=idx)


def draw_icon(size, plan_key):
    """按目标像素尺寸绘制；以 192 为设计基准等比缩放到任意密度。"""
    _, layout, fkey = PLANS[plan_key]
    im = Image.new("RGBA", (size, size), RED)
    d = ImageDraw.Draw(im)
    s = size / 192.0
    m1, m2 = 9 * s, 16 * s

    # 双线边框（外粗内细），沿用现有图标形制
    d.rectangle([m1, m1, size - m1, size - m1], outline=WHITE, width=max(1, round(4 * s)))
    d.rectangle([m2, m2, size - m2, size - m2], outline=WHITE, width=max(1, round(2 * s)))

    inner = size - 2 * m2
    if layout in ("grid-ltr", "grid-trad"):
        fs = max(1, int(inner * 0.46))
        f = font(fs, fkey)
        # 传统序：右上博→左上雅→右下阅→左下读（从右往左读"博雅阅读"）
        # 现代序：左上博→右上雅→左下阅→右下读（从左往右读"博雅阅读"）
        pos = (
            [(0.72, 0.26, "博"), (0.28, 0.26, "雅"),
             (0.72, 0.74, "阅"), (0.28, 0.74, "读")]
            if layout == "grid-trad" else
            [(0.28, 0.26, "博"), (0.72, 0.26, "雅"),
             (0.28, 0.74, "阅"), (0.72, 0.74, "读")]
        )
        for cx, cy, ch in pos:
            box = d.textbbox((0, 0), ch, font=f)
            w, h = box[2] - box[0], box[3] - box[1]
            x = m2 + inner * cx - w / 2 - box[0]
            y = m2 + inner * cy - h / 2 - box[1]
            d.text((x, y), ch, font=f, fill=WHITE)
    else:  # two-rows
        fs = max(1, int(inner * 0.40))
        f = font(fs, fkey)
        for row, text in enumerate(("博雅", "阅读")):
            box = d.textbbox((0, 0), text, font=f)
            w, h = box[2] - box[0], box[3] - box[1]
            x = size / 2 - w / 2 - box[0]
            y = m2 + inner * (0.29 if row == 0 else 0.71) - h / 2 - box[1]
            d.text((x, y), text, font=f, fill=WHITE)
    return im


def make_preview():
    out = os.path.join(ROOT, "output")
    os.makedirs(out, exist_ok=True)
    big, small, gap, pad, label_h = 192, 48, 26, 24, 50
    n = len(PLANS)
    W = pad * 2 + n * (big + gap) - gap
    H = pad + label_h + 22 + big + 10 + small + 34 + pad
    canvas = Image.new("RGB", (W, H), (247, 244, 238))
    d = ImageDraw.Draw(canvas)
    labf = font(16, "hei")
    d.text((pad, 10), "博雅阅读器 · 四字印章图标候选（大字 192px / 桌面真实 48px）",
           fill=(43, 52, 64), font=labf)
    for i, key in enumerate(PLANS):
        x = pad + i * (big + gap)
        y0 = pad + label_h
        d.text((x, y0), "%s  %s" % (key, PLANS[key][0]), fill=(120, 60, 50), font=labf)
        big_im = draw_icon(384, key).resize((big, big), Image.LANCZOS)
        canvas.paste(big_im, (x, y0 + 22), big_im)
        sm_im = draw_icon(small, key)
        canvas.paste(sm_im, (x, y0 + 22 + big + 10), sm_im)
        d.text((x, y0 + 22 + big + 10 + small + 6), "48px 真机尺寸",
               fill=(120, 120, 120), font=labf)
    d.text((W - 108, H - 24), "松朗制图", fill=(150, 150, 150), font=labf)
    p = os.path.join(out, "icon-candidates.png")
    canvas.save(p)
    print("候选对比图:", p)


def build(plan_key):
    if plan_key not in PLANS:
        print("未知方案，可选:", ", ".join(PLANS))
        return
    for density, px in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                        ("xxhdpi", 144), ("xxxhdpi", 192)):
        path = os.path.join(ROOT, "res", "mipmap-" + density, "ic_launcher.png")
        draw_icon(px, plan_key).save(path)
        print("已生成", path, px)


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "build":
        build(sys.argv[2] if len(sys.argv) > 2 else "A")
    else:
        make_preview()
