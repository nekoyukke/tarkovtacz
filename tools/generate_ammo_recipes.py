#!/usr/bin/env python3
"""Generate ammo_types_default.json + Gun Smith Table recipes from the table below.
Run from repo root: python3 tools/generate_ammo_recipes.py
The generated JSON is the shipped default; at runtime it is copied to
config/tarkovtacz/ammo_types.json where users can edit it freely.
Ammo types are defined directly under each caliber (no variant layer).
Production cost = the caliber base cost (TaCZ existing ammo recipe values
in CALIBERS) scaled by cost tier; see cost_for(). (The runtime cost
calculation was removed in v1.7.1; baseCost/costTier in the JSON remain
as the generation spec for these static recipes.)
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
 # v1.3.0: calibers from the Tarkov gunpack (eft) with no TaCZ default AmmoId;
 # base costs are the gunpack's own ammo recipe values for a representative type
 ("127x55","12.7x55mm",None,"lc_specialized",20,[("forge:ingots/copper",10),("forge:gunpowder",3),("forge:gems/lapis",2),("forge:ingots/iron",1)]),
 ("20ga","20/70",None,"shotgun_shells",25,[("forge:ingots/copper",10),("forge:gunpowder",2),("forge:nuggets/iron",3)]),
 ("22lr",".22 LR",None,"pd_cartridges",30,[("forge:ingots/copper",5),("forge:gunpowder",1)]),
 ("366tkm",".366 TKM",None,"ifp_rifle_cartridges",20,[("forge:ingots/copper",6),("forge:gunpowder",2)]),
 ("9x21","9x21mm",None,"pd_cartridges",30,[("forge:ingots/copper",6),("forge:gunpowder",2)]),
 ("40x46","40x46mm",None,"lc_specialized",1,[("forge:ingots/iron",1),("forge:gunpowder",2),("forge:ingots/copper",2)]),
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
 # v1.3.0: named types that exist as separate AmmoIds in the Tarkov gunpack
 # (eft:<caliber>_<type>); penetration mirrors the gunpack armor_ignore x100
 ("556x45","fmj","FMJ",13,1.10,"fmj","",False),
 ("556x45","hp","HP",7,1.50,"hp","",False),
 ("556x45","mk255","Mk 255 Mod 0",10,1.45,"hp","",False),
 ("556x45","sost","Mk 318 Mod 0 (SOST)",33,1.05,"fmj","",False),
 ("556x45","ssaap","SSA AP",57,0.85,"ap","",False),
 ("545x39","fmj","FMJ",24,1.05,"fmj","",False),
 ("545x39","prs","PRS",13,1.15,"hp","",False),
 ("545x39","sp","SP",15,1.20,"hp","",False),
 ("545x39","t","T",20,1.05,"tracer","tracer",False),
 ("545x39","7n40","7N40",42,0.95,"ap","",False),
 ("545x39","7n39","7N39 Igolnik",62,0.85,"ap","",False),
 ("762x39","fmj","FMJ",26,1.05,"fmj","",False),
 ("762x39","sp","SP",20,1.25,"hp","",False),
 ("762x39","pp","PP gzh",41,0.98,"ap","",False),
 ("762x39","maiap","MAI AP",58,0.90,"ap","",False),
 ("762x51","fmj","BPZ FMJ",37,1.02,"fmj","",False),
 ("762x51","sp","TPZ SP",30,1.15,"hp","",False),
 ("762x51","m80a1","M80A1",55,0.95,"ap","",False),
 ("762x51","m993","M993",65,0.88,"ap","",False),
 ("762x54","fmj","FMJ",36,1.02,"fmj","",False),
 ("762x54","hpbt","HP BT",26,1.20,"hp","",False),
 ("762x54","spbt","SP BT",31,1.10,"hp","",False),
 ("762x54","t46m","T-46M",41,1.00,"tracer","tracer",False),
 ("762x54","7bt1","7BT1",55,0.95,"tracer","tracer",False),
 ("762x54","7n37","7N37",70,0.88,"ap","",False),
 ("9x19","pso","PSO gzh",10,1.15,"hp","",False),
 ("9x19","m882","FMJ M882",18,1.05,"fmj","",False),
 ("9x19","cci","Luger CCI",10,1.30,"hp","",False),
 ("9x19","gt","Green Tracer",14,1.05,"tracer","tracer",True),
 ("9x19","7n31","7N31",39,0.92,"ap","",False),
 ("46x30","jspsx","JSP SX",32,1.15,"hp","",False),
 ("58x42","dbp191","DBP191",40,0.98,"fmj","",False),
 ("58x42","dvc12","DVC-12",55,0.90,"ap","",False),
 ("58x42","rrlp","RRLP",5,1.40,"hp","",False),
 ("50ae","cs","Copper Solid",33,1.05,"fmj","",False),
 ("50bmg","hp","HP",34,1.30,"hp","",False),
 ("50bmg","m21","M21 Tracer",45,1.00,"tracer","tracer",False),
 ("12ga","65","6.5mm Express Buckshot",2,1.15,"hp","",False),
 ("12ga","poleva3","Poleva-3 Slug",17,1.25,"fmj","",False),
 ("12ga","piranha","Piranha",24,1.10,"hp","",False),
 ("12ga","rip","RIP",2,1.60,"hp","",False),
 ("12ga","50bmg",".50 BMG Slug",26,1.20,"fmj","",False),
 ("9x39","pab9","PAB-9",47,0.98,"ap","",False),
 ("9x39","fmj","FMJ",28,1.05,"fmj","",False),
 ("127x55","ps12a","PS12A",10,1.50,"hp","",True),
 ("127x55","ps12","PS12",28,1.10,"fmj","",True),
 ("127x55","ps12b","PS12B",46,0.95,"ap","",True),
 ("127x55","sts130pt","SC-130PT",45,1.00,"fmj","",False),
 ("127x55","sts130pt2","SC-130PT2",50,0.98,"ap","",False),
 ("127x55","sts130vps","SC-130VPS",85,0.85,"ap","",False),
 ("20ga","75","7.5mm Buckshot",2,1.15,"hp","",True),
 ("20ga","6u","Poleva-6u Slug",17,1.25,"fmj","",True),
 ("20ga","flechette","Flechette",24,0.95,"ap","",False),
 ("20ga","tss","TSS AP Slug",30,1.05,"ap","",True),
 ("22lr","fmj",".22 LR",10,1.00,"fmj","",True),
 ("366tkm","shotshell","Shotshell",2,1.30,"hp","",False),
 ("366tkm","fmj","FMJ",23,1.05,"fmj","",True),
 ("366tkm","eko","EKO",30,1.10,"fmj","",False),
 ("366tkm","ap","AP-M",42,0.95,"ap","",True),
 ("9x21","sp12","SP12",15,1.25,"hp","",True),
 ("9x21","sp11","SP11",18,1.15,"hp","",False),
 ("9x21","sp10","SP10",22,1.10,"fmj","",True),
 ("9x21","7u4","7U4",27,1.05,"subsonic","subsonic",True),
 ("9x21","sp13","SP13",32,0.98,"ap","",False),
 ("9x21","7n42","7N42",38,0.95,"ap","",True),
 ("40x46","m382","M381 HE",50,1.00,"fmj","",True),
 ("40x46","m406","M386 HE",50,1.00,"fmj","",False),
 ("40x46","m433","M433 HEDP",60,1.00,"ap","",False),
 ("40x46","m576","M576 MP-APERS",20,1.00,"hp","",False),
]
JAM = {"hp":1.3,"subsonic":0.6,"ap":1.1,"tracer":1.0,"fmj":1.0}
def tier(pen): return 1 if pen<=20 else 2 if pen<=32 else 3 if pen<=44 else 4 if pen<=55 else 5
COUNT_FACTOR = {1:1.0,2:0.8,3:0.6,4:0.45,5:0.3}

# muzzle velocity m/s: caliber default, per-type overrides, subsonic default
CAL_VEL = {"556x45":920,"545x39":880,"762x39":715,"762x51":840,"9x19":400,"45acp":260,
 "57x28":715,"46x30":610,"300blk":670,"762x54":830,"9x39":290,"12ga":400,"50bmg":900,
 "338":900,"762x25":420,"357mag":430,"50ae":470,"58x42":930,"68x51":900,
 "127x55":300,"20ga":400,"22lr":330,"366tkm":580,"9x21":460,"40x46":76}
VEL_OVERRIDE = {("556x45","m856"):940,("556x45","m856a1"):945,("556x45","m855a1"):960,
 ("556x45","m995"):1013,("556x45","warmageddon"):900,("545x39","us"):303,
 ("762x39","us"):293,("9x19","quakemaker"):305,("9x19","rip"):430,("57x28","sb193"):305,
 ("46x30","subsonic_sx"):290,("300blk","whisper"):305,("12ga","buckshot"):385,
 ("12ga","flechette"):320,("12ga","ap20"):510,("762x51","m61"):850,("338","ap"):920}
# tracer glow color (RGB hex): NATO/western red, Russian/Chinese green, shotgun orange
GREEN_CALS = {"545x39","762x39","762x54","9x39","762x25","58x42","127x55","366tkm","9x21"}
def glow_color(cal):
    if cal in GREEN_CALS: return "#3DFF57"
    if cal in ("12ga","20ga"): return "#FF9500"
    return "#FF3B30"
def velocity(cal, vid, flags):
    if (cal,vid) in VEL_OVERRIDE: return VEL_OVERRIDE[(cal,vid)]
    if "subsonic" in flags: return 300
    return CAL_VEL.get(cal, 800)
def cost_for(base_count, base_mats, t):
    """Base recipe scaled by tier (generation spec; no runtime mirror)."""
    mats = [{"item":{"tag":tag},"count":cnt} for tag,cnt in base_mats]
    if t>=3: mats.append({"item":{"tag":"forge:nuggets/iron"},"count":t*2})
    if t>=4: mats.append({"item":{"tag":"forge:ingots/iron"},"count":t-2})
    if t>=5: mats.append({"item":{"tag":"forge:gems/lapis"},"count":2})
    return max(1, round(base_count*COUNT_FACTOR[t])), mats

def main():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    labels = {c[0]:c[1] for c in CALIBERS}
    calibers = {}
    variants = []
    for cal,label,ammo_id,group,base_count,base_mats in CALIBERS:
        calibers[cal] = {
            "label": label, "ammoId": ammo_id, "group": group,
            "baseCost": {"count": base_count,
                         "materials": [{"tag": tag, "count": cnt} for tag,cnt in base_mats]},
            "types": [],
        }
    for cal,vid,name,pen,dmg,typ,flags,rep in V:
        tracer = "tracer" in flags
        entry = {
            "id": vid, "name": name, "penetration": pen, "damage": dmg, "type": typ,
            "tracer": tracer, "subsonic": "subsonic" in flags,
            "jamMultiplier": JAM[typ], "costTier": tier(pen), "representative": rep,
            "velocity": velocity(cal, vid, flags),
            "glowColor": glow_color(cal),
            "glowIntensity": 1.0 if tracer else 0.0,
            "glowEvery": 1 if tracer else 0,
            "hitGlow": tracer,
        }
        calibers[cal]["types"].append(entry)
        variants.append(dict(entry, caliber=cal, caliberLabel=labels[cal]))
    doc = {"_comment": "tarkovtacz ammo types, defined directly under each caliber. Edit freely: "
                       "add/remove types, change name/penetration/damage/velocity/glow. "
                       "caliber key is matched against the gunpack AmmoId path (aliases like 9mm=9x19, 308=762x51). "
                       "damage is a multiplier on the gun's base damage; penetration uses the Tarkov scale; "
                       "velocity is muzzle velocity in m/s (distance falloff). "
                       "glowColor is RGB hex (#FF3B30) or [r,g,b]; glowEvery = glow every Nth shot (0 = never); "
                       "glowIntensity 0-2; hitGlow = glow effect on hit. "
                       "baseCost is the caliber's base production cost (TaCZ existing ammo recipe values); "
                       "workbench cost scales it by costTier. "
                       "Apply edits with /tarkovtacz ammo reload (OP) or restart.",
           "version": 3, "calibers": calibers}
    res = os.path.join(root,"src/main/resources/assets/tarkovtacz/ammo_types_default.json")
    with open(res,"w") as f: json.dump(doc,f,indent=1,ensure_ascii=False); f.write("\n")
    old = os.path.join(root,"src/main/resources/assets/tarkovtacz/ammo_variants_default.json")
    if os.path.exists(old): os.remove(old)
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
        count, mats = cost_for(cal[4], cal[5], t)
        recipe = {"materials":mats,
                  "result":{"type":"ammo","group":cal[3],"id":cal[2],"count":count,
                            "nbt":{"tarkovtacz":{"ammoType":v["type"],"ammoTypeId":v["id"]}}},
                  "type":"tacz:gun_smith_table_crafting"}
        with open(os.path.join(outdir,"ammo",f"{v['caliber']}_{v['id']}.json"),"w") as f:
            json.dump(recipe,f,indent=1); f.write("\n")
        n+=1
    # magazines / blank frame / cleaning kit as custom results in the ammo tab group
    def custom(name, item, count, nbt, mats):
        r = {"materials":[{"item":({"tag":m[0]} if m[0].startswith("forge:") else {"item":m[0]}),"count":m[1]} for m in mats],
             "result":{"type":"custom","group":"tacz:ammo",
                       "item":{"item":item,"count":count,"nbt":nbt}},
             "type":"tacz:gun_smith_table_crafting"}
        with open(os.path.join(outdir,name+".json"),"w") as f: json.dump(r,f,indent=1); f.write("\n")
        eftdir = os.path.join(root,"src/main/resources/data/eft/recipes/tarkovtacz")
        os.makedirs(eftdir,exist_ok=True)
        # eft-namespace copies only matter with the Tarkov gunpack, which
        # requires Arcana (modid taczexpands): gate them on it so they do
        # not clutter the workbench in gunpack-less environments. (A gunpack
        # is not a mod, so forge:mod_loaded cannot test for it directly.)
        eft_r = {"conditions":[{"type":"forge:mod_loaded","modid":"taczexpands"}], **r}
        with open(os.path.join(eftdir,name+".json"),"w") as f: json.dump(eft_r,f,indent=1); f.write("\n")
    # family magazine materials must stay unique per family (same trick as old crafting recipes)
    # Clear stale eft-namespace output before custom() writes fresh copies.
    eft_root = os.path.join(root,"src/main/resources/data/eft")
    if os.path.isdir(eft_root): shutil.rmtree(eft_root)
    fam_extra = {"stanag":"minecraft:iron_nugget","ak762":"minecraft:coal","ak545":"minecraft:redstone",
                 "sr25":"minecraft:ender_pearl","scarh":"minecraft:blaze_powder","fal":"minecraft:flint",
                 "g3":"minecraft:gunpowder","mp5":"minecraft:slime_ball","glock":"minecraft:gold_nugget",
                 "m1911":"minecraft:gold_ingot","usp":"minecraft:diamond","svd":"minecraft:amethyst_shard",
                 "vss":"minecraft:echo_shard","p90":"minecraft:glowstone_dust","g36":"minecraft:lapis_lazuli",
                 "aug":"minecraft:quartz","ak556":"minecraft:copper_ingot","ump":"minecraft:clay_ball",
                 "vector":"minecraft:prismarine_shard","mp7":"minecraft:phantom_membrane",
                 "mp9":"minecraft:rabbit_foot","pp2000":"minecraft:spider_eye",
                 "deagle":"minecraft:netherite_scrap","famas":"minecraft:emerald","tavor":"minecraft:bone",
                 "qsz92":"minecraft:sugar","mp443":"minecraft:paper","fn57":"minecraft:feather",
                 "ucp":"minecraft:string","ash12":"minecraft:iron_block","vks":"minecraft:gold_block",
                 "ak50":"minecraft:diamond_block","qbz95":"minecraft:bamboo","sr2":"minecraft:kelp",
                 "sv99":"minecraft:stick","vpo101":"minecraft:oak_log","rsh12":"minecraft:obsidian"}
    fam_cap = {"glock":17,"m1911":7,"usp":12,"deagle":7,"svd":10,"sr25":20,"scarh":20,"fal":20,"g3":20,"vss":20,"p90":50,"vector":33,
               "qsz92":20,"mp443":17,"fn57":20,"ucp":20,"ash12":20,"vks":5,"ak50":10,"qbz95":30,"sr2":30,"sv99":10,"vpo101":10,"rsh12":5}
    # Extended capacities on the workbench too (v1.7.1): every named
    # capacity above the standard one, up to the family cap (mirror of
    # FamilyTable.defaultCap), at base materials + the same upgrade
    # surcharge scaled by capacity: iron-equivalent cap//5 (blocks +
    # ingots), 100 = netherite scrap + iron. Strictly increasing in
    # cap so two capacities of one family never share ingredients
    # (glock 19/21/33, ak545 45/60/95). The
    # crafting upgrade stays: it preserves family/condition of an
    # existing empty magazine, which a static workbench result cannot.
    fam_max = {"glock":33,"m1911":33,"usp":33,"deagle":33,"qsz92":33,"mp443":33,
               "fn57":33,"ucp":33,"p90":50,"mp5":50,"ump":50,"vector":50,"mp7":50,
               "mp9":50,"pp2000":50,"sr2":50,"qbz95":75,"vks":20,"ak50":20,"rsh12":20,
               "stanag":100,"ak762":100,"ak545":100,"ak556":100,"g36":100,"aug":100,
               "famas":100,"tavor":100}
    def upgrade_surcharge(cap):
        if cap >= 100:
            return [("minecraft:netherite_scrap",1),("forge:ingots/iron",1)]
        iron = max(1, cap // 5)
        out = []
        if iron // 9: out.append(("minecraft:iron_block", iron // 9))
        if iron % 9: out.append(("forge:ingots/iron", iron % 9))
        return out
    names_path = os.path.join(root,"src/main/resources/assets/tarkovtacz/magazine_names_default.json")
    with open(names_path) as f: mag_names = json.load(f)["families"]
    for fam,extra in fam_extra.items():
        cap = fam_cap.get(fam,30)
        base_mats = [("forge:ingots/iron",2),("forge:ingots/copper",1),(extra,1)]
        custom(f"magazine_{fam}","tarkovtacz:magazine",1,
               "{tarkovtacz:{family:\"%s\",capacity:%d,condition:100.0,checked:1b}}"%(fam,cap),
               base_mats)
        named_caps = sorted(int(c) for c in mag_names.get(fam,{}).get("names",{}))
        for ext_cap in named_caps:
            if ext_cap <= cap or ext_cap > fam_max.get(fam,30): continue
            custom(f"magazine_{fam}_{ext_cap}","tarkovtacz:magazine",1,
                   "{tarkovtacz:{family:\"%s\",capacity:%d,condition:100.0,checked:1b}}"%(fam,ext_cap),
                   base_mats + upgrade_surcharge(ext_cap))
    custom("blank_magazine","tarkovtacz:blank_magazine",2,"{}",
           [("forge:ingots/iron",7)])
    custom("cleaning_kit","tarkovtacz:cleaning_kit",2,"{}",
           [("minecraft:paper",1),("minecraft:iron_nugget",1),("minecraft:glass_bottle",1)])
    # Tarkov gunpack (eft) workbench: recipes under the eft namespace pass its
    # whitelist (^eft:.*$) and produce the gunpack's named ammo directly.
    # Materials/counts are the gunpack's own ammo recipe values
    # (tools/eft_ammo_recipes.json snapshot). The two types whose gunpack
    # recipe result id is mistyped (545x39_ps, 762x54r_spbt) get recipes here
    # with the sibling recipe's cost.
    with open(os.path.join(root,"tools/eft_ammo_recipes.json")) as f: eft_recipes = json.load(f)
    eft_recipes.setdefault("eft:545x39_ps", eft_recipes["eft:545x39_fmj"])
    eft_recipes.setdefault("eft:762x54r_spbt", eft_recipes["eft:762x54r_hpbt"])
    eft_ammo_dir = os.path.join(root,"src/main/resources/data/eft/recipes/tarkovtacz/ammo")
    os.makedirs(eft_ammo_dir,exist_ok=True)
    m=0
    for ammo_id,rec in sorted(eft_recipes.items()):
        path = ammo_id.split(":",1)[1]
        recipe = {"conditions":[{"type":"forge:mod_loaded","modid":"taczexpands"}],
                  "materials":rec["materials"],
                  "result":{"type":"ammo","group":"tacz:ammo","id":ammo_id,"count":rec["count"]},
                  "type":"tacz:gun_smith_table_crafting"}
        with open(os.path.join(eft_ammo_dir,path+".json"),"w") as f:
            json.dump(recipe,f,indent=1); f.write("\n")
        m+=1
    # recipe filter merge: TaCZ merges same-id filters from all packs, so this
    # adds tarkovtacz recipes to the EFT workbench whitelist without touching
    # the gunpack's own filter file.
    filter_dir = os.path.join(root,"src/main/resources/data/eft/recipe_filters")
    os.makedirs(filter_dir,exist_ok=True)
    with open(os.path.join(filter_dir,"eft_workbench.json"),"w") as f:
        json.dump({"whitelist":["^tarkovtacz:.*$"],"blacklist":[]},f,indent=1); f.write("\n")
    print(f"types={len(variants)} ammo recipes={n} eft ammo recipes={m}")

if __name__=="__main__": main()
