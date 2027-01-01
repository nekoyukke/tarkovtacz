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
        var dummyTag = stack.getTag();
        if (dummyTag != null && dummyTag.contains("tarkovtacz_dummy_w"))
            return new int[]{Math.max(1, Math.min(16, dummyTag.getInt("tarkovtacz_dummy_w"))),
                             Math.max(1, Math.min(16, dummyTag.getInt("tarkovtacz_dummy_h")))};
        if (!stack.isEmpty()) {
            int h = overrides().hashCode() * 31 + bonusLines().hashCode()
                + profiles().hashCode() * 131 + ItemSizeConfig.generation() * 17;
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
    // Config values throw before the config loads (dev) / are absent in
    // unit tests; footprint resolution must not crash on early calls.
    private static java.util.List<? extends String> overrides() {
        try { return Config.SIZE_OVERRIDES.get(); } catch (IllegalStateException e) { return java.util.List.of(); }
    }
    private static java.util.List<? extends String> bonusLines() {
        try { return Config.ATTACHMENT_SIZE_BONUS.get(); } catch (IllegalStateException e) { return java.util.List.of(); }
    }
    private static java.util.List<? extends String> profiles() {
        try { return Config.PROFILES.get(); } catch (IllegalStateException e) { return java.util.List.of(); }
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
        for (String line : overrides()) {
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
            // Gun-type footprint table lives in config/tarkovtacz/item_sizes.json.
            return AttachmentSizes.sizedWithAttachments(ItemSizeConfig.gunType(type), stack);
        }
        if (IAmmo.getIAmmoOrNull(stack) != null) return ItemSizeConfig.ammo();
        IAttachment att = IAttachment.getIAttachmentOrNull(stack);
        if (att != null && att.getType(stack) != null)
            return ItemSizeConfig.attachmentType(att.getType(stack).name());
        if (stack.getItem() instanceof com.nekoyukke.tarkovtacz.item.MagazineItem)
            return ItemSizeConfig.magazine(GunState.magFamily(stack), GunState.magCapacity(stack));
        Item item = stack.getItem();
        if (item instanceof ArmorItem armor)
            return ItemSizeConfig.armorSlot(armor.getEquipmentSlot().getName());
        // Class -> config key is the basic rule; the sizes are config values.
        String classKey =
            item instanceof SwordItem ? "sword" :
            item instanceof TridentItem ? "trident" :
            item instanceof PickaxeItem ? "pickaxe" :
            item instanceof AxeItem ? "axe" :
            item instanceof ShovelItem ? "shovel" :
            item instanceof HoeItem ? "hoe" :
            item instanceof BowItem ? "bow" :
            item instanceof CrossbowItem ? "crossbow" :
            item instanceof ShieldItem ? "shield" :
            item instanceof BlockItem ? "block" : null;
        if (classKey != null) {
            int[] s = ItemSizeConfig.itemClass(classKey);
            if (s != null) return s;
        }
        int[] byName = ItemSizeConfig.nameKeyword(itemId.getPath());
        if (byName != null) return byName;
        return ItemSizeConfig.fallback();
    }
    static int[] parse(String s) {
        try { String[] a = s.trim().toLowerCase().split("x");
            return new int[]{Math.max(1, Math.min(16, Integer.parseInt(a[0]))), Math.max(1, Math.min(16, Integer.parseInt(a[1])))}; }
        catch (Exception e) { return null; }
    }
}
