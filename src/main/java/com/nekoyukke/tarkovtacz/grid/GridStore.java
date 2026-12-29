package com.nekoyukke.tarkovtacz.grid;

import net.minecraft.nbt.*;
import net.minecraft.world.item.ItemStack;
import java.util.*;

/** Placements stored in the container item's own NBT. */
public final class GridStore {
    private GridStore() {}
    public static final class Placement {
        public ItemStack stack; public int x, y; public boolean rotated;
        public Placement(ItemStack s, int x, int y, boolean r) { stack = s; this.x = x; this.y = y; rotated = r; }
    }
    public static List<Placement> load(ItemStack container) {
        List<Placement> out = new ArrayList<>();
        CompoundTag root = container.getTag();
        if (root == null) return out;
        ListTag list = root.getList("tarkovtacz_grid", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag c = list.getCompound(i);
            ItemStack s = ItemStack.of(c.getCompound("stack"));
            if (!s.isEmpty()) out.add(new Placement(s, c.getInt("x"), c.getInt("y"), c.getBoolean("rot")));
        }
        return out;
    }
    public static void save(ItemStack container, List<Placement> placements) {
        ListTag list = new ListTag();
        for (Placement p : placements) {
            if (p.stack.isEmpty()) continue;
            CompoundTag c = new CompoundTag();
            c.putInt("x", p.x); c.putInt("y", p.y); c.putBoolean("rot", p.rotated);
            c.put("stack", p.stack.save(new CompoundTag()));
            list.add(c);
        }
        container.getOrCreateTag().put("tarkovtacz_grid", list);
    }
    public static List<GridMath.Rect> rects(List<Placement> placements) {
        List<GridMath.Rect> out = new ArrayList<>();
        for (Placement p : placements) { int[] s = ItemSizes.sizeOf(p.stack); out.add(GridMath.rect(p.x, p.y, s[0], s[1], p.rotated)); }
        return out;
    }
    /** Try to insert whole stack (merge first, then auto-place). Returns leftover count. */
    public static int insert(ItemStack container, int cols, int rows, ItemStack stack) {
        if (stack.isEmpty()) return 0;
        if (stack.getItem() instanceof com.nekoyukke.tarkovtacz.item.ContainerItem) return stack.getCount(); // no nesting, any path
        List<Placement> placements = load(container);
        int remaining = stack.getCount();
        for (Placement p : placements) {
            if (remaining <= 0) break;
            if (ItemStack.isSameItemSameTags(p.stack, stack)) {
                int add = com.nekoyukke.tarkovtacz.gun.GunState.mergeAmount(remaining, p.stack.getCount(), p.stack.getMaxStackSize());
                if (add > 0) { p.stack.grow(add); remaining -= add; }
            }
        }
        if (remaining > 0) {
            int[] size = ItemSizes.sizeOf(stack);
            int[] spot = GridMath.findSpot(cols, rows, rects(placements), size[0], size[1]);
            if (spot != null) {
                int put = Math.min(remaining, stack.getMaxStackSize());
                ItemStack copy = stack.copy(); copy.setCount(put);
                placements.add(new Placement(copy, spot[0], spot[1], spot[2] == 1));
                remaining -= put;
            }
        }
        save(container, placements);
        return remaining;
    }
}
