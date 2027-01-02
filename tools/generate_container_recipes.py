#!/usr/bin/env python3
"""Generate chest-rig / backpack crafting recipes with material cost
proportional to the square of the grid area (user decision, v1.7.1).

Cost model (basic rule in code, values here so they can be retuned):
  target points P = round(area^2 / SCALE), area = cols * rows
  material points: leather 1, string 1, chest 4, iron_ingot 3,
                   iron_block 27 (= 9 iron ingots)
Dimensions are the shipped defaults from item_sizes.json "containers";
if a user edits those dimensions the recipes do not follow (recipes are
static JSON) -- rerun this script after changing DIMS to rebalance.

Run from repo root: python3 tools/generate_container_recipes.py
"""
import json, os

SCALE = 128
POINTS = {
    "minecraft:leather": 1,
    "minecraft:string": 1,
    "minecraft:chest": 4,
    "minecraft:iron_ingot": 3,
    "minecraft:iron_block": 27,
}
KEY = {
    "minecraft:leather": "L",
    "minecraft:string": "S",
    "minecraft:chest": "C",
    "minecraft:iron_ingot": "I",
    "minecraft:iron_block": "B",
}
# kind -> (cols, rows, {material: count})  counts chosen so the point
# total matches round(area^2 / SCALE); verified below.
RECIPES = {
    "chest_rig_small": (6, 3, {"minecraft:leather": 2, "minecraft:string": 1}),
    "chest_rig":       (8, 4, {"minecraft:chest": 1, "minecraft:leather": 4}),
    "chest_rig_large": (9, 5, {"minecraft:chest": 1, "minecraft:iron_ingot": 2,
                               "minecraft:leather": 6}),
    "backpack_small":  (7, 5, {"minecraft:chest": 1, "minecraft:leather": 6}),
    "backpack":        (10, 7, {"minecraft:iron_block": 1, "minecraft:chest": 1,
                                "minecraft:leather": 7}),
    "backpack_large":  (10, 8, {"minecraft:iron_block": 1, "minecraft:chest": 2,
                                "minecraft:iron_ingot": 5}),
}

def pattern(mats):
    """Lay materials into a 3x3 shaped pattern, heaviest first, centred."""
    cells = []
    for item in sorted(mats, key=lambda i: -POINTS[i]):
        cells += [KEY[item]] * mats[item]
    assert len(cells) <= 9, cells
    rows = []
    for r in range(3):
        row = "".join(cells[r * 3:(r + 1) * 3]).ljust(3)
        rows.append(row)
    while rows and not rows[-1].strip():
        rows.pop()
    return rows

def main():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    outdir = os.path.join(root, "src/main/resources/data/tarkovtacz/recipes")
    for kind, (cols, rows, mats) in RECIPES.items():
        area = cols * rows
        target = round(area * area / SCALE)
        total = sum(POINTS[i] * n for i, n in mats.items())
        assert total == target, (kind, area, target, total)
        recipe = {
            "type": "minecraft:crafting_shaped",
            "pattern": pattern(mats),
            "key": {KEY[i]: {"item": i} for i in mats},
            "result": {"item": f"tarkovtacz:{kind}"},
        }
        path = os.path.join(outdir, kind + ".json")
        with open(path, "w") as f:
            json.dump(recipe, f, indent=1)
            f.write("\n")
        print(f"{kind}: {cols}x{rows} area={area} points={total} "
              f"(area^2/{SCALE}={area * area / SCALE:.2f}) {mats}")

if __name__ == "__main__":
    main()
