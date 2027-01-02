package com.nekoyukke.tarkovtacz.player;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.grid.GridStore;
import com.nekoyukke.tarkovtacz.grid.Nesting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Player stash (persistent storage grid) and mail inbox (overflow
 * receiver), both in the player's Forge persistent data:
 *   tarkovtacz_stash = dummy stack carrying GridStore placements
 *                      (same format as pockets)
 *   tarkovtacz_mail  = list of {stack: <stack NBT>, time: <epoch ms>}
 *
 * Loss prevention first:
 * - Disabling stash/mail only hides the UI and stops new deposits;
 *   stored contents stay stored and reappear when re-enabled.
 * - Mail over the soft limit (mailMaxEntries) is kept, never deleted;
 *   expired mail is kept unless mailExpiryDelete is explicitly on.
 *   The only deletion-like bound is a hard safety cap of
 *   {@link #MAX_MAIL_ENTRIES_HARD} entries, beyond which overflow
 *   drops on the ground instead of mailing (documented in config).
 * - Unknown-item mail entries (mod removed) are kept as raw NBT and
 *   written back verbatim, like raw grid placements.
 * - Clone (death / End return) moves both keys from the original to
 *   the clone explicitly, overwriting any Forge-copied copy, so the
 *   contents survive exactly once.
 *
 * Server-side only (persistent data is not synced; the loadout menu
 * mirrors contents through its sync dummy slots).
 */
public final class StashMail {
    private StashMail() {}

    public static final String STASH_KEY = "tarkovtacz_stash";
    public static final String MAIL_KEY = "tarkovtacz_mail";
    public static final int STASH_DEFAULT_COLS = 10, STASH_DEFAULT_ROWS = 8;
    /** Hard safety cap: beyond this, overflow drops instead of mailing. */
    public static final int MAX_MAIL_ENTRIES_HARD = 10_000;
    private static final long DAY_MS = 86_400_000L;

    public static boolean stashEnabled() {
        try { return Config.ENABLE_STASH.get() && Config.ENABLE_GRID.get(); }
        catch (RuntimeException e) { return false; } // config not loaded yet
    }
    public static boolean mailEnabled() {
        try { return Config.ENABLE_MAIL.get(); }
        catch (RuntimeException e) { return false; }
    }

    // ---------- pure logic (unit-testable) ----------

    /** Where an overflow stack goes, in priority order. */
    public enum OverflowDest { STASH, MAIL, DROP }
    public static OverflowDest overflowDestination(boolean stashOn, boolean stashFits,
                                                   boolean mailOn, int mailCount) {
        if (stashOn && stashFits) return OverflowDest.STASH;
        if (mailOn && mailCount < MAX_MAIL_ENTRIES_HARD) return OverflowDest.MAIL;
        return OverflowDest.DROP;
    }
    /** Soft-limit check: over-limit mail is kept, this only drives warnings. */
    public static boolean mailOverSoftLimit(int count, int softMax) {
        return softMax > 0 && count > softMax;
    }
    public static boolean mailExpired(long sentMs, long nowMs, int expiryDays) {
        return expiryDays > 0 && sentMs > 0 && nowMs - sentMs > expiryDays * DAY_MS;
    }
    /** How many of {@code carried} pouches exceed the limit (0 = unlimited). */
    public static int pouchExcess(int carried, int limit) {
        return limit <= 0 ? 0 : Math.max(0, carried - limit);
    }

    // ---------- stash ----------

    public static int[] stashDims() {
        int[] s = com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.container("stash");
        if (s == null) return new int[]{STASH_DEFAULT_COLS, STASH_DEFAULT_ROWS};
        return new int[]{Math.max(1, Math.min(16, s[0])), Math.max(1, Math.min(12, s[1]))};
    }
    /** Fresh dummy stack carrying the stash placements (copy-out). */
    public static ItemStack stashStack(Player player) {
        CompoundTag data = PlayerData.persistentData(player);
        if (data.contains(STASH_KEY, CompoundTag.TAG_COMPOUND)) {
            ItemStack s = ItemStack.of(data.getCompound(STASH_KEY).copy());
            if (!s.isEmpty()) return s;
        }
        return new ItemStack(Items.PAPER);
    }
    /** Persist a stash dummy stack (copy-in). */
    public static void setStashStack(Player player, ItemStack dummy) {
        CompoundTag data = PlayerData.persistentData(player);
        if (dummy == null || GridStore.load(dummy).isEmpty()) {
            data.remove(STASH_KEY);
            return;
        }
        ItemStack one = dummy.copy(); one.setCount(1);
        data.put(STASH_KEY, one.save(new CompoundTag()));
    }
    /**
     * Insert into the stash (containers allowed: it is storage, not a
     * carried grid). Sanitize ejections (config shrink) go to
     * {@code eject} and are persisted before inserting, so they cannot
     * duplicate on the next insert. Returns leftover count; the
     * caller's stack is not mutated.
     */
    public static int insertStash(Player player, ItemStack stack, Consumer<ItemStack> eject) {
        if (stack == null || stack.isEmpty()) return 0;
        int[] dims = stashDims();
        ItemStack dummy = stashStack(player);
        if (GridStore.sanitize(dummy, dims[0], dims[1], eject))
            setStashStack(player, dummy);
        ItemStack moving = stack.copy();
        int leftover = GridStore.insert(dummy, dims[0], dims[1], moving,
            Nesting.GridKind.STASH, Nesting.siccEnabled());
        if (leftover < moving.getCount()) setStashStack(player, dummy);
        return leftover;
    }
    /** Would the whole stack fit in the stash right now? Read-only. */
    public static boolean stashHasRoom(Player player, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return true;
        int[] dims = stashDims();
        ItemStack dummy = stashStack(player);
        // Judge against the repaired layout without mutating stored data.
        var placements = GridStore.load(dummy);
        List<com.nekoyukke.tarkovtacz.grid.GridMath.Rect> repaired = new ArrayList<>();
        for (var r : com.nekoyukke.tarkovtacz.grid.GridMath.repair(dims[0], dims[1],
                GridStore.rects(placements)))
            if (r != null) repaired.add(r);
        int[] size = com.nekoyukke.tarkovtacz.grid.ItemSizes.sizeOf(stack);
        if (com.nekoyukke.tarkovtacz.grid.GridMath.findSpot(
                dims[0], dims[1], repaired, size[0], size[1]) != null) return true;
        int mergeRoom = 0;
        for (var p : placements) {
            if (p.isRaw()) continue;
            if (ItemStack.isSameItemSameTags(p.stack, stack))
                mergeRoom += com.nekoyukke.tarkovtacz.gun.GunState.mergeAmount(
                    stack.getCount(), p.stack.getCount(), p.stack.getMaxStackSize());
        }
        return mergeRoom >= stack.getCount();
    }

    // ---------- mail ----------

    /** One mail entry. raw != null: unknown item, kept verbatim, not claimable. */
    public static final class MailEntry {
        public ItemStack stack;
        public long timeMs;
        public CompoundTag raw;
        public MailEntry(ItemStack stack, long timeMs) { this.stack = stack; this.timeMs = timeMs; }
        public boolean isRaw() { return raw != null; }
    }
    public static List<MailEntry> mailEntries(Player player) {
        List<MailEntry> out = new ArrayList<>();
        CompoundTag data = PlayerData.persistentData(player);
        if (!data.contains(MAIL_KEY, Tag.TAG_LIST)) return out;
        ListTag list = data.getList(MAIL_KEY, Tag.TAG_COMPOUND);
        for (int i = 0; i < Math.min(list.size(), MAX_MAIL_ENTRIES_HARD); i++) {
            CompoundTag c = list.getCompound(i);
            CompoundTag stackTag = c.getCompound("stack");
            ItemStack s = ItemStack.of(stackTag.copy());
            MailEntry entry = new MailEntry(s, c.getLong("time"));
            if (s.isEmpty()) {
                String id = stackTag.getString("id");
                if (id.isEmpty() || "minecraft:air".equals(id)) continue; // junk entry
                entry.raw = c.copy(); // unknown item: preserve verbatim
            }
            out.add(entry);
        }
        // Entries beyond the hard cap (crafted NBT) are preserved as one
        // raw blob entry so a load->save round trip cannot drop them.
        if (list.size() > MAX_MAIL_ENTRIES_HARD) {
            MailEntry blob = new MailEntry(ItemStack.EMPTY, 0);
            blob.raw = new CompoundTag();
            ListTag rest = new ListTag();
            for (int i = MAX_MAIL_ENTRIES_HARD; i < list.size(); i++)
                rest.add(list.getCompound(i).copy());
            blob.raw.put("tarkovtacz_mail_blob", rest);
            out.add(blob);
        }
        return out;
    }
    public static void saveMail(Player player, List<MailEntry> entries) {
        CompoundTag data = PlayerData.persistentData(player);
        ListTag list = new ListTag();
        for (MailEntry entry : entries) {
            if (entry.raw != null && entry.raw.contains("tarkovtacz_mail_blob")) {
                ListTag rest = entry.raw.getList("tarkovtacz_mail_blob", Tag.TAG_COMPOUND);
                for (int i = 0; i < rest.size(); i++) list.add(rest.getCompound(i).copy());
                continue;
            }
            if (entry.isRaw()) { list.add(entry.raw.copy()); continue; }
            if (entry.stack == null || entry.stack.isEmpty()) continue;
            // Split over-max counts: stack NBT count is a byte and would wrap.
            ItemStack rest = entry.stack.copy();
            while (!rest.isEmpty()) {
                int chunk = Math.min(rest.getCount(), Math.max(1, rest.getMaxStackSize()));
                ItemStack part = rest.copy(); part.setCount(chunk);
                rest.shrink(chunk);
                CompoundTag c = new CompoundTag();
                c.put("stack", part.save(new CompoundTag()));
                c.putLong("time", entry.timeMs);
                list.add(c);
            }
        }
        if (list.isEmpty()) data.remove(MAIL_KEY);
        else data.put(MAIL_KEY, list);
    }
    public static int mailCount(Player player) {
        CompoundTag data = PlayerData.persistentData(player);
        return data.contains(MAIL_KEY, Tag.TAG_LIST)
            ? data.getList(MAIL_KEY, Tag.TAG_COMPOUND).size() : 0;
    }
    /**
     * Append a stack to the mail (split into max-stack entries).
     * Returns the new total entry count, or -1 when the hard cap
     * refused it (caller drops instead; documented in config).
     */
    public static int addMail(Player player, ItemStack stack, long nowMs) {
        if (stack == null || stack.isEmpty()) return mailCount(player);
        List<MailEntry> entries = mailEntries(player);
        int maxStack = Math.max(1, stack.getMaxStackSize());
        int chunks = (stack.getCount() + maxStack - 1) / maxStack;
        // Atomic refusal: never mail part of a stack and drop the rest
        // without the caller knowing which part went where.
        if (entries.size() + chunks > MAX_MAIL_ENTRIES_HARD) return -1;
        ItemStack rest = stack.copy();
        while (!rest.isEmpty()) {
            int chunk = Math.min(rest.getCount(), maxStack);
            ItemStack part = rest.copy(); part.setCount(chunk);
            rest.shrink(chunk);
            entries.add(new MailEntry(part, nowMs));
        }
        saveMail(player, entries);
        return entries.size();
    }
    /** Delete expired entries (only when config explicitly allows it).
     *  Returns how many were deleted. Raw entries are never deleted. */
    public static int purgeExpiredMail(Player player, long nowMs, int expiryDays) {
        if (expiryDays <= 0) return 0;
        List<MailEntry> entries = mailEntries(player);
        int before = entries.size();
        entries.removeIf(e -> !e.isRaw() && mailExpired(e.timeMs, nowMs, expiryDays));
        if (entries.size() != before) saveMail(player, entries);
        return before - entries.size();
    }

    // ---------- clone ----------

    /** Move stash + mail from original to clone exactly once (death and
     *  End return alike: storage is not raid loot). Overwrites any
     *  Forge-copied copy on the clone so nothing duplicates. */
    public static void moveToClone(Player original, Player clone) {
        CompoundTag from = PlayerData.persistentData(original);
        CompoundTag to = PlayerData.persistentData(clone);
        for (String key : new String[]{STASH_KEY, MAIL_KEY}) {
            if (from.contains(key)) {
                to.put(key, from.get(key).copy());
                from.remove(key);
            } else {
                to.remove(key);
            }
        }
    }
}
