package com.nekoyukke.tarkovtacz.grid;

import net.minecraft.nbt.*;
import net.minecraft.world.item.ItemStack;
import java.util.*;

/** Placements stored in the container item's own NBT. */
public final class GridStore {
    private GridStore() {}
    /** Cap on placements parsed into live ItemStacks. Config containers can
     *  be up to 16x12 (ItemSizeConfig container caps), and legacy grids
     *  could be 32x32, so a legit grid can hold 1024 1x1 placements. Entries beyond the cap
     *  (crafted NBT) are kept as raw placements and written back untouched,
     *  so load->save never silently drops contents. */
    public static final int MAX_PLACEMENTS = 1024;
    /** Entries beyond this are kept as one aggregated raw blob (written
     *  back verbatim) so crafted NBT cannot make every load/sanitize/
     *  weight scan walk hundreds of thousands of placements. */
    public static final int MAX_SCAN = 8192;
    public static final class Placement {
        public ItemStack stack; public int x, y; public boolean rotated;
        /** Raw placement compound for entries we cannot materialize: unknown
         *  item id (mod removed) or beyond MAX_PLACEMENTS. stack is EMPTY;
         *  save() writes raw back verbatim so the contents survive until the
         *  mod returns. Never eject or hand out a raw placement. */
        public CompoundTag raw;
        /** Aggregated overflow entries (beyond MAX_SCAN), verbatim. */
        public ListTag rawList;
        public Placement(ItemStack s, int x, int y, boolean r) { stack = s; this.x = x; this.y = y; rotated = r; }
        public Placement(CompoundTag raw, int x, int y, boolean r) {
            this.stack = ItemStack.EMPTY; this.raw = raw; this.x = x; this.y = y; rotated = r;
        }
        public boolean isRaw() { return raw != null || rawList != null; }
    }
    public static List<Placement> load(ItemStack container) {
        List<Placement> out = new ArrayList<>();
        CompoundTag root = container.getTag();
        if (root == null) return out;
        ListTag list = root.getList("tarkovtacz_grid", Tag.TAG_COMPOUND);
        int parsed = 0;
        for (int i = 0; i < list.size(); i++) {
            if (i >= MAX_SCAN) {
                Placement blob = new Placement((CompoundTag) null, 0, 0, false);
                blob.rawList = new ListTag();
                for (int j = i; j < list.size(); j++)
                    blob.rawList.add(list.getCompound(j).copy());
                out.add(blob);
                break;
            }
            CompoundTag c = list.getCompound(i);
            int x = c.getInt("x"), y = c.getInt("y");
            boolean rot = c.getBoolean("rot");
            CompoundTag stackTag = c.getCompound("stack");
            if (parsed >= MAX_PLACEMENTS) {
                out.add(new Placement(c.copy(), x, y, rot)); // preserve verbatim
                continue;
            }
            ItemStack s = ItemStack.of(stackTag);
            if (s.isEmpty()) {
                // Unknown item id (or corrupt): keep the raw entry instead of
                // dropping it on the next save. Truly empty entries (no id)
                // are junk and can go.
                String id = stackTag.getString("id");
                if (!id.isEmpty() && !"minecraft:air".equals(id))
                    out.add(new Placement(c.copy(), x, y, rot));
                continue;
            }
            // Count is a byte in stack NBT; placements written by save()
            // carry the real count in "count" when it exceeds the byte range.
            if (c.contains("count", Tag.TAG_INT)) {
                int real = c.getInt("count");
                if (real > 0) s.setCount(real);
            }
            parsed++;
            out.add(new Placement(s, x, y, rot));
        }
        return out;
    }
    public static void save(ItemStack container, List<Placement> placements) {
        ListTag list = new ListTag();
        for (Placement p : placements) {
            if (p.rawList != null) {
                for (int i = 0; i < p.rawList.size(); i++)
                    list.add(p.rawList.getCompound(i).copy());
                continue;
            }
            if (p.isRaw()) {
                CompoundTag c = p.raw.copy();
                c.putInt("x", p.x); c.putInt("y", p.y); c.putBoolean("rot", p.rotated);
                list.add(c);
                continue;
            }
            if (p.stack.isEmpty()) continue;
            CompoundTag c = new CompoundTag();
            c.putInt("x", p.x); c.putInt("y", p.y); c.putBoolean("rot", p.rotated);
            if (p.stack.getCount() > 127) {
                // Stack NBT count is a byte: writing 200 wraps to -56 and the
                // stack vanishes on reload. Store a byte-safe copy plus the
                // real count alongside; load() restores it.
                ItemStack copy = p.stack.copy();
                copy.setCount(127);
                c.put("stack", copy.save(new CompoundTag()));
                c.putInt("count", p.stack.getCount());
            } else {
                c.put("stack", p.stack.save(new CompoundTag()));
            }
            list.add(c);
        }
        container.getOrCreateTag().put("tarkovtacz_grid", list);
    }
    /**
     * Repair placements that no longer fit (attachment growth, config size
     * change, edited NBT): relocate what fits, eject the rest via the
     * consumer (inventory/drop; never trapped or lost). Returns true when
     * the container NBT was rewritten. Shared by GridMenu (open/click) and
     * MagSearch (search/extract/return) so grown guns are re-placed on
     * every path, not only on grid clicks.
     * Raw placements (unknown item / over cap) are never ejected or dropped:
     * they keep occupying their cell until they can materialize again.
     */
    public static boolean sanitize(ItemStack container, int cols, int rows,
                                   java.util.function.Consumer<ItemStack> eject) {
        List<Placement> placements = load(container);
        boolean changed = false;
        int maxPlacements = Math.max(1, cols * rows);
        // Only live placements count against the grid capacity; raw entries
        // are preserved regardless (they are not ours to throw away).
        List<Placement> live = new ArrayList<>();
        for (Placement p : placements) if (!p.isRaw()) live.add(p);
        if (live.size() > maxPlacements) {
            Set<Placement> excess = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Placement p : live.subList(maxPlacements, live.size())) {
                excess.add(p);
                if (!p.stack.isEmpty()) eject.accept(p.stack);
            }
            placements.removeIf(excess::contains);
            changed = true;
        }
        List<GridMath.Rect> fixed = GridMath.repair(cols, rows, rects(placements));
        List<Placement> out = new ArrayList<>();
        for (int i = 0; i < placements.size(); i++) {
            Placement p = placements.get(i);
            GridMath.Rect r = fixed.get(i);
            if (r == null) {
                if (p.isRaw()) { out.add(p); continue; } // keep verbatim, cell or not
                changed = true;
                if (!p.stack.isEmpty()) eject.accept(p.stack);
                continue;
            }
            int[] size = ItemSizes.sizeOf(p.stack);
            boolean rot = p.rotated;
            if (r.w() == size[0] && r.h() == size[1]) rot = false;
            else if (r.w() == size[1] && r.h() == size[0]) rot = true;
            if (r.x() != p.x || r.y() != p.y || rot != p.rotated) changed = true;
            p.x = r.x(); p.y = r.y(); p.rotated = rot;
            out.add(p);
        }
        if (changed) save(container, out);
        return changed;
    }
    public static List<GridMath.Rect> rects(List<Placement> placements) {
        List<GridMath.Rect> out = new ArrayList<>();
        for (Placement p : placements) { int[] s = ItemSizes.sizeOf(p.stack); out.add(GridMath.rect(p.x, p.y, s[0], s[1], p.rotated)); }
        return out;
    }
    /** Try to insert whole stack (merge first, then auto-place). Returns leftover count.
     *  Legacy entry point: no container nesting at all. */
    public static int insert(ItemStack container, int cols, int rows, ItemStack stack) {
        return insert(container, cols, rows, stack, Nesting.GridKind.OTHER, false);
    }
    /** Insert with the nesting rules for the target grid kind: SICC case
     *  into the pouch, containers into the stash, shulker/bundle never
     *  into pouch/case (see Nesting). Returns leftover count. */
    public static int insert(ItemStack container, int cols, int rows, ItemStack stack,
                             Nesting.GridKind target, boolean siccEnabled) {
        if (stack.isEmpty()) return 0;
        if (!Nesting.canPlaceInGrid(target, stack, siccEnabled)) return stack.getCount();
        List<Placement> placements = load(container);
        int remaining = stack.getCount();
        for (Placement p : placements) {
            if (remaining <= 0) break;
            if (p.isRaw()) continue;
            if (ItemStack.isSameItemSameTags(p.stack, stack)) {
                int add = com.nekoyukke.tarkovtacz.gun.GunState.mergeAmount(remaining, p.stack.getCount(), p.stack.getMaxStackSize());
                if (add > 0) { p.stack.grow(add); remaining -= add; }
            }
        }
        // Auto-place in max-stack chunks: a crafted count>maxStack stack
        // must not land as one placement (byte-count wrap on save) and must
        // not report a leftover that was actually placed.
        while (remaining > 0) {
            int[] size = ItemSizes.sizeOf(stack);
            int[] spot = GridMath.findSpot(cols, rows, rects(placements), size[0], size[1]);
            if (spot == null) break;
            int put = Math.min(remaining, Math.max(1, stack.getMaxStackSize()));
            ItemStack copy = stack.copy(); copy.setCount(put);
            placements.add(new Placement(copy, spot[0], spot[1], spot[2] == 1));
            remaining -= put;
        }
        save(container, placements);
        return remaining;
    }
}
