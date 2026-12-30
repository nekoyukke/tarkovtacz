package com.nekoyukke.tarkovtacz.grid;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Tarkov-style searched grid over a vanilla block container (chest / barrel /
 * shulker box / double chest via CompoundContainer). The container's own
 * slots stay the single source of truth: placements are derived
 * deterministically from contents (slot order, ItemSizes, GridMath.findSpot)
 * on every use, never stored. Items that do not fit in cols x rows are
 * "overflow": still in the container, shown in the overflow strip, and pulled
 * into the grid automatically by the next repack once space frees up.
 * Nothing here ever creates or destroys a stack except moving it between
 * container slot / carried / player inventory on the server thread.
 *
 * Integration (parent): register MenuType "chest_grid" with
 * IForgeMenuType.create(ChestGridMenu::new) and set menuTypeSupplier.
 */
public class ChestGridMenu extends AbstractContainerMenu {
    public static final int CELL = GridMenu.CELL, GRID_X = 8, GRID_Y = 18;
    public static final int STRIP_ROWS = 2, STRIP_LABEL_H = 12;
    public static final int MAX_ROWS = 10, MIN_ROWS = 3;
    /** TODO(parent): set once at registration, e.g.
     *  ChestGridMenu.menuTypeSupplier = CHEST_MENU::get; (evaluated per menu,
     *  after registries freeze). Null only so this file compiles pre-wiring;
     *  opening a menu with a null type throws in getType(), so wiring is
     *  mandatory before first open. */
    public static volatile Supplier<MenuType<ChestGridMenu>> menuTypeSupplier;

    public final int cols, rows, containerSize;
    public final BlockPos pos;
    private final Container container;
    private final Player player;
    private final boolean[] revealed;
    private int searchTicks;
    private int searchProgressPermille;

    /** One derived placement. rect == null means overflow (strip). */
    public record Placement(int slot, GridMath.Rect rect, boolean rotated) {}

    /** Client constructor; buf written by writeOpenData on the server. */
    public ChestGridMenu(int id, Inventory inv, FriendlyByteBuf buf) {
        this(id, inv, new SimpleContainer(clamp(buf.readVarInt(), 1, 216)),
            buf.readBlockPos(), buf.readVarInt(), buf.readVarInt(), false);
    }
    /** Server constructor. rows <= 0 = auto-compute from contents.
     *  Calls container.startOpen(player); parent must not call it again. */
    public ChestGridMenu(int id, Inventory inv, Container container, BlockPos pos, int cols, int rows) {
        this(id, inv, container, pos, cols, rows, true);
    }
    private ChestGridMenu(int id, Inventory inv, Container container, BlockPos pos,
                          int cols, int rows, boolean server) {
        super(menuTypeSupplier != null ? menuTypeSupplier.get() : null, id);
        this.container = container;
        this.pos = pos;
        this.player = inv.player;
        this.cols = clamp(cols, 1, 32);
        this.rows = rows <= 0 ? computeRows(container, this.cols) : clamp(rows, 1, 16);
        this.containerSize = container.getContainerSize();
        this.revealed = new boolean[containerSize];
        // Container slots offscreen: contents still sync to the client (the
        // screen renders revealed ones from here), but no vanilla click can
        // target them; all interaction goes through handleChestClick.
        for (int i = 0; i < containerSize; i++) addSlot(new ChestSlot(container, i));
        int invY = invY();
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            addSlot(new Slot(inv, c + r * 9 + 9, GRID_X + c * CELL, invY + r * CELL));
        for (int c = 0; c < 9; c++)
            addSlot(new Slot(inv, c, GRID_X + c * CELL, invY + 58));
        // DataSlots: progress permille, then one 0/1 per container slot.
        // (revealed/total counts are derived client-side from synced contents
        // + revealed flags, so they need no slot of their own.)
        addDataSlot(new DataSlot() {
            @Override public int get() { return searchProgressPermille; }
            @Override public void set(int v) { searchProgressPermille = v; }
        });
        for (int i = 0; i < containerSize; i++) {
            final int slot = i;
            addDataSlot(new DataSlot() {
                @Override public int get() { return revealed[slot] ? 1 : 0; }
                @Override public void set(int v) { revealed[slot] = v != 0; }
            });
        }
        if (server) container.startOpen(player);
    }

    /** Open-data buf layout, parent writes this in NetworkHooks.openScreen:
     *  containerSize, pos, cols, rows. rows must be the value the server menu
     *  was constructed with (computeRows first if auto). */
    public static void writeOpenData(FriendlyByteBuf buf, BlockPos pos, int cols, int rows, int containerSize) {
        buf.writeVarInt(containerSize);
        buf.writeBlockPos(pos);
        buf.writeVarInt(cols);
        buf.writeVarInt(rows);
    }

    // ---------- layout (shared with ChestGridScreen) ----------
    public int stripLabelY() { return GRID_Y + rows * CELL + 6; }
    public int stripY() { return stripLabelY() + STRIP_LABEL_H; }
    public int invY() { return stripY() + STRIP_ROWS * CELL + 14; }
    public int imageWidth() { return Math.max(cols, 9) * CELL + 16; }
    public int imageHeight() { return invY() + 76; }

    private class ChestSlot extends Slot {
        ChestSlot(Container c, int idx) { super(c, idx, -1000, -1000); }
        @Override public boolean mayPickup(Player p) {
            return getContainerSlot() < revealed.length && revealed[getContainerSlot()];
        }
        @Override public boolean mayPlace(ItemStack s) { return false; }
    }

    @Override public boolean stillValid(Player p) {
        if (!p.isAlive()) return false;
        // container.stillValid is authoritative for block containers (BE still
        // there + within 8 blocks; CompoundContainer checks both halves).
        // The generous pos check only guards a stale/wrong container ref.
        return container.stillValid(p)
            && p.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= 100.0;
    }

    @Override public void removed(Player p) {
        super.removed(p); // carried -> back to inventory (or dropped if dead/disconnected)
        if (!p.level().isClientSide) container.stopOpen(p);
    }

    /** Vanilla clicks must never touch container slots (SWAP/THROW/PICKUP on
     *  an offscreen slot would bypass search). Player slots behave normally;
     *  grid interaction is packet -> handleChestClick only. */
    @Override public void clicked(int slotId, int button, ClickType type, Player p) {
        if (slotId >= 0 && slotId < containerSize) return;
        super.clicked(slotId, button, type, p);
    }
    /** Double-click gather (PICKUP_ALL) defaults to gathering from every
     *  slot; restrict it to player slots so unsearched stacks stay put. */
    @Override public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
        return slot.index >= containerSize;
    }

    // ---------- derived placements ----------
    /** Placements for every non-empty container slot, in slot order.
     *  Deterministic for identical contents on both sides. */
    public List<Placement> placements() {
        int[][] sizes = sizes();
        boolean[] present = present();
        int[][] packed = packSizes(col(sizes, 0), col(sizes, 1), present, cols, rows);
        List<Placement> out = new ArrayList<>();
        for (int i = 0; i < containerSize; i++) {
            if (!present[i]) continue;
            int[] pk = packed[i];
            out.add(pk == null
                ? new Placement(i, null, false)
                : new Placement(i, GridMath.rect(pk[0], pk[1], sizes[i][0], sizes[i][1], pk[2] == 1), pk[2] == 1));
        }
        return out;
    }
    public ItemStack stackAt(int slot) {
        return slot >= 0 && slot < containerSize ? container.getItem(slot) : ItemStack.EMPTY;
    }
    private boolean[] present() {
        boolean[] present = new boolean[containerSize];
        for (int i = 0; i < containerSize; i++) present[i] = !container.getItem(i).isEmpty();
        return present;
    }
    private int[][] sizes() {
        int[][] sizes = new int[containerSize][];
        for (int i = 0; i < containerSize; i++) {
            int[] s = ItemSizes.sizeOf(container.getItem(i));
            // Clamp footprint to the grid so an oversized item (config 16x16)
            // is always displayable/takeable instead of permanent overflow.
            sizes[i] = new int[]{Math.min(s[0], cols), Math.min(s[1], MAX_ROWS)};
        }
        return sizes;
    }
    private static int[] col(int[][] a, int c) {
        int[] out = new int[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i][c];
        return out;
    }

    // ---------- pure logic (unit-testable, no Minecraft types) ----------
    /** Auto-pack in index order. Returns per index {x, y, rotated?1:0}, or
     *  null when absent (present[i] false) or overflow (does not fit). */
    public static int[][] packSizes(int[] ws, int[] hs, boolean[] present, int cols, int rows) {
        int[][] out = new int[present.length][];
        List<GridMath.Rect> occupied = new ArrayList<>();
        for (int i = 0; i < present.length; i++) {
            if (!present[i]) continue;
            int[] spot = GridMath.findSpot(cols, rows, occupied, ws[i], hs[i]);
            if (spot == null) continue; // overflow: stays in container, strip shows it
            out[i] = spot;
            occupied.add(GridMath.rect(spot[0], spot[1], ws[i], hs[i], spot[2] == 1));
        }
        return out;
    }
    /** Rows needed to pack everything, capped at maxRows, floored at minRows. */
    public static int computeRowsPure(int[] ws, int[] hs, boolean[] present, int cols, int maxRows, int minRows) {
        int[][] packed = packSizes(ws, hs, present, cols, maxRows);
        int needed = minRows;
        for (int i = 0; i < present.length; i++) {
            if (packed[i] == null) continue;
            int h = packed[i][2] == 1 ? ws[i] : hs[i];
            needed = Math.max(needed, packed[i][1] + h);
        }
        return clamp(needed, 1, Math.max(1, maxRows));
    }
    public static int nextUnrevealed(boolean[] revealed, boolean[] present) {
        for (int i = 0; i < present.length; i++)
            if (present[i] && (i >= revealed.length || !revealed[i])) return i;
        return -1;
    }
    public static int countRevealed(boolean[] revealed, boolean[] present) {
        int n = 0;
        for (int i = 0; i < present.length; i++)
            if (present[i] && i < revealed.length && revealed[i]) n++;
        return n;
    }
    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    public static int computeRows(Container container, int cols) {
        return computeRows(container, cols, MAX_ROWS);
    }
    public static int computeRows(Container container, int cols, int maxRows) {
        int size = container.getContainerSize();
        int[] ws = new int[size], hs = new int[size];
        boolean[] present = new boolean[size];
        for (int i = 0; i < size; i++) {
            ItemStack s = container.getItem(i);
            present[i] = !s.isEmpty();
            int[] sz = ItemSizes.sizeOf(s);
            ws[i] = Math.min(sz[0], cols);
            hs[i] = Math.min(sz[1], MAX_ROWS);
        }
        return computeRowsPure(ws, hs, present, cols, maxRows, MIN_ROWS);
    }

    // ---------- search state ----------
    public boolean isRevealed(int slot) {
        return slot >= 0 && slot < revealed.length && revealed[slot];
    }
    public int revealedCount() { return countRevealed(revealed, present()); }
    public int totalCount() {
        int n = 0;
        for (boolean b : present()) if (b) n++;
        return n;
    }
    public boolean isFullySearched() { return nextUnrevealed(revealed, present()) < 0; }
    public int searchProgressPermille() { return searchProgressPermille; }
    /** Copy for parent-side persistence (per player + container position). */
    public boolean[] getRevealedSlots() { return revealed.clone(); }
    /** Restore persisted state. Call right after construction, before the
     *  menu opens, so the initial DataSlot sync carries it. Indices are
     *  container slot indices; contents changed since saving may make a
     *  restored flag point at a different item (accepted, see report). */
    public void setRevealedSlots(boolean[] state) {
        if (state == null) return;
        System.arraycopy(state, 0, revealed, 0, Math.min(state.length, revealed.length));
        searchTicks = 0;
        searchProgressPermille = isFullySearched() ? 1000 : 0;
    }
    /** Reveal the next unsearched item immediately. @return slot or -1. */
    public int revealNext() {
        int next = nextUnrevealed(revealed, present());
        if (next >= 0) revealed[next] = true;
        return next;
    }
    /**
     * Advance searching by one server tick. Parent calls this every tick for
     * each open ChestGridMenu (e.g. PlayerTickEvent END, containerMenu check)
     * with Config.CHEST_SEARCH_TICKS. ticksPerItem <= 0 reveals everything.
     * @return true if an item was revealed this tick (sound hook).
     */
    public boolean advanceSearch(int ticksPerItem) {
        if (player.level().isClientSide) return false;
        int next = nextUnrevealed(revealed, present());
        if (next < 0) { searchTicks = 0; searchProgressPermille = 1000; return false; }
        if (ticksPerItem <= 0) {
            for (int i = 0; i < revealed.length; i++) revealed[i] = true;
            searchTicks = 0; searchProgressPermille = 1000;
            return true;
        }
        searchProgressPermille = clamp(searchTicks * 1000 / ticksPerItem, 0, 999);
        if (++searchTicks < ticksPerItem) return false;
        searchTicks = 0;
        revealed[next] = true;
        searchProgressPermille = isFullySearched() ? 1000 : 0;
        return true;
    }

    // ---------- interaction (server-authoritative) ----------
    /**
     * Grid click intent from the client packet. cellY in [0, rows) is the
     * grid; cellY in [rows, rows+STRIP_ROWS) is the overflow strip with
     * ordinal (cellY-rows)*cols+cellX. Placement is derived, so putting the
     * carried stack in does not use the clicked cell: it goes to the first
     * empty container slot (auto-pack decides where it shows, possibly the
     * strip) and is revealed immediately since the player put it there.
     * ContainerItem (backpack/rig/pouch) may be stored: a block container is
     * not an item, so the no-nesting rule does not apply here. Vanilla
     * canPlaceItem still applies (no shulker box inside a shulker box).
     */
    public void handleChestClick(int cellX, int cellY, boolean shift) {
        if (player.level().isClientSide || !player.isAlive() || player.isSpectator()) return;
        if (!stillValid(player)) return;
        if (cellX < 0 || cellX >= cols || cellY < 0 || cellY >= rows + STRIP_ROWS) return;
        int hit = hitSlot(cellX, cellY);
        ItemStack carried = getCarried();
        if (shift) {
            if (hit >= 0 && revealed[hit]) takeToInventory(hit);
            return;
        }
        if (hit >= 0 && revealed[hit]) {
            ItemStack target = container.getItem(hit);
            if (target.isEmpty()) return; // contents changed under us; repack next click
            if (carried.isEmpty()) {
                setCarried(container.removeItem(hit, target.getCount()));
                container.setChanged();
            } else if (ItemStack.isSameItemSameTags(target, carried)
                    && container.canPlaceItem(hit, carried)) {
                int cap = Math.min(target.getMaxStackSize(), container.getMaxStackSize());
                int add = Math.min(carried.getCount(), cap - target.getCount());
                if (add > 0) {
                    target.grow(add);
                    carried.shrink(add);
                    if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                    container.setChanged();
                }
            } else if (container.canPlaceItem(hit, carried)) {
                // Swap atomically in the same slot; revealed stays true, the
                // incoming stack is the player's own known item.
                ItemStack old = container.getItem(hit);
                container.setItem(hit, carried);
                setCarried(old);
                container.setChanged();
            }
            return;
        }
        // Empty cell or unsearched item: only putting carried in is allowed,
        // and it reveals nothing about what is already there.
        if (!carried.isEmpty()) putCarried(carried);
    }

    private int hitSlot(int cellX, int cellY) {
        List<Placement> placements = placements();
        if (cellY < rows) {
            for (Placement p : placements)
                if (p.rect() != null && p.rect().contains(cellX, cellY)) return p.slot();
            return -1;
        }
        int ordinal = (cellY - rows) * cols + cellX;
        int seen = 0;
        for (Placement p : placements) {
            if (p.rect() != null) continue;
            if (seen++ == ordinal) return p.slot();
        }
        return -1;
    }

    private void takeToInventory(int slot) {
        ItemStack stack = container.getItem(slot);
        if (stack.isEmpty()) return;
        int before = stack.getCount();
        player.getInventory().add(stack); // shrinks stack in place
        if (stack.isEmpty()) container.setItem(slot, ItemStack.EMPTY);
        if (stack.getCount() != before || stack.isEmpty()) container.setChanged();
    }

    /** Insert carried into first empty slot. @return true if fully inserted. */
    private boolean putCarried(ItemStack carried) {
        for (int i = 0; i < containerSize; i++) {
            if (!container.getItem(i).isEmpty() || !container.canPlaceItem(i, carried)) continue;
            container.setItem(i, carried);
            revealed[i] = true;
            setCarried(ItemStack.EMPTY);
            container.setChanged();
            return true;
        }
        return false;
    }

    /**
     * Shift-click. Container -> player only for revealed slots; player ->
     * container merges into revealed same-item stacks first (merging into an
     * unsearched stack would leak its presence via merge success), then an
     * empty slot. Always returns EMPTY after handling so the vanilla
     * quick-move loop runs exactly once (same convention as GridMenu).
     * Note clicked() blocks vanilla clicks on container slots, so the
     * container->player branch is reached only via handleChestClick shift
     * or direct callers; it is kept safe regardless.
     */
    @Override public ItemStack quickMoveStack(Player p, int index) {
        if (p.level().isClientSide) return ItemStack.EMPTY; // server moves, client syncs
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        if (index < containerSize) {
            if (!revealed[index]) return ItemStack.EMPTY;
            moveItemStackTo(stack, containerSize, slots.size(), true);
            if (stack.isEmpty()) slot.set(ItemStack.EMPTY);
            slot.setChanged();
            return ItemStack.EMPTY;
        }
        // Player -> container.
        int remaining = stack.getCount();
        for (int i = 0; i < containerSize && remaining > 0; i++) {
            if (!revealed[i]) continue;
            ItemStack target = container.getItem(i);
            if (target.isEmpty() || !ItemStack.isSameItemSameTags(target, stack)
                    || !container.canPlaceItem(i, stack)) continue;
            int cap = Math.min(target.getMaxStackSize(), container.getMaxStackSize());
            int add = Math.min(remaining, cap - target.getCount());
            if (add > 0) { target.grow(add); remaining -= add; }
        }
        if (remaining > 0) {
            for (int i = 0; i < containerSize; i++) {
                if (!container.getItem(i).isEmpty() || !container.canPlaceItem(i, stack)) continue;
                ItemStack put = stack.copy();
                put.setCount(remaining);
                container.setItem(i, put);
                revealed[i] = true;
                remaining = 0;
                break;
            }
        }
        if (remaining == stack.getCount()) return ItemStack.EMPTY;
        if (remaining == 0) slot.set(ItemStack.EMPTY); else stack.setCount(remaining);
        slot.setChanged();
        container.setChanged();
        return ItemStack.EMPTY;
    }
}
