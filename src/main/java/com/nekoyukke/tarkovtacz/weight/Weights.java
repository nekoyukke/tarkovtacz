package com.nekoyukke.tarkovtacz.weight;

import com.nekoyukke.tarkovtacz.grid.GridStore;
import com.nekoyukke.tarkovtacz.gun.AmmoTypes;
import com.nekoyukke.tarkovtacz.gun.GunState;
import com.nekoyukke.tarkovtacz.item.ContainerItem;
import com.nekoyukke.tarkovtacz.item.MagazineItem;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IAmmo;
import com.tacz.guns.api.item.IAmmoBox;
import com.tacz.guns.api.item.IAttachment;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Item weight model (kg). Pure functions (caliber / gun type / armor /
 * vanilla heuristic / overload penalties) are static and unit-testable;
 * stack/player totals walk live ItemStacks.
 *
 * Resolution order per unit: config override > TaCZ gun/ammo/attachment >
 * this mod's magazine/container > armor > vanilla heuristic.
 * An override replaces the WHOLE unit weight (loaded rounds and container
 * contents included), so "tacz:ak47" style gun overrides are predictable.
 * Override keys: "<itemId>=<kg>" or "gun:<gunId>=<kg>" (same shape as
 * Config.SIZE_OVERRIDES). The parent feeds Config.WEIGHT_OVERRIDES into
 * {@link #setOverrides(List)} on config load/reload; until then no overrides.
 *
 * Container contents recurse through GridStore (this mod's containers) and
 * through vanilla-style NBT item lists (shulker BlockEntityTag.Items,
 * bundle Items). Depth is capped at {@link #MAX_DEPTH} and the number of
 * visited stacks at {@link #MAX_NODES}, so cyclic/duplicated NBT cannot
 * hang the tick; deeper contents simply stop adding weight.
 */
public final class Weights {
    private Weights() {}

    public static final int MAX_DEPTH = 4;
    public static final int MAX_NODES = 1024;

    // ---------- config overrides (fed by parent from Config) ----------
    private static volatile Map<String, Double> overrides = Map.of();

    /** Parse "itemId=kg" / "gun:gunId=kg" lines. Bad lines are skipped, kg clamped to [0, 10000]. Pure. */
    public static Map<String, Double> parseOverrides(List<? extends String> lines) {
        Map<String, Double> out = new HashMap<>();
        if (lines == null) return out;
        for (String line : lines) {
            if (line == null) continue;
            int eq = line.lastIndexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            try {
                double kg = Double.parseDouble(line.substring(eq + 1).trim());
                if (Double.isNaN(kg) || Double.isInfinite(kg)) continue;
                out.put(key, Math.max(0, Math.min(10_000, kg)));
            } catch (NumberFormatException ignored) {}
        }
        return out;
    }

        /** Rig/backpack shell weight coefficients (config; defaults keep the
     *  pre-v1.6.0 formula so existing weights do not change). */
    public static volatile double containerWeightBaseKg = 0.6;
    public static volatile double containerWeightPerCellKg = 0.02;
    public static double containerShellKg(ContainerItem ci) {
        return containerWeightBaseKg + ci.cols() * ci.rows() * containerWeightPerCellKg;
    }
public static void setOverrides(List<? extends String> lines) {
        overrides = Map.copyOf(parseOverrides(lines));
    }

    public static void setOverrides(Map<String, Double> map) {
        overrides = map == null ? Map.of() : Map.copyOf(map);
    }

    public static Map<String, Double> overrides() { return overrides; }

    // ---------- pure weight tables ----------

    /** Weight of one loose round by caliber key or full AmmoId. Pure. */
    public static double roundWeightKg(String caliberOrAmmoId) {
        if (caliberOrAmmoId == null) return 0.015;
        String cal = AmmoTypes.canonicalCaliber(caliberOrAmmoId);
        return switch (cal) {
            case "22lr" -> 0.0035;
            case "57x28" -> 0.006;
            case "46x30" -> 0.007;
            case "762x25" -> 0.011;
            case "9x19", "9x21" -> 0.012;
            case "58x42" -> 0.013;
            case "300blk" -> 0.014;
            case "545x39" -> 0.0105;
            case "556x45" -> 0.012;
            case "68x51" -> 0.020;
            case "762x39", "366tkm" -> 0.016;
            case "45acp" -> 0.021;
            case "9x39" -> 0.023;
            case "762x54" -> 0.024;
            case "762x51" -> 0.025;
            case "50ae" -> 0.030;
            case "20ga" -> 0.035;
            case "12ga" -> 0.045;
            case "338" -> 0.045;
            case "127x55" -> 0.055;
            case "50bmg" -> 0.115;
            case "40x46" -> 0.23;
            default -> cal.startsWith("338") ? 0.045 : 0.015;
        };
    }

    /** Empty gun weight by TaCZ common-index type. Pure. */
    public static double gunTypeWeightKg(String type) {
        if (type == null) return 3.5;
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "pistol" -> 1.0;
            case "smg" -> 2.8;
            case "rifle" -> 3.6;
            case "shotgun" -> 3.8;
            case "dmr" -> 4.5;
            case "sniper" -> 6.0;
            case "rpg" -> 7.0;
            case "mg" -> 8.0;
            default -> 3.5;
        };
    }

    /** Installed/loose attachment weight by slot type. Pure. */
    public static double attachmentWeightKg(AttachmentType type) {
        if (type == null) return 0.2;
        return switch (type) {
            case SCOPE -> 0.45;
            case STOCK -> 0.5;
            case MUZZLE -> 0.25;
            case EXTENDED_MAG -> 0.2;
            case GRIP -> 0.15;
            case LASER -> 0.1;
            case NONE -> 0.2;
        };
    }

    /** Empty magazine weight from capacity (pistol families are lighter). Pure. */
    public static double magEmptyWeightKg(String family, int capacity) {
        int cap = Math.max(0, Math.min(GunState.MAX_QUEUE, capacity));
        String f = family == null ? "" : family.toLowerCase(Locale.ROOT);
        boolean pistol = f.equals("glock") || f.equals("m1911") || f.equals("usp")
            || f.equals("deagle") || f.equals("mp443") || f.equals("qsz92") || f.equals("fn57");
        return pistol ? 0.06 + cap * 0.003 : 0.08 + cap * 0.004;
    }

    /** Armor weight from slot + material name (unknown materials scale by defense). Pure. */
    public static double armorWeightKg(EquipmentSlot slot, String materialName, int defense) {
        double base = switch (slot == null ? EquipmentSlot.CHEST : slot) {
            case HEAD -> 1.2;
            case CHEST -> 4.5;
            case LEGS -> 3.0;
            case FEET -> 1.0;
            default -> 2.0;
        };
        String m = materialName == null ? "" : materialName.toLowerCase(Locale.ROOT);
        double factor = switch (m) {
            case "leather" -> 0.6;
            case "turtle" -> 0.7;
            case "chain", "chainmail" -> 0.9;
            case "iron" -> 1.0;
            case "diamond" -> 1.3;
            case "netherite" -> 1.5;
            case "gold" -> 1.6;
            default -> Math.max(0.4, Math.min(2.0, 0.5 + Math.max(0, defense) * 0.08));
        };
        return base * factor;
    }

    /**
     * Vanilla / unknown-item heuristic by id path. Deliberately game-scaled
     * (a full stack of cobblestone must not be 64 kg), not real-world.
     * Pure: flags are passed in so tests need no registries.
     */
    public static double heuristicWeightKg(String itemId, boolean isBlock, boolean isFood, int maxStackSize) {
        String path = itemId == null ? "" : itemId.toLowerCase(Locale.ROOT);
        int colon = path.lastIndexOf(':');
        if (colon >= 0) path = path.substring(colon + 1);

        // this mod's small items (also matches other mods' same-named items, fine)
        if (path.contains("bandage")) return 0.05;
        if (path.contains("splint")) return 0.10;
        if (path.contains("painkiller")) return 0.05;
        if (path.contains("medkit") || path.contains("ai2") || path.contains("ai_2")) return 0.35;
        if (path.contains("tourniquet")) return 0.08;
        if (path.equals("cms") || path.contains("surgical")) return 0.40;
        if (path.contains("cleaning_kit")) return 0.30;
        if (path.contains("blank_magazine")) return 0.15;

        if (path.contains("anvil")) return 25.0;
        if (path.contains("minecart")) return 8.0;
        if (path.endsWith("_boat") || path.contains("boat")) return 5.0;
        if (path.contains("obsidian")) return 2.0;
        if (path.contains("iron_block") || path.contains("gold_block") || path.contains("copper_block")
                || path.contains("netherite_block") || path.contains("raw_iron_block")
                || path.contains("raw_gold_block") || path.contains("raw_copper_block")) return 4.0;
        if (path.contains("diamond_block") || path.contains("emerald_block") || path.contains("lapis_block")
                || path.contains("redstone_block") || path.contains("coal_block")) return 2.0;
        if (path.contains("tnt")) return 1.5;
        if (path.contains("elytra")) return 1.5;
        if (path.contains("saddle")) return 2.0;
        if (path.contains("shield")) return 3.0;
        if (path.contains("crossbow")) return 1.5;
        if (path.equals("bow") || path.endsWith("_bow")) return 0.8;
        if (path.contains("trident")) return 1.5;
        if (path.contains("pickaxe")) return 1.8;
        if (path.contains("axe")) return 1.6; // also matches pickaxe, already handled above
        if (path.contains("sword")) return 1.2;
        if (path.contains("shovel")) return 1.2;
        if (path.contains("hoe")) return 1.2;
        if (path.contains("fishing_rod")) return 0.4;
        if (path.contains("arrow")) return 0.03;
        if (path.contains("water_bucket") || path.contains("lava_bucket") || path.contains("milk_bucket")
                || path.contains("powder_snow_bucket")) return 3.0;
        if (path.contains("bucket")) return 0.8;
        if (path.contains("potion") || path.contains("bottle")) return 0.5;
        if (path.contains("netherite_ingot") || path.contains("gold_ingot")) return 1.2;
        if (path.contains("ingot") || path.contains("raw_iron") || path.contains("raw_gold")
                || path.contains("raw_copper")) return 0.8;
        if (path.contains("nugget")) return 0.1;
        if (path.contains("diamond") || path.contains("emerald")) return 0.05;
        if (path.contains("coal") || path.contains("charcoal")) return 0.2;
        if (path.contains("gunpowder")) return 0.1;
        if (path.contains("redstone")) return 0.05;
        if (path.contains("ender_pearl")) return 0.1;
        if (path.equals("bed") || path.endsWith("_bed")) return 3.0;
        if (path.contains("door")) return 2.0;
        if (path.contains("book")) return 0.4;
        if (path.contains("paper")) return 0.01;
        if (path.contains("stick")) return 0.05;
        if (path.contains("string")) return 0.02;
        if (path.contains("backpack") || path.contains("rucksack")) return 2.0;
        if (path.contains("shulker_box")) return 1.0;
        if (path.contains("bundle")) return 0.2;

        if (isFood) {
            if (path.contains("beef") || path.contains("pork") || path.contains("mutton")
                    || path.contains("chicken") || path.contains("rabbit") || path.contains("cod")
                    || path.contains("salmon")) return 0.4;
            if (path.contains("bread") || path.contains("potato") || path.contains("carrot")
                    || path.contains("beetroot")) return 0.3;
            if (path.contains("apple") || path.contains("berries") || path.contains("melon")
                    || path.contains("cookie") || path.contains("kelp")) return 0.15;
            return 0.25;
        }
        if (isBlock) {
            if (path.contains("log") || path.contains("wood") || path.contains("stem")) return 1.2;
            if (path.contains("planks") || path.contains("slab") || path.contains("stairs")) return 0.6;
            if (path.contains("glass")) return 0.3;
            if (path.contains("dirt") || path.contains("sand") || path.contains("gravel")
                    || path.contains("clay")) return 0.5;
            if (path.contains("ore")) return 1.0;
            if (path.contains("leaves") || path.contains("wool") || path.contains("carpet")) return 0.1;
            return 0.4;
        }
        if (maxStackSize >= 64) return 0.10;
        if (maxStackSize >= 16) return 0.25;
        return 0.8;
    }

    // ---------- overload penalties (pure) ----------

    /**
     * Overload curve parameters. softKg: penalties start; hardKg: penalties
     * max out. maxSpeedPenalty/maxJumpPenalty are fractions removed at hard
     * (0.45 = 55% speed left); maxHungerMul is the exhaustion multiplier at
     * hard. Parent builds this from config each use (cheap) or caches it.
     */
    public record PenaltyParams(double softKg, double hardKg, double maxSpeedPenalty,
                                double maxJumpPenalty, double maxHungerMul) {
        public static final PenaltyParams DEFAULT = new PenaltyParams(20, 55, 0.45, 0.5, 3.0);
        /** Normalize soft>hard (swapped) / soft==hard (1kg ramp) so a
         *  misconfigured pair cannot create a penalty cliff. */
        public PenaltyParams {
            if (Double.isNaN(softKg)) softKg = 0;
            if (Double.isNaN(hardKg)) hardKg = softKg + 1;
            if (hardKg < softKg) { double t = softKg; softKg = hardKg; hardKg = t; }
            if (hardKg <= softKg) hardKg = softKg + 1;
        }
    }

    /** 0 at/below soft, 1 at/above hard, linear between. Pure. */
    public static double overloadFraction(double kg, double softKg, double hardKg) {
        if (Double.isNaN(kg) || kg <= softKg) return 0;
        if (hardKg <= softKg) return 1;
        return Math.max(0, Math.min(1, (kg - softKg) / (hardKg - softKg)));
    }

    public static double speedMultiplier(double kg, PenaltyParams p) {
        return 1.0 - clamp01(p.maxSpeedPenalty()) * overloadFraction(kg, p.softKg(), p.hardKg());
    }

    public static double jumpMultiplier(double kg, PenaltyParams p) {
        return 1.0 - clamp01(p.maxJumpPenalty()) * overloadFraction(kg, p.softKg(), p.hardKg());
    }

    public static double hungerMultiplier(double kg, PenaltyParams p) {
        double mul = Math.max(1.0, p.maxHungerMul());
        return 1.0 + (mul - 1.0) * overloadFraction(kg, p.softKg(), p.hardKg());
    }

    public static double speedMultiplier(double kg) { return speedMultiplier(kg, PenaltyParams.DEFAULT); }
    public static double jumpMultiplier(double kg) { return jumpMultiplier(kg, PenaltyParams.DEFAULT); }
    public static double hungerMultiplier(double kg) { return hungerMultiplier(kg, PenaltyParams.DEFAULT); }

    private static double clamp01(double v) {
        return Double.isNaN(v) ? 0 : Math.max(0, Math.min(1, v));
    }

    // ---------- stack / player totals ----------

    /** Total weight of a stack, count included. */
    public static double weightOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        int count = Math.max(0, stack.getCount());
        // Corrupt count>1 container: contents exist once, only the shell
        // weight repeats (contents must not be double-counted).
        if (count > 1 && stack.getItem() instanceof ContainerItem ci)
            return unitWeightKg(stack) + (count - 1) * (ci.secure ? 0.5 : containerShellKg(ci));
        return unitWeightKg(stack) * count;
    }

    /** Weight of one item in the stack (container contents included). */
    public static double unitWeightKg(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        return unitWeight(stack, 0, new int[]{0});
    }

    public static double weightOfStacks(Iterable<ItemStack> stacks) {
        double total = 0;
        if (stacks != null) for (ItemStack s : stacks) total += weightOf(s);
        return total;
    }

    /**
     * Carried total: main inventory + hotbar + armor + offhand.
     * NOT included (parent adds if wanted): cursor-carried stack
     * (player.containerMenu.getCarried()) and any externally-worn container
     * (Curios etc.) — just add weightOf(thatStack), contents recurse.
     */
    public static double totalWeightKg(Player player) {
        if (player == null) return 0;
        var inv = player.getInventory();
        return weightOfStacks(inv.items) + weightOfStacks(inv.armor) + weightOfStacks(inv.offhand);
    }

    private static double unitWeight(ItemStack stack, int depth, int[] nodes) {
        if (stack == null || stack.isEmpty() || nodes[0]++ > MAX_NODES) return 0;
        Item item = stack.getItem();
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(item);
        IGun gun = IGun.getIGunOrNull(stack);

        Map<String, Double> ov = overrides;
        if (!ov.isEmpty()) {
            Double v = null;
            if (gun != null) v = ov.get("gun:" + String.valueOf(gun.getGunId(stack)).toLowerCase(Locale.ROOT));
            if (v == null && itemId != null) v = ov.get(itemId.toString().toLowerCase(Locale.ROOT));
            if (v != null) {
                // Override replaces the shell/base weight, not the
                // contents: a container override used to make everything
                // inside weightless, a gun override its loaded rounds.
                if (stack.getItem() instanceof ContainerItem)
                    return v + contentsWeight(stack, depth, nodes);
                if (gun != null) return v + loadedRoundsWeight(stack, gun);
                if (item instanceof MagazineItem)
                    return v + queueSize(stack) * roundWeightKg(GunState.magAmmoId(stack));
                return v;
            }
        }

        if (gun != null) return gunWeight(stack, gun);
        if (item instanceof MagazineItem) {
            int loaded = queueSize(stack);
            return magEmptyWeightKg(GunState.magFamily(stack), GunState.magCapacity(stack))
                + loaded * roundWeightKg(GunState.magAmmoId(stack));
        }
        if (item instanceof ContainerItem ci) {
            double self = ci.secure ? 0.5 : containerShellKg(ci);
            return self + contentsWeight(stack, depth, nodes);
        }
        IAmmoBox box = item instanceof IAmmoBox b ? b : null;
        if (box != null) {
            if (box.isCreative(stack) || box.isAllTypeCreative(stack)) return 0.3;
            int count = Math.max(0, Math.min(10_000, box.getAmmoCount(stack)));
            return 0.3 + count * roundWeightKg(String.valueOf(box.getAmmoId(stack)));
        }
        IAmmo ammo = IAmmo.getIAmmoOrNull(stack);
        if (ammo != null) return roundWeightKg(String.valueOf(ammo.getAmmoId(stack)));
        IAttachment att = IAttachment.getIAttachmentOrNull(stack);
        if (att != null) return attachmentWeightKg(att.getType(stack));
        if (item instanceof ArmorItem armor) {
            String mat = null;
            try { mat = armor.getMaterial().getName(); } catch (Exception ignored) {}
            return armorWeightKg(armor.getEquipmentSlot(), mat, armor.getDefense());
        }
        double self = heuristicWeightKg(itemId == null ? "" : itemId.toString(),
            item instanceof BlockItem, item.isEdible(), item.getMaxStackSize());
        // shulker boxes / bundles / other NBT containers: self + contents
        return self + contentsWeight(stack, depth, nodes);
    }

    private static double loadedRoundsWeight(ItemStack stack, IGun gun) {
        int queued = queueSize(stack);
        int loaded = queued > 0 ? queued
            : GunState.clampTotal(Math.max(0, gun.getCurrentAmmoCount(stack))
                + (gun.hasBulletInBarrel(stack) ? 1 : 0));
        if (loaded <= 0) return 0;
        String ammoId = TimelessAPI.getCommonGunIndex(gun.getGunId(stack))
            .map(i -> i.getGunData().getAmmoId() == null ? null : i.getGunData().getAmmoId().toString())
            .orElse(null);
        if (ammoId == null) ammoId = GunState.magAmmoId(stack);
        return loaded * roundWeightKg(ammoId);
    }
    private static double gunWeight(ItemStack stack, IGun gun) {
        String type = TimelessAPI.getCommonGunIndex(gun.getGunId(stack))
            .map(i -> i.getType()).orElse("");
        double w = gunTypeWeightKg(type);
        for (AttachmentType t : AttachmentType.values()) {
            if (t == AttachmentType.NONE) continue;
            ItemStack att = gun.getAttachment(stack, t);
            if (att != null && !att.isEmpty()) w += attachmentWeightKg(t);
        }
        return w + loadedRoundsWeight(stack, gun);
    }

    /** Loaded-round queue length without decoding every round. */
    private static int queueSize(ItemStack stack) {
        // Overflow rounds are real rounds and weigh the same.
        return Math.min(10_000, GunState.queueSize(stack));
    }

    private static double contentsWeight(ItemStack container, int depth, int[] nodes) {
        if (depth >= MAX_DEPTH) return 0;
        double total = 0;
        List<ItemStack> contents = new ArrayList<>();
        if (container.getItem() instanceof ContainerItem) {
            for (GridStore.Placement p : GridStore.load(container)) {
                if (!p.isRaw()) { contents.add(p.stack); continue; }
                // Unknown-item placement: estimate from raw id + count so
                // it is not weightless.
                var stackTag = p.raw.getCompound("stack");
                String id = stackTag.getString("id");
                int count = p.raw.contains("count", Tag.TAG_INT)
                    ? Math.max(0, p.raw.getInt("count"))
                    : Math.max(0, stackTag.getByte("Count"));
                total += heuristicWeightKg(id, false, false, 64) * count;
            }
        } else {
            CompoundTag tag = container.getTag();
            if (tag == null) return 0;
            ListTag items = null;
            if (tag.contains("BlockEntityTag", Tag.TAG_COMPOUND))
                items = tag.getCompound("BlockEntityTag").getList("Items", Tag.TAG_COMPOUND);
            else if (tag.contains("Items", Tag.TAG_LIST))
                items = tag.getList("Items", Tag.TAG_COMPOUND);
            if (items == null) return 0;
            // Cap parsed entries: a crafted shulker/bundle Items list must
            // not stall the tick (legit containers hold <=27 / bundle cap).
            for (int i = 0; i < Math.min(items.size(), 256); i++) {
                ItemStack s = ItemStack.of(items.getCompound(i));
                if (!s.isEmpty()) contents.add(s);
            }
        }
        for (ItemStack s : contents) {
            if (nodes[0] > MAX_NODES) break;
            total += unitWeight(s, depth + 1, nodes) * Math.max(0, s.getCount());
        }
        return total;
    }
}
