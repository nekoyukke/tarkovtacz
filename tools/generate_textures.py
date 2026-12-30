#!/usr/bin/env python3
"""Generate the placeholder 16x16 item textures (border + fill).

The PNGs are generated rather than committed as binaries in some
distribution channels; running this script reproduces them exactly.
Usage: python3 tools/generate_textures.py
"""
import os
import struct
import zlib

TEXTURES = {
    # name: (border_rgb, fill_rgb)
    "ammo_kit_ap": ((100, 40, 30), (200, 80, 60)),
    "ammo_kit_hp": ((110, 80, 30), (220, 160, 60)),
    "ammo_kit_subsonic": ((40, 60, 100), (80, 120, 200)),
    "ammo_kit_tracer": ((120, 110, 40), (240, 220, 80)),
    "backpack": ((35, 45, 25), (70, 90, 50)),
    "blank_magazine": ((30, 30, 35), (60, 60, 70)),
    "chest_rig": ((45, 50, 30), (90, 100, 60)),
    "cleaning_kit": ((80, 80, 85), (160, 160, 170)),
    "magazine": ((30, 30, 35), (60, 60, 70)),
    "bandage": ((120, 110, 100), (235, 225, 210)),
    "splint": ((90, 60, 30), (180, 130, 80)),
    "painkiller": ((100, 100, 110), (220, 220, 230)),
    "medkit": ((120, 30, 30), (230, 240, 240)),
    "secure_pouch": ((60, 45, 20), (120, 90, 40)),
}

OUT_DIR = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..", "src", "main", "resources", "assets", "tarkovtacz", "textures", "item",
)


def chunk(tag, data):
    return (
        struct.pack(">I", len(data))
        + tag
        + data
        + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    )


def write_png(path, size, border, fill):
    rows = []
    for y in range(size):
        row = bytearray(b"\x00")
        for x in range(size):
            if x in (0, size - 1) or y in (0, size - 1):
                rgb = border
            elif (x + y) % 5 == 0:
                rgb = tuple(min(255, c + 50) for c in fill)
            else:
                rgb = fill
            row += bytes(rgb) + b"\xff"
        rows.append(bytes(row))
    png = (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(b"".join(rows)))
        + chunk(b"IEND", b"")
    )
    with open(path, "wb") as f:
        f.write(png)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    for name, (border, fill) in TEXTURES.items():
        write_png(os.path.join(OUT_DIR, name + ".png"), 16, border, fill)
        print("wrote", name + ".png")


if __name__ == "__main__":
    main()
