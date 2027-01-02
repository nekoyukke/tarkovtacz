package com.nekoyukke.tarkovtacz.net;

import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.grid.ChestGridMenu;
import com.nekoyukke.tarkovtacz.grid.GridMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.*;
import net.minecraftforge.network.simple.SimpleChannel;

public final class Net {
    // v10: stash/mail sections in the loadout menu (dims array grew),
    // medical-cancel packet, extra StatusSync feature flags.
    // v11 (v1.7.0): mouse-button field on the click packets and the
    // LoadoutTab packet (loadout screen centre-column tab state, so
    // the server can reject clicks on hidden sections).
    // v12 (v1.7.1): no packet shape change, but the loadout menu grew
    // from a 2x2 to a 3x3 crafting grid (slot count changed), so mixed
    // 1.7.0/1.7.1 clients must not connect. Client and server must
    // both be 1.7.1.
    private static final String VERSION = "12";
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation(TarkovTacz.MODID, "main"), () -> VERSION, VERSION::equals, VERSION::equals);
    private Net() {}
    public static void register() {
        int id = 0;
        CHANNEL.registerMessage(id++, GridClick.class, GridClick::encode, GridClick::decode, GridClick::handle);
        CHANNEL.registerMessage(id++, ClearJam.class, (m, b) -> {}, b -> new ClearJam(), ClearJam::handle);
        CHANNEL.registerMessage(id++, MagCheck.class, (m, b) -> {}, b -> new MagCheck(), MagCheck::handle);
        CHANNEL.registerMessage(id++, MagReload.class, (m, b) -> {}, b -> new MagReload(), MagReload::handle);
        CHANNEL.registerMessage(id++, AmmoTypesSync.class, AmmoTypesSync::encode, AmmoTypesSync::decode, AmmoTypesSync::handle);
        CHANNEL.registerMessage(id++, ChestClick.class, ChestClick::encode, ChestClick::decode, ChestClick::handle);
        CHANNEL.registerMessage(id++, EquipAction.class, EquipAction::encode, EquipAction::decode, EquipAction::handle);
        CHANNEL.registerMessage(id++, StatusSync.class, StatusSync::encode, StatusSync::decode, StatusSync::handle);
        CHANNEL.registerMessage(id++, MagazineNamesSync.class, MagazineNamesSync::encode, MagazineNamesSync::decode, MagazineNamesSync::handle);
        CHANNEL.registerMessage(id++, ItemSizesSync.class, ItemSizesSync::encode, ItemSizesSync::decode, ItemSizesSync::handle);
        CHANNEL.registerMessage(id++, LoadoutClick.class, LoadoutClick::encode, LoadoutClick::decode, LoadoutClick::handle);
        CHANNEL.registerMessage(id++, OpenLoadout.class, (m, b) -> {}, b -> new OpenLoadout(), OpenLoadout::handle);
        CHANNEL.registerMessage(id++, CancelMedical.class, (m, b) -> {}, b -> new CancelMedical(), CancelMedical::handle);
        CHANNEL.registerMessage(id++, LoadoutTab.class, LoadoutTab::encode, LoadoutTab::decode, LoadoutTab::handle);
    }
    // JSON table sync (ammo_types / magazine_names / item_sizes): one
    // size gate + send path for all three; wire format is a single
    // UTF string per packet, unchanged by the v1.7.1 refactor.
    private static final int JSON_SYNC_MAX = 262144;
    private static boolean jsonFits(String json, int maxBytes) {
        return json != null && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
            <= maxBytes;
    }
    private static void sendJson(ServerPlayer p, Object packet, String json, int maxBytes) {
        if (jsonFits(json, maxBytes))
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), packet);
    }
    private static void broadcastJson(Object packet, String json, int maxBytes) {
        if (jsonFits(json, maxBytes))
            CHANNEL.send(PacketDistributor.ALL.noArg(), packet);
    }
    private static void handleJsonSync(java.util.function.Supplier<NetworkEvent.Context> ctx,
                                       java.util.function.Consumer<String> apply, String json) {
        ctx.get().enqueueWork(() -> {
            if (ctx.get().getDirection() == NetworkDirection.PLAY_TO_CLIENT) apply.accept(json);
        });
        ctx.get().setPacketHandled(true);
    }
    public static void sendTypes(ServerPlayer p, String json) {
        sendJson(p, new AmmoTypesSync(json), json,
            com.nekoyukke.tarkovtacz.gun.AmmoTypes.MAX_JSON_BYTES);
    }
    public static void broadcastTypes(String json) {
        broadcastJson(new AmmoTypesSync(json), json,
            com.nekoyukke.tarkovtacz.gun.AmmoTypes.MAX_JSON_BYTES);
    }
    public static void sendMagazineNames(ServerPlayer p, String json) {
        sendJson(p, new MagazineNamesSync(json), json,
            com.nekoyukke.tarkovtacz.gun.MagazineNames.MAX_JSON_BYTES);
    }
    public static void broadcastMagazineNames(String json) {
        broadcastJson(new MagazineNamesSync(json), json,
            com.nekoyukke.tarkovtacz.gun.MagazineNames.MAX_JSON_BYTES);
    }
    public static void sendItemSizes(ServerPlayer p, String json) {
        sendJson(p, new ItemSizesSync(json), json,
            com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.MAX_JSON_BYTES);
    }
    public static void broadcastItemSizes(String json) {
        broadcastJson(new ItemSizesSync(json), json,
            com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.MAX_JSON_BYTES);
    }
    /** Common packet gate: alive, not spectating, and (for hand actions) no screen open. */
    static boolean validSender(ServerPlayer p, boolean requireNoScreen) {
        if (p == null || !p.isAlive() || p.isSpectator() || p.isSleeping()) return false;
        return !requireNoScreen || p.containerMenu == p.inventoryMenu;
    }
    // Click-packet rate limit (grid/chest sanitize+repack per click):
    // at most one click per 2 ticks per player.
    private static final java.util.Map<java.util.UUID, Long> LAST_CLICK = new java.util.concurrent.ConcurrentHashMap<>();
    static boolean clickAllowed(ServerPlayer p) {
        // Monotonic clock: dimension gameTime can go backwards on
        // dimension change and block clicks for a long stretch.
        long now = System.nanoTime() / 50_000_000L; // ~ticks
        Long last = LAST_CLICK.get(p.getUUID());
        if (last != null && now - last < 2) return false;
        LAST_CLICK.put(p.getUUID(), now);
        return true;
    }
    public static void clearPlayer(java.util.UUID uuid) { LAST_CLICK.remove(uuid); }
    public record GridClick(int x, int y, boolean rotated, boolean shift, int button) {
        void encode(FriendlyByteBuf b) { b.writeVarInt(x); b.writeVarInt(y); b.writeBoolean(rotated); b.writeBoolean(shift); b.writeVarInt(button); }
        static GridClick decode(FriendlyByteBuf b) { return new GridClick(b.readVarInt(), b.readVarInt(), b.readBoolean(), b.readBoolean(), b.readVarInt()); }
        static void handle(GridClick m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, false) && clickAllowed(p) && p.containerMenu instanceof GridMenu menu)
                    menu.handleGridClick(null, m.x(), m.y(), m.rotated(), m.shift(), m.button());
            });
            ctx.get().setPacketHandled(true);
        }
    }
    public record ClearJam() {
        static void handle(ClearJam m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> { ServerPlayer p = ctx.get().getSender(); if (validSender(p, true)) TarkovTacz.startClearJam(p); });
            ctx.get().setPacketHandled(true);
        }
    }
    /** Client detected the reload key but TaCZ would not start a reload (no loose ammo, only magazines). */
    public record MagReload() {
        static void handle(MagReload m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, true)) com.nekoyukke.tarkovtacz.Events.requestMagReload(p);
            });
            ctx.get().setPacketHandled(true);
        }
    }
    public record AmmoTypesSync(String json) {
        void encode(FriendlyByteBuf b) { b.writeUtf(json, JSON_SYNC_MAX); }
        static AmmoTypesSync decode(FriendlyByteBuf b) { return new AmmoTypesSync(b.readUtf(JSON_SYNC_MAX)); }
        static void handle(AmmoTypesSync m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            handleJsonSync(ctx, com.nekoyukke.tarkovtacz.gun.AmmoTypes::applyServerJson, m.json());
        }
    }
    /** Server magazine_names.json, so item names match the server config. */
    public record MagazineNamesSync(String json) {
        void encode(FriendlyByteBuf b) { b.writeUtf(json, JSON_SYNC_MAX); }
        static MagazineNamesSync decode(FriendlyByteBuf b) { return new MagazineNamesSync(b.readUtf(JSON_SYNC_MAX)); }
        static void handle(MagazineNamesSync m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            handleJsonSync(ctx, com.nekoyukke.tarkovtacz.gun.MagazineNames::applyServerJson, m.json());
        }
    }
    /** Server item_sizes.json, so grid footprints match the server config. */
    public record ItemSizesSync(String json) {
        void encode(FriendlyByteBuf b) { b.writeUtf(json, JSON_SYNC_MAX); }
        static ItemSizesSync decode(FriendlyByteBuf b) { return new ItemSizesSync(b.readUtf(JSON_SYNC_MAX)); }
        static void handle(ItemSizesSync m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            handleJsonSync(ctx, com.nekoyukke.tarkovtacz.grid.ItemSizeConfig::applyServerJson, m.json());
        }
    }
    /** Loadout grid section click intent (server validates everything). */
    public record LoadoutClick(int section, int x, int y, boolean rotated, boolean shift, int button) {
        void encode(FriendlyByteBuf b) { b.writeVarInt(section); b.writeVarInt(x); b.writeVarInt(y); b.writeBoolean(rotated); b.writeBoolean(shift); b.writeVarInt(button); }
        static LoadoutClick decode(FriendlyByteBuf b) { return new LoadoutClick(b.readVarInt(), b.readVarInt(), b.readVarInt(), b.readBoolean(), b.readBoolean(), b.readVarInt()); }
        static void handle(LoadoutClick m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, false) && clickAllowed(p)
                        && p.containerMenu instanceof com.nekoyukke.tarkovtacz.grid.LoadoutMenu menu)
                    menu.handleSectionClick(m.section(), m.x(), m.y(), m.rotated(), m.shift(), m.button());
            });
            ctx.get().setPacketHandled(true);
        }
    }
    /** Loadout screen centre-column tab switch (gear/stash/mail).
     *  The server stores it on the menu and rejects section clicks
     *  for hidden panels, so a modified client cannot click through
     *  a tab it is not showing. */
    public record LoadoutTab(int tab) {
        void encode(FriendlyByteBuf b) { b.writeVarInt(tab); }
        static LoadoutTab decode(FriendlyByteBuf b) { return new LoadoutTab(b.readVarInt()); }
        static void handle(LoadoutTab m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, false)
                        && p.containerMenu instanceof com.nekoyukke.tarkovtacz.grid.LoadoutMenu menu)
                    menu.setActiveTab(m.tab());
            });
            ctx.get().setPacketHandled(true);
        }
    }
    /** Client pressed the inventory key and the overhaul is on: open the
     *  loadout menu instead of the vanilla inventory screen. */
    public record OpenLoadout() {
        static void handle(OpenLoadout m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, true) && clickAllowed(p)) com.nekoyukke.tarkovtacz.Events.openLoadout(p);
            });
            ctx.get().setPacketHandled(true);
        }
    }
    /** Client pressed the medical-cancel key while treating. */
    public record CancelMedical() {
        static void handle(CancelMedical m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, true)) com.nekoyukke.tarkovtacz.Events.cancelMedical(p);
            });
            ctx.get().setPacketHandled(true);
        }
    }
    public record MagCheck() {
        static void handle(MagCheck m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> { ServerPlayer p = ctx.get().getSender(); if (validSender(p, true)) TarkovTacz.magCheck(p); });
            ctx.get().setPacketHandled(true);
        }
    }

    public record ChestClick(int x, int y, boolean shift, int button) {
        void encode(FriendlyByteBuf b) { b.writeVarInt(x); b.writeVarInt(y); b.writeBoolean(shift); b.writeVarInt(button); }
        static ChestClick decode(FriendlyByteBuf b) { return new ChestClick(b.readVarInt(), b.readVarInt(), b.readBoolean(), b.readVarInt()); }
        static void handle(ChestClick m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, false) && clickAllowed(p) && p.containerMenu instanceof ChestGridMenu menu)
                    menu.handleChestClick(m.x(), m.y(), m.shift(), m.button());
            });
            ctx.get().setPacketHandled(true);
        }
    }
    /** action: 0=open rig, 1=open backpack, 2=unequip rig, 3=unequip backpack */
    public record EquipAction(int action) {
        void encode(FriendlyByteBuf b) { b.writeVarInt(action); }
        static EquipAction decode(FriendlyByteBuf b) { return new EquipAction(b.readVarInt()); }
        static void handle(EquipAction m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (m.action() < 0 || m.action() > 3) return; // out-of-range must not become a valid action
                if (validSender(p, true) && clickAllowed(p)) com.nekoyukke.tarkovtacz.Events.handleEquipAction(p, m.action());
            });
            ctx.get().setPacketHandled(true);
        }
    }
    // Client-side status (weight + body + worn containers + config values
    // the HUD/tooltips/reload-key detection need), filled by StatusSync.
    public static volatile float clientWeightKg = -1;
    public static volatile float[] clientBodyHp = null;
    public static volatile int clientBleedMask = 0, clientFractureMask = 0, clientHeavyBleedMask = 0, clientPainkillerTicks = 0;
    public static volatile boolean clientInPain = false;
    public static volatile float clientWeightSoftKg = 25f, clientWeightHardKg = 60f;
    public static volatile float clientMedkitHeal = -1f;
    public static volatile int clientMedkitMaxCharges = -1, clientPainkillerDurationTicks = -1;
    public static volatile net.minecraft.world.item.ItemStack clientEquippedRig =
        net.minecraft.world.item.ItemStack.EMPTY;
    public static volatile net.minecraft.world.item.ItemStack clientEquippedBackpack =
        net.minecraft.world.item.ItemStack.EMPTY;
    public static volatile boolean clientInventoryOverhaul = false;
    public static volatile boolean clientWeaponSlots = false;
    public static volatile net.minecraft.world.item.ItemStack clientPockets =
        net.minecraft.world.item.ItemStack.EMPTY;
    // Server config values the client predicts with (weapon-slot rules,
    // reload-key detection, HUD). Synced in StatusSync so a client whose
    // local config differs still predicts with the server's rules.
    public static volatile boolean clientConfigSynced = false;
    public static volatile java.util.List<String> clientPrimaryTypes = null;
    public static volatile java.util.List<String> clientSidearmTypes = null;
    public static volatile boolean clientQuickAllowGuns = false;
    public static volatile String clientMagScope = null;
    public static volatile boolean clientEnableMagazines = true;
    public static volatile boolean clientEnableJam = true;
    public static volatile boolean clientEnableAmmoTypes = true;
    public static volatile boolean clientEnableEquip = true;
    public static volatile boolean clientEnableGrid = true;
    public static volatile boolean clientEnableChestGrid = true;
    public static volatile boolean clientEnableMedicalCancel = true;
    public static volatile boolean clientEnableStash = true;
    public static volatile boolean clientEnableMail = true;
    public static volatile boolean clientOffhandAllowGuns = false;
    public static volatile boolean clientEnableSiccCase = true;
    public static boolean useSyncedConfig() {
        return clientConfigSynced
            && net.minecraftforge.fml.loading.FMLEnvironment.dist.isClient();
    }
    public record StatusSync(float weightKg, float[] hp, int bleedMask, int fractureMask, int heavyBleedMask,
                             boolean inPain, int painkillerTicks,
                             float softKg, float hardKg, float medkitHeal, int medkitMaxCharges,
                             int painkillerDurationTicks,
                             boolean rigChanged, net.minecraft.world.item.ItemStack rig,
                             boolean backpackChanged, net.minecraft.world.item.ItemStack backpack,
                             boolean inventoryOverhaul, boolean weaponSlots,
                             boolean pocketsChanged, net.minecraft.world.item.ItemStack pockets,
                             String primaryTypes, String sidearmTypes, boolean quickAllowGuns,
                             String magScope, int featureFlags) {
        void encode(FriendlyByteBuf b) {
            b.writeFloat(weightKg);
            for (int i = 0; i < 7; i++) b.writeFloat(hp != null && i < hp.length ? hp[i] : 0);
            b.writeVarInt(bleedMask); b.writeVarInt(fractureMask); b.writeVarInt(heavyBleedMask);
            b.writeBoolean(inPain); b.writeVarInt(painkillerTicks);
            b.writeFloat(softKg); b.writeFloat(hardKg); b.writeFloat(medkitHeal);
            b.writeVarInt(medkitMaxCharges); b.writeVarInt(painkillerDurationTicks);
            b.writeBoolean(rigChanged);
            b.writeItem(rig == null ? net.minecraft.world.item.ItemStack.EMPTY : rig);
            b.writeBoolean(backpackChanged);
            b.writeItem(backpack == null ? net.minecraft.world.item.ItemStack.EMPTY : backpack);
            b.writeBoolean(inventoryOverhaul); b.writeBoolean(weaponSlots);
            b.writeBoolean(pocketsChanged);
            b.writeItem(pockets == null ? net.minecraft.world.item.ItemStack.EMPTY : pockets);
            b.writeUtf(primaryTypes == null ? "" : primaryTypes, 4096);
            b.writeUtf(sidearmTypes == null ? "" : sidearmTypes, 4096);
            b.writeBoolean(quickAllowGuns);
            b.writeUtf(magScope == null ? "all" : magScope, 64);
            b.writeVarInt(featureFlags);
        }
        static StatusSync decode(FriendlyByteBuf b) {
            float w = b.readFloat(); float[] hp = new float[7];
            for (int i = 0; i < 7; i++) hp[i] = b.readFloat();
            int bleed = b.readVarInt(), fracture = b.readVarInt(), heavy = b.readVarInt();
            boolean inPain = b.readBoolean(); int pain = b.readVarInt();
            float soft = b.readFloat(), hard = b.readFloat(), heal = b.readFloat();
            int charges = b.readVarInt(), duration = b.readVarInt();
            boolean rigChanged = b.readBoolean();
            var rig = b.readItem();
            boolean backpackChanged = b.readBoolean();
            var backpack = b.readItem();
            boolean overhaul = b.readBoolean(), weaponSlots = b.readBoolean();
            boolean pocketsChanged = b.readBoolean();
            var pockets = b.readItem();
            String primary = b.readUtf(4096), sidearm = b.readUtf(4096);
            boolean quickAllow = b.readBoolean();
            String scope = b.readUtf(64);
            int flags = b.readVarInt();
            return new StatusSync(w, hp, bleed, fracture, heavy, inPain, pain, soft, hard, heal, charges, duration,
                rigChanged, rig, backpackChanged, backpack, overhaul, weaponSlots, pocketsChanged, pockets,
                primary, sidearm, quickAllow, scope, flags);
        }
        static void handle(StatusSync m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                if (ctx.get().getDirection() == NetworkDirection.PLAY_TO_CLIENT) {
                    clientWeightKg = m.weightKg(); clientBodyHp = m.hp();
                    clientBleedMask = m.bleedMask(); clientFractureMask = m.fractureMask();
                    clientHeavyBleedMask = m.heavyBleedMask(); clientInPain = m.inPain();
                    clientPainkillerTicks = m.painkillerTicks();
                    clientWeightSoftKg = m.softKg(); clientWeightHardKg = m.hardKg();
                    clientMedkitHeal = m.medkitHeal(); clientMedkitMaxCharges = m.medkitMaxCharges();
                    clientPainkillerDurationTicks = m.painkillerDurationTicks();
                    if (m.rigChanged()) clientEquippedRig = m.rig();
                    if (m.backpackChanged()) clientEquippedBackpack = m.backpack();
                    clientInventoryOverhaul = m.inventoryOverhaul();
                    clientWeaponSlots = m.weaponSlots();
                    if (m.pocketsChanged()) clientPockets = m.pockets();
                    clientPrimaryTypes = m.primaryTypes() == null || m.primaryTypes().isEmpty()
                        ? java.util.List.of() : java.util.List.of(m.primaryTypes().split(","));
                    clientSidearmTypes = m.sidearmTypes() == null || m.sidearmTypes().isEmpty()
                        ? java.util.List.of() : java.util.List.of(m.sidearmTypes().split(","));
                    clientQuickAllowGuns = m.quickAllowGuns();
                    clientMagScope = m.magScope();
                    clientEnableMagazines = (m.featureFlags() & 1) != 0;
                    clientEnableJam = (m.featureFlags() & 2) != 0;
                    clientEnableAmmoTypes = (m.featureFlags() & 4) != 0;
                    clientEnableEquip = (m.featureFlags() & 8) != 0;
                    clientEnableGrid = (m.featureFlags() & 16) != 0;
                    clientEnableChestGrid = (m.featureFlags() & 32) != 0;
                    clientEnableMedicalCancel = (m.featureFlags() & 64) != 0;
                    clientEnableStash = (m.featureFlags() & 128) != 0;
                    clientEnableMail = (m.featureFlags() & 256) != 0;
                    clientOffhandAllowGuns = (m.featureFlags() & 512) != 0;
                    clientEnableSiccCase = (m.featureFlags() & 1024) != 0;
                    clientConfigSynced = true;
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }
    public static void sendStatus(ServerPlayer p, StatusSync m) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), m);
    }
}
