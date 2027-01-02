#!/usr/bin/env python3
"""Generate the 16x16 item textures from pixel maps.

Each sprite is a 16x16 grid of characters plus a palette mapping those
characters to hex colours; '.' is transparent.  The PNGs are generated
rather than committed as binaries in some distribution channels; running
this script reproduces them exactly.

Usage: python3 tools/generate_textures.py
"""
import os
import struct
import zlib

# ---------------------------------------------------------------- sprites
# Light comes from the upper left in every sprite: highlight colours sit on
# the left/top edges, shadow colours on the right/bottom.

# Curved box magazine.  The loaded one shows brass cartridge tops in the
# feed lips; the blank frame is the exact same shell in the same colours,
# just without the brass (dark empty mouth instead).
MAG_GRID = [
    "....KKKKKK......",
    "...KYyYYyYK.....",
    "...KLMMMDDK.....",
    "...KLMMMDDK.....",
    "...KrrrrrrK.....",
    "....KLLMMDDK....",
    "....KLMMMDDK....",
    "....KrrrrrrK....",
    ".....KLLMMDDK...",
    ".....KLMMMDDK...",
    ".....KrrrrrrK...",
    "......KLLMMDDK..",
    "......KLMMMDDK..",
    "......KBBBBBBK..",
    "......KKKKKKKK..",
    "................",
]

SPRITES = {
    # --- gear ---
    "backpack": (
        {
            "K": "#1e2a1a", "G": "#5d7345", "L": "#82995e", "D": "#42542f",
            "F": "#4c6038", "S": "#6b4a2f", "B": "#c9a44a", "P": "#54683e",
        },
        [
            "......SSSS......",
            ".....S....S.....",
            "....KKKKKKKK....",
            "...KLLFFFFFDK...",
            "..KLLFFFFFFFDK..",
            "..KFFSFFFFSFFK..",
            "..KDDSDDDDSDDK..",
            "..KLGSGGGGSGDK..",
            "..KLGBGGGGBGDK..",
            "..KLGKKKKKKGDK..",
            "..KLGKFFFFKGDK..",
            "..KLGKPPPPKGDK..",
            "..KLGKPPPPKGDK..",
            "..KLGGKKKKGGDK..",
            "...KKKKKKKKKK...",
            "................",
        ],
    ),
    "chest_rig": (
        {
            "K": "#2a2418", "T": "#9a8659", "L": "#bda76f", "D": "#77653f",
            "P": "#8a7648", "F": "#6f5c36", "S": "#5c4c2e", "B": "#c9a44a",
            "M": "#3c4046",
        },
        [
            "...KKK....KKK...",
            "...KSK....KSK...",
            "...KSK....KSK...",
            "..KSSKKKKKKSSK..",
            "..KLTDTTDTTDDK..",
            "..KLTTKKKKTTDK..",
            "..KLTTKPPKTTDK..",
            "..KLTTKKKKTTDK..",
            "..KMMKKMMKKMMK..",
            "..KKKKKKKKKKKK..",
            "..KFFKKFFKKFFK..",
            "..KPPKKPPKKPPK..",
            "..KPBKKPBKKPBK..",
            "..KPPKKPPKKPPK..",
            "...KKKKKKKKKK...",
            "................",
        ],
    ),
    "secure_pouch": (
        {
            "K": "#33241a", "B": "#8a6238", "L": "#a87f4a", "D": "#6b4a28",
            "Z": "#c9ccd0", "P": "#5d6b45", "S": "#e0c896", "M": "#9aa0a3",
        },
        [
            "......KKKK......",
            "......K..K......",
            "...KLLBBBBBDK...",
            "..KZDZDZDZDZDK..",
            "..KLBBBBBBMMDK..",
            "..KLBBBBBBBBDK..",
            "..KLDDDDDDDDDK..",
            "..KLDSDSDSDSDK..",
            "..KLBBBBBBBBDK..",
            "..KLDDDDDDDDDK..",
            "..KLDSDSDSDSDK..",
            "..KLSBSBSBSBDK..",
            "..KLLBBBBBBDDK..",
            "...KKKKKKKKKK...",
            "................",
            "................",
        ],
    ),
    # SICC case: hard document case, gold latch, fits inside the pouch.
    "sicc_case": (
        {
            "K": "#1d1f22", "L": "#4a5058", "M": "#33383f", "D": "#262a30",
            "G": "#c9973f", "g": "#e8c268", "R": "#8a2f2a",
        },
        [
            "................",
            ".....KKKKKK.....",
            "....K......K....",
            "..KKKKKKKKKKKK..",
            "..KLLMMMMMMDDK..",
            "..KLMMMMMMMMDK..",
            "..KMMMMGGMMMMK..",
            "..KMMMMGgMMMMK..",
            "..KKKKKKKKKKKK..",
            "..KMMMMMMMMMDK..",
            "..KMMRRMMMMMDK..",
            "..KMMRRMMMMMDK..",
            "..KMMMMMMMMMDK..",
            "..KDDDDDDDDDDK..",
            "...KKKKKKKKKK...",
            "................",
        ],
    ),
    "magazine": (
        {
            "K": "#202226", "L": "#8a939e", "M": "#565e68", "D": "#363c44",
            "r": "#262a30", "Y": "#c9973f", "y": "#e8c268", "B": "#22252a",
        },
        MAG_GRID,
    ),
    "blank_magazine": (
        {
            "K": "#202226", "L": "#8a939e", "M": "#565e68", "D": "#363c44",
            "r": "#262a30", "Y": "#262a30", "y": "#262a30", "B": "#22252a",
        },
        MAG_GRID,
    ),
    # Canvas tool roll: cleaning rod, brush and oil bottle in pockets.
    "cleaning_kit": (
        {
            "K": "#22262b", "C": "#6a7256", "L": "#87916c", "D": "#4c543c",
            "B": "#c9973f", "R": "#3a3f45", "T": "#d8b878", "d": "#b8934f",
            "O": "#b97a2e", "G": "#3f6b4a",
            "S": "#4f4230", "M": "#c9ccd0", "H": "#7a5636",
        },
        [
            "..KBK...........",
            "..KRK.KTdK......",
            "..KRK.KdTK.KK...",
            "..KRK.KTdKKGGK..",
            "..KRK.KTdKKGGK..",
            "..KRK..HH.KOOK..",
            ".KKKKKKKKKKKKKK.",
            ".KLCCCDCCCDCCDK.",
            ".KLCCCDCCCDCCDK.",
            ".KSSSSSBBSSSSDK.",
            ".KLCCCDCCCDCCDK.",
            ".KLCCCDCCCDCCDK.",
            ".KLLCCCCCCCCDDK.",
            "..KKKKKKKKKKKK..",
            "................",
            "................",
        ],
    ),
    # --- medical ---
    # Roll of bandage with the loose end trailing off to the right.
    "bandage": (
        {
            "K": "#6b5f4f", "W": "#f2ead8", "L": "#fffaf0", "S": "#d9c9a8",
            "D": "#b8a37e",
        },
        [
            "................",
            "....KKKKK.......",
            "..KKLLLWWKK.....",
            ".KLWWWWWWWWK....",
            ".KLWKKKKKWWK....",
            ".KLWKWWWKWWK....",
            ".KLWKWDWKWWKKK..",
            ".KLWKWWWKWWWSK..",
            ".KLWKKKKKWWWSWK.",
            ".KLWWWWWWWS.KWK.",
            "..KKWWWWSSKKKWK.",
            "....KKKKKK..KWK.",
            "............KWK.",
            "............KSK.",
            "............K.K.",
            "................",
        ],
    ),
    # Two wooden boards strapped together.
    "splint": (
        {
            "K": "#4a3319", "W": "#c49a5e", "L": "#deb87e", "D": "#9c743d",
            "G": "#8a6234", "S": "#4f5a3a", "B": "#c9ccd0",
        },
        [
            "..KKKKK..KKKKK..",
            "..KLWWK..KLWWK..",
            "..KLWGK..KLWGK..",
            "..KLWWK..KLWWK..",
            ".KSSSSSSSSSSSSK.",
            ".KSSSSSBBSSSSSK.",
            "..KLWWK..KLWWK..",
            "..KLWGK..KLWGK..",
            ".KSSSSSSSSSSSSK.",
            ".KSSSSSBBSSSSSK.",
            "..KLWWK..KLWWK..",
            "..KLWGK..KLWGK..",
            ".KSSSSSSSSSSSSK.",
            ".KSSSSSBBSSSSSK.",
            "..KLWWK..KLWWK..",
            "..KKKKK..KKKKK..",
        ],
    ),
    # Blister sheet of pale blue tablets, one cavity already emptied.
    "painkiller": (
        {
            "K": "#4a5560", "F": "#b9c2cc", "L": "#d7dee6", "D": "#8a96a2",
            "P": "#7fb2d9", "p": "#cfe8fa", "E": "#5a6672", "S": "#6a7684",
        },
        [
            "................",
            "...KKKKKKKKKK...",
            "..KLLFFFFFFFFK..",
            "..KFSSFFFFSSFK..",
            "..KSpPSFFSpPSK..",
            "..KFSSFFFFSSFK..",
            "..KFFFFDDFFFFK..",
            "..KFSSFFFFSSFK..",
            "..KSpPSFFSpPSK..",
            "..KFSSFFFFSSFK..",
            "..KFFFFDDFFFFK..",
            "..KFSSFFFFSSFK..",
            "..KSpPSFFSEESK..",
            "..KFSSFFFFSSFK..",
            "...KKKKKKKKKK...",
            "................",
        ],
    ),
    # Dark green hard case, white band with two green dots, latches.
    "medkit": (
        {
            "K": "#17301f", "G": "#27613a", "L": "#3f8a52", "D": "#1d4a2a",
            "W": "#eef2ee", "S": "#d4dcd4", "M": "#b9c0c4", "H": "#222222",
        },
        [
            "................",
            ".....KKKKKK.....",
            "....KH....HK....",
            "....KH....HK....",
            "..KKKKKKKKKKKK..",
            ".KLLDDGGGGDDGDK.",
            ".KLGDDGGGGDDGDK.",
            ".KDDMMDDDDMMDDK.",
            ".KLGMMGGGGMMGDK.",
            ".KLGDDGGGGDDGDK.",
            ".KWWDDWWWWDDWWK.",
            ".KWWDDWWWWDDWSK.",
            ".KLGDDGGGGDDGDK.",
            ".KLLDDGGGGDDDDK.",
            "..KKKKKKKKKKKK..",
            "................",
        ],
    ),
    # Orange strap loop with a windlass bar across the top.
    "tourniquet": (
        {
            "K": "#3a2410", "O": "#e67e22", "L": "#f5a54a", "D": "#b85c14",
            "M": "#4a4f55", "m": "#8a9299",
        },
        [
            "................",
            ".KKKKOOKKOOKKKK.",
            ".KMMmOOmmOOmMMK.",
            ".KKKKOOKKOOKKKK.",
            "....KKKKKKKK....",
            "...KLLLLLLLLK...",
            "..KLLOOOOOODDK..",
            "..KLOKKKKKKODK..",
            "..KLOK....KODK..",
            "..KLOK....KODK..",
            "..KLOK....KODK..",
            "..KLOKKKKKKODK..",
            "..KLLOOOOOODDK..",
            "...KDDDDDDDDK...",
            "....KKKKKKKK....",
            "................",
        ],
    ),
    # Teal surgical case, white label with a scalpel drawn on it.
    "cms": (
        {
            "K": "#123a3d", "T": "#1f7a80", "L": "#35a3a8", "D": "#15565c",
            "W": "#eef4f2", "M": "#b9c0c4", "S": "#5a6672",
        },
        [
            "................",
            ".....KKKKKK.....",
            "....K......K....",
            "....K......K....",
            "...KKKKKKKKKK...",
            "..KLLTTTTTTTDK..",
            "..KLTTTTTTTTDK..",
            "..KDDDDDDDDDDK..",
            "..KLMMTTTTMMDK..",
            "..KLKKKKKKKKDK..",
            "..KLKWWWWSSKDK..",
            "..KLKWWWSSWKDK..",
            "..KLKWSSWWWKDK..",
            "..KLKKKKKKKKDK..",
            "...KKKKKKKKKK...",
            "................",
        ],
    ),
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


# Size variants (v1.6.0): same silhouette family, palette shifts so the
# tier reads at a glance (small = lighter/faded, large = darker/heavier).
def _variant(base, **palette_overrides):
    palette, grid = SPRITES[base]
    merged = dict(palette); merged.update(palette_overrides)
    return (merged, grid)

SPRITES["backpack_small"] = _variant("backpack", G="#7d9260", L="#9db37c", F="#63784a", P="#6d8156")
SPRITES["backpack_large"] = _variant("backpack", G="#43552f", L="#5d7345", F="#37482a", P="#3e4f30", B="#e0b84e")
SPRITES["chest_rig_small"] = _variant("chest_rig", T="#b3a075", L="#cfbc8d", P="#a08c5c")
SPRITES["chest_rig_large"] = _variant("chest_rig", T="#7d6c44", L="#9a8659", P="#6f5c36", B="#e0b84e")

def parse_hex(colour):
    return bytes(int(colour[i:i + 2], 16) for i in (1, 3, 5)) + b"\xff"


def write_png(path, palette, grid):
    if len(grid) != 16:
        raise ValueError("%s: %d rows, want 16" % (path, len(grid)))
    rows = []
    for y, line in enumerate(grid):
        if len(line) != 16:
            raise ValueError("%s row %d: %d chars, want 16: %r"
                             % (path, y, len(line), line))
        row = bytearray(b"\x00")
        for char in line:
            if char == ".":
                row += b"\x00\x00\x00\x00"
            elif char in palette:
                row += parse_hex(palette[char])
            else:
                raise ValueError("%s row %d: %r not in palette"
                                 % (path, y, char))
        rows.append(bytes(row))
    png = (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", 16, 16, 8, 6, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(b"".join(rows)))
        + chunk(b"IEND", b"")
    )
    with open(path, "wb") as f:
        f.write(png)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    for name, (palette, grid) in SPRITES.items():
        write_png(os.path.join(OUT_DIR, name + ".png"), palette, grid)
        print("wrote", name + ".png")


if __name__ == "__main__":
    main()
