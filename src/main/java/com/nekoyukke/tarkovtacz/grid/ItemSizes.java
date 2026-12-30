package com.nekoyukke.tarkovtacz.grid;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.gun.*;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;

/** Footprint (w x h) resolution: config override > TaCZ data > vanilla heuristic > 1x1. */
public final class ItemSizes {
    private ItemSizes() {}
    private static final java.util.Map<String, int[]> CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static int cacheHash = Integer.MIN_VALUE;
    public static int[] sizeOf(ItemStack stack) {
        if (!stack.isEmpty()) {
            int h = Config.SIZE_OVERRIDES.get().hashCode() * 31 + Config.ATTACHMENT_SIZE_BONUS.get().hashCode()
                + Config.PROFILES.get().hashCode() * 131;
            if (h != cacheHash) { CACHE.clear(); cacheHash = h; }
            // Key on size-relevant identity only: whole-NBT keys churn every shot
            // (condition/queue tags) and bloat the cache.
            IGun keyGun = IGun.getIGunOrNull(stack);
            IAttachment keyAtt = IAttachment.getIAttachmentOrNull(stack);
            String key = BuiltInRegistries.ITEM.getKey(stack.getItem())
                + "|" + (keyGun != null ? keyGun.getGunId(stack) : "")
                + "|" + (stack.getItem() instanceof com.nekoyukke.tarkovtacz.item.MagazineItem
                        ? GunState.magFamily(stack) + ":" + GunState.magCapacity(stack) : "")
                + "|" + (keyAtt != null ? String.valueOf(keyAtt.getAttachmentId(stack)) : "")
                + "|" + (keyGun != null ? AttachmentSizes.cacheKeyPart(stack) : "")
                + "|" + dummyKey(stack);
            int[] hit = CACHE.get(key);
            if (hit != null) return hit;
            int[] r = sizeOfUncached(stack);
            if (CACHE.size() < 4096) CACHE.put(key, r);
            return r;
        }
        return sizeOfUncached(stack);
    }
    /** Unsearched-chest dummy stacks carry only their footprint (B2). */
    private static String dummyKey(ItemStack stack) {
        var tag = stack.getTag();
        return tag != null && tag.contains("tarkovtacz_dummy_w")
            ? "dummy" + tag.getInt("tarkovtacz_dummy_w") + "x" + tag.getInt("tarkovtacz_dummy_h") : "";
    }
    private static int[] sizeOfUncached(ItemStack stack) {
        if (stack.isEmpty()) return new int[]{1, 1};
        var dummyTag = stack.getTag();
        if (dummyTag != null && dummyTag.contains("tarkovtacz_dummy_w"))
            return new int[]{Math.max(1, Math.min(16, dummyTag.getInt("tarkovtacz_dummy_w"))),
                             Math.max(1, Math.min(16, dummyTag.getInt("tarkovtacz_dummy_h")))};
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        IGun gun = IGun.getIGunOrNull(stack);
        String gunId = gun != null ? gun.getGunId(stack).toString() : null;
        for (String line : Config.SIZE_OVERRIDES.get()) {
            String[] a = line.split("=");
            if (a.length != 2) continue;
            String key = a[0].trim();
            if (key.equals(itemId.toString()) || (gunId != null && key.equals("gun:" + gunId))) {
                int[] g = parse(a[1]); if (g != null) return g;
            }
        }
        if (gun != null) {
            Profile prof = TarkovTacz.profileOf(stack);
            if (prof != null && prof.grid != null)
                return AttachmentSizes.sizedWithAttachments(prof.grid.clone(), stack);
            String type = TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).map(i -> i.getType()).orElse("");
            return AttachmentSizes.sizedWithAttachments(switch (type == null ? "" : type.toLowerCase()) {
                case "pistol" -> new int[]{2, 1};
                case "smg" -> new int[]{3, 2};
                case "rifle", "shotgun" -> new int[]{5, 2};
                case "dmr" -> new int[]{5, 2};
                case "sniper" -> new int[]{6, 2};
                case "mg" -> new int[]{6, 3};
                case "rpg" -> new int[]{6, 3};
                default -> new int[]{4, 2};
            }, stack);
        }
        if (IAmmo.getIAmmoOrNull(stack) != null) return new int[]{1, 1};
        IAttachment att = IAttachment.getIAttachmentOrNull(stack);
        if (att != null && att.getType(stack) != null) {
            return switch (att.getType(stack)) {
                case SCOPE, STOCK, EXTENDED_MAG -> new int[]{2, 1};
                default -> new int[]{1, 1};
            };
        }
        if (stack.getItem() instanceof com.nekoyukke.tarkovtacz.item.MagazineItem) {
            int cap = GunState.magCapacity(stack);
            if (cap >= 75) return new int[]{2, 2};
            if (cap >= 60) return new int[]{1, 3};
            if (cap >= 40) return new int[]{1, 2};
            String fam = GunState.magFamily(stack);
            if (fam.equals("glock") || fam.equals("m1911") || fam.equals("usp") || fam.equals("deagle")) return new int[]{1, 1};
            return new int[]{1, 2};
        }
        Item item = stack.getItem();
        if (item instanceof ArmorItem armor) {
            return switch (armor.getEquipmentSlot()) {
                case HEAD -> new int[]{2, 2};
                case CHEST -> new int[]{3, 3};
                case LEGS -> new int[]{2, 3};
                default -> new int[]{2, 2};
            };
        }
        if (item instanceof SwordItem || item instanceof TridentItem) return new int[]{1, 3};
        if (item instanceof PickaxeItem || item instanceof AxeItem || item instanceof ShovelItem || item instanceof HoeItem) return new int[]{1, 3};
        if (item instanceof BowItem || item instanceof CrossbowItem) return new int[]{2, 3};
        if (item instanceof ShieldItem) return new int[]{2, 3};
        if (item instanceof BlockItem) return new int[]{1, 1};
        String path = itemId.getPath();
        if (path.contains("backpack") || path.contains("rucksack")) return new int[]{4, 4};
        return new int[]{1, 1};
    }
    static int[] parse(String s) {
        try { String[] a = s.trim().toLowerCase().split("x");
            return new int[]{Math.max(1, Math.min(16, Integer.parseInt(a[0]))), Math.max(1, Math.min(16, Integer.parseInt(a[1])))}; }
        catch (Exception e) { return null; }
    }
}
