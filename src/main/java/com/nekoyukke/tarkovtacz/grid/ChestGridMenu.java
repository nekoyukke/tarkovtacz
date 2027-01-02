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
    public static final int MAX_ROWS = 6, MIN_ROWS = 3; // taller grids overflow the screen; excess goes to the paged strip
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
    /** Item fingerprint (id + count + tag hash) each revealed flag was
     *  earned against. Contents swapped underneath (hopper, another
     *  player) un-reveal the slot instead of inheriting searched state. */
    private final String[] fingerprints;
    private int searchTicks;
    private int searchTarget = -1;
    private String searchTargetPrint;
    private final ItemStack[] revealedSnapshots;
    private int searchProgressPermille;
    private int stripPage;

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
        this.cols = clamp(cols, 1, 16);
        this.rows = rows <= 0 ? computeRows(container, this.cols) : clamp(rows, 1, 16);
        this.containerSize = container.getContainerSize();
        this.revealed = new boolean[containerSize];
        this.fingerprints = new String[containerSize];
        this.revealedSnapshots = new ItemStack[containerSize];
        // Container slots offscreen: contents still sync to the client (the
        // screen renders revealed ones from here), but no vanilla click can
        // target them; all interaction goes through handleChestClick.
        for (int i = 0; i < containerSize; i++) addSlot(new ChestSlot(container, i));
        int invY = invY();
        for (int r = 0; r < 3; r++) for (int c = 0; c < 9; c++)
            addSlot(new PlayerSlot(inv, c + r * 9 + 9, GRID_X + c * CELL, invY + r * CELL));
        for (int c = 0; c < 9; c++)
            addSlot(new PlayerSlot(inv, c, GRID_X + c * CELL, invY + 58));
        // DataSlots: progress permille, then one 0/1 per container slot.
        // (revealed/total counts are derived client-side from synced contents
        // + revealed flags, so they need no slot of their own.)
        addDataSlot(new DataSlot() {
            @Override public int get() { return searchProgressPermille; }
            @Override public void set(int v) { searchProgressPermille = v; }
        });
        addDataSlot(new DataSlot() {
            @Override public int get() { return stripPage; }
            @Override public void set(int v) { stripPage = v; }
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

    private class PlayerSlot extends Slot {
        PlayerSlot(Inventory inv, int idx, int x, int y) { super(inv, idx, x, y); }
        @Override public boolean mayPlace(ItemStack s) {
            return com.nekoyukke.tarkovtacz.player.Loadout.fitsInventorySlot(getContainerSlot(), s);
        }
    }
    private class ChestSlot extends Slot {
        ChestSlot(Container c, int idx) { super(c, idx, -1000, -1000); }
        @Override public boolean mayPickup(Player p) {
            return getContainerSlot() < revealed.length && revealed[getContainerSlot()];
        }
        @Override public boolean mayPlace(ItemStack s) { return false; }
        /**
         * Slot sync must not leak unsearched contents: the server syncs a
         * dummy stack carrying only the footprint (ItemSizes reads it), so
         * a modified client cannot see what has not been searched yet.
         * Server code reads the container directly, never this getter,
         * except quickMove on revealed slots (real stack returned then).
         */
        @Override public ItemStack getItem() {
            ItemStack real = super.getItem();
            int slot = getContainerSlot();
            if (player.level().isClientSide || real.isEmpty()
                    || (slot < revealed.length && revealed[slot])) return real;
            int[] size = ItemSizes.sizeOf(real);
            ItemStack dummy = new ItemStack(net.minecraft.world.item.Items.BARRIER);
            var tag = dummy.getOrCreateTag();
            tag.putInt("tarkovtacz_dummy_w", Math.min(size[0], cols));
            tag.putInt("tarkovtacz_dummy_h", Math.min(size[1], MAX_ROWS));
            return dummy;
        }
    }

    @Override public boolean stillValid(Player p) {
        try {
            if (!com.nekoyukke.tarkovtacz.Config.ENABLE_CHEST_GRID.get()
                    || !com.nekoyukke.tarkovtacz.Config.ENABLE_GRID.get()) return false;
        } catch (RuntimeException ignored) {}
        if (!p.isAlive()) return false;
        // container.stillValid is authoritative for block containers (BE still
        // there + within 8 blocks; CompoundContainer checks both halves).
        // The generous pos check only guards a stale/wrong container ref.
        return container.stillValid(p)
            && p.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= 100.0;
    }

    @Override public void removed(Player p) {
        if (!p.level().isClientSide) {
            com.nekoyukke.tarkovtacz.Events.stashCarriedPouchIfNoRoom(p);
            ItemStack carried = getCarried();
            if (carried.getCount() > carried.getMaxStackSize()) {
                com.nekoyukke.tarkovtacz.Events.returnMenuStack(p, carried);
                setCarried(ItemStack.EMPTY);
            }
        }
        super.removed(p); // carried -> back to inventory (or dropped if dead/disconnected)
        if (!p.level().isClientSide) {
            container.stopOpen(p);
            // Persist search state on close, not only on the 20-tick cycle:
            // closing right after a reveal must not lose it.
            if (p instanceof net.minecraft.server.level.ServerPlayer sp)
                com.nekoyukke.tarkovtacz.Events.saveSearchState(sp, this);
        }
    }

    /** Vanilla clicks must never touch container slots (SWAP/THROW/PICKUP on
     *  an offscreen slot would bypass search). Player slots behave normally;
     *  grid interaction is packet -> handleChestClick only. */
    @Override public void clicked(int slotId, int button, ClickType type, Player p) {
        if (slotId >= 0 && slotId < containerSize) return;
        if (type == ClickType.SWAP && !p.level().isClientSide
                && slotId >= containerSize && slotId < slots.size() && button == 40) {
            Slot slot = slots.get(slotId);
            if (!com.nekoyukke.tarkovtacz.player.Loadout.fitsOffhand(slot.getItem())) return;
            ItemStack off = p.getInventory().getItem(40);
            if (!off.isEmpty() && !slot.mayPlace(off)) return;
        }
        if (type == ClickType.SWAP && !p.level().isClientSide
                && slotId >= containerSize && slotId < slots.size() && button >= 0 && button <= 8) {
            Slot slot = slots.get(slotId);
            ItemStack hotbarStack = p.getInventory().getItem(button);
            if ((!hotbarStack.isEmpty() && !slot.mayPlace(hotbarStack))
                    || (!slot.getItem().isEmpty()
                        && !com.nekoyukke.tarkovtacz.player.Loadout.fitsInventorySlot(button, slot.getItem())))
                return;
        }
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
            // Corrupt sizes (0/negative/overflow) never pack: they stay in
            // the overflow strip instead of overlapping other placements.
            if (i >= ws.length || i >= hs.length
                    || ws[i] < 1 || ws[i] > GridMath.MAX_ITEM_DIM
                    || hs[i] < 1 || hs[i] > GridMath.MAX_ITEM_DIM) continue;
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

    // ---------- fingerprints ----------
    /** Identity a revealed flag is bound to: SHA-256 of id+count+tag
     *  (the old 32-bit String.hashCode was collision-searchable). */
    public static String fingerprintOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        var id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
        String raw = id + "x" + stack.getCount() + "#"
            + (stack.hasTag() ? stack.getTag().toString() : "");
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return raw;
        }
    }
    /**
     * Reconcile revealed flags with current contents (server, every tick
     * and before clicks): empty slots lose their flag, swapped contents
     * un-reveal. Returns true when anything changed.
     */
    public boolean validateContents() {
        if (player.level().isClientSide) return false;
        boolean changed = false;
        for (int i = 0; i < containerSize; i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) {
                if (revealed[i] || fingerprints[i] != null) {
                    revealed[i] = false; fingerprints[i] = null;
                    revealedSnapshots[i] = null; changed = true;
                }
            } else if (revealed[i]) {
                ItemStack snap = revealedSnapshots[i];
                if (snap != null) {
                    // Fast path: no per-tick tag stringification.
                    if (snap.getCount() != stack.getCount()
                            || !ItemStack.isSameItemSameTags(snap, stack)) {
                        revealed[i] = false; fingerprints[i] = null;
                        revealedSnapshots[i] = null; changed = true;
                    }
                } else {
                    String fp = fingerprintOf(stack);
                    if (fingerprints[i] == null) {
                        fingerprints[i] = fp; revealedSnapshots[i] = stack.copy();
                    } else if (!fingerprints[i].equals(fp)) {
                        revealed[i] = false; fingerprints[i] = null; changed = true;
                    } else revealedSnapshots[i] = stack.copy();
                }
            }
        }
        return changed;
    }
    private void markRevealed(int slot) {
        revealed[slot] = true;
        ItemStack stack = container.getItem(slot);
        fingerprints[slot] = fingerprintOf(stack);
        revealedSnapshots[slot] = stack.isEmpty() ? null : stack.copy();
    }
    public String[] getFingerprints() { return fingerprints.clone(); }
    /** Current strip page, clamped: contents shrinking under an open menu
     *  must not leave the strip showing an empty page past the end. */
    public int stripPage() {
        stripPage = clamp(stripPage, 0, stripPages() - 1);
        return stripPage;
    }
    public int stripCapacity() { return cols * STRIP_ROWS; }
    public int overflowCount() {
        int n = 0;
        for (Placement pl : placements()) if (pl.rect() == null) n++;
        return n;
    }
    public int stripPages() {
        return Math.max(1, (overflowCount() + stripCapacity() - 1) / stripCapacity());
    }
    /** Page the overflow strip; x<0 clicks from the screen land here. */
    public void turnStripPage(int delta) {
        stripPage = clamp(stripPage + delta, 0, stripPages() - 1);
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
    public void setRevealedSlots(boolean[] state) { setRevealedSlots(state, null); }
    /** Restore with fingerprints: flags whose item changed since saving
     *  are dropped by validateContents on the first tick/click. Legacy
     *  saves without fingerprints restore nothing (search restarts). */
    public void setRevealedSlots(boolean[] state, String[] prints) {
        if (state == null) return;
        if (prints == null) { searchTicks = 0; return; }
        System.arraycopy(state, 0, revealed, 0, Math.min(state.length, revealed.length));
        System.arraycopy(prints, 0, fingerprints, 0, Math.min(prints.length, fingerprints.length));
        validateContents();
        searchTicks = 0;
        searchProgressPermille = isFullySearched() ? 1000 : 0;
    }
    /** Reveal the next unsearched item immediately. @return slot or -1. */
    public int revealNext() {
        validateContents();
        int next = nextUnrevealed(revealed, present());
        if (next >= 0) markRevealed(next);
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
        validateContents();
        int next = nextUnrevealed(revealed, present());
        if (next < 0) {
            searchTicks = 0; searchTarget = -1; searchTargetPrint = null;
            searchProgressPermille = 1000; return false;
        }
        // Progress belongs to one target item: if contents changed under
        // us (hopper/other player), the new item starts from zero.
        String print = fingerprintOf(container.getItem(next));
        if (next != searchTarget || !java.util.Objects.equals(print, searchTargetPrint)) {
            searchTarget = next; searchTargetPrint = print; searchTicks = 0;
        }
        if (ticksPerItem <= 0) {
            for (int i = 0; i < revealed.length; i++)
                if (!container.getItem(i).isEmpty()) markRevealed(i);
            searchTicks = 0; searchProgressPermille = 1000;
            return true;
        }
        searchProgressPermille = clamp(searchTicks * 1000 / ticksPerItem, 0, 999);
        if (++searchTicks < ticksPerItem) return false;
        searchTicks = 0; searchTarget = -1; searchTargetPrint = null;
        markRevealed(next);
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
    public void handleChestClick(int cellX, int cellY, boolean shift, int button) {
        if (player.level().isClientSide || !player.isAlive() || player.isSpectator()) return;
        if (!stillValid(player)) return;
        validateContents();
        if (cellX == -1 || cellX == -2) { turnStripPage(cellX == -1 ? -1 : 1); return; }
        if (cellX < 0 || cellX >= cols || cellY < 0 || cellY >= rows + STRIP_ROWS) return;
        int hit = hitSlot(cellX, cellY);
        ItemStack carried = getCarried();
        if (button == 1) {
            // Right-click split only (v1.7.0): half take from a revealed
            // stack / one place (merging into revealed stacks first).
            if (carried.isEmpty() && hit >= 0 && revealed[hit]) {
                ItemStack target = container.getItem(hit);
                int take = GridMath.splitHalf(target.getCount());
                if (take <= 0) return;
                ItemStack taken = container.removeItem(hit, take);
                setCarried(taken);
                if (!container.getItem(hit).isEmpty()) markRevealed(hit);
                container.setChanged();
            } else if (!carried.isEmpty() && hit >= 0 && revealed[hit]
                    && ItemStack.isSameItemSameTags(container.getItem(hit), carried)
                    && container.canPlaceItem(hit, carried)) {
                ItemStack target = container.getItem(hit);
                int cap = Math.min(target.getMaxStackSize(), container.getMaxStackSize());
                int add = GridMath.placeOneAmount(carried.getCount(), target.getCount(), cap);
                if (add > 0) {
                    target.grow(add); carried.shrink(add);
                    if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                    markRevealed(hit);
                    container.setChanged();
                }
            } else if (!carried.isEmpty()) {
                putCarried(carried, 1);
            }
            return;
        }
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
                    markRevealed(hit); // count changed: refresh fingerprint
                    container.setChanged();
                }
            } else if (container.canPlaceItem(hit, carried)
                    && carried.getCount() <= Math.min(carried.getMaxStackSize(), container.getMaxStackSize())) {
                // Swap atomically in the same slot; revealed stays true, the
                // incoming stack is the player's own known item. Over-max
                // carried stacks are refused: the slot save would wrap the
                // byte count and the stack would vanish.
                ItemStack old = container.getItem(hit);
                container.setItem(hit, carried);
                setCarried(old);
                markRevealed(hit);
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
        int ordinal = stripPage() * stripCapacity() + (cellY - rows) * cols + cellX;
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
        com.nekoyukke.tarkovtacz.player.Loadout.addToInventory(player, stack); // shrinks in place, respects weapon slots
        if (stack.isEmpty()) container.setItem(slot, ItemStack.EMPTY);
        else if (stack.getCount() != before) markRevealed(slot); // remainder stays searched
        if (stack.getCount() != before || stack.isEmpty()) container.setChanged();
    }

    /** Insert carried (at most maxMove, -1 = all): merge into revealed
     *  same-item stacks first (v1.7.0; merging into an unsearched stack
     *  would leak its presence), then empty slots in max-stack chunks
     *  (an over-max stack in one slot would wrap the byte count on
     *  container save). Remainder stays on the cursor. */
    private boolean putCarried(ItemStack carried) { return putCarried(carried, -1); }
    private boolean putCarried(ItemStack carried, int maxMove) {
        int cap = Math.max(1, Math.min(carried.getMaxStackSize(), container.getMaxStackSize()));
        int budget = maxMove < 0 ? carried.getCount() : Math.min(maxMove, carried.getCount());
        boolean moved = false;
        for (int i = 0; i < containerSize && budget > 0; i++) {
            if (!revealed[i]) continue;
            ItemStack target = container.getItem(i);
            if (target.isEmpty() || !ItemStack.isSameItemSameTags(target, carried)
                    || !container.canPlaceItem(i, carried)) continue;
            int add = Math.min(budget, cap - target.getCount());
            if (add > 0) {
                target.grow(add); carried.shrink(add); budget -= add;
                markRevealed(i);
                moved = true;
            }
        }
        for (int i = 0; i < containerSize && budget > 0; i++) {
            if (!container.getItem(i).isEmpty() || !container.canPlaceItem(i, carried)) continue;
            int put = Math.min(budget, cap);
            ItemStack chunk = carried.copy(); chunk.setCount(put);
            container.setItem(i, chunk);
            markRevealed(i);
            carried.shrink(put); budget -= put;
            moved = true;
        }
        if (moved) {
            if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
            container.setChanged();
        }
        return carried.isEmpty();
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
        validateContents();
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        if (index < containerSize) {
            if (!revealed[index]) return ItemStack.EMPTY;
            // Respect weapon/quick rules (moveItemStackTo merge ignores mayPlace).
            int beforeCount = stack.getCount();
            com.nekoyukke.tarkovtacz.player.Loadout.addToInventory(p, stack);
            if (stack.isEmpty()) slot.set(ItemStack.EMPTY);
            else if (stack.getCount() != beforeCount) markRevealed(index);
            slot.setChanged();
            container.setChanged();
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
            if (add > 0) { target.grow(add); remaining -= add; markRevealed(i); }
        }
        if (remaining > 0) {
            // Fill empty slots in max-stack chunks; one over-max slot would
            // wrap the byte count when the container saves.
            int cap = Math.max(1, Math.min(stack.getMaxStackSize(), container.getMaxStackSize()));
            for (int i = 0; i < containerSize && remaining > 0; i++) {
                if (!container.getItem(i).isEmpty() || !container.canPlaceItem(i, stack)) continue;
                int putCount = Math.min(remaining, cap);
                ItemStack put = stack.copy();
                put.setCount(putCount);
                container.setItem(i, put);
                markRevealed(i);
                remaining -= putCount;
            }
        }
        if (remaining == stack.getCount()) return ItemStack.EMPTY;
        if (remaining == 0) slot.set(ItemStack.EMPTY); else stack.setCount(remaining);
        slot.setChanged();
        container.setChanged();
        return ItemStack.EMPTY;
    }
}
