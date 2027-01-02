package com.nekoyukke.tarkovtacz.grid;

import com.nekoyukke.tarkovtacz.item.ContainerItem;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.ItemStack;

/**
 * Container nesting rules (basic rules only; dimensions and the SICC
 * on/off switch come from config).
 *
 * The one allowed nesting is SICC case -> secure pouch. The stash is
 * player storage, not a carried container, so container items (spare
 * rig/backpack/pouch/case) may be stored there. Shulker boxes and
 * bundles never fit in the pouch or the case: that would smuggle
 * capacity (and a death-kept pouch) past the pouch rules. A secure
 * pouch hidden inside a shulker box/bundle is extracted by enforcement
 * (Events) to stash/mail instead of gaining death-keep through the box.
 */
public final class Nesting {
    private Nesting() {}

    /** Which grid a stack is being placed into. */
    public enum GridKind { POCKETS, RIG, BACKPACK, POUCH, SICC, STASH, OTHER }

    public static boolean isSicc(ItemStack stack) {
        return stack != null && !stack.isEmpty()
            && stack.getItem() instanceof ContainerItem ci && ci.sicc;
    }
    public static boolean isSecurePouch(ItemStack stack) {
        return stack != null && !stack.isEmpty()
            && stack.getItem() instanceof ContainerItem ci && ci.secure;
    }
    public static boolean isContainer(ItemStack stack) {
        return stack != null && !stack.isEmpty()
            && stack.getItem() instanceof ContainerItem;
    }
    /** Shulker box (any colour) or bundle, by class or registry path. */
    public static boolean isShulkerOrBundle(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.getItem() instanceof BundleItem) return true;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && isShulkerOrBundlePath(id.getPath());
    }
    /** Pure path check (unit-testable): vanilla shulker/bundle naming. */
    public static boolean isShulkerOrBundlePath(String path) {
        if (path == null) return false;
        String p = path.toLowerCase(java.util.Locale.ROOT);
        return p.contains("shulker_box") || p.equals("bundle") || p.endsWith("_bundle");
    }

    /**
     * Pure nesting decision. carriedKind: 0 = plain item, 1 = container
     * (rig/backpack), 2 = secure pouch, 3 = SICC case, 4 = shulker/bundle.
     */
    public static boolean canPlace(GridKind target, int carriedKind, boolean siccEnabled) {
        if (target == null) return false;
        return switch (carriedKind) {
            case 0 -> true;
            case 4 -> target != GridKind.POUCH && target != GridKind.SICC;
            case 3 -> target == GridKind.STASH || (target == GridKind.POUCH && siccEnabled);
            case 1, 2 -> target == GridKind.STASH;
            default -> false;
        };
    }
    public static int carriedKindOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        if (isShulkerOrBundle(stack)) return 4;
        if (stack.getItem() instanceof ContainerItem ci)
            return ci.sicc ? 3 : ci.secure ? 2 : 1;
        return 0;
    }
    public static boolean canPlaceInGrid(GridKind target, ItemStack stack, boolean siccEnabled) {
        return canPlace(target, carriedKindOf(stack), siccEnabled);
    }
    /** Grid kind of a container item itself (what its own grid is). */
    public static GridKind kindOfContainer(ItemStack container) {
        if (container == null || !(container.getItem() instanceof ContainerItem ci))
            return GridKind.OTHER;
        if (ci.sicc) return GridKind.SICC;
        if (ci.secure) return GridKind.POUCH;
        return "rig".equals(ci.equipKind) ? GridKind.RIG : GridKind.BACKPACK;
    }
    /**
     * Pull secure-pouch entries out of a shulker box / bundle stack
     * (mutates its NBT) and return their raw stack tags, Slot key
     * stripped. Raw tags are returned so unknown-item entries survive
     * verbatim in mail instead of being deleted. Bounded scan: crafted
     * Items lists cannot stall the tick.
     */
    public static java.util.List<net.minecraft.nbt.CompoundTag> extractSecurePouches(ItemStack stack) {
        java.util.List<net.minecraft.nbt.CompoundTag> out = new java.util.ArrayList<>();
        if (!isShulkerOrBundle(stack) || !stack.hasTag()) return out;
        net.minecraft.nbt.CompoundTag tag = stack.getTag();
        net.minecraft.nbt.ListTag items = null;
        boolean shulker = tag.contains("BlockEntityTag", net.minecraft.nbt.Tag.TAG_COMPOUND);
        if (shulker)
            items = tag.getCompound("BlockEntityTag")
                .getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
        else if (tag.contains("Items", net.minecraft.nbt.Tag.TAG_LIST))
            items = tag.getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
        if (items == null || items.isEmpty()) return out;
        for (int i = Math.min(items.size(), 256) - 1; i >= 0; i--) {
            net.minecraft.nbt.CompoundTag entry = items.getCompound(i);
            String id = entry.getString("id");
            String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
            if (!"secure_pouch".equals(path)) continue;
            net.minecraft.nbt.CompoundTag copy = entry.copy();
            copy.remove("Slot");
            out.add(copy);
            items.remove(i);
        }
        if (!out.isEmpty() && items.isEmpty()) {
            // Drop the empty container tag like vanilla does on emptying.
            if (shulker) tag.getCompound("BlockEntityTag").remove("Items");
            else tag.remove("Items");
        }
        return out;
    }
    /** SICC on/off for server paths; client prediction uses the synced flag. */
    public static boolean siccEnabled() {
        if (com.nekoyukke.tarkovtacz.net.Net.useSyncedConfig())
            return com.nekoyukke.tarkovtacz.net.Net.clientEnableSiccCase;
        try { return com.nekoyukke.tarkovtacz.Config.ENABLE_SICC_CASE.get(); }
        catch (RuntimeException e) { return true; } // config not loaded yet
    }
}
