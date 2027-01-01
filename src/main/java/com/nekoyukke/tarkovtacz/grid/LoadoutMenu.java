package com.nekoyukke.tarkovtacz.grid;

import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.item.ContainerItem;
import com.nekoyukke.tarkovtacz.player.Loadout;
import com.nekoyukke.tarkovtacz.player.PlayerData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import java.util.*;

/**
 * Tarkov-style loadout screen menu (v1.6.0): weapon slots + quick slots
 * (hotbar 0-2 / 3-8), armor, pockets grid, worn rig grid, worn backpack
 * grid, secure pouch grid, 2x2 crafting, and the vanilla main inventory
 * as a migration overflow section.
 *
 * Grid sections reuse GridStore placements. Each section's container stack
 * is mirrored into an offscreen sync slot so the client renders placements
 * from live data. Server is authoritative: clients only send click intent.
 *
 * Divergence guard (same lesson as GridMenu): if a section's source changed
 * underneath the open menu (magazine reload extracting from the rig, equip
 * swap, pouch moved), the click is aborted and the section is refreshed
 * from the source instead of overwriting it with a stale copy. Nothing is
 * duplicated or lost; the player simply clicks again.
 */
public class LoadoutMenu extends AbstractContainerMenu {
    public static final int CELL = 18;
    public static final int SECTION_POCKETS = 0, SECTION_RIG = 1, SECTION_BACKPACK = 2, SECTION_POUCH = 3;
    public static final int SECTION_COUNT = 4;

    public final int[] sectionCols = new int[SECTION_COUNT];
    public final int[] sectionRows = new int[SECTION_COUNT];
    public final int[] sectionX = new int[SECTION_COUNT];
    public final int[] sectionY = new int[SECTION_COUNT];
    public final int imageWidth, imageHeight;
    // slot-area origins for the screen
    public final int hotbarX = 8, hotbarY = 30;
    public final int armorX = 8, armorY = 54;
    public final int craftX = 8, craftY;
    public final int overflowX = 8, overflowY;

    private final Player player;
    private final net.minecraft.world.SimpleContainer syncBox =
        new net.minecraft.world.SimpleContainer(SECTION_COUNT);
    private final String[] baselines = new String[SECTION_COUNT];
    private final CraftingContainer craftSlots = new TransientCraftingContainer(this, 2, 2);
    private final ResultContainer resultSlots = new ResultContainer();
    private int dummySlotStart;

    public LoadoutMenu(int id, Inventory inv, FriendlyByteBuf buf) {
        this(id, inv, readDims(buf));
    }
    private static int[][] readDims(FriendlyByteBuf buf) {
        int[][] dims = new int[SECTION_COUNT][2];
        for (int i = 0; i < SECTION_COUNT; i++) {
            dims[i][0] = buf.readVarInt(); dims[i][1] = buf.readVarInt();
        }
        return dims;
    }
    public static void writeDims(FriendlyByteBuf buf, int[][] dims) {
        for (int i = 0; i < SECTION_COUNT; i++) {
            buf.writeVarInt(dims[i][0]); buf.writeVarInt(dims[i][1]);
        }
    }
    /** Section dimensions for a player (0 cols = section absent). */
    public static int[][] dimsFor(Player player) {
        int[][] dims = new int[SECTION_COUNT][2];
        int[] pockets = Loadout.pocketDims();
        dims[SECTION_POCKETS] = pockets;
        // Worn sections only when equip is enabled and the stored stack
        // really belongs in that slot: a corrupt kind-mismatched stack
        // could never be written back, so showing it would duplicate.
        boolean equip = true;
        try { equip = com.nekoyukke.tarkovtacz.Config.ENABLE_EQUIP.get(); }
        catch (RuntimeException ignored) {}
        if (equip) {
            ItemStack rig = PlayerData.get(player, PlayerData.EquipSlot.RIG);
            if (PlayerData.slotOf(rig) == PlayerData.EquipSlot.RIG && rig.getItem() instanceof ContainerItem ci)
                dims[SECTION_RIG] = new int[]{ci.cols(), ci.rows()};
            ItemStack backpack = PlayerData.get(player, PlayerData.EquipSlot.BACKPACK);
            if (PlayerData.slotOf(backpack) == PlayerData.EquipSlot.BACKPACK && backpack.getItem() instanceof ContainerItem ci)
                dims[SECTION_BACKPACK] = new int[]{ci.cols(), ci.rows()};
        }
        ItemStack pouch = findPouch(player);
        if (pouch.getItem() instanceof ContainerItem ci) dims[SECTION_POUCH] = new int[]{ci.cols(), ci.rows()};
        return dims;
    }
    public static ItemStack findPouch(Player player) {
        for (ItemStack s : player.getInventory().items)
            if (s.getItem() instanceof ContainerItem ci && ci.secure) return s;
        ItemStack off = player.getOffhandItem();
        if (off.getItem() instanceof ContainerItem ci && ci.secure) return off;
        return ItemStack.EMPTY;
    }

    public LoadoutMenu(int id, Inventory inv, int[][] dims) {
        super(TarkovTacz.LOADOUT_MENU.get(), id);
        this.player = inv.player;
        for (int i = 0; i < SECTION_COUNT; i++) {
            // Clamp crafted/huge dims: render loops and layout math must
            // stay bounded even if a server sends nonsense.
            sectionCols[i] = Math.max(0, Math.min(32, dims[i][0]));
            sectionRows[i] = Math.max(0, Math.min(32, dims[i][1]));
        }
        // layout: left column (weapons/quick, armor, pockets, crafting,
        // overflow), middle rig, right backpack + pouch below it
        int leftW = Math.max(9, sectionCols[SECTION_POCKETS]) * CELL;
        int pocketsY = armorY + CELL + 16;
        sectionX[SECTION_POCKETS] = 8; sectionY[SECTION_POCKETS] = pocketsY;
        craftY = pocketsY + Math.max(1, sectionRows[SECTION_POCKETS]) * CELL + 16;
        overflowY = craftY + 2 * CELL + 16;
        int leftH = overflowY + 3 * CELL + 8;
        int rigW = Math.max(1, sectionCols[SECTION_RIG]) * CELL;
        int backpackW = Math.max(1, sectionCols[SECTION_BACKPACK]) * CELL;
        sectionX[SECTION_RIG] = 8 + leftW + 14; sectionY[SECTION_RIG] = 30;
        sectionX[SECTION_BACKPACK] = sectionX[SECTION_RIG] + rigW + 14; sectionY[SECTION_BACKPACK] = 30;
        sectionX[SECTION_POUCH] = sectionX[SECTION_BACKPACK];
        sectionY[SECTION_POUCH] = 30 + Math.max(1, sectionRows[SECTION_BACKPACK]) * CELL + 16;
        int rightH = sectionY[SECTION_POUCH] + Math.max(1, sectionRows[SECTION_POUCH]) * CELL + 8;
        int midH = 30 + Math.max(1, sectionRows[SECTION_RIG]) * CELL + 8;
        imageWidth = sectionX[SECTION_BACKPACK] + backpackW + 8;
        imageHeight = Math.max(leftH, Math.max(midH, rightH));

        // hotbar: weapon slots 0-2, quick slots 3-8
        for (int c = 0; c < 9; c++) addSlot(new HotbarSlot(inv, c, hotbarX + c * CELL, hotbarY));
        // armor (head..feet) + offhand
        EquipmentSlot[] armorOrder = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        for (int i = 0; i < 4; i++) {
            EquipmentSlot es = armorOrder[i];
            addSlot(new Slot(inv, 39 - i, armorX + i * CELL, armorY) {
                @Override public boolean mayPlace(ItemStack s) {
                    return net.minecraft.world.entity.Mob.getEquipmentSlotForItem(s) == es;
                }
                @Override public int getMaxStackSize() { return 1; }
            });
        }
        addSlot(new Slot(inv, 40, armorX + 5 * CELL, armorY));
        // crafting 2x2 + result
        for (int r = 0; r < 2; r++) for (int c = 0; c < 2; c++)
            addSlot(new Slot(craftSlots, c + r * 2, craftX + c * CELL, craftY + r * CELL));
        addSlot(new ResultSlot(player, craftSlots, resultSlots, 0, craftX + 3 * CELL, craftY + 9));
        // overflow: vanilla main inventory 9-35
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            addSlot(new Slot(inv, 9 + c + r * 9, overflowX + c * CELL, overflowY + r * CELL));
        // section sync dummies (offscreen, display only)
        dummySlotStart = slots.size();
        for (int i = 0; i < SECTION_COUNT; i++) {
            addSlot(new Slot(syncBox, i, -1000, -1000) {
                @Override public boolean mayPickup(Player p) { return false; }
                @Override public boolean mayPlace(ItemStack s) { return false; }
            });
        }
        if (!player.level().isClientSide) {
            for (int i = 0; i < SECTION_COUNT; i++) refreshSection(i);
        }
    }

    private class HotbarSlot extends Slot {
        HotbarSlot(Inventory inv, int idx, int x, int y) { super(inv, idx, x, y); }
        @Override public boolean mayPlace(ItemStack s) {
            if (!Loadout.weaponSlotsEnabled()) return true;
            int idx = getContainerSlot();
            if (Loadout.isWeaponSlot(idx)) return Loadout.fitsWeaponSlot(idx, s);
            return Loadout.fitsQuickSlot(s);
        }
    }

    // ---------- section sources ----------
    private ItemStack sectionSource(int section) {
        return switch (section) {
            case SECTION_POCKETS -> Loadout.pocketsStack(player);
            case SECTION_RIG -> PlayerData.get(player, PlayerData.EquipSlot.RIG);
            case SECTION_BACKPACK -> PlayerData.get(player, PlayerData.EquipSlot.BACKPACK);
            case SECTION_POUCH -> findPouch(player);
            default -> ItemStack.EMPTY;
        };
    }
    private static String snapshotOf(ItemStack s) {
        return s == null || s.isEmpty() ? "" : s.save(new net.minecraft.nbt.CompoundTag()).toString();
    }
    /** Reload a section dummy from its source and reset its baseline. */
    private void refreshSection(int section) {
        ItemStack source = sectionSource(section);
        syncBox.setItem(section, source.isEmpty() ? ItemStack.EMPTY : source.copy());
        baselines[section] = snapshotOf(source);
        if (section == SECTION_POCKETS) baselines[section] = snapshotOf(Loadout.pocketsStack(player));
    }
    private boolean sectionInSync(int section) {
        return snapshotOf(sectionSource(section)).equals(baselines[section] == null ? "" : baselines[section]);
    }
    /** Persist the dummy back to its source; false when diverged. */
    private boolean persistSection(int section) {
        if (player.level().isClientSide) return true;
        if (!sectionInSync(section)) { refreshSection(section); return false; }
        ItemStack dummy = syncBox.getItem(section);
        boolean ok = switch (section) {
            case SECTION_POCKETS -> { Loadout.setPocketsStack(player, dummy); yield true; }
            case SECTION_RIG -> dummy.isEmpty() || PlayerData.set(player, PlayerData.EquipSlot.RIG, dummy);
            case SECTION_BACKPACK -> dummy.isEmpty() || PlayerData.set(player, PlayerData.EquipSlot.BACKPACK, dummy);
            case SECTION_POUCH -> {
                ItemStack pouch = findPouch(player);
                if (pouch.isEmpty() || dummy.isEmpty()) yield pouch.isEmpty() && dummy.isEmpty();
                // mutate the live pouch stack's grid tag in place
                if (dummy.hasTag() && dummy.getTag().contains("tarkovtacz_grid"))
                    pouch.getOrCreateTag().put("tarkovtacz_grid",
                        dummy.getTag().getList("tarkovtacz_grid", net.minecraft.nbt.Tag.TAG_COMPOUND).copy());
                else if (pouch.hasTag()) pouch.getTag().remove("tarkovtacz_grid");
                yield true;
            }
            default -> false;
        };
        if (ok) {
            baselines[section] = snapshotOf(sectionSource(section));
            player.getInventory().setChanged();
            if (player instanceof net.minecraft.server.level.ServerPlayer sp)
                com.nekoyukke.tarkovtacz.Events.syncStatus(sp);
        }
        return ok;
    }
    public ItemStack sectionStack(int section) { return syncBox.getItem(section); }
    public boolean sectionPresent(int section) {
        return sectionCols[section] > 0 && sectionRows[section] > 0
            && (section == SECTION_POCKETS || !syncBox.getItem(section).isEmpty());
    }

    @Override public boolean stillValid(Player p) {
        return p.isAlive() && Loadout.overhaulEnabled();
    }
    /** Logout (before player-data save): return crafting contents so
     *  they persist in the inventory instead of depending on removed()
     *  running after the save. */
    public void returnCraftingForLogout() {
        if (player.level().isClientSide) return;
        for (int i = 0; i < craftSlots.getContainerSize(); i++) {
            ItemStack s = craftSlots.removeItemNoUpdate(i);
            if (!s.isEmpty()) com.nekoyukke.tarkovtacz.Events.returnMenuStack(player, s);
        }
        ItemStack carried = getCarried();
        if (!carried.isEmpty() && carried.getCount() > carried.getMaxStackSize()) {
            com.nekoyukke.tarkovtacz.Events.returnMenuStack(player, carried);
            setCarried(ItemStack.EMPTY);
        }
    }

    // ---------- grid clicks ----------
    public void handleSectionClick(int section, int cellX, int cellY, boolean rotated, boolean shift) {
        if (player.level().isClientSide || section < 0 || section >= SECTION_COUNT) return;
        if (!player.isAlive() || player.isSpectator()) return;
        if (!sectionInSync(section)) { refreshSection(section); return; } // changed underneath: abort + resync
        ItemStack container = syncBox.getItem(section);
        if (section != SECTION_POCKETS && container.isEmpty()) { refreshSection(section); return; }
        int cols = sectionCols[section], rows = sectionRows[section];
        if (cols <= 0 || rows <= 0 || cellX < 0 || cellY < 0 || cellX >= cols || cellY >= rows) return;
        // Persist sanitize ejections immediately: acting (or no-oping)
        // on an unpersisted dummy re-ejected the same items on every
        // open/click, duplicating them.
        if (GridStore.sanitize(container, cols, rows, s -> TarkovTacz.giveOrDrop(player, s))
                && !persistSection(section)) return;
        List<GridStore.Placement> placements = GridStore.load(container);
        List<GridMath.Rect> rects = GridStore.rects(placements);
        int hit = -1;
        for (int i = 0; i < rects.size(); i++) if (rects.get(i).contains(cellX, cellY)) { hit = i; break; }
        if (hit >= 0 && placements.get(hit).isRaw()) return;
        ItemStack carried = getCarried();
        if (shift) {
            if (hit >= 0) {
                ItemStack moving = placements.get(hit).stack;
                int before = moving.getCount();
                shiftOut(section, moving, -1);
                if (moving.isEmpty()) placements.remove(hit);
                else if (moving.getCount() != before) placements.get(hit).stack = moving;
                GridStore.save(container, placements);
                persistSection(section);
            }
            return;
        }
        if (hit >= 0 && carried.isEmpty()) {
            setCarried(placements.remove(hit).stack);
            GridStore.save(container, placements);
            persistSection(section);
            return;
        }
        if (hit >= 0 && !carried.isEmpty()
                && ItemStack.isSameItemSameTags(placements.get(hit).stack, carried)) {
            ItemStack target = placements.get(hit).stack;
            int add = com.nekoyukke.tarkovtacz.gun.GunState.mergeAmount(
                carried.getCount(), target.getCount(), target.getMaxStackSize());
            if (add > 0) {
                target.grow(add); carried.shrink(add);
                if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
            }
            GridStore.save(container, placements);
            persistSection(section);
            return;
        }
        if (!carried.isEmpty()) {
            if (carried.getItem() instanceof ContainerItem) return; // no nesting
            int[] size = ItemSizes.sizeOf(carried);
            if (hit >= 0) {
                GridStore.Placement old = placements.get(hit);
                GridMath.Rect swapCand = GridMath.rect(old.x, old.y, size[0], size[1], rotated);
                if (carried.getCount() <= carried.getMaxStackSize()
                        && GridMath.canPlace(cols, rows, rects, swapCand, hit)) {
                    ItemStack oldStack = old.stack;
                    placements.set(hit, new GridStore.Placement(carried, old.x, old.y, rotated));
                    setCarried(oldStack);
                    GridStore.save(container, placements);
                    persistSection(section);
                }
                return;
            }
            GridMath.Rect cand = GridMath.rect(cellX, cellY, size[0], size[1], rotated);
            if (GridMath.canPlace(cols, rows, rects, cand, -1)) {
                int put = Math.min(carried.getCount(), Math.max(1, carried.getMaxStackSize()));
                ItemStack placed = carried.copy(); placed.setCount(put);
                placements.add(new GridStore.Placement(placed, cellX, cellY, rotated));
                carried.shrink(put);
                if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                GridStore.save(container, placements);
                persistSection(section);
            }
        }
    }
    /** Shift-click out of a grid: quick slots first (non-guns), then the
     *  other grid sections, then vanilla inventory overflow. Mutates
     *  moving's count down by whatever was placed. */
    private void shiftOut(int fromSection, ItemStack moving, int excludeInvSlot) {
        if (moving.isEmpty() || moving.getItem() instanceof ContainerItem) return;
        // weapon slot for a gun, quick slot for the rest
        if (Loadout.weaponSlotsEnabled() && Loadout.isGun(moving)) {
            for (int slot : new int[]{Loadout.PRIMARY_1, Loadout.PRIMARY_2, Loadout.SIDEARM}) {
                if (slot != excludeInvSlot && player.getInventory().getItem(slot).isEmpty()
                        && Loadout.fitsWeaponSlot(slot, moving)) {
                    player.getInventory().setItem(slot, moving.copy());
                    moving.setCount(0);
                    player.getInventory().setChanged();
                    return;
                }
            }
        } else if (Loadout.fitsQuickSlot(moving) && (!Loadout.isGun(moving) || moving.getCount() == 1)) {
            for (int slot = Loadout.QUICK_FIRST; slot <= Loadout.QUICK_LAST && !moving.isEmpty(); slot++) {
                if (slot == excludeInvSlot) continue; // never merge into the source slot
                ItemStack cur = player.getInventory().getItem(slot);
                if (cur.isEmpty()) {
                    int put = Math.min(moving.getCount(), moving.getMaxStackSize());
                    ItemStack copy = moving.copy(); copy.setCount(put);
                    player.getInventory().setItem(slot, copy);
                    moving.shrink(put);
                } else if (ItemStack.isSameItemSameTags(cur, moving)) {
                    int add = com.nekoyukke.tarkovtacz.gun.GunState.mergeAmount(
                        moving.getCount(), cur.getCount(), cur.getMaxStackSize());
                    cur.grow(add); moving.shrink(add);
                }
            }
            if (moving.isEmpty()) { player.getInventory().setChanged(); return; }
        }
        for (int section : new int[]{SECTION_POCKETS, SECTION_RIG, SECTION_BACKPACK, SECTION_POUCH}) {
            if (section == fromSection || moving.isEmpty()) continue;
            if (sectionCols[section] <= 0 || sectionRows[section] <= 0) continue;
            if (!sectionInSync(section)) { refreshSection(section); continue; }
            ItemStack container = syncBox.getItem(section);
            if (section != SECTION_POCKETS && container.isEmpty()) continue;
            if (GridStore.sanitize(container, sectionCols[section], sectionRows[section],
                    s -> TarkovTacz.giveOrDrop(player, s)) && !persistSection(section)) continue;
            int before = moving.getCount();
            int leftover = GridStore.insert(container, sectionCols[section], sectionRows[section], moving);
            if (leftover < before) {
                if (persistSection(section)) moving.setCount(leftover);
                else moving.setCount(before); // insert discarded with dummy: nothing moved
            }
        }
        if (!moving.isEmpty()) {
            // Overflow only, never the source slot, never a weapon/quick
            // slot the stack does not fit (vanilla add did all three).
            Loadout.addToOverflow(player, moving, excludeInvSlot);
        }
    }

    // ---------- vanilla slot interaction ----------
    @Override public ItemStack quickMoveStack(Player p, int index) {
        if (p.level().isClientSide) return ItemStack.EMPTY;
        if (index < 0 || index >= slots.size() || index >= dummySlotStart) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();
        // armor / hotbar / overflow -> grids first. The crafting result
        // slot is excluded: its ingredients are consumed by onTake, which
        // only the vanilla move path below triggers correctly.
        if (!(slot instanceof ResultSlot) && !(stack.getItem() instanceof ContainerItem)) {
            ItemStack moving = stack.copy();
            shiftOut(-1, moving, invSlotOf(index));
            int moved = stack.getCount() - moving.getCount();
            if (moved > 0) {
                if (moving.isEmpty()) slot.set(ItemStack.EMPTY);
                else stack.setCount(moving.getCount());
                slot.setChanged();
                return original;
            }
        }
        // Fallback moves respect weapon/quick rules too (vanilla
        // moveItemStackTo merging ignores mayPlace and could park a
        // rifle in a quick slot).
        int overflowStart = 9 + 5 + 5; // 9 hotbar + 5 armor/offhand + 5 crafting
        if (slot instanceof ResultSlot) {
            // All-or-nothing: a partial take followed by onTake consumed
            // ingredients for the full craft and slotsChanged overwrote
            // the remainder. Only take when everything fits.
            if (Loadout.inventoryCapacityFor(p, stack) < stack.getCount())
                return ItemStack.EMPTY;
            Loadout.addToOverflow(p, stack, -1);
            if (!stack.isEmpty()) Loadout.addToInventory(p, stack);
            if (!stack.isEmpty()) return ItemStack.EMPTY; // cannot happen after capacity check
            slot.onTake(p, stack);
        } else if (index < 9) {
            int before = stack.getCount();
            Loadout.addToOverflow(p, stack, -1);
            if (stack.getCount() == before) return ItemStack.EMPTY;
        } else if (index >= overflowStart) {
            // Container items (skipped by shiftOut) and anything else:
            // only into a hotbar slot it actually fits.
            int before = stack.getCount();
            for (int i = 0; i <= Loadout.QUICK_LAST && !stack.isEmpty(); i++) {
                if (!Loadout.fitsInventorySlot(i, stack)) continue;
                ItemStack cur = p.getInventory().getItem(i);
                if (cur.isEmpty()) {
                    int put = Math.min(stack.getCount(), Math.max(1, stack.getMaxStackSize()));
                    ItemStack copy = stack.copy(); copy.setCount(put);
                    p.getInventory().setItem(i, copy);
                    stack.shrink(put);
                } else if (ItemStack.isSameItemSameTags(cur, stack)) {
                    int add = Math.min(stack.getCount(),
                        Math.max(1, stack.getMaxStackSize()) - cur.getCount());
                    if (add > 0) { cur.grow(add); stack.shrink(add); }
                }
            }
            if (stack.getCount() == before) return ItemStack.EMPTY;
            p.getInventory().setChanged();
        } else return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.set(ItemStack.EMPTY); else slot.setChanged();
        return original;
    }
    /** Vanilla inventory slot behind a menu index, or -1 (crafting/result). */
    private int invSlotOf(int menuIndex) {
        if (menuIndex >= 0 && menuIndex < 9) return menuIndex;
        int overflowStart = 9 + 5 + 5;
        if (menuIndex >= overflowStart && menuIndex < overflowStart + 27)
            return Loadout.MAIN_FIRST + (menuIndex - overflowStart);
        return -1;
    }
    /** Crafting-grid contents (weight accounting while the menu is open). */
    public List<ItemStack> craftStacks() {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < craftSlots.getContainerSize(); i++) out.add(craftSlots.getItem(i));
        return out;
    }
    @Override public void clicked(int slotId, int button, ClickType type, Player p) {
        if (slotId >= dummySlotStart) return; // sync dummies are display-only
        // Number-key SWAP: vanilla does not consult mayPlace for either
        // side, so validate both resulting placements ourselves.
        if (type == ClickType.SWAP && !p.level().isClientSide
                && slotId >= 0 && slotId < slots.size() && (button >= 0 && button <= 8 || button == 40)) {
            Slot slot = slots.get(slotId);
            if (button == 40) {
                // F-key: result must never swap into offhand (no onTake =
                // free craft); armor/offhand policy is a semantics item.
                if (slot instanceof ResultSlot) return;
                ItemStack off = p.getInventory().getItem(40);
                if (!off.isEmpty() && !slot.mayPlace(off)) return;
            } else {
                ItemStack hotbarStack = p.getInventory().getItem(button);
                // Empty side needs no mayPlace check (weapon/armor/result
                // slots reject EMPTY and blocked legitimate swaps).
                if ((!hotbarStack.isEmpty() && !slot.mayPlace(hotbarStack))
                        || (!slot.getItem().isEmpty()
                            && !Loadout.fitsInventorySlot(button, slot.getItem()))) return;
            }
        }
        super.clicked(slotId, button, type, p);
    }
    @Override public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
        return slot.index < dummySlotStart && !(slot instanceof ResultSlot);
    }
    @Override public void slotsChanged(net.minecraft.world.Container container) {
        if (container == craftSlots && !player.level().isClientSide
                && player instanceof net.minecraft.server.level.ServerPlayer sp) {
            // CraftingMenu.slotChangedCraftingGrid is protected; same logic:
            var recipe = sp.level().getRecipeManager()
                .getRecipeFor(RecipeType.CRAFTING, craftSlots, sp.level());
            resultSlots.setRecipeUsed(recipe.orElse(null));
            resultSlots.setItem(0, recipe
                .map(r -> r.assemble(craftSlots, sp.level().registryAccess()))
                .orElse(ItemStack.EMPTY));
            sp.connection.send(new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(
                containerId, incrementStateId(), 18, resultSlots.getItem(0)));
        }
    }
    @Override public void removed(Player p) {
        if (!p.level().isClientSide) {
            com.nekoyukke.tarkovtacz.Events.stashCarriedPouchIfNoRoom(p);
            ItemStack carried = getCarried();
            if (carried.getCount() > carried.getMaxStackSize()) {
                com.nekoyukke.tarkovtacz.Events.returnMenuStack(p, carried);
                setCarried(ItemStack.EMPTY);
            }
            // return crafting grid contents (dead/disconnected: drop or
            // stash pouch, never into a corpse / post-save inventory)
            for (int i = 0; i < craftSlots.getContainerSize(); i++) {
                ItemStack s = craftSlots.removeItemNoUpdate(i);
                if (!s.isEmpty()) com.nekoyukke.tarkovtacz.Events.returnMenuStack(p, s);
            }
        }
        super.removed(p);
    }
}
