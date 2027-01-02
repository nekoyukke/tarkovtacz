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
    /** Serialized worn container as last seen/written by this menu. If the
     *  stored worn container changes underneath us (reload completing into
     *  the rig, equip swap via use packet, ...), persistEquipped must NOT
     *  overwrite it with this menu's stale copy: that duplicated/vanished
     *  magazines. On divergence the menu closes without writing. */
    private String equipBaseline;

    public GridMenu(int id, Inventory inv, FriendlyByteBuf buf) {
        this(id, inv, buf.readEnum(InteractionHand.class), buf.readUUID(), buf.readVarInt(), buf.readVarInt(),
            buf.isReadable() ? buf.readByte() : -1);
    }
    public GridMenu(int id, Inventory inv, InteractionHand hand, UUID uuid, int cols, int rows) {
        this(id, inv, hand, uuid, cols, rows, -1);
    }
    public GridMenu(int id, Inventory inv, InteractionHand hand, UUID uuid, int cols, int rows, int equipOrdinal) {
        super(TarkovTacz.GRID_MENU.get(), id);
        this.cols = Math.max(1, Math.min(ItemSizeConfig.MAX_CONTAINER_COLS, cols));
        this.rows = Math.max(1, Math.min(ItemSizeConfig.MAX_CONTAINER_ROWS, rows));
        this.containerUuid = uuid; this.player = inv.player;
        this.equipOrdinal = equipOrdinal;
        if (equipOrdinal >= 0 && !inv.player.level().isClientSide) {
            ItemStack worn = com.nekoyukke.tarkovtacz.player.PlayerData.get(inv.player,
                com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal]);
            // Corrupt kind-mismatched worn stack can never be written
            // back; refuse to open it instead of duplicating contents.
            if (matches(worn) && com.nekoyukke.tarkovtacz.player.PlayerData.slotOf(worn)
                    == com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal])
                equipBox.setItem(0, worn);
            equipBaseline = snapshotOf(com.nekoyukke.tarkovtacz.player.PlayerData.get(player,
                com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal]));
        }
        int invY = GRID_Y + this.rows * CELL + 14;
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            addSlot(new GridSlot(inv, c + r * 9 + 9, GRID_X + c * CELL, invY + r * CELL));
        for (int c = 0; c < 9; c++) addSlot(new GridSlot(inv, c, GRID_X + c * CELL, invY + 58));
        // Worn-container sync slot (offscreen, never clickable): keeps the
        // equipped rig/backpack contents live on the client like inventory sync.
        addSlot(new Slot(equipBox, 0, -1000, -1000) {
            @Override public boolean mayPickup(Player p) { return false; }
            @Override public boolean mayPlace(ItemStack s) { return false; }
        });
        // Re-place grown guns (attachment size) on open, not only on the
        // first click, so the screen never renders an overflowing layout.
        if (!inv.player.level().isClientSide) {
            ItemStack container = containerStack();
            if (!container.isEmpty()) { sanitize(container); persistEquipped(); }
        }
    }
    private static String snapshotOf(ItemStack s) {
        return s == null || s.isEmpty() ? "" : s.save(new net.minecraft.nbt.CompoundTag()).toString();
    }
    /** True when the stored worn container still equals our baseline. */
    private boolean equipInSync() {
        if (equipOrdinal < 0 || player.level().isClientSide) return true;
        ItemStack stored = com.nekoyukke.tarkovtacz.player.PlayerData.get(player,
            com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal]);
        return snapshotOf(stored).equals(equipBaseline == null ? "" : equipBaseline);
    }
    private void persistEquipped() {
        if (equipOrdinal < 0 || player.level().isClientSide) return;
        if (!equipInSync()) return; // changed underneath us: never overwrite
        ItemStack worn = equipBox.getItem(0);
        if (!worn.isEmpty() && com.nekoyukke.tarkovtacz.player.PlayerData.set(player,
                com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal], worn)) {
            equipBaseline = snapshotOf(worn);
            if (player instanceof net.minecraft.server.level.ServerPlayer sp)
                com.nekoyukke.tarkovtacz.Events.syncStatus(sp);
        }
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
        try { if (!com.nekoyukke.tarkovtacz.Config.ENABLE_GRID.get()) return false; }
        catch (RuntimeException ignored) {}
        if (!p.isAlive() || containerStack().isEmpty()) return false;
        if (equipOrdinal >= 0 && !p.level().isClientSide)
            // Divergence (reload/swap under the open menu) closes the menu
            // without persisting the stale copy.
            return equipInSync() && com.nekoyukke.tarkovtacz.player.PlayerData.has(p,
                com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()[equipOrdinal]);
        return true;
    }
    /** The open container itself must not be picked up from its own menu
     *  (stillValid would drop the menu and the container with it). */
    private class GridSlot extends Slot {
        GridSlot(Inventory inv, int idx, int x, int y) { super(inv, idx, x, y); }
        @Override public boolean mayPickup(Player p) { return !matches(getItem()) && super.mayPickup(p); }
        @Override public boolean mayPlace(ItemStack s) {
            return com.nekoyukke.tarkovtacz.player.Loadout.fitsInventorySlot(getContainerSlot(), s);
        }
    }

    @Override public ItemStack quickMoveStack(Player p, int index) { ItemStack r = quickMoveInner(p, index); persistEquipped(); return r; }
    private ItemStack quickMoveInner(Player p, int index) {
        if (p.level().isClientSide) return ItemStack.EMPTY; // server moves, client syncs
        if (!equipInSync()) return ItemStack.EMPTY; // stale copy: menu will close
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack container = containerStack();
        if (container.isEmpty()) return ItemStack.EMPTY;
        // Nesting: only a SICC case may enter (and only into the pouch).
        if (!Nesting.canPlaceInGrid(Nesting.kindOfContainer(container), stack, Nesting.siccEnabled()))
            return ItemStack.EMPTY;
        sanitize(container);
        int leftover = GridStore.insert(container, cols, rows, stack,
            Nesting.kindOfContainer(container), Nesting.siccEnabled());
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
        // giveOrDrop splits over-max stacks; a raw drop of count>127 would
        // wrap the byte count in the item entity NBT and vanish.
        boolean changed = GridStore.sanitize(container, cols, rows,
            stack -> com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, stack));
        if (changed) player.getInventory().setChanged();
    }

    public void handleGridClick(ServerPlayerAccessor sp, int cellX, int cellY, boolean rotated, boolean shift, int button) { handleGridClickInner(cellX, cellY, rotated, shift, button); persistEquipped(); }
    private void handleGridClickInner(int cellX, int cellY, boolean rotated, boolean shift, int button) {
        if (!player.isAlive() || player.isSpectator()) return;
        if (!equipInSync()) return; // reload/swap changed the worn container: do not act on the stale copy
        ItemStack container = containerStack();
        if (container.isEmpty() || cellX < 0 || cellY < 0 || cellX >= cols || cellY >= rows) return;
        if (!stillValid(player)) return;
        sanitize(container);
        List<GridStore.Placement> placements = GridStore.load(container);
        List<GridMath.Rect> rects = GridStore.rects(placements);
        int hit = -1;
        for (int i = 0; i < rects.size(); i++) if (rects.get(i).contains(cellX, cellY)) { hit = i; break; }
        ItemStack carried = getCarried();
        if (hit >= 0 && placements.get(hit).isRaw()) return; // unknown item: preserved, not takeable
        if (button == 1) {
            // Right-click split only (v1.7.0): half take / one place.
            // No swap, no drag distribution.
            if (carried.isEmpty() && hit >= 0) {
                ItemStack target = placements.get(hit).stack;
                int take = GridMath.splitHalf(target.getCount());
                if (take <= 0) return;
                ItemStack taken = target.copy(); taken.setCount(take);
                target.shrink(take);
                if (target.isEmpty()) placements.remove(hit);
                setCarried(taken);
                GridStore.save(container, placements);
            } else if (!carried.isEmpty() && hit >= 0
                    && ItemStack.isSameItemSameTags(placements.get(hit).stack, carried)) {
                ItemStack target = placements.get(hit).stack;
                int add = GridMath.placeOneAmount(carried.getCount(), target.getCount(),
                    target.getMaxStackSize());
                if (add > 0) {
                    target.grow(add); carried.shrink(add);
                    if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                    GridStore.save(container, placements);
                }
            } else if (!carried.isEmpty() && hit < 0) {
                if (!Nesting.canPlaceInGrid(Nesting.kindOfContainer(container), carried, Nesting.siccEnabled()))
                    return;
                int[] size = ItemSizes.sizeOf(carried);
                GridMath.Rect cand = GridMath.rect(cellX, cellY, size[0], size[1], rotated);
                if (GridMath.canPlace(cols, rows, rects, cand, -1)) {
                    ItemStack placed = carried.copy(); placed.setCount(1);
                    placements.add(new GridStore.Placement(placed, cellX, cellY, rotated));
                    carried.shrink(1);
                    if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                    GridStore.save(container, placements);
                }
            }
            return;
        }
        if (shift) {
            if (hit >= 0) {
                ItemStack moving = placements.get(hit).stack;
                int before = moving.getCount();
                com.nekoyukke.tarkovtacz.player.Loadout.addToInventory(player, moving); // mutates count down, respects weapon slots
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
            // Nesting: only SICC case -> secure pouch; shulker/bundle
            // never into pouch/case (capacity/death-keep bypass).
            if (!Nesting.canPlaceInGrid(Nesting.kindOfContainer(container), carried, Nesting.siccEnabled()))
                return;
            int[] size = ItemSizes.sizeOf(carried);
            GridMath.Rect cand = GridMath.rect(cellX, cellY, size[0], size[1], rotated);
            if (hit >= 0) {
                // swap if carried fits where the hit placement was (using its origin)
                GridStore.Placement old = placements.get(hit);
                GridMath.Rect swapCand = GridMath.rect(old.x, old.y, size[0], size[1], rotated);
                // Swap only when the whole carried stack can land: an
                // over-max carried stack placed whole would wrap the byte
                // count on save. Refusing keeps both stacks intact.
                if (carried.getCount() <= carried.getMaxStackSize()
                        && GridMath.canPlace(cols, rows, rects, swapCand, hit)) {
                    ItemStack oldStack = old.stack;
                    placements.set(hit, new GridStore.Placement(carried, old.x, old.y, rotated));
                    setCarried(oldStack);
                    GridStore.save(container, placements);
                }
                return;
            }
            if (GridMath.canPlace(cols, rows, rects, cand, -1)) {
                // Place at most one max-stack chunk; the remainder stays on
                // the cursor instead of wrapping the byte count on save.
                int put = Math.min(carried.getCount(), Math.max(1, carried.getMaxStackSize()));
                ItemStack placed = carried.copy(); placed.setCount(put);
                placements.add(new GridStore.Placement(placed, cellX, cellY, rotated));
                carried.shrink(put);
                if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                GridStore.save(container, placements);
            }
        }
    }
    @Override public void removed(Player p) {
        if (!p.level().isClientSide) {
            com.nekoyukke.tarkovtacz.Events.stashCarriedPouchIfNoRoom(p);
            // Over-max carried: vanilla menu-close return would drop it
            // whole and the byte count would wrap on entity save.
            ItemStack carried = getCarried();
            if (carried.getCount() > carried.getMaxStackSize()) {
                com.nekoyukke.tarkovtacz.Events.returnMenuStack(p, carried);
                setCarried(ItemStack.EMPTY);
            }
        }
        super.removed(p);
        persistEquipped();
    }
    @Override public void clicked(int slotId, int button, ClickType type, Player p) {
        if (slotId == slots.size() - 1) return; // equip sync slot is display-only
        if (!p.level().isClientSide && !equipInSync()) return; // stale menu: no vanilla moves either
        if (type == ClickType.SWAP && !p.level().isClientSide
                && slotId >= 0 && slotId < slots.size() - 1 && button == 40) {
            Slot slot = slots.get(slotId);
            if (!com.nekoyukke.tarkovtacz.player.Loadout.fitsOffhand(slot.getItem())) return;
            ItemStack off = p.getInventory().getItem(40);
            if (!off.isEmpty() && !slot.mayPlace(off)) return;
        }
        if (type == ClickType.SWAP && !p.level().isClientSide
                && slotId >= 0 && slotId < slots.size() - 1 && button >= 0 && button <= 8) {
            Slot slot = slots.get(slotId);
            ItemStack hotbarStack = p.getInventory().getItem(button);
            if ((!hotbarStack.isEmpty() && !slot.mayPlace(hotbarStack))
                    || (!slot.getItem().isEmpty()
                        && !com.nekoyukke.tarkovtacz.player.Loadout.fitsInventorySlot(button, slot.getItem())))
                return;
        }
        super.clicked(slotId, button, type, p);
        persistEquipped();
    }
    @Override public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
        return slot.index != slots.size() - 1;
    }
    public interface ServerPlayerAccessor {}
}
