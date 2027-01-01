package com.nekoyukke.tarkovtacz.player;

import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.item.ContainerItem;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Worn containers (chest rig / backpack) stored as serialized ItemStacks in
 * the player's Forge persistent data, under one compound:
 *   tarkovtacz_equip = { rig: <stack NBT>, backpack: <stack NBT> }
 *
 * Copy-in / copy-out contract: {@link #get} deserializes a fresh stack and
 * {@link #set} serializes immediately, so mutating a stack returned by get()
 * (e.g. GridStore.save into it) does NOTHING until it is written back with
 * set(). Every consumer that mutates an equipped container must write back.
 * MagSearch does this internally; GridMenu integration must do it after each
 * grid mutation (see integration notes in the v1.4.0 report).
 *
 * Server-side only: persistent data is not synced, so on the client get()
 * returns EMPTY. Client UI (grid screen, HUD, weight) needs its own sync
 * packet carrying the equipped stacks.
 *
 * The secure pouch is deliberately not equippable: it stays an inventory item
 * kept on death by the existing stash logic in Events.
 */
public final class PlayerData {
    private PlayerData() {}

    public enum EquipSlot {
        RIG("rig", "chest_rig"),
        BACKPACK("backpack", "backpack");
        /** Key inside the tarkovtacz_equip compound. */
        public final String key;
        /** Registry path of the container item that fits this slot. */
        public final String itemPath;
        EquipSlot(String key, String itemPath) { this.key = key; this.itemPath = itemPath; }
    }

    private static final String ROOT = "tarkovtacz_equip";

    // Entity#getPersistentData is a Forge-added method absent from plain Mojang
    // mappings; reflective access compiles and runs in both environments
    // (same approach as Events.persistentData).
    private static volatile java.lang.reflect.Method persistentDataMethod;
    public static CompoundTag persistentData(Player p) {
        try {
            java.lang.reflect.Method m = persistentDataMethod;
            if (m == null) {
                m = p.getClass().getMethod("getPersistentData");
                persistentDataMethod = m;
            }
            return (CompoundTag) m.invoke(p);
        } catch (Exception ex) { throw new IllegalStateException("getPersistentData unavailable", ex); }
    }

    private static CompoundTag root(Player p, boolean create) {
        CompoundTag data = persistentData(p);
        if (data.contains(ROOT, CompoundTag.TAG_COMPOUND)) return data.getCompound(ROOT);
        if (!create) return null;
        CompoundTag root = new CompoundTag();
        data.put(ROOT, root); // also replaces a corrupt non-compound value
        return root;
    }

    // ---------- kind detection ----------

    /** Which equip slot this stack fits, or null (secure pouch included). */
    public static EquipSlot slotOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        if (!(stack.getItem() instanceof ContainerItem ci) || ci.secure) return null;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null || !TarkovTacz.MODID.equals(id.getNamespace())) return null;
        // Size variants share their kind's slot (chest_rig_small/large -> RIG).
        for (EquipSlot slot : EquipSlot.values())
            if (slot.key.equals(ci.equipKind)) return slot;
        return null;
    }
    public static boolean isEquippable(ItemStack stack) { return slotOf(stack) != null; }
    public static boolean canEquipIn(EquipSlot slot, ItemStack stack) {
        return stack == null || stack.isEmpty() || slotOf(stack) == slot;
    }

    // ---------- get / set / swap ----------

    /**
     * Fresh deserialized copy of the worn stack, or EMPTY. Mutations are lost
     * unless written back with {@link #set}. A stored stack of the wrong kind
     * (hand-edited NBT) is returned as-is rather than silently deleted, so it
     * can still drop on death; kind-checking consumers use {@link #slotOf}.
     */
    public static ItemStack get(Player player, EquipSlot slot) {
        CompoundTag root = root(player, false);
        if (root == null || !root.contains(slot.key, CompoundTag.TAG_COMPOUND)) return ItemStack.EMPTY;
        // copy(): ItemStack.of keeps a reference to the nested "tag" compound,
        // so without it mutating the result would alias the stored NBT.
        return ItemStack.of(root.getCompound(slot.key).copy());
    }
    public static boolean has(Player player, EquipSlot slot) { return !get(player, slot).isEmpty(); }

    /** Copy of the raw stored stack tag (read-only use: weight scans etc.), or null. */
    public static CompoundTag peekStoredTag(Player player, EquipSlot slot) {
        CompoundTag root = root(player, false);
        if (root == null || !root.contains(slot.key, CompoundTag.TAG_COMPOUND)) return null;
        return root.getCompound(slot.key).copy();
    }

    /**
     * Store a copy of stack in the slot (EMPTY clears it). Returns false and
     * changes nothing if the stack does not belong in this slot.
     */
    public static boolean set(Player player, EquipSlot slot, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            CompoundTag root = root(player, false);
            if (root != null) root.remove(slot.key);
            return true;
        }
        if (slotOf(stack) != slot) return false;
        // A worn container is exactly one item; corrupt count>1 stacks are
        // normalized to 1 here (callers that hold the excess, e.g.
        // swapWithHand, hand it back separately so nothing vanishes).
        ItemStack one = stack.copy(); one.setCount(1);
        root(player, true).put(slot.key, one.save(new CompoundTag()));
        return true;
    }

    /** Remove and return the worn stack (EMPTY if none). */
    public static ItemStack clear(Player player, EquipSlot slot) {
        ItemStack prev = get(player, slot);
        CompoundTag root = root(player, false);
        if (root != null) root.remove(slot.key);
        return prev;
    }

    /**
     * Put incoming in the slot and return what was worn before (EMPTY if
     * nothing). Returns null and changes nothing if incoming is a non-empty
     * stack that does not fit this slot. Incoming EMPTY = unequip.
     */
    public static ItemStack swap(Player player, EquipSlot slot, ItemStack incoming) {
        if (!canEquipIn(slot, incoming)) return null;
        ItemStack prev = get(player, slot);
        set(player, slot, incoming == null ? ItemStack.EMPTY : incoming);
        return prev;
    }

    /**
     * Equip gesture: the hand holds a rig/backpack, swap it with the worn one
     * (previous worn stack lands in the hand). Returns false if the hand stack
     * is not equippable. Caller checks Config.ENABLE_EQUIP and side.
     */
    public static boolean swapWithHand(Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        EquipSlot slot = slotOf(held);
        if (slot == null) return false;
        // Corrupt count>1: wear one, the remainder stays in hand and the
        // previously worn container goes to inventory/drop, never vanishes.
        ItemStack excess = ItemStack.EMPTY;
        ItemStack wear = held;
        if (held.getCount() > 1) {
            wear = held.copy(); wear.setCount(1);
            excess = held.copy(); excess.setCount(held.getCount() - 1);
        }
        ItemStack prev = swap(player, slot, wear);
        if (prev == null) return false; // cannot happen: slotOf matched
        if (!excess.isEmpty()) {
            player.setItemInHand(hand, excess);
            if (!prev.isEmpty() && !player.getInventory().add(prev)) player.drop(prev, false);
        } else {
            player.setItemInHand(hand, prev);
        }
        player.getInventory().setChanged();
        return true;
    }

    /** Unequip into an empty hand. Returns false if hand is occupied or slot empty. */
    public static boolean unequipToHand(Player player, InteractionHand hand, EquipSlot slot) {
        if (!player.getItemInHand(hand).isEmpty() || !has(player, slot)) return false;
        player.setItemInHand(hand, clear(player, slot));
        player.getInventory().setChanged();
        return true;
    }

    /** Both worn stacks (copies, rig first, empties skipped). For weight/menu scans. */
    public static List<ItemStack> equippedStacks(Player player) {
        List<ItemStack> out = new ArrayList<>(2);
        for (EquipSlot slot : EquipSlot.values()) {
            ItemStack s = get(player, slot);
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    // ---------- GridMenu integration helpers ----------

    /** Equip slot whose worn container carries this menu UUID, or null. */
    public static EquipSlot findSlotByUuid(Player player, UUID uuid) {
        if (uuid == null) return null;
        for (EquipSlot slot : EquipSlot.values()) {
            ItemStack s = get(player, slot);
            if (s.getItem() instanceof ContainerItem && s.hasTag()
                    && s.getTag().hasUUID("tarkovtacz_uuid")
                    && uuid.equals(s.getTag().getUUID("tarkovtacz_uuid"))) return slot;
        }
        return null;
    }

    /**
     * Prepare to open the worn container's grid: reissue its menu UUID (same
     * anti-duplicate measure as ContainerItem.use), write it back, and return
     * the UUID to open GridMenu with. Null if nothing valid is worn there.
     */
    public static UUID prepareOpen(Player player, EquipSlot slot) {
        ItemStack s = get(player, slot);
        if (slotOf(s) != slot) return null;
        UUID uuid = UUID.randomUUID();
        s.getOrCreateTag().putUUID("tarkovtacz_uuid", uuid);
        return set(player, slot, s) ? uuid : null;
    }

    // ---------- death / clone ----------

    /**
     * Remove both worn containers and return them for dropping. Idempotent:
     * a second call returns an empty list, so wiring both LivingDeathEvent
     * and LivingDropsEvent cannot double-drop.
     *
     * Recommended wiring: LivingDropsEvent only, adding each returned stack
     * to e.getDrops() as an ItemEntity. That event does not fire under
     * keepInventory, which is exactly the desired behavior. If some other
     * path suppresses the drops event, {@link #handleClone} returns the
     * leftovers instead of losing them.
     */
    public static List<ItemStack> extractAllForDeath(Player player) {
        List<ItemStack> out = new ArrayList<>(2);
        for (EquipSlot slot : EquipSlot.values()) {
            ItemStack s = clear(player, slot);
            if (s.isEmpty()) continue;
            if (s.getCount() > 1) { // corrupt count: split, drop every copy
                ItemStack excess = s.copy(); excess.setCount(s.getCount() - 1);
                s.setCount(1);
                out.add(s); out.add(excess);
            } else out.add(s);
        }
        return out;
    }

    /**
     * PlayerEvent.Clone migration. Returns stacks the caller must drop/give
     * (normally empty).
     *
     * - Not death (End return): worn containers move to the clone.
     * - Death + keepInventory: worn containers move to the clone.
     * - Death without keepInventory: the clone gets nothing (the drops-event
     *   extraction already dropped them); if the original still holds them
     *   because extraction was missed/suppressed, they are returned here so
     *   the caller can drop them at the respawn point — never lost, never
     *   duplicated.
     *
     * The clone's stored equip is always cleared first, because Forge may
     * already have copied persistent data to the clone (same duplication
     * guard as the secure-pouch stash in Events.onClone).
     */
    public static List<ItemStack> handleClone(Player original, Player clone,
                                              boolean wasDeath, boolean keepInventory) {
        List<ItemStack> worn = extractAllForDeath(original);
        extractAllForDeath(clone); // discard any Forge-copied equip: original is authoritative
        if (!wasDeath || keepInventory) {
            for (ItemStack s : worn) {
                EquipSlot slot = slotOf(s);
                if (slot != null && !has(clone, slot)) set(clone, slot, s);
                else return leftover(worn, s); // corrupt/duplicate kind: hand back, do not lose
            }
            return List.of();
        }
        return worn;
    }
    private static List<ItemStack> leftover(List<ItemStack> worn, ItemStack from) {
        return new ArrayList<>(worn.subList(worn.indexOf(from), worn.size()));
    }
}
