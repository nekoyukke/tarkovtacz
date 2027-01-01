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
            out.accept(SECURE_POUCH.get());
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
                        // Overhaul switched off live: pockets must not strand items.
                        if (!com.nekoyukke.tarkovtacz.player.Loadout.overhaulEnabled())
                            Events.evacuatePockets(sp);
                        Events.syncStatus(sp);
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
            int base = idx.getGunData().getAmmoAmount();
            int[] ext = idx.getGunData().getExtendedMagAmmoAmount();
            return ext != null && ext.length > 0 && ext[0] > base ? ext[0] : base;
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
        if (iAmmo != null && id != null) iAmmo.setAmmoId(stack, new ResourceLocation(id));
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
            if (!player.getInventory().add(part) && !part.isEmpty()) player.drop(part, false);
        }
    }
    /** First loose-ammo stack in player inventory matching ammoId (any caliber if null). */
    public static ItemStack findLooseAmmo(Player player, String ammoId) {
        for (ItemStack s : player.getInventory().items) {
            IAmmo a = IAmmo.getIAmmoOrNull(s);
            if (a != null && (ammoId == null ? !GunState.isExplosiveCaliber(String.valueOf(a.getAmmoId(s)))
                                             : ammoId.equals(String.valueOf(a.getAmmoId(s))))) return s;
        }
        ItemStack off = player.getOffhandItem();
        IAmmo a = IAmmo.getIAmmoOrNull(off);
        if (a != null && (ammoId == null ? !GunState.isExplosiveCaliber(String.valueOf(a.getAmmoId(off)))
                                         : ammoId.equals(String.valueOf(a.getAmmoId(off))))) return off;
        return null;
    }
    /** First loose-ammo stack whose parsed caliber matches (named types of
     *  the same caliber mix freely: top-loading). */
    public static ItemStack findLooseAmmoByCaliber(Player player, String caliberKey) {
        for (ItemStack s : player.getInventory().items) {
            IAmmo a = IAmmo.getIAmmoOrNull(s);
            if (a != null && !GunState.isExplosiveCaliber(String.valueOf(a.getAmmoId(s)))
                    && (caliberKey == null
                        || AmmoTypes.canonicalCaliber(String.valueOf(a.getAmmoId(s))).equals(caliberKey)))
                return s;
        }
        ItemStack off = player.getOffhandItem();
        IAmmo a = IAmmo.getIAmmoOrNull(off);
        if (a != null && !GunState.isExplosiveCaliber(String.valueOf(a.getAmmoId(off)))
                && (caliberKey == null
                    || AmmoTypes.canonicalCaliber(String.valueOf(a.getAmmoId(off))).equals(caliberKey)))
            return off;
        return null;
    }
    /** Caliber an empty magazine accepts: its family's caliber, if known. */
    public static String magCaliberKey(ItemStack mag) {
        String ammoId = GunState.magAmmoId(mag);
        if (ammoId != null) return AmmoTypes.canonicalCaliber(ammoId);
        return FamilyTable.familyCaliber(GunState.magFamily(mag));
    }
    public static boolean packOneRound(Player player, ItemStack mag) {
        List<GunState.Round> q = GunState.queue(mag);
        if (q.size() >= GunState.magCapacity(mag)) return false;
        ItemStack loose = findLooseAmmoByCaliber(player, magCaliberKey(mag));
        if (loose == null) return false;
        IAmmo a = IAmmo.getIAmmoOrNull(loose);
        String caliber = String.valueOf(a.getAmmoId(loose));
        AmmoTypes.AmmoDef def = GunState.ammoDefOf(loose, caliber);
        if (!player.getAbilities().instabuild) loose.shrink(1);
        boolean wasEmpty = q.isEmpty();
        q.add(new GunState.Round(caliber, def.type(), def.id())); // packed last = fires last
        GunState.setQueue(mag, q);
        if (wasEmpty) GunState.tag(mag).putString("ammoId", caliber);
        GunState.tag(mag).putBoolean("checked", true);
        return true;
    }
    public static void unloadOneRound(Player player, ItemStack mag) {
        List<GunState.Round> q = GunState.queue(mag);
        if (q.isEmpty()) return;
        GunState.Round r = q.remove(0); // top round = next to fire (Tarkov unload order)
        GunState.setQueue(mag, q);
        if (q.isEmpty()) GunState.tag(mag).remove("ammoId");
        GunState.tag(mag).putBoolean("checked", true);
        giveOrDrop(player, makeAmmoDef(r.ammoId(), r.def(), 1));
    }
    public static void magCheck(Player player) {
        // Checking takes time (Tarkov-style) and is server-authoritative:
        // schedule completion, never reveal instantly on the client.
        if (player instanceof net.minecraft.server.level.ServerPlayer sp) Events.startMagCheck(sp);
    }
    public static void startClearJam(Player player) { if (player instanceof net.minecraft.server.level.ServerPlayer sp) Events.startClearJam(sp); }
}
