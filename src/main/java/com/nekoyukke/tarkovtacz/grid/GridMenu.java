package com.nekoyukke.tarkovtacz.grid;

import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.item.ContainerItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import java.util.*;

public class GridMenu extends AbstractContainerMenu {
    public static final int CELL = 18, GRID_X = 8, GRID_Y = 18;
    public final int cols, rows;
    public final UUID containerUuid;
    /** -1 = carried container, else PlayerData.EquipSlot ordinal (worn rig/backpack). */
    public final int equipOrdinal;
    private final net.minecraft.world.SimpleContainer equipBox = new net.minecraft.world.SimpleContainer(1);
    private final Player player;

    public GridMenu(int id, Inventory inv, FriendlyByteBuf buf) {
        this(id, inv, buf.readEnum(InteractionHand.class), buf.readUUID(), buf.readVarInt(), buf.readVarInt(),
            buf.isReadable() ? buf.readByte() : -1);
    }
    public GridMenu(int id, Inventory inv, InteractionHand hand, UUID uuid, int cols, int rows) {
        this(id, inv, hand, uuid, cols, rows, -1);
    }
    public GridMenu(int id, Inventory inv, InteractionHand hand, UUID uuid, int cols, int rows, int equipOrdinal) {
        super(TarkovTacz.GRID_MENU.get(), id);
        this.cols = cols; this.rows = rows; this.containerUuid = uuid; this.player = inv.player;
        this.equipOrdinal = equipOrdinal;
        if (equipOrdinal >= 0 && !inv.player.level().isClientSide) {
            ItemStack worn = com.nekoyukke.tarkovtacz.player.PlayerData.get(inv.player,
                com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal]);
            if (matches(worn)) equipBox.setItem(0, worn);
        }
        int invY = GRID_Y + rows * CELL + 14;
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            addSlot(new GridSlot(inv, c + r * 9 + 9, GRID_X + c * CELL, invY + r * CELL));
        for (int c = 0; c < 9; c++) addSlot(new GridSlot(inv, c, GRID_X + c * CELL, invY + 58));
        // Worn-container sync slot (offscreen, never clickable): keeps the
        // equipped rig/backpack contents live on the client like inventory sync.
        addSlot(new Slot(equipBox, 0, -1000, -1000) {
            @Override public boolean mayPickup(Player p) { return false; }
            @Override public boolean mayPlace(ItemStack s) { return false; }
        });
    }
    private void persistEquipped() {
        if (equipOrdinal < 0 || player.level().isClientSide) return;
        ItemStack worn = equipBox.getItem(0);
        if (!worn.isEmpty()) com.nekoyukke.tarkovtacz.player.PlayerData.set(player,
            com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal], worn);
    }
    public int imageWidth() { return Math.max(cols * CELL, 9 * CELL) + 16; }
    public int imageHeight() { return GRID_Y + rows * CELL + 14 + 76; }

    public ItemStack containerStack() {
        if (equipOrdinal >= 0) {
            ItemStack worn = equipBox.getItem(0);
            return matches(worn) ? worn : ItemStack.EMPTY;
        }
        for (ItemStack s : player.getInventory().items) if (matches(s)) return s;
        if (matches(player.getOffhandItem())) return player.getOffhandItem();
        return ItemStack.EMPTY;
    }
    private boolean matches(ItemStack s) {
        return s.getItem() instanceof ContainerItem && s.hasTag() && s.getTag().hasUUID("tarkovtacz_uuid")
            && containerUuid.equals(s.getTag().getUUID("tarkovtacz_uuid"));
    }
    @Override public boolean stillValid(Player p) {
        if (!p.isAlive() || containerStack().isEmpty()) return false;
        if (equipOrdinal >= 0 && !p.level().isClientSide)
            return com.nekoyukke.tarkovtacz.player.PlayerData.has(p,
                com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal]);
        return true;
    }
    /** The open container itself must not be picked up from its own menu
     *  (stillValid would drop the menu and the container with it). */
    private class GridSlot extends Slot {
        GridSlot(Inventory inv, int idx, int x, int y) { super(inv, idx, x, y); }
        @Override public boolean mayPickup(Player p) { return !matches(getItem()) && super.mayPickup(p); }
    }

    @Override public ItemStack quickMoveStack(Player p, int index) { ItemStack r = quickMoveInner(p, index); persistEquipped(); return r; }
    private ItemStack quickMoveInner(Player p, int index) {
        if (p.level().isClientSide) return ItemStack.EMPTY; // server moves, client syncs
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        if (stack.getItem() instanceof ContainerItem) return ItemStack.EMPTY;
        ItemStack container = containerStack();
        if (container.isEmpty()) return ItemStack.EMPTY;
        sanitize(container);
        int leftover = GridStore.insert(container, cols, rows, stack);
        if (leftover == stack.getCount()) return ItemStack.EMPTY;
        if (leftover == 0) slot.set(ItemStack.EMPTY); else stack.setCount(leftover);
        slot.setChanged();
        return ItemStack.EMPTY;
    }

    /** Server-authoritative grid click. Client only sends intent. */
    /**
     * Placements can become invalid when config sizes change or NBT is edited:
     * relocate what fits, eject the rest to the player instead of trapping it.
     */
    private void sanitize(ItemStack container) {
        List<GridStore.Placement> placements = GridStore.load(container);
        // Corrupt NBT can hold far more placements than cells; eject the excess
        // instead of running repair over an unbounded list.
        int maxPlacements = Math.max(1, cols * rows);
        if (placements.size() > maxPlacements) {
            List<GridStore.Placement> excess = placements.subList(maxPlacements, placements.size());
            for (GridStore.Placement p : excess)
                if (!player.getInventory().add(p.stack) && !p.stack.isEmpty()) player.drop(p.stack, false);
            placements = new ArrayList<>(placements.subList(0, maxPlacements));
            GridStore.save(container, placements);
            player.getInventory().setChanged();
        }
        List<GridMath.Rect> fixed = GridMath.repair(cols, rows, GridStore.rects(placements));
        boolean changed = false;
        List<GridStore.Placement> out = new ArrayList<>();
        for (int i = 0; i < placements.size(); i++) {
            GridStore.Placement p = placements.get(i);
            GridMath.Rect r = fixed.get(i);
            if (r == null) {
                changed = true;
                if (!player.getInventory().add(p.stack) && !p.stack.isEmpty()) player.drop(p.stack, false);
                continue;
            }
            int[] size = ItemSizes.sizeOf(p.stack);
            boolean rot = r.w() == size[1] && r.h() == size[0] && size[0] != size[1] ? !p.rotated : p.rotated;
            // repair() may have rotated relative to the rect it was given
            if (r.w() == size[0] && r.h() == size[1]) rot = false;
            else if (r.w() == size[1] && r.h() == size[0]) rot = true;
            if (r.x() != p.x || r.y() != p.y || rot != p.rotated) changed = true;
            out.add(new GridStore.Placement(p.stack, r.x(), r.y(), rot));
        }
        if (changed) { GridStore.save(container, out); player.getInventory().setChanged(); }
    }

    public void handleGridClick(ServerPlayerAccessor sp, int cellX, int cellY, boolean rotated, boolean shift) { handleGridClickInner(cellX, cellY, rotated, shift); persistEquipped(); }
    private void handleGridClickInner(int cellX, int cellY, boolean rotated, boolean shift) {
        if (!player.isAlive() || player.isSpectator()) return;
        ItemStack container = containerStack();
        if (container.isEmpty() || cellX < 0 || cellY < 0 || cellX >= cols || cellY >= rows) return;
        if (!stillValid(player)) return;
        sanitize(container);
        List<GridStore.Placement> placements = GridStore.load(container);
        List<GridMath.Rect> rects = GridStore.rects(placements);
        int hit = -1;
        for (int i = 0; i < rects.size(); i++) if (rects.get(i).contains(cellX, cellY)) { hit = i; break; }
        ItemStack carried = getCarried();
        if (shift) {
            if (hit >= 0) {
                ItemStack moving = placements.get(hit).stack;
                int before = moving.getCount();
                player.getInventory().add(moving); // mutates count down
                if (moving.isEmpty()) placements.remove(hit);
                else if (moving.getCount() != before) placements.get(hit).stack = moving;
                GridStore.save(container, placements);
                player.getInventory().setChanged();
            }
            return;
        }
        if (hit >= 0 && carried.isEmpty()) {
            setCarried(placements.remove(hit).stack);
            GridStore.save(container, placements);
            return;
        }
        if (hit >= 0 && !carried.isEmpty() && ItemStack.isSameItemSameTags(placements.get(hit).stack, carried)) {
            ItemStack target = placements.get(hit).stack;
            int add = com.nekoyukke.tarkovtacz.gun.GunState.mergeAmount(
                carried.getCount(), target.getCount(), target.getMaxStackSize());
            if (add > 0) { target.grow(add); carried.shrink(add); if (carried.isEmpty()) setCarried(ItemStack.EMPTY); }
            GridStore.save(container, placements);
            return;
        }
        if (!carried.isEmpty()) {
            if (carried.getItem() instanceof ContainerItem) return; // no nesting
            int[] size = ItemSizes.sizeOf(carried);
            GridMath.Rect cand = GridMath.rect(cellX, cellY, size[0], size[1], rotated);
            if (hit >= 0) {
                // swap if carried fits where the hit placement was (using its origin)
                GridStore.Placement old = placements.get(hit);
                GridMath.Rect swapCand = GridMath.rect(old.x, old.y, size[0], size[1], rotated);
                if (GridMath.canPlace(cols, rows, rects, swapCand, hit)) {
                    ItemStack oldStack = old.stack;
                    placements.set(hit, new GridStore.Placement(carried, old.x, old.y, rotated));
                    setCarried(oldStack);
                    GridStore.save(container, placements);
                }
                return;
            }
            if (GridMath.canPlace(cols, rows, rects, cand, -1)) {
                placements.add(new GridStore.Placement(carried, cellX, cellY, rotated));
                setCarried(ItemStack.EMPTY);
                GridStore.save(container, placements);
            }
        }
    }
    @Override public void clicked(int slotId, int button, ClickType type, Player p) {
        if (slotId == slots.size() - 1) return; // equip sync slot is display-only
        super.clicked(slotId, button, type, p);
    }
    @Override public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
        return slot.index != slots.size() - 1;
    }
    public interface ServerPlayerAccessor {}
}
