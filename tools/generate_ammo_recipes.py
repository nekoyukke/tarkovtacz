#!/usr/bin/env python3
"""Generate ammo_variants_default.json + Gun Smith Table recipes from the table below.
Run from repo root: python3 tools/generate_ammo_recipes.py
The generated JSON is the shipped default; at runtime it is copied to
config/tarkovtacz/ammo_variants.json where users can edit it freely.
Workbench recipes are static datapack files, so they only cover these defaults.
"""
import json, os, shutil

# caliber key, label, tacz ammo id (None = no workbench recipe), group, base count, base materials
CALIBERS = [
 ("556x45","5.56x45mm","tacz:556x45","ifp_rifle_cartridges",45,[("forge:ingots/copper",15),("forge:gunpowder",3)]),
 ("545x39","5.45x39mm","tacz:545x39","ifp_rifle_cartridges",45,[("forge:ingots/copper",13),("forge:gunpowder",3)]),
 ("762x39","7.62x39mm","tacz:762x39","ifp_rifle_cartridges",35,[("forge:ingots/copper",15),("forge:gunpowder",3)]),
 ("762x51","7.62x51mm","tacz:308","ifp_rifle_cartridges",60,[("forge:ingots/copper",30),("forge:gunpowder",10),("forge:gems/lapis",1)]),
 ("9x19","9x19mm","tacz:9mm","pd_cartridges",50,[("forge:ingots/copper",10),("forge:gunpowder",2)]),
 ("45acp",".45 ACP","tacz:45acp","pd_cartridges",30,[("forge:ingots/copper",10),("forge:gunpowder",2)]),
 ("57x28","5.7x28mm","tacz:57x28","pd_cartridges",48,[("forge:ingots/copper",15),("forge:gems/lapis",5),("forge:gunpowder",2)]),
 ("46x30","4.6x30mm","tacz:46x30","pd_cartridges",48,[("forge:ingots/copper",12),("forge:gunpowder",2)]),
 ("300blk",".300 BLK","tacz:300blk","ifp_rifle_cartridges",45,[("forge:ingots/copper",15),("forge:gunpowder",3)]),
 ("762x54","7.62x54mmR","tacz:762x54","ifp_rifle_cartridges",60,[("forge:ingots/copper",25),("forge:gunpowder",8)]),
 ("9x39","9x39mm",None,"ifp_rifle_cartridges",30,[("forge:ingots/copper",15),("forge:gunpowder",3)]),
 ("12ga","12ga","tacz:12g","shotgun_shells",18,[("forge:ingots/copper",15),("forge:gunpowder",6),("forge:nuggets/iron",18)]),
 ("50bmg",".50 BMG","tacz:50bmg","lc_specialized",24,[("forge:ingots/copper",110),("forge:gunpowder",20),("forge:gems/lapis",12),("forge:rods/blaze",1)]),
 ("338",".338 Lapua","tacz:338","lc_specialized",18,[("forge:ingots/copper",25),("forge:gunpowder",8),("forge:gems/lapis",4)]),
 ("762x25","7.62x25mm","tacz:762x25","pd_cartridges",45,[("forge:ingots/copper",10),("forge:gunpowder",2)]),
 ("357mag",".357 Magnum","tacz:357mag","lc_specialized",48,[("forge:ingots/copper",25),("forge:gunpowder",6)]),
 ("50ae",".50 AE","tacz:50ae","lc_specialized",36,[("forge:ingots/copper",30),("forge:gunpowder",7),("forge:gems/lapis",5)]),
 ("58x42","5.8x42mm","tacz:58x42","ifp_rifle_cartridges",40,[("forge:ingots/copper",15),("forge:gunpowder",3)]),
 ("68x51","6.8x51mm","tacz:68x51fury","ifp_rifle_cartridges",40,[("forge:ingots/copper",15),("forge:gunpowder",5)]),
]
# caliber, id, name, penetration (Tarkov scale), damage multiplier, generic type, flags, representative
V = [
 ("556x45","warmageddon","Warmageddon",11,1.60,"hp","",True),
 ("556x45","m856","M856",23,1.05,"tracer","tracer",True),
 ("556x45","m855","M855",31,1.00,"fmj","",True),
 ("556x45","m856a1","M856A1",37,1.02,"tracer","tracer",False),
 ("556x45","m855a1","M855A1",44,0.95,"ap","",True),
 ("556x45","m995","M995",53,0.88,"ap","",False),
 ("545x39","hp","HP",11,1.45,"hp","",True),
 ("545x39","us","US",17,1.25,"subsonic","subsonic",True),
 ("545x39","ps","PS",27,1.00,"fmj","",True),
 ("545x39","pp","PP",30,0.98,"fmj","",False),
 ("545x39","bt","BT",37,0.95,"tracer","tracer",True),
 ("545x39","bp","BP",45,0.92,"ap","",True),
 ("545x39","bs","BS",51,0.85,"ap","",False),
 ("762x39","hp","HP",15,1.50,"hp","",True),
 ("762x39","us","US",22,1.15,"subsonic","subsonic",True),
 ("762x39","t45m1","T-45M1",30,1.05,"tracer","tracer",True),
 ("762x39","ps","PS",32,1.00,"fmj","",True),
 ("762x39","bp","BP",47,0.98,"ap","",True),
 ("762x51","ultra_nosler","Ultra Nosler",15,1.45,"hp","",True),
 ("762x51","bcp_fmj","BCP FMJ",31,1.05,"fmj","",True),
 ("762x51","m80","M80",41,1.00,"fmj","",False),
 ("762x51","m62","M62",44,0.98,"tracer","tracer",True),
 ("762x51","m61","M61",64,0.90,"ap","",True),
 ("9x19","rip","RIP",2,1.90,"hp","",True),
 ("9x19","quakemaker","QuakeMaker",8,1.55,"subsonic","subsonic",True),
 ("9x19","pst","Pst gzh",20,1.00,"fmj","",True),
 ("9x19","ap63","AP 6.3",30,0.95,"ap","",False),
 ("9x19","pbp","PBP gzh",39,0.92,"ap","",True),
 ("45acp","rip","RIP",2,1.90,"hp","",True),
 ("45acp","hydra_shok","Hydra-Shok",18,1.25,"hp","",False),
 ("45acp","lasermatch","Lasermatch FMJ",19,1.15,"tracer","tracer",True),
 ("45acp","fmj","FMJ",25,1.00,"fmj","",True),
 ("45acp","ap","AP",38,0.98,"ap","",True),
 ("57x28","r37f","R37.F",12,1.55,"hp","",True),
 ("57x28","ss197sr","SS197SR",20,1.20,"fmj","",True),
 ("57x28","l191","L191",33,0.95,"tracer","tracer",True),
 ("57x28","sb193","SB193",35,1.05,"subsonic","subsonic",True),
 ("57x28","ss190","SS190",37,0.95,"ap","",True),
 ("46x30","action_sx","Action SX",18,1.45,"hp","",True),
 ("46x30","fmj","FMJ SX",20,1.00,"fmj","",True),
 ("46x30","subsonic_sx","Subsonic SX",31,0.90,"subsonic","subsonic",True),
 ("46x30","ap_sx","AP SX",53,0.80,"ap","",True),
 ("300blk","vmax","V-Max",20,1.25,"hp","",True),
 ("300blk","whisper","Whisper",23,1.50,"subsonic","subsonic",True),
 ("300blk","bcp_fmj","BCP FMJ",26,1.15,"fmj","",True),
 ("300blk","m62","M62 Tracer",43,1.00,"tracer","tracer",True),
 ("300blk","ap","AP",48,0.95,"ap","",True),
 ("762x54","lps","LPS gzh",42,1.00,"fmj","",True),
 ("762x54","7n1","7N1",45,1.05,"fmj","",False),
 ("762x54","bt","BT",55,0.95,"tracer","tracer",True),
 ("762x54","snb","SNB",62,0.92,"ap","",True),
 ("9x39","sp5","SP-5",38,1.10,"fmj","",True),
 ("9x39","sp6","SP-6",46,0.95,"ap","",True),
 ("9x39","spp","SPP",50,1.02,"ap","",False),
 ("9x39","bp","BP",55,0.98,"ap","",False),
 ("12ga","buckshot","7mm Buckshot",3,1.15,"hp","",True),
 ("12ga","slug","Lead Slug",20,1.30,"fmj","",True),
 ("12ga","flechette","Flechette",31,0.95,"ap","",False),
 ("12ga","ap20","AP-20 Slug",37,1.10,"ap","",True),
 ("50bmg","m33","M33 Ball",47,1.00,"fmj","",True),
 ("50bmg","m903","M903 SLAP",80,0.90,"ap","",True),
 ("338","fmj","FMJ",47,1.00,"fmj","",True),
 ("338","ap","AP",70,0.92,"ap","",True),
 ("762x25","lrnpc","LRNPC",7,1.30,"hp","",True),
 ("762x25","pst","Pst gzh",25,1.00,"fmj","",True),
 ("762x25","pt","PT gzh",26,0.95,"tracer","tracer",True),
 ("357mag","hp","HP",20,1.45,"hp","",True),
 ("357mag","fmj","FMJ",35,1.00,"fmj","",True),
 ("50ae","hp","JHP",18,1.30,"hp","",True),
 ("50ae","fmj","FMJ",35,1.00,"fmj","",True),
 ("58x42","dbp87","DBP87",30,1.00,"fmj","",True),
 ("58x42","dbp10","DBP10",40,0.95,"ap","",True),
 ("68x51","fmj","FMJ",40,1.00,"fmj","",True),
 ("68x51","ap","AP",55,0.92,"ap","",True),
]
JAM = {"hp":1.3,"subsonic":0.6,"ap":1.1,"tracer":1.0,"fmj":1.0}
def tier(pen): return 1 if pen<=20 else 2 if pen<=32 else 3 if pen<=44 else 4 if pen<=55 else 5
COUNT_FACTOR = {1:1.0,2:0.8,3:0.6,4:0.45,5:0.3}

def main():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    labels = {c[0]:c[1] for c in CALIBERS}
    variants = []
    for cal,vid,name,pen,dmg,typ,flags,rep in V:
        variants.append({
            "caliber": cal, "caliberLabel": labels[cal], "id": vid, "name": name,
            "penetration": pen, "damage": dmg, "type": typ,
            "tracer": "tracer" in flags, "subsonic": "subsonic" in flags,
            "jamMultiplier": JAM[typ], "costTier": tier(pen), "representative": rep,
        })
    doc = {"_comment": "tarkovtacz ammo variants. Edit freely: add/remove entries, change name/penetration/damage. "
                       "caliber is matched against the gunpack AmmoId path (aliases like 9mm=9x19, 308=762x51 are understood). "
                       "damage is a multiplier on the gun's base damage. penetration uses the Tarkov scale. "
                       "type is one of fmj/ap/hp/tracer/subsonic (legacy generic class). "
                       "Apply edits with /tarkovtacz ammo reload (OP) or restart.",
           "version": 1, "variants": variants}
    res = os.path.join(root,"src/main/resources/assets/tarkovtacz/ammo_variants_default.json")
    with open(res,"w") as f: json.dump(doc,f,indent=1,ensure_ascii=False); f.write("\n")
    # workbench recipes
    outdir = os.path.join(root,"src/main/resources/data/tarkovtacz/recipes/workbench")
    if os.path.isdir(outdir): shutil.rmtree(outdir)
    os.makedirs(os.path.join(outdir,"ammo"))
    calmap = {c[0]:c for c in CALIBERS}
    n=0
    for v in variants:
        cal = calmap[v["caliber"]]
        if cal[2] is None: continue
        t = v["costTier"]
        mats = [{"item":{"tag":tag},"count":cnt} for tag,cnt in cal[5]]
        if t>=3: mats.append({"item":{"tag":"forge:nuggets/iron"},"count":t*2})
        if t>=4: mats.append({"item":{"tag":"forge:ingots/iron"},"count":t-2})
        if t>=5: mats.append({"item":{"tag":"forge:gems/lapis"},"count":2})
        count = max(1, round(cal[4]*COUNT_FACTOR[t]))
        recipe = {"materials":mats,
                  "result":{"type":"ammo","group":cal[3],"id":cal[2],"count":count,
                            "nbt":{"tarkovtacz":{"ammoType":v["type"],"variant":v["id"]}}},
                  "type":"tacz:gun_smith_table_crafting"}
        with open(os.path.join(outdir,"ammo",f"{v['caliber']}_{v['id']}.json"),"w") as f:
            json.dump(recipe,f,indent=1); f.write("\n")
        n+=1
    # magazines / blank frame / kits / cleaning kit as custom results in the ammo tab group
    def custom(name, item, count, nbt, mats):
        r = {"materials":[{"item":({"tag":m[0]} if m[0].startswith("forge:") else {"item":m[0]}),"count":m[1]} for m in mats],
             "result":{"type":"custom","group":"ifp_rifle_cartridges",
                       "item":{"item":item,"count":count,"nbt":nbt}},
             "type":"tacz:gun_smith_table_crafting"}
        with open(os.path.join(outdir,name+".json"),"w") as f: json.dump(r,f,indent=1); f.write("\n")
    # family magazine materials must stay unique per family (same trick as old crafting recipes)
    fam_extra = {"stanag":"minecraft:iron_nugget","ak762":"minecraft:coal","ak545":"minecraft:redstone",
                 "sr25":"minecraft:ender_pearl","scarh":"minecraft:blaze_powder","fal":"minecraft:flint",
                 "g3":"minecraft:gunpowder","mp5":"minecraft:slime_ball","glock":"minecraft:gold_nugget",
                 "m1911":"minecraft:gold_ingot","usp":"minecraft:diamond","svd":"minecraft:amethyst_shard",
                 "vss":"minecraft:echo_shard","p90":"minecraft:glowstone_dust","g36":"minecraft:lapis_lazuli",
                 "aug":"minecraft:quartz","ak556":"minecraft:copper_ingot","ump":"minecraft:clay_ball",
                 "vector":"minecraft:prismarine_shard","mp7":"minecraft:phantom_membrane",
                 "mp9":"minecraft:rabbit_foot","pp2000":"minecraft:spider_eye",
                 "deagle":"minecraft:netherite_scrap","famas":"minecraft:emerald","tavor":"minecraft:bone"}
    fam_cap = {"glock":17,"m1911":7,"usp":12,"deagle":7,"svd":10,"sr25":20,"scarh":20,"fal":20,"g3":20,"vss":20,"p90":50,"vector":33}
    for fam,extra in fam_extra.items():
        cap = fam_cap.get(fam,30)
        custom(f"magazine_{fam}","tarkovtacz:magazine",1,
               "{tarkovtacz:{family:\"%s\",capacity:%d,condition:100.0,checked:1b}}"%(fam,cap),
               [("forge:ingots/iron",2),("forge:ingots/copper",1),(extra,1)])
    custom("blank_magazine","tarkovtacz:blank_magazine",2,"{}",
           [("forge:ingots/iron",7)])
    for kit,extra in [("ammo_kit_ap","minecraft:iron_nugget"),("ammo_kit_hp","minecraft:clay_ball"),
                      ("ammo_kit_tracer","minecraft:glowstone_dust"),("ammo_kit_subsonic","minecraft:feather")]:
        custom(kit,f"tarkovtacz:{kit}",2,"{}",[("minecraft:paper",1),(extra,1)])
    custom("cleaning_kit","tarkovtacz:cleaning_kit",2,"{}",
           [("minecraft:paper",1),("minecraft:iron_nugget",1),("minecraft:glass_bottle",1)])
    print(f"variants={len(variants)} ammo recipes={n}")

if __name__=="__main__": main()
