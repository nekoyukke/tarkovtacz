package com.nekoyukke.tarkovtacz;

import com.nekoyukke.tarkovtacz.grid.ChestGridMenu;
import com.nekoyukke.tarkovtacz.grid.GridMenu;
import com.nekoyukke.tarkovtacz.gun.*;
import com.nekoyukke.tarkovtacz.item.*;
import com.nekoyukke.tarkovtacz.net.Net;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.*;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.pojo.data.gun.*;
import net.minecraft.core.registries.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.*;
import java.util.*;

@Mod(TarkovTacz.MODID)
public class TarkovTacz {
    public static final String MODID = "tarkovtacz";

    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    public static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(ForgeRegistries.MENU_TYPES, MODID);
    public static final DeferredRegister<RecipeSerializer<?>> SERIALIZERS = DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, MODID);
    public static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);

    // Containers S/M/L (v1.6.0): existing chest_rig/backpack are the medium
    // tier, so old saves and worn containers keep working unchanged.
    // Dimensions come from item_sizes.json "containers"; the numbers here
    // are registration fallbacks only.
    public static final RegistryObject<Item> CHEST_RIG_SMALL = ITEMS.register("chest_rig_small", () -> new ContainerItem("chest_rig_small", 6, 3, false));
    public static final RegistryObject<Item> CHEST_RIG = ITEMS.register("chest_rig", () -> new ContainerItem("chest_rig", 8, 4, false));
    public static final RegistryObject<Item> CHEST_RIG_LARGE = ITEMS.register("chest_rig_large", () -> new ContainerItem("chest_rig_large", 9, 5, false));
    public static final RegistryObject<Item> BACKPACK_SMALL = ITEMS.register("backpack_small", () -> new ContainerItem("backpack_small", 7, 5, false));
    public static final RegistryObject<Item> BACKPACK = ITEMS.register("backpack", () -> new ContainerItem("backpack", 10, 7, false));
    public static final RegistryObject<Item> BACKPACK_LARGE = ITEMS.register("backpack_large", () -> new ContainerItem("backpack_large", 10, 8, false));
    public static final RegistryObject<Item> SECURE_POUCH = ITEMS.register("secure_pouch", () -> new ContainerItem("secure_pouch", 4, 3, true));
    public static final RegistryObject<Item> SICC_CASE = ITEMS.register("sicc_case", () -> new ContainerItem("sicc_case", 3, 2, false));
    public static final RegistryObject<Item> MAGAZINE = ITEMS.register("magazine", MagazineItem::new);
    public static final RegistryObject<Item> BLANK_MAGAZINE = ITEMS.register("blank_magazine", BlankMagazineItem::new);
    public static final RegistryObject<Item> CLEANING_KIT = ITEMS.register("cleaning_kit", SimpleItems.CleaningKit::new);
    public static final RegistryObject<Item> BANDAGE = ITEMS.register("bandage", MedicalItems.BandageItem::new);
    public static final RegistryObject<Item> SPLINT = ITEMS.register("splint", MedicalItems.SplintItem::new);
    public static final RegistryObject<Item> PAINKILLER = ITEMS.register("painkiller", MedicalItems.PainkillerItem::new);
    public static final RegistryObject<Item> MEDKIT = ITEMS.register("medkit", MedicalItems.MedkitItem::new);
    public static final RegistryObject<Item> TOURNIQUET = ITEMS.register("tourniquet", MedicalItems.TourniquetItem::new);
    public static final RegistryObject<Item> CMS = ITEMS.register("cms", MedicalItems.CmsItem::new);
    public static final RegistryObject<MenuType<GridMenu>> GRID_MENU = MENUS.register("grid", () -> IForgeMenuType.create(GridMenu::new));
    public static final RegistryObject<MenuType<ChestGridMenu>> CHEST_MENU = MENUS.register("chest_grid", () -> IForgeMenuType.create(ChestGridMenu::new));
    public static final RegistryObject<MenuType<com.nekoyukke.tarkovtacz.grid.LoadoutMenu>> LOADOUT_MENU =
        MENUS.register("loadout", () -> IForgeMenuType.create(com.nekoyukke.tarkovtacz.grid.LoadoutMenu::new));
    public static final RegistryObject<RecipeSerializer<MagUpgradeRecipe>> MAG_UPGRADE_SERIALIZER =
        SERIALIZERS.register("mag_upgrade", MagUpgradeRecipe.Serializer::new);
    public static final RegistryObject<RecipeSerializer<MagCraftRecipe>> MAG_CRAFT_SERIALIZER =
        SERIALIZERS.register("mag_craft", MagCraftRecipe.Serializer::new);
    public static final RegistryObject<CreativeModeTab> TAB = TABS.register("main", () -> CreativeModeTab.builder(CreativeModeTab.Row.TOP, 0)
        .title(Component.translatable("itemGroup.tarkovtacz"))
        .icon(() -> new ItemStack(BACKPACK.get()))
        .displayItems((params, out) -> {
            out.accept(CHEST_RIG_SMALL.get()); out.accept(CHEST_RIG.get()); out.accept(CHEST_RIG_LARGE.get());
            out.accept(BACKPACK_SMALL.get()); out.accept(BACKPACK.get()); out.accept(BACKPACK_LARGE.get());
            out.accept(SECURE_POUCH.get()); out.accept(SICC_CASE.get());
            out.accept(CLEANING_KIT.get()); out.accept(BLANK_MAGAZINE.get());
            out.accept(BANDAGE.get()); out.accept(TOURNIQUET.get()); out.accept(SPLINT.get()); out.accept(PAINKILLER.get()); out.accept(MEDKIT.get()); out.accept(CMS.get());
            for (String fam : List.of("stanag", "ak762", "ak545", "ak556", "sr25", "scarh", "fal", "g3",
                    "mp5", "ump", "vector", "mp7", "mp9", "pp2000", "glock", "m1911", "usp", "deagle",
                    "svd", "vss", "p90", "g36", "aug", "famas", "tavor",
                    "qsz92", "mp443", "fn57", "ucp", "ash12", "vks", "ak50", "qbz95", "sr2", "sv99", "vpo101")) {
                for (int cap : new int[]{7, 10, 12, 17, 20, 30, 33, 40, 50, 60, 75, 100}) {
                    if (cap > FamilyTable.defaultCap(fam)) continue;
                    // standard capacities per family, plus extended/drum where allowed
                    boolean standard = switch (fam) {
                        case "m1911" -> cap == 7;
                        case "svd", "vks", "sv99", "vpo101", "ak50" -> cap == 10;
                        case "qsz92", "fn57", "ucp", "ash12" -> cap == 20;
                        case "mp443" -> cap == 17;
                        case "qbz95", "sr2" -> cap == 30 || cap == 40;
                        case "usp" -> cap == 12 || cap == 20;
                        case "glock", "deagle" -> cap == 17 || cap == 33;
                        case "sr25", "scarh", "fal", "g3", "vss" -> cap == 20 || cap == 30;
                        case "p90", "mp5", "ump", "vector", "mp7", "mp9", "pp2000" -> cap == 30 || cap == 40 || cap == 50;
                        default -> cap == 30 || cap == 40 || cap == 60 || cap == 75 || cap == 100;
                    };
                    if (standard) out.accept(makeMagazine(fam, cap));
                }
            }
        }).build());

    public TarkovTacz() {
        ChestGridMenu.menuTypeSupplier = CHEST_MENU::get;
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(bus); MENUS.register(bus); SERIALIZERS.register(bus); TABS.register(bus);
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, Config.SPEC);
        AmmoTypes.ensureLoaded(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
            .resolve("tarkovtacz").resolve("ammo_types.json"));
        MagazineNames.ensureLoaded(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
            .resolve("tarkovtacz").resolve("magazine_names.json"));
        com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.ensureLoaded(
            net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
                .resolve("tarkovtacz").resolve("item_sizes.json"));
        bus.addListener(this::commonSetup);
        // Medical/weight config values are applied on load/reload only,
        // not re-applied every 10 ticks per player.
        bus.addListener((net.minecraftforge.fml.event.config.ModConfigEvent e) -> {
            try {
                Events.applyMedicalConfig();
                var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                if (server != null)
                    for (var sp : server.getPlayerList().getPlayers()) {
                        try {
                            // Dead/spectating: evacuation waits for respawn
                            // (processLoadout/login), giving items to a
                            // corpse loses them at clone.
                            if (!sp.isAlive() || sp.isSpectator()) continue;
                            // Dims/rules may have changed under an open
                            // menu: close it so stale layout cannot act.
                            if (sp.containerMenu instanceof com.nekoyukke.tarkovtacz.grid.LoadoutMenu
                                    || sp.containerMenu instanceof GridMenu
                                    || sp.containerMenu instanceof ChestGridMenu)
                                sp.closeContainer();
                            // Overhaul switched off live: pockets must not strand items.
                            if (!com.nekoyukke.tarkovtacz.player.Loadout.overhaulEnabled())
                                Events.evacuatePockets(sp);
                            Events.syncStatus(sp);
                        } catch (Exception ignored) { /* one player must not stop the rest */ }
                    }
            } catch (Exception ignored) { /* config not ready yet; login applies it */ }
        });
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(Events.class);
        if (net.minecraftforge.fml.loading.FMLEnvironment.dist.isClient()) {
            ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, Config.CLIENT_SPEC);
            bus.register(com.nekoyukke.tarkovtacz.client.Client.class);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(com.nekoyukke.tarkovtacz.client.Client.class);
        }
    }
    private void commonSetup(FMLCommonSetupEvent e) { e.enqueueWork(Net::register); }

    // ---------- shared helpers ----------
    public static ItemStack makeMagazine(String family, int capacity) {
        ItemStack mag = new ItemStack(MAGAZINE.get());
        GunState.initMagazine(mag, family, capacity);
        GunState.tag(mag).putBoolean("checked", true);
        return mag;
    }
    public static Optional<CommonGunIndex> indexOf(ItemStack gunStack) {
        IGun gun = IGun.getIGunOrNull(gunStack);
        return gun == null ? Optional.empty() : TimelessAPI.getCommonGunIndex(gun.getGunId(gunStack));
    }
    public static Profile profileOf(ItemStack gunStack) {
        IGun gun = IGun.getIGunOrNull(gunStack);
        if (gun == null) return null;
        ResourceLocation gunId = gun.getGunId(gunStack);
        return indexOf(gunStack).map(idx -> {
            String autoFeed = idx.getGunData().getReloadData().getType() == FeedType.MAGAZINE ? "magazine" : "internal";
            if (!Config.ENABLE_MAGAZINES.get()) autoFeed = "internal";
            return Profile.resolve(gunId.toString(), gunId.getPath(),
                idx.getGunData().getAmmoId() == null ? null : idx.getGunData().getAmmoId().toString(), autoFeed,
                idx.getType());
        }).orElseGet(() -> Profile.resolve(gunId.toString(), gunId.getPath(), null, "internal"));
    }
    /** Chamber round count: 1, or 0 for open-bolt guns (their barrel flag
     *  must not double-count against the magazine). Single source. */
    public static int chamberRounds(ItemStack gunStack) {
        IGun gun = IGun.getIGunOrNull(gunStack);
        if (gun == null || !gun.hasBulletInBarrel(gunStack)) return 0;
        return indexOf(gunStack).map(i -> i.getGunData().getBolt() != Bolt.OPEN_BOLT).orElse(true) ? 1 : 0;
    }
    public static int totalRounds(ItemStack gunStack) {
        IGun gun = IGun.getIGunOrNull(gunStack);
        if (gun == null) return 0;
        boolean barrel = gun.hasBulletInBarrel(gunStack)
            && indexOf(gunStack).map(i -> i.getGunData().getBolt() != Bolt.OPEN_BOLT).orElse(true);
        // Clamp: corrupt/huge ammo-count NBT must not drive queue generation.
        return GunState.clampTotal(Math.max(0, gun.getCurrentAmmoCount(gunStack)) + (barrel ? 1 : 0));
    }
    public static void syncCounts(ItemStack gunStack, int total) {
        total = GunState.clampTotal(total);
        IGun gun = IGun.getIGunOrNull(gunStack);
        if (gun == null) return;
        Bolt bolt = indexOf(gunStack).map(i -> i.getGunData().getBolt()).orElse(Bolt.CLOSED_BOLT);
        if (bolt == Bolt.OPEN_BOLT) {
            gun.setBulletInBarrel(gunStack, false);
            gun.setCurrentAmmoCount(gunStack, Math.max(0, total));
        } else {
            gun.setBulletInBarrel(gunStack, total > 0);
            gun.setCurrentAmmoCount(gunStack, Math.max(0, total - 1));
        }
    }
    public static ItemStack makeAmmo(String ammoId, AmmoType type, int count) {
        return makeAmmoDef(ammoId, AmmoTypes.representative(ammoId, type), count);
    }
    /** Standard magazine capacity for a gun: gunpacks like Tacz from Tarkov
     *  set base ammo_amount to a short magazine (often 10) and put the real
     *  standard capacity in extended_mag_ammo_amount[0]. */
    public static int standardCapacity(ItemStack gunStack) {
        return indexOf(gunStack).map(idx -> {
            int base = Math.max(0, Math.min(1000, idx.getGunData().getAmmoAmount()));
            int[] ext = idx.getGunData().getExtendedMagAmmoAmount();
            int standard = ext != null && ext.length > 0 && ext[0] > base ? ext[0] : base;
            return Math.max(0, Math.min(1000, standard));
        }).orElse(30);
    }
    public static ItemStack makeAmmoDef(String ammoId, AmmoTypes.AmmoDef def, int count) {
        Item item = BuiltInRegistries.ITEM.get(new ResourceLocation("tacz", "ammo"));
        ItemStack stack = new ItemStack(item, count);
        IAmmo iAmmo = IAmmo.getIAmmoOrNull(stack);
        String id = ammoId;
        if (def != null && ammoId != null) {
            // Named-ammo packs: the type lives in the AmmoId itself, so a
            // different def means the sibling named id (eft:556x45_m995),
            // when that ammo actually exists in the loaded packs.
            String sibling = AmmoTypes.siblingAmmoId(ammoId, def.id());
            if (sibling != null && !sibling.equals(ammoId)
                    && TimelessAPI.getCommonAmmoIndex(new ResourceLocation(sibling)).isPresent())
                id = sibling;
        }
        if (iAmmo != null && id != null) {
            ResourceLocation parsed = ResourceLocation.tryParse(id);
            // Corrupt queue ammoId must not throw mid-swap (candidate mag
            // already extracted = item loss); fall back to a safe id.
            iAmmo.setAmmoId(stack, parsed != null ? parsed : new ResourceLocation("tacz", "556x45"));
        }
        if (def != null) GunState.setAmmoDef(stack, def);
        return stack;
    }
    public static void giveOrDrop(Player player, ItemStack stack) {
        // Split over-max stacks first: inventory slots and item entities
        // store count as a byte, so count>127 given/dropped whole wraps
        // negative on save and the stack vanishes.
        while (!stack.isEmpty()) {
            int chunk = Math.min(stack.getCount(), Math.max(1, stack.getMaxStackSize()));
            ItemStack part = stack.copy(); part.setCount(chunk);
            stack.shrink(chunk);
            // Dead players cannot receive: adding to a corpse inventory
            // loses the stack at clone/respawn. Drop it instead.
            if (!player.isAlive() || (player instanceof net.minecraft.server.level.ServerPlayer sp
                    && sp.hasDisconnected())) { player.drop(part, false); continue; }
            // Respect weapon/quick slot rules (vanilla add bypassed them).
            com.nekoyukke.tarkovtacz.player.Loadout.addToInventory(player, part);
            if (!part.isEmpty()) player.drop(part, false);
        }
    }
    /** Loose-ammo locations beyond the vanilla inventory: pockets and
     *  (per magazineSearchScope) carried/worn containers. The secure
     *  pouch is never a source. Snapshots only; consumption goes
     *  through consumeLooseRound which persists each location. */
    private static List<ItemStack> storedStacks(Player player) {
        List<ItemStack> out = new ArrayList<>();
        if (player.level().isClientSide) {
            // Client mirrors: pockets/worn arrive via StatusSync, carried
            // containers are live in the client inventory.
            var pockets = com.nekoyukke.tarkovtacz.net.Net.clientPockets;
            if (pockets != null && !pockets.isEmpty())
                for (var pl : com.nekoyukke.tarkovtacz.grid.GridStore.load(pockets)) out.add(pl.stack);
            MagSearch.Scope scope = MagSearch.Scope.fromConfig();
            if (scope.includesEquipped())
                for (ItemStack worn : new ItemStack[]{
                        com.nekoyukke.tarkovtacz.net.Net.clientEquippedRig,
                        com.nekoyukke.tarkovtacz.net.Net.clientEquippedBackpack})
                    if (worn != null && worn.getItem() instanceof ContainerItem ci && !ci.secure)
                        for (var pl : com.nekoyukke.tarkovtacz.grid.GridStore.load(worn)) out.add(pl.stack);
            if (scope.includesCarried())
                for (ItemStack c : player.getInventory().items)
                    if (c.getItem() instanceof ContainerItem ci && !ci.secure)
                        for (var pl : com.nekoyukke.tarkovtacz.grid.GridStore.load(c)) out.add(pl.stack);
            return out;
        }
        if (com.nekoyukke.tarkovtacz.player.Loadout.overhaulEnabled())
            out.addAll(com.nekoyukke.tarkovtacz.player.Loadout.pocketContents(player));
        MagSearch.Scope scope = MagSearch.Scope.fromConfig();
        if (scope.includesEquipped())
            for (ItemStack worn : com.nekoyukke.tarkovtacz.player.PlayerData.equippedStacks(player))
                if (worn.getItem() instanceof ContainerItem ci && !ci.secure
                        && com.nekoyukke.tarkovtacz.player.PlayerData.slotOf(worn) != null)
                    for (var pl : com.nekoyukke.tarkovtacz.grid.GridStore.load(worn)) out.add(pl.stack);
        if (scope.includesCarried()) {
            List<ItemStack> all = new ArrayList<>(player.getInventory().items);
            all.add(player.getOffhandItem());
            for (ItemStack c : all)
                if (c.getItem() instanceof ContainerItem ci && !ci.secure)
                    for (var pl : com.nekoyukke.tarkovtacz.grid.GridStore.load(c)) out.add(pl.stack);
        }
        return out;
    }
    private static boolean looseMatches(ItemStack s, String ammoId, String caliberKey) {
        IAmmo a = IAmmo.getIAmmoOrNull(s);
        if (a != null) {
            String id = String.valueOf(a.getAmmoId(s));
            if (GunState.isExplosiveCaliber(id)) return false;
            return ammoId != null ? ammoId.equals(id)
                : caliberKey == null || AmmoTypes.canonicalCaliber(id).equals(caliberKey);
        }
        if (s.getItem() instanceof IAmmoBox box && box.getAmmoCount(s) > 0) {
            String id = String.valueOf(box.getAmmoId(s));
            if (GunState.isExplosiveCaliber(id)) return false;
            return ammoId != null ? ammoId.equals(id)
                : caliberKey == null || AmmoTypes.canonicalCaliber(id).equals(caliberKey);
        }
        return false;
    }
    /** First loose-ammo stack matching ammoId (inventory, offhand, then
     *  pockets/containers). Snapshot for stored locations: do not shrink
     *  the returned stack expecting it to persist; use consumeLooseRound. */
    public static ItemStack findLooseAmmo(Player player, String ammoId) {
        for (ItemStack s : player.getInventory().items)
            if (looseMatches(s, ammoId, null)) return s;
        if (looseMatches(player.getOffhandItem(), ammoId, null)) return player.getOffhandItem();
        for (ItemStack s : storedStacks(player))
            if (looseMatches(s, ammoId, null)) return s;
        return null;
    }
    /** First loose-ammo stack whose parsed caliber matches (named types of
     *  the same caliber mix freely: top-loading). */
    public static ItemStack findLooseAmmoByCaliber(Player player, String caliberKey) {
        for (ItemStack s : player.getInventory().items)
            if (looseMatches(s, null, caliberKey)) return s;
        if (looseMatches(player.getOffhandItem(), null, caliberKey)) return player.getOffhandItem();
        for (ItemStack s : storedStacks(player))
            if (looseMatches(s, null, caliberKey)) return s;
        return null;
    }
    /** Caliber an empty magazine accepts: its family's caliber, if known. */
    public static String magCaliberKey(ItemStack mag) {
        String ammoId = GunState.magAmmoId(mag);
        if (ammoId != null) return AmmoTypes.canonicalCaliber(ammoId);
        return FamilyTable.familyCaliber(GunState.magFamily(mag));
    }
    private static GunState.Round roundOf(ItemStack loose) {
        IAmmo a = IAmmo.getIAmmoOrNull(loose);
        if (a != null) {
            String caliber = String.valueOf(a.getAmmoId(loose));
            AmmoTypes.AmmoDef def = GunState.ammoDefOf(loose, caliber);
            return new GunState.Round(caliber, def.type(), def.id());
        }
        IAmmoBox box = (IAmmoBox) loose.getItem();
        String caliber = String.valueOf(box.getAmmoId(loose));
        return new GunState.Round(caliber, AmmoType.FMJ,
            AmmoTypes.representative(caliber, AmmoType.FMJ).id());
    }
    /** Take one round out of a placement list; true when taken. */
    private static boolean takeFromPlacements(List<com.nekoyukke.tarkovtacz.grid.GridStore.Placement> placements,
                                              String caliberKey, GunState.Round[] out) {
        for (int i = 0; i < placements.size(); i++) {
            var pl = placements.get(i);
            if (pl.isRaw() || !looseMatches(pl.stack, null, caliberKey)) continue;
            out[0] = roundOf(pl.stack);
            if (pl.stack.getItem() instanceof IAmmoBox box) {
                box.setAmmoCount(pl.stack, box.getAmmoCount(pl.stack) - 1);
            } else {
                pl.stack.shrink(1);
                if (pl.stack.isEmpty()) placements.remove(i);
            }
            return true;
        }
        return false;
    }
    /**
     * Consume one loose round of the caliber from inventory -> offhand ->
     * pockets -> worn -> carried (scope-gated, pouch never), persisting
     * each location. Returns the round, or null when none exists.
     * Creative players get the round without consumption.
     */
    public static GunState.Round consumeLooseRound(Player player, String caliberKey) {
        return consumeLooseRound(player, caliberKey, true);
    }
    /** Batch variant for internal reload: one StatusSync at the end
     *  (completeInternalReload syncs), not one per round. */
    public static java.util.List<GunState.Round> consumeLooseRounds(Player player, String caliberKey, int need) {
        java.util.List<GunState.Round> out = new ArrayList<>();
        while (out.size() < need) {
            GunState.Round r = consumeLooseRound(player, caliberKey, false);
            if (r == null) break;
            out.add(r);
        }
        return out;
    }
    private static GunState.Round consumeLooseRound(Player player, String caliberKey, boolean syncStatus) {
        boolean creative = player.getAbilities().instabuild;
        List<ItemStack> live = new ArrayList<>(player.getInventory().items);
        live.add(player.getOffhandItem());
        for (ItemStack s : live) {
            if (!looseMatches(s, null, caliberKey)) continue;
            GunState.Round r = roundOf(s);
            if (!creative) {
                if (s.getItem() instanceof IAmmoBox box) box.setAmmoCount(s, box.getAmmoCount(s) - 1);
                else s.shrink(1);
                player.getInventory().setChanged();
            }
            return r;
        }
        if (player.level().isClientSide) return null; // stored locations are server-owned
        GunState.Round[] out = new GunState.Round[1];
        if (com.nekoyukke.tarkovtacz.player.Loadout.overhaulEnabled()) {
            ItemStack pockets = com.nekoyukke.tarkovtacz.player.Loadout.pocketsStack(player);
            var placements = com.nekoyukke.tarkovtacz.grid.GridStore.load(pockets);
            if (takeFromPlacements(placements, caliberKey, out)) {
                if (!creative) {
                    com.nekoyukke.tarkovtacz.grid.GridStore.save(pockets, placements);
                    com.nekoyukke.tarkovtacz.player.Loadout.setPocketsStack(player, pockets);
                    if (syncStatus && player instanceof net.minecraft.server.level.ServerPlayer sp) Events.syncStatus(sp);
                }
                return out[0];
            }
        }
        MagSearch.Scope scope = MagSearch.Scope.fromConfig();
        if (scope.includesEquipped()) {
            for (var slot : com.nekoyukke.tarkovtacz.player.PlayerData.EquipSlot.values()) {
                ItemStack worn = com.nekoyukke.tarkovtacz.player.PlayerData.get(player, slot);
                if (com.nekoyukke.tarkovtacz.player.PlayerData.slotOf(worn) != slot) continue;
                var placements = com.nekoyukke.tarkovtacz.grid.GridStore.load(worn);
                if (!takeFromPlacements(placements, caliberKey, out)) continue;
                if (!creative) {
                    com.nekoyukke.tarkovtacz.grid.GridStore.save(worn, placements);
                    if (!com.nekoyukke.tarkovtacz.player.PlayerData.set(player, slot, worn))
                        return null; // cannot persist: round not taken
                    if (syncStatus && player instanceof net.minecraft.server.level.ServerPlayer sp) Events.syncStatus(sp);
                }
                return out[0];
            }
        }
        if (scope.includesCarried()) {
            for (ItemStack c : live) {
                if (!(c.getItem() instanceof ContainerItem ci) || ci.secure) continue;
                var placements = com.nekoyukke.tarkovtacz.grid.GridStore.load(c);
                if (!takeFromPlacements(placements, caliberKey, out)) continue;
                if (!creative) {
                    com.nekoyukke.tarkovtacz.grid.GridStore.save(c, placements);
                    player.getInventory().setChanged();
                }
                return out[0];
            }
        }
        return null;
    }
    public static boolean packOneRound(Player player, ItemStack mag) {
        if (GunState.queueSize(mag) >= GunState.magCapacity(mag)) return false;
        String caliberKey = magCaliberKey(mag);
        if (caliberKey == null) return false; // unknown family: never pack any-caliber
        GunState.Round r = consumeLooseRound(player, caliberKey);
        if (r == null) return false;
        List<GunState.Round> q = GunState.queue(mag);
        boolean wasEmpty = q.isEmpty() && GunState.overflowSize(mag) == 0;
        q.add(r); // packed last = fires last
        GunState.setQueue(mag, q);
        if (wasEmpty) GunState.tag(mag).putString("ammoId", r.ammoId());
        // Packing one round must not reveal the exact count: checked
        // stays as it was (empty mag was known-empty, now known 1).
        if (wasEmpty) GunState.tag(mag).putBoolean("checked", true);
        return true;
    }
    public static void unloadOneRound(Player player, ItemStack mag) {
        List<GunState.Round> q = GunState.queue(mag);
        if (q.isEmpty()) {
            // Overflow-only magazine: fold overflow back in first.
            if (GunState.overflowSize(mag) == 0) return;
            GunState.setQueue(mag, q);
            q = GunState.queue(mag);
            if (q.isEmpty()) return;
        }
        GunState.Round r = q.remove(0); // top round = next to fire (Tarkov unload order)
        GunState.setQueue(mag, q);
        // Keep ammoId on empty: it records the caliber this magazine was
        // packed with (multi-caliber families must not forget it).
        if (GunState.queueSize(mag) == 0) GunState.tag(mag).putBoolean("checked", true);
        giveOrDrop(player, makeAmmoDef(r.ammoId(), r.def(), 1));
    }
    public static void magCheck(Player player) {
        // Checking takes time (Tarkov-style) and is server-authoritative:
        // schedule completion, never reveal instantly on the client.
        if (player instanceof net.minecraft.server.level.ServerPlayer sp) Events.startMagCheck(sp);
    }
    public static void startClearJam(Player player) { if (player instanceof net.minecraft.server.level.ServerPlayer sp) Events.startClearJam(sp); }
}
