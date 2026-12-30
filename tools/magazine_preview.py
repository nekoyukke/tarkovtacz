#!/usr/bin/env python3
"""Offline preview of the 3D magazine renderer.

Mirrors MagazineRenderMath/MagazineRenderer shape, colour and cartridge
parameters and draws them with an oblique projection. This is NOT an
in-game screenshot; it exists so the silhouettes can be reviewed without
launching Minecraft.
"""
import math
from PIL import Image, ImageDraw, ImageFont

FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
FONT_B = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"

# family -> (width, depth, length, curve, body, accent)
SHAPES = {
    "stanag": (0.46, 0.24, 0.78, 0.25, 0x4A4F45, 0x30342C),
    "ak545":  (0.46, 0.24, 0.80, 0.34, 0x9A5A30, 0x6E3E20),
    "mp5":    (0.36, 0.20, 0.74, 0.08, 0x39424A, 0x232A30),
}

def length_scale(cap):
    if cap <= 7: return 0.68
    if cap <= 10: return 0.76
    if cap <= 17: return 0.86
    if cap <= 20: return 0.90
    if cap <= 30: return 1.00
    if cap <= 40: return 1.13
    if cap <= 50: return 1.22
    if cap <= 60: return 1.32
    return 1.18

def shade(rgb, f):
    r = min(255, int(((rgb >> 16) & 0xFF) * f))
    g = min(255, int(((rgb >> 8) & 0xFF) * f))
    b = min(255, int((rgb & 0xFF) * f))
    return (r, g, b)

class Canvas:
    """Collects boxes, then painter-draws front/right/top faces."""
    def __init__(self, draw, ox, oy, scale):
        self.d = draw; self.ox = ox; self.oy = oy; self.s = scale
        self.faces = []  # (depth, points, colour)

    def proj(self, x, y, z):
        return (self.ox + (x + z * 0.48) * self.s,
                self.oy + (-y + z * 0.24) * self.s)

    def box(self, cx, cy, cz, sx, sy, sz, angle_deg, rgb):
        a = math.radians(angle_deg)
        ca, sa = math.cos(a), math.sin(a)
        corners = {}
        for ix, dx in enumerate((-sx/2, sx/2)):
            for iy, dy in enumerate((-sy/2, sy/2)):
                for iz, dz in enumerate((-sz/2, sz/2)):
                    rx = dx * ca - dy * sa
                    ry = dx * sa + dy * ca
                    corners[(ix, iy, iz)] = (cx + rx, cy + ry, cz + dz)
        faces = [
            # front (+z), right (+x), top (+y)
            ([(0,0,1),(1,0,1),(1,1,1),(0,1,1)], 1.00),
            ([(1,0,1),(1,0,0),(1,1,0),(1,1,1)], 0.78),
            ([(0,1,1),(1,1,1),(1,1,0),(0,1,0)], 1.12),
            ([(0,0,0),(0,0,1),(0,1,1),(0,1,0)], 0.66),
        ]
        for idxs, f in faces:
            pts = [corners[i] for i in idxs]
            depth = sum(p[2] for p in pts) / 4 - sum(p[0] for p in pts) / 4 * 0.15
            self.faces.append((depth, [self.proj(*p) for p in pts], shade(rgb, f)))

    def flush(self):
        for _, pts, col in sorted(self.faces, key=lambda t: t[0]):
            self.d.polygon(pts, fill=col, outline=(18, 18, 20))
        self.faces.clear()

def draw_mag(draw, ox, oy, scale, family, capacity, count):
    w0, d0, len0, curve0, body, accent = SHAPES[family]
    length = len0 * length_scale(capacity)
    depth = d0 * (1.12 if capacity >= 50 else 1.0)
    reference = len0 * 1.32
    fit = min(0.94 / (w0 + curve0 + 0.06), 0.96 / (reference + 0.24))
    w, d, ln, curve = w0*fit, depth*fit, length*fit, curve0*fit
    top = 0.80
    x0 = 0.5 - curve / 2
    rib = shade(body, 0.82)
    rib_rgb = (rib[0] << 16) | (rib[1] << 8) | rib[2]
    c = Canvas(draw, ox, oy, scale)
    fill = count / capacity if capacity else 0
    segs = 8
    for i in range(segs):
        t = (i + 0.5) / segs
        cx = x0 + curve * t * t
        cy = top - ln * t
        angle = math.degrees(math.atan2(2 * curve * t, ln))
        seg_h = ln / segs * 1.10
        c.box(cx, cy, 0.5, w, seg_h, d, angle, body)
        filled = count > 0 and (1.0 - t) <= fill + 1e-9
        c.box(cx - w*0.30, cy, 0.5 + d/2 + 0.004, max(0.035, w*0.13),
              seg_h*0.92, 0.008, angle, 0xD8A84E if filled else 0x1C1E20)
        if i > 0 and i % 2 == 0:
            rt = i / segs
            c.box(x0 + curve*rt*rt, top - ln*rt, 0.5, w*1.05, 0.020, d*1.05,
                  math.degrees(math.atan2(2*curve*rt, ln)), rib_rgb)
    base_angle = math.degrees(math.atan2(2*curve, ln))
    c.box(x0 + curve, top - ln - 0.018, 0.5, w*1.10, 0.045, d*1.12, base_angle, accent)
    c.box(x0, top + 0.030, 0.5, w*0.74, 0.085, d*0.82, 0, accent)
    c.box(x0 - w*0.24, top + 0.082, 0.5, w*0.20, 0.035, d*0.86, 0, rib_rgb)
    c.box(x0 + w*0.24, top + 0.082, 0.5, w*0.20, 0.035, d*0.86, 0, rib_rgb)
    if count > 0:
        cw, cd = w*0.40, d*0.52
        case_h, tip_w, tip_h = 0.085, 0.72, 0.045
        if family == "ak545":
            cw *= 0.86; case_h, tip_w, tip_h = 0.095, 0.58, 0.055
        elif family == "mp5":
            case_h, tip_w, tip_h = 0.062, 0.86, 0.034
        c.box(x0, top + 0.062 + case_h/2, 0.5, cw, case_h, cd, 0, 0xC9973F)
        c.box(x0, top + 0.062 + case_h + tip_h/2, 0.5, cw*tip_w, tip_h, cd*0.78, 0, 0xB87333)
        c.box(x0, top + 0.062 + case_h + tip_h + 0.017, 0.5, cw*tip_w*0.55, 0.034, cd*0.46, 0, 0xA85F2A)
    else:
        c.box(x0, top + 0.078, 0.5, w*0.56, 0.018, d*0.62, 0, 0x101214)
        c.box(x0, top + 0.088, 0.5, w*0.46, 0.012, d*0.50, 0, 0xC46A28)
    c.flush()

PANELS = [
    # (row label, family, [(col label, capacity, count), ...])
    ("5.56 STANAG", "stanag", [("通常 30連・満タン", 30, 30), ("拡張 60連・満タン", 60, 60), ("通常 30連・空", 30, 0)]),
    ("5.45 AK", "ak545", [("通常 30連・満タン", 30, 30), ("拡張 60連・満タン", 60, 60), ("通常 30連・空", 30, 0)]),
    ("9mm MP5", "mp5", [("通常 30連・満タン", 30, 30), ("拡張 50連・満タン", 50, 50), ("通常 30連・空", 30, 0)]),
]

def main(out):
    pw, ph = 340, 400
    title_h = 64
    img = Image.new("RGB", (pw*3 + 40, title_h + ph*3 + 30), (32, 34, 38))
    d = ImageDraw.Draw(img)
    d.text((24, 14), "マガジン3D見本（オフライン描画・実機スクショではない）",
           font=ImageFont.truetype(FONT_B, 26), fill=(240, 240, 240))
    for row, (label, family, cols) in enumerate(PANELS):
        for col, (clabel, cap, count) in enumerate(cols):
            x = 20 + col * pw
            y = title_h + row * ph
            d.rounded_rectangle([x+6, y+6, x+pw-6, y+ph-6], 12, fill=(44, 47, 52))
            d.text((x+18, y+14), label, font=ImageFont.truetype(FONT_B, 22), fill=(255, 220, 150))
            d.text((x+18, y+44), clabel, font=ImageFont.truetype(FONT, 20), fill=(225, 225, 225))
            draw_mag(d, x + 38, y + ph - 40, 238, family, cap, count)
    img.save(out)
    print(out, img.size)

if __name__ == "__main__":
    import sys
    main(sys.argv[1] if len(sys.argv) > 1 else "magazine-preview.png")
