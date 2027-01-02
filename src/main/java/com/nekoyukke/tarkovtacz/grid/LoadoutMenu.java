package com.nekoyukke.tarkovtacz.grid;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.item.ContainerItem;
import com.nekoyukke.tarkovtacz.player.Loadout;
import com.nekoyukke.tarkovtacz.player.PlayerData;
import com.nekoyukke.tarkovtacz.player.StashMail;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import java.util.*;

/**
 * Tarkov-style loadout screen menu, three columns left to right:
 * character (weapon/quick slots, armor, offhand, rig/backpack equip
 * slots), centre storage panel with gear/stash/mail tabs (worn rig +
 * backpack grids, stash grid, mail inbox), and pockets + secure
 * pouch + 3x3 crafting. There is no overflow section: the vanilla
 * main inventory is internal staging that sorting empties into
 * grids/hotbar/stash/mail. The active tab is synced to the server
 * (Net.LoadoutTab) and clicks on hidden panels are rejected here.
 *
 * Grid sections reuse GridStore placements. Each section's container
 * stack is mirrored into an offscreen sync slot so the client renders
 * placements from live data. Rig/backpack/pouch sections reserve the
 * largest variant's dimensions so equipping or picking up a pouch
 * while the screen is open does not need a reopen; clicks are judged
 * against the actually worn/carried container's dimensions.
 *
 * Divergence guard (same lesson as GridMenu): if a section's source
 * changed underneath the open menu (magazine reload extracting from
 * the rig, equip swap, pouch moved, overflow landing in the stash),
 * the dummy is refreshed from the source (broadcastChanges, hash
 * check) and a click that still races the change is aborted instead
 * of overwriting the source with a stale copy. Nothing is duplicated
 * or lost; the player simply clicks again.
 */
public class LoadoutMenu extends AbstractContainerMenu {
    public static final int CELL = 18;
    public static final int SECTION_POCKETS = 0, SECTION_RIG = 1, SECTION_BACKPACK = 2,
        SECTION_POUCH = 3, SECTION_STASH = 4;
    public static final int SECTION_COUNT = 5;
    /** Pseudo-sections for LoadoutClick: mail entry index / equip ordinal in x. */
    public static final int SECTION_MAIL = 5, SECTION_EQUIP = 6;
    public static final int MAIL_COLS = 8, MAIL_ROWS = 4, MAIL_SLOTS = MAIL_COLS * MAIL_ROWS;
    /** Centre-column tabs: worn rig/backpack, stash, mail. */
    public static final int TAB_GEAR = 0, TAB_STASH = 1, TAB_MAIL = 2;
    /** Which tab a section is visible/clickable in; pockets, pouch and
     *  the equip slots live outside the centre panel (always visible). */
    public static boolean sectionVisibleInTab(int section, int tab) {
        return switch (section) {
            case SECTION_RIG, SECTION_BACKPACK -> tab == TAB_GEAR;
            case SECTION_STASH -> tab == TAB_STASH;
            case SECTION_MAIL -> tab == TAB_MAIL;
            default -> true;
        };
    }
    public static int defaultTab(boolean gear, boolean stash, boolean mail) {
        return gear ? TAB_GEAR : stash ? TAB_STASH : TAB_MAIL;
    }

    public final int[] sectionCols = new int[SECTION_COUNT];
    public final int[] sectionRows = new int[SECTION_COUNT];
    public final int[] sectionX = new int[SECTION_COUNT];
    public final int[] sectionY = new int[SECTION_COUNT];
    public final boolean mailEnabled;
    public final int mailX, mailY;
    public final int[] equipX = new int[2];
    public final int imageWidth, imageHeight;
    public final boolean[] tabAvailable = new boolean[3];
    // column origins for the screen (left character / centre tabs /
    // right pockets+pouch+craft)
    public final int hotbarX = 8, hotbarY = 30;
    public final int armorX = 8, armorY = 66;
    public final int centerX, centerW, tabY = 14, panelY = 32;
    public final int rightX, rightW;
    public final int craftX, craftY;
    private int activeTab;
    public int activeTab() { return activeTab; }
    /** Server-side tab state (client syncs via Net.LoadoutTab);
     *  unavailable tabs are refused, keeping the previous tab. */
    public void setActiveTab(int tab) {
        if (tab >= 0 && tab < tabAvailable.length && tabAvailable[tab]) activeTab = tab;
    }

    private final Player player;
    private final net.minecraft.world.SimpleContainer syncBox =
        new net.minecraft.world.SimpleContainer(SECTION_COUNT);
    private final net.minecraft.world.SimpleContainer equipBox =
        new net.minecraft.world.SimpleContainer(2);
    private final net.minecraft.world.SimpleContainer mailBox =
        new net.minecraft.world.SimpleContainer(MAIL_SLOTS);
    private final String[] baselines = new String[SECTION_COUNT];
    private final int[] baselineHashes = new int[SECTION_COUNT];
    private final int[] equipHashes = new int[2];
    private int mailHash = Integer.MIN_VALUE;
    private int mailTotal;
    private final CraftingContainer craftSlots = new TransientCraftingContainer(this, 3, 3);
    private final ResultContainer resultSlots = new ResultContainer();
    private int dummySlotStart;

    public LoadoutMenu(int id, Inventory inv, FriendlyByteBuf buf) {
        this(id, inv, readDims(buf), buf.isReadable() && buf.readBoolean());
    }
    private static int[][] readDims(FriendlyByteBuf buf) {
        int[][] dims = new int[SECTION_COUNT][2];
        for (int i = 0; i < SECTION_COUNT; i++) {
            dims[i][0] = buf.readVarInt(); dims[i][1] = buf.readVarInt();
        }
        return dims;
    }
    public static void writeDims(FriendlyByteBuf buf, int[][] dims, boolean mail) {
        for (int i = 0; i < SECTION_COUNT; i++) {
            buf.writeVarInt(dims[i][0]); buf.writeVarInt(dims[i][1]);
        }
        buf.writeBoolean(mail);
    }
    /** Reserved section dimensions for a player (0 cols = section absent).
     *  Rig/backpack reserve the largest size variant so in-screen
     *  equip/unequip works without reopening; pouch reserves its config
     *  size whether or not one is currently carried. */
    public static int[][] dimsFor(Player player) {
        int[][] dims = new int[SECTION_COUNT][2];
        if (Loadout.overhaulEnabled()) dims[SECTION_POCKETS] = Loadout.pocketDims();
        boolean equip = true, grid = true;
        try {
            equip = Config.ENABLE_EQUIP.get();
            grid = Config.ENABLE_GRID.get();
        } catch (RuntimeException ignored) {}
        if (equip && grid) {
            dims[SECTION_RIG] = reservedDims(
                new String[]{"chest_rig_small", "chest_rig", "chest_rig_large"},
                new int[][]{{6, 3}, {8, 4}, {9, 5}});
            dims[SECTION_BACKPACK] = reservedDims(
                new String[]{"backpack_small", "backpack", "backpack_large"},
                new int[][]{{7, 5}, {10, 7}, {10, 8}});
        }
        if (grid) {
            int[] pouch = ItemSizeConfig.container("secure_pouch");
            dims[SECTION_POUCH] = pouch == null ? new int[]{4, 3} : pouch;
        }
        if (StashMail.stashEnabled()) dims[SECTION_STASH] = StashMail.stashDims();
        return dims;
    }
    private static int[] reservedDims(String[] kinds, int[][] fallbacks) {
        int cols = 0, rows = 0;
        for (int i = 0; i < kinds.length; i++) {
            int[] s = ItemSizeConfig.container(kinds[i]);
            if (s == null) s = fallbacks[i];
            cols = Math.max(cols, s[0]);
            rows = Math.max(rows, s[1]);
        }
        return new int[]{cols, rows};
    }
    public static ItemStack findPouch(Player player) {
        for (ItemStack s : player.getInventory().items)
            if (s.getItem() instanceof ContainerItem ci && ci.secure) return s;
        ItemStack off = player.getOffhandItem();
        if (off.getItem() instanceof ContainerItem ci && ci.secure) return off;
        return ItemStack.EMPTY;
    }

    public LoadoutMenu(int id, Inventory inv, int[][] dims, boolean mailEnabled) {
        super(TarkovTacz.LOADOUT_MENU.get(), id);
        this.player = inv.player;
        this.mailEnabled = mailEnabled;
        for (int i = 0; i < SECTION_COUNT; i++) {
            // Clamp crafted/huge dims: render loops and layout math must
            // stay bounded even if a server sends nonsense.
            sectionCols[i] = Math.max(0, Math.min(ItemSizeConfig.MAX_CONTAINER_COLS, dims[i][0]));
            sectionRows[i] = Math.max(0, Math.min(ItemSizeConfig.MAX_CONTAINER_ROWS, dims[i][1]));
        }
        // layout, left to right: character column (weapons/quick,
        // armor+offhand+equip), centre tab panel (gear rig/backpack,
        // stash, mail), right column (pockets, pouch, crafting).
        // Uniform rhythm: 12px label above each block, 8px between
        // blocks, 14px between columns, 8px outer padding.
        int gearCols = Math.max(sectionCols[SECTION_RIG], sectionCols[SECTION_BACKPACK]);
        tabAvailable[TAB_GEAR] = gearCols > 0;
        tabAvailable[TAB_STASH] = sectionCols[SECTION_STASH] > 0;
        tabAvailable[TAB_MAIL] = mailEnabled;
        activeTab = defaultTab(tabAvailable[TAB_GEAR], tabAvailable[TAB_STASH],
            tabAvailable[TAB_MAIL]);
        centerX = 8 + 9 * CELL + 14;
        centerW = Math.max(gearCols, Math.max(sectionCols[SECTION_STASH],
            mailEnabled ? MAIL_COLS : 0)) * CELL;
        rightX = centerW > 0 ? centerX + centerW + 14 : centerX;
        rightW = Math.max(5, Math.max(sectionCols[SECTION_POCKETS],
            sectionCols[SECTION_POUCH])) * CELL;
        int gearH = 0;
        sectionX[SECTION_RIG] = centerX;
        sectionY[SECTION_RIG] = panelY + 12;
        if (sectionRows[SECTION_RIG] > 0) gearH += 12 + sectionRows[SECTION_RIG] * CELL;
        sectionX[SECTION_BACKPACK] = centerX;
        sectionY[SECTION_BACKPACK] = panelY + gearH + (gearH > 0 ? 8 : 0) + 12;
        if (sectionRows[SECTION_BACKPACK] > 0)
            gearH += (gearH > 0 ? 8 : 0) + 12 + sectionRows[SECTION_BACKPACK] * CELL;
        sectionX[SECTION_STASH] = centerX;
        sectionY[SECTION_STASH] = panelY + 12;
        int stashH = sectionRows[SECTION_STASH] > 0
            ? 12 + sectionRows[SECTION_STASH] * CELL : 0;
        mailX = centerX; mailY = panelY + 12;
        int mailH = mailEnabled ? 12 + MAIL_ROWS * CELL : 0;
        int rightY = 30;
        sectionX[SECTION_POCKETS] = rightX; sectionY[SECTION_POCKETS] = rightY;
        if (sectionRows[SECTION_POCKETS] > 0)
            rightY += sectionRows[SECTION_POCKETS] * CELL + 20;
        sectionX[SECTION_POUCH] = rightX; sectionY[SECTION_POUCH] = rightY;
        if (sectionRows[SECTION_POUCH] > 0)
            rightY += sectionRows[SECTION_POUCH] * CELL + 20;
        craftX = rightX; craftY = rightY;
        imageWidth = rightX + rightW + 8;
        imageHeight = Math.max(armorY + CELL,
            Math.max(panelY + Math.max(gearH, Math.max(stashH, mailH)),
                craftY + 3 * CELL)) + 8;
        equipX[0] = armorX + 7 * CELL;
        equipX[1] = armorX + 8 * CELL;

        // hotbar: weapon slots 0-2, quick slots 3-8
        for (int c = 0; c < 9; c++) addSlot(new HotbarSlot(inv, c, hotbarX + c * CELL, hotbarY));
        // armor (head..feet) + offhand (guns banned there by default)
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
        addSlot(new Slot(inv, 40, armorX + 5 * CELL, armorY) {
            @Override public boolean mayPlace(ItemStack s) { return Loadout.fitsOffhand(s); }
        });
        // crafting 3x3 (workbench grade) + result; the right column is
        // at least 5 cells wide so grid + result fit side by side
        for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++)
            addSlot(new Slot(craftSlots, c + r * 3, craftX + c * CELL, craftY + r * CELL));
        addSlot(new ResultSlot(player, craftSlots, resultSlots, 0, craftX + 4 * CELL, craftY + CELL));
        // No overflow slots: main inventory 9-35 is internal staging
        // only and is never shown. Display-only dummies (section sync
        // and mail offscreen -- the mail panel is tab-rendered by the
        // screen so hidden-tab items cannot show through; equip
        // visible but never vanilla-clickable: clicks are packets)
        dummySlotStart = slots.size();
        for (int i = 0; i < SECTION_COUNT; i++) {
            addSlot(new Slot(syncBox, i, -1000, -1000) {
                @Override public boolean mayPickup(Player p) { return false; }
                @Override public boolean mayPlace(ItemStack s) { return false; }
            });
        }
        for (int i = 0; i < 2; i++) {
            addSlot(new Slot(equipBox, i, equipX[i], armorY) {
                @Override public boolean mayPickup(Player p) { return false; }
                @Override public boolean mayPlace(ItemStack s) { return false; }
            });
        }
        if (mailEnabled) {
            for (int i = 0; i < MAIL_SLOTS; i++) {
                addSlot(new Slot(mailBox, i, -1000, -1000) {
                    @Override public boolean mayPickup(Player p) { return false; }
                    @Override public boolean mayPlace(ItemStack s) { return false; }
                });
            }
        }
        addDataSlot(new DataSlot() {
            @Override public int get() { return mailTotal; }
            @Override public void set(int v) { mailTotal = v; }
        });
        if (!player.level().isClientSide) {
            for (int i = 0; i < SECTION_COUNT; i++) refreshSection(i);
            refreshEquipDummies(true);
            refreshMailDummy(true);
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
            case SECTION_STASH -> StashMail.stashStack(player);
            default -> ItemStack.EMPTY;
        };
    }
    public static Nesting.GridKind sectionKind(int section) {
        return switch (section) {
            case SECTION_POCKETS -> Nesting.GridKind.POCKETS;
            case SECTION_RIG -> Nesting.GridKind.RIG;
            case SECTION_BACKPACK -> Nesting.GridKind.BACKPACK;
            case SECTION_POUCH -> Nesting.GridKind.POUCH;
            case SECTION_STASH -> Nesting.GridKind.STASH;
            default -> Nesting.GridKind.OTHER;
        };
    }
    private static String snapshotOf(ItemStack s) {
        return s == null || s.isEmpty() ? "" : s.save(new net.minecraft.nbt.CompoundTag()).toString();
    }
    private static int hashOf(ItemStack s) {
        return s == null || s.isEmpty() ? 0 : s.save(new net.minecraft.nbt.CompoundTag()).hashCode();
    }
    /** Reload a section dummy from its source and reset its baseline. */
    private void refreshSection(int section) {
        ItemStack source = sectionSource(section);
        syncBox.setItem(section, source.isEmpty() ? ItemStack.EMPTY : source.copy());
        baselines[section] = snapshotOf(source);
        baselineHashes[section] = hashOf(source);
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
            case SECTION_STASH -> { StashMail.setStashStack(player, dummy); yield true; }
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
            baselineHashes[section] = hashOf(sectionSource(section));
            player.getInventory().setChanged();
            if (player instanceof net.minecraft.server.level.ServerPlayer sp)
                com.nekoyukke.tarkovtacz.Events.syncStatus(sp);
        }
        return ok;
    }
    public ItemStack sectionStack(int section) { return syncBox.getItem(section); }
    public boolean sectionPresent(int section) {
        if (sectionCols[section] <= 0 || sectionRows[section] <= 0) return false;
        return section == SECTION_POCKETS || section == SECTION_STASH
            || !syncBox.getItem(section).isEmpty();
    }
    /** Usable dimensions: reserved area may exceed the worn/carried
     *  container (smaller variant equipped); clicks judge by these. */
    public int[] actualDims(int section) {
        if (section == SECTION_POCKETS || section == SECTION_STASH)
            return new int[]{sectionCols[section], sectionRows[section]};
        ItemStack container = syncBox.getItem(section);
        if (container.getItem() instanceof ContainerItem ci)
            return new int[]{Math.min(ci.cols(), sectionCols[section]),
                             Math.min(ci.rows(), sectionRows[section])};
        return new int[]{0, 0};
    }
    public ItemStack equipStack(int ordinal) { return equipBox.getItem(ordinal); }
    public ItemStack mailStack(int index) {
        return index >= 0 && index < MAIL_SLOTS ? mailBox.getItem(index) : ItemStack.EMPTY;
    }
    public int mailTotal() { return mailTotal; }

    private void refreshEquipDummies(boolean force) {
        for (int i = 0; i < 2; i++) {
            ItemStack worn = PlayerData.get(player, PlayerData.EquipSlot.values()[i]);
            int h = hashOf(worn);
            if (force || h != equipHashes[i]) {
                equipHashes[i] = h;
                equipBox.setItem(i, worn.isEmpty() ? ItemStack.EMPTY : worn.copy());
            }
        }
    }
    private void refreshMailDummy(boolean force) {
        if (!mailEnabled) return;
        List<StashMail.MailEntry> entries = StashMail.mailEntries(player);
        // Cheap change check (this runs every tick): arrivals/removals
        // change the size; claims refresh forcibly. Hashing every entry
        // would stringify up to 10000 stacks per tick.
        int h = entries.size();
        if (!entries.isEmpty()) {
            StashMail.MailEntry first = entries.get(0);
            h = h * 31 + (first.isRaw() ? first.raw.hashCode() : hashOf(first.stack));
            h = h * 31 + (int) (first.timeMs ^ (first.timeMs >>> 32));
        }
        if (!force && h == mailHash) return;
        mailHash = h;
        mailTotal = entries.size();
        long nowMs = System.currentTimeMillis();
        int expiryDays = 0;
        try { expiryDays = Config.MAIL_EXPIRY_DAYS.get(); } catch (RuntimeException ignored) {}
        for (int i = 0; i < MAIL_SLOTS; i++) {
            if (i >= entries.size()) { mailBox.setItem(i, ItemStack.EMPTY); continue; }
            StashMail.MailEntry e = entries.get(i);
            if (e.isRaw()) {
                // Unknown item: barrier placeholder, entry kept verbatim.
                ItemStack dummy = new ItemStack(net.minecraft.world.item.Items.BARRIER);
                dummy.getOrCreateTag().putBoolean("tarkovtacz_mail_raw", true);
                mailBox.setItem(i, dummy);
            } else {
                ItemStack copy = e.stack.copy();
                if (StashMail.mailExpired(e.timeMs, nowMs, expiryDays))
                    copy.getOrCreateTag().putBoolean("tarkovtacz_mail_expired", true);
                mailBox.setItem(i, copy);
            }
        }
    }
    @Override public void broadcastChanges() {
        if (!player.level().isClientSide) {
            // Live-refresh diverged sections (equip swap, pouch picked
            // up, overflow landing in the stash, reload extracting a
            // magazine): the dummy then matches the source again, and
            // the click-time string guard remains the authority.
            for (int i = 0; i < SECTION_COUNT; i++)
                if (hashOf(sectionSource(i)) != baselineHashes[i]) refreshSection(i);
            refreshEquipDummies(false);
            refreshMailDummy(false);
        }
        super.broadcastChanges();
    }

    @Override public boolean stillValid(Player p) {
        return p.isAlive() && Loadout.loadoutUiEnabled();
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

    // ---------- clicks ----------
    public void handleSectionClick(int section, int cellX, int cellY, boolean rotated, boolean shift, int button) {
        if (player.level().isClientSide) return;
        if (!player.isAlive() || player.isSpectator()) return;
        if (section == SECTION_MAIL) {
            if (button == 0 && activeTab == TAB_MAIL) handleMailClick(cellX);
            return;
        }
        if (section == SECTION_EQUIP) { if (button == 0) handleEquipClick(cellX, shift); return; }
        if (section < 0 || section >= SECTION_COUNT) return;
        if (!sectionVisibleInTab(section, activeTab)) return; // hidden tab panel
        if (!sectionInSync(section)) { refreshSection(section); return; } // changed underneath: abort + resync
        ItemStack container = syncBox.getItem(section);
        if (section != SECTION_POCKETS && section != SECTION_STASH && container.isEmpty()) {
            refreshSection(section);
            return;
        }
        int[] dims = actualDims(section);
        int cols = dims[0], rows = dims[1];
        if (cols <= 0 || rows <= 0 || cellX < 0 || cellY < 0 || cellX >= cols || cellY >= rows) return;
        // Persist sanitize ejections immediately: acting (or no-oping)
        // on an unpersisted dummy re-ejected the same items on every
        // open/click, duplicating them. Stash ejections skip the stash.
        if (GridStore.sanitize(container, cols, rows,
                s -> com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, s, section == SECTION_STASH))
                && !persistSection(section)) return;
        List<GridStore.Placement> placements = GridStore.load(container);
        List<GridMath.Rect> rects = GridStore.rects(placements);
        int hit = -1;
        for (int i = 0; i < rects.size(); i++) if (rects.get(i).contains(cellX, cellY)) { hit = i; break; }
        if (hit >= 0 && placements.get(hit).isRaw()) return;
        ItemStack carried = getCarried();
        if (button == 1) {
            // Right-click split only (v1.7.0): half take / one place.
            if (carried.isEmpty() && hit >= 0) {
                ItemStack target = placements.get(hit).stack;
                int take = GridMath.splitHalf(target.getCount());
                if (take <= 0) return;
                ItemStack taken = target.copy(); taken.setCount(take);
                target.shrink(take);
                if (target.isEmpty()) placements.remove(hit);
                setCarried(taken);
                GridStore.save(container, placements);
                persistSection(section);
            } else if (!carried.isEmpty() && hit >= 0
                    && ItemStack.isSameItemSameTags(placements.get(hit).stack, carried)) {
                ItemStack target = placements.get(hit).stack;
                int add = GridMath.placeOneAmount(carried.getCount(), target.getCount(),
                    target.getMaxStackSize());
                if (add > 0) {
                    target.grow(add); carried.shrink(add);
                    if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                    GridStore.save(container, placements);
                    persistSection(section);
                }
            } else if (!carried.isEmpty() && hit < 0) {
                if (!Nesting.canPlaceInGrid(sectionKind(section), carried, Nesting.siccEnabled())) return;
                int[] size = ItemSizes.sizeOf(carried);
                GridMath.Rect cand = GridMath.rect(cellX, cellY, size[0], size[1], rotated);
                if (GridMath.canPlace(cols, rows, rects, cand, -1)) {
                    ItemStack placed = carried.copy(); placed.setCount(1);
                    placements.add(new GridStore.Placement(placed, cellX, cellY, rotated));
                    carried.shrink(1);
                    if (carried.isEmpty()) setCarried(ItemStack.EMPTY);
                    GridStore.save(container, placements);
                    persistSection(section);
                }
            }
            return;
        }
        if (shift) {
            if (hit >= 0) {
                ItemStack moving = placements.get(hit).stack;
                int before = moving.getCount();
                shiftOut(section, moving, -1, true);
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
            // Nesting rules: SICC case into the pouch, containers into
            // the stash, shulker/bundle never into pouch/case.
            if (!Nesting.canPlaceInGrid(sectionKind(section), carried, Nesting.siccEnabled())) return;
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
    /** Mail entry click: file it into grids (pockets/rig/backpack/
     *  pouch/stash), then weapon/quick slots (the shift-click order
     *  minus the mail fallback); whatever does not fit stays in the
     *  mail. Raw (unknown-item) entries stay. */
    private void handleMailClick(int index) {
        if (!mailEnabled || index < 0 || index >= MAIL_SLOTS) return;
        List<StashMail.MailEntry> entries = StashMail.mailEntries(player);
        if (index >= entries.size()) { refreshMailDummy(true); return; }
        StashMail.MailEntry entry = entries.get(index);
        if (entry.isRaw() || entry.stack.isEmpty()) return;
        ItemStack moving = entry.stack.copy();
        int before = moving.getCount();
        shiftOut(-1, moving, -1, false); // leftover stays in the mail
        if (moving.getCount() == before) {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp)
                sp.displayClientMessage(net.minecraft.network.chat.Component
                    .translatable("msg.tarkovtacz.mail_no_space"), true);
            return;
        }
        if (moving.isEmpty()) entries.remove(index);
        else entry.stack = moving;
        StashMail.saveMail(player, entries);
        refreshMailDummy(true);
        player.getInventory().setChanged();
    }
    /** Equip-slot click: empty cursor unequips to the cursor (Shift:
     *  to inventory/stash/mail), a fitting carried rig/backpack swaps
     *  with the worn one. Full inventory cannot lose anything: the
     *  swap is cursor-to-slot, and overflow returns go to stash/mail. */
    private void handleEquipClick(int ordinal, boolean shift) {
        if (ordinal < 0 || ordinal > 1) return;
        PlayerData.EquipSlot slot = PlayerData.EquipSlot.values()[ordinal];
        int section = ordinal == 0 ? SECTION_RIG : SECTION_BACKPACK;
        if (!sectionInSync(section)) { refreshSection(section); return; }
        ItemStack worn = PlayerData.get(player, slot);
        ItemStack carried = getCarried();
        if (carried.isEmpty()) {
            if (worn.isEmpty()) return;
            ItemStack taken = PlayerData.clear(player, slot);
            if (shift) com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, taken);
            else setCarried(taken);
        } else if (PlayerData.slotOf(carried) == slot) {
            boolean equip = true;
            try { equip = Config.ENABLE_EQUIP.get(); } catch (RuntimeException ignored) {}
            if (!equip) return; // unequip only while equip is disabled
            if (carried.getCount() > 1) { // corrupt count: wear one, rest stays on cursor
                ItemStack wear = carried.copy(); wear.setCount(1);
                ItemStack excess = carried.copy(); excess.setCount(carried.getCount() - 1);
                ItemStack prev = PlayerData.swap(player, slot, wear);
                if (prev == null) return;
                setCarried(excess);
                if (!prev.isEmpty()) com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, prev);
            } else {
                ItemStack prev = PlayerData.swap(player, slot, carried);
                if (prev == null) return;
                setCarried(prev);
            }
        } else return;
        refreshSection(section);
        refreshEquipDummies(true);
        player.getInventory().setChanged();
        if (player instanceof net.minecraft.server.level.ServerPlayer sp)
            com.nekoyukke.tarkovtacz.Events.syncStatus(sp);
    }
    /** Shift-click destination order (v1.7.0, Loadout.shiftDestinationOrder):
     *  grid sections first (pockets -> rig -> backpack -> pouch ->
     *  stash, skipping the source section), then the fitting hotbar
     *  slot (weapon slot for a gun, quick slot for the rest), then
     *  mail (unless mailFallback is false: mail claims stay in the
     *  mail). Hotbar-internal moves are last, so
     *  shift-clicking a hotbar/overflow stack files it into a grid
     *  instead of shuffling it along the hotbar. Containers keep their
     *  special order (SICC to pouch, rig/backpack to equip slot).
     *  Mutates moving's count down by whatever was placed. */
    private void shiftOut(int fromSection, ItemStack moving, int excludeInvSlot,
                          boolean mailFallback) {
        if (moving.isEmpty()) return;
        if (moving.getItem() instanceof ContainerItem) {
            shiftOutContainer(fromSection, moving, excludeInvSlot, mailFallback);
            return;
        }
        // Destination order is the shared constant (Loadout.
        // shiftDestinationOrder), not a hand-copied sequence: changing
        // the order there changes shift-click, and the unit test that
        // pins the order pins this behaviour too.
        for (Loadout.ShiftDest dest : Loadout.shiftDestinationOrder()) {
            if (moving.isEmpty()) return;
            switch (dest) {
                case POCKETS, RIG, BACKPACK, POUCH, STASH -> {
                    int section = switch (dest) {
                        case POCKETS -> SECTION_POCKETS;
                        case RIG -> SECTION_RIG;
                        case BACKPACK -> SECTION_BACKPACK;
                        case POUCH -> SECTION_POUCH;
                        default -> SECTION_STASH;
                    };
                    if (section != fromSection
                            && Nesting.canPlaceInGrid(sectionKind(section), moving,
                                Nesting.siccEnabled()))
                        insertIntoSection(section, moving);
                }
                case HOTBAR -> shiftToHotbar(moving, excludeInvSlot);
                case MAIL -> {
                    if (mailFallback)
                        // Last resort: mail (stash was already tried as a
                        // section; skip it again when shifting out of the
                        // stash itself).
                        com.nekoyukke.tarkovtacz.Events.fileToStashMail(player, moving,
                            fromSection == SECTION_STASH);
                }
            }
        }
    }
    /** Weapon slot for a gun, quick slot for the rest; never the source
     *  slot (merging into itself was the v1.6.0 self-merge loss). */
    private void shiftToHotbar(ItemStack moving, int excludeInvSlot) {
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
            if (moving.isEmpty()) player.getInventory().setChanged();
        }
    }
    private void shiftOutContainer(int fromSection, ItemStack moving, int excludeInvSlot,
                                   boolean mailFallback) {
        // SICC case belongs in the pouch.
        if (Nesting.isSicc(moving) && fromSection != SECTION_POUCH)
            insertIntoSection(SECTION_POUCH, moving);
        if (moving.isEmpty()) return;
        // Rig/backpack onto an empty equip slot.
        PlayerData.EquipSlot equipSlot = PlayerData.slotOf(moving);
        boolean equip = true;
        try { equip = Config.ENABLE_EQUIP.get(); } catch (RuntimeException ignored) {}
        if (equip && equipSlot != null && moving.getCount() == 1
                && !PlayerData.has(player, equipSlot)) {
            int section = equipSlot == PlayerData.EquipSlot.RIG ? SECTION_RIG : SECTION_BACKPACK;
            if (sectionInSync(section) && PlayerData.set(player, equipSlot, moving)) {
                moving.setCount(0);
                refreshSection(section);
                refreshEquipDummies(true);
                player.getInventory().setChanged();
                if (player instanceof net.minecraft.server.level.ServerPlayer sp)
                    com.nekoyukke.tarkovtacz.Events.syncStatus(sp);
                return;
            }
        }
        // Hotbar slots it fits, never the source slot (main inventory
        // is staging only and never a shift-click destination).
        Loadout.addToHotbar(player, moving, excludeInvSlot);
        if (moving.isEmpty()) return;
        // Stash storage, then mail as the last resort.
        if (fromSection != SECTION_STASH) insertIntoSection(SECTION_STASH, moving);
        if (!moving.isEmpty() && mailFallback)
            com.nekoyukke.tarkovtacz.Events.fileToStashMail(player, moving,
                fromSection == SECTION_STASH);
    }
    /** Insert into one section dummy and persist; moving shrinks by
     *  whatever landed. Divergence aborts that section only. */
    private void insertIntoSection(int section, ItemStack moving) {
        if (moving.isEmpty()) return;
        int[] dims = actualDims(section);
        if (dims[0] <= 0 || dims[1] <= 0) return;
        if (!sectionInSync(section)) { refreshSection(section); return; }
        ItemStack container = syncBox.getItem(section);
        if (section != SECTION_POCKETS && section != SECTION_STASH && container.isEmpty()) return;
        if (GridStore.sanitize(container, dims[0], dims[1],
                s -> com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, s, section == SECTION_STASH))
                && !persistSection(section)) return;
        int before = moving.getCount();
        int leftover = GridStore.insert(container, dims[0], dims[1], moving,
            sectionKind(section), Nesting.siccEnabled());
        if (leftover < before) {
            if (persistSection(section)) moving.setCount(leftover);
            else moving.setCount(before); // insert discarded with dummy: nothing moved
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
        // armor / hotbar / crafting -> grids first (containers: equip /
        // pouch / stash). The crafting result slot is excluded: its
        // ingredients are consumed by onTake, which only the vanilla
        // move path below triggers correctly.
        if (!(slot instanceof ResultSlot)) {
            ItemStack moving = stack.copy();
            shiftOut(-1, moving, invSlotOf(index), true);
            int moved = stack.getCount() - moving.getCount();
            if (moved > 0) {
                if (moving.isEmpty()) slot.set(ItemStack.EMPTY);
                else stack.setCount(moving.getCount());
                slot.setChanged();
                return original;
            }
        }
        // Crafting result: all-or-nothing take (a partial take
        // followed by onTake consumed ingredients for the full craft
        // and slotsChanged overwrote the remainder). Hotbar first,
        // then main-inventory staging, which sorting files away.
        if (slot instanceof ResultSlot) {
            if (Loadout.inventoryCapacityFor(p, stack) < stack.getCount())
                return ItemStack.EMPTY;
            Loadout.addToInventory(p, stack);
            if (!stack.isEmpty()) return ItemStack.EMPTY; // cannot happen after capacity check
            slot.onTake(p, stack);
        } else return ItemStack.EMPTY; // shiftOut found nowhere: stay put
        if (stack.isEmpty()) slot.set(ItemStack.EMPTY); else slot.setChanged();
        return original;
    }
    /** Vanilla inventory slot behind a menu index, or -1 (armor,
     *  offhand, crafting/result; main inventory has no menu slots). */
    private int invSlotOf(int menuIndex) {
        return menuIndex >= 0 && menuIndex < 9 ? menuIndex : -1;
    }
    /** Crafting-grid contents (weight accounting while the menu is open). */
    public List<ItemStack> craftStacks() {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < craftSlots.getContainerSize(); i++) out.add(craftSlots.getItem(i));
        return out;
    }
    @Override public void clicked(int slotId, int button, ClickType type, Player p) {
        if (slotId >= dummySlotStart) return; // sync/equip/mail dummies are packet-only
        // Number-key SWAP: vanilla does not consult mayPlace for either
        // side, so validate both resulting placements ourselves.
        if (type == ClickType.SWAP && !p.level().isClientSide
                && slotId >= 0 && slotId < slots.size() && (button >= 0 && button <= 8 || button == 40)) {
            Slot slot = slots.get(slotId);
            if (button == 40) {
                // F-key: result must never swap into offhand (no onTake =
                // free craft); guns never swap into the offhand either.
                if (slot instanceof ResultSlot) return;
                if (!Loadout.fitsOffhand(slot.getItem())) return;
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
