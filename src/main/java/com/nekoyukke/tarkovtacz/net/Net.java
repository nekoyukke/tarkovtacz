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
    private static final String VERSION = "4";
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
    }
    public static void sendTypes(ServerPlayer p, String json) {
        if (json == null || json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > com.nekoyukke.tarkovtacz.gun.AmmoTypes.MAX_JSON_BYTES) return;
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), new AmmoTypesSync(json));
    }
    public static void broadcastTypes(String json) {
        if (json == null || json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > com.nekoyukke.tarkovtacz.gun.AmmoTypes.MAX_JSON_BYTES) return;
        CHANNEL.send(PacketDistributor.ALL.noArg(), new AmmoTypesSync(json));
    }
    /** Common packet gate: alive, not spectating, and (for hand actions) no screen open. */
    static boolean validSender(ServerPlayer p, boolean requireNoScreen) {
        if (p == null || !p.isAlive() || p.isSpectator()) return false;
        return !requireNoScreen || p.containerMenu == p.inventoryMenu;
    }
    public record GridClick(int x, int y, boolean rotated, boolean shift) {
        void encode(FriendlyByteBuf b) { b.writeVarInt(x); b.writeVarInt(y); b.writeBoolean(rotated); b.writeBoolean(shift); }
        static GridClick decode(FriendlyByteBuf b) { return new GridClick(b.readVarInt(), b.readVarInt(), b.readBoolean(), b.readBoolean()); }
        static void handle(GridClick m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, false) && p.containerMenu instanceof GridMenu menu)
                    menu.handleGridClick(null, m.x(), m.y(), m.rotated(), m.shift());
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
        void encode(FriendlyByteBuf b) { b.writeUtf(json, 262144); }
        static AmmoTypesSync decode(FriendlyByteBuf b) { return new AmmoTypesSync(b.readUtf(262144)); }
        static void handle(AmmoTypesSync m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                if (ctx.get().getDirection() == NetworkDirection.PLAY_TO_CLIENT)
                    com.nekoyukke.tarkovtacz.gun.AmmoTypes.applyServerJson(m.json());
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

    public record ChestClick(int x, int y, boolean shift) {
        void encode(FriendlyByteBuf b) { b.writeVarInt(x); b.writeVarInt(y); b.writeBoolean(shift); }
        static ChestClick decode(FriendlyByteBuf b) { return new ChestClick(b.readVarInt(), b.readVarInt(), b.readBoolean()); }
        static void handle(ChestClick m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer p = ctx.get().getSender();
                if (validSender(p, false) && p.containerMenu instanceof ChestGridMenu menu)
                    menu.handleChestClick(m.x(), m.y(), m.shift());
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
                if (validSender(p, true)) com.nekoyukke.tarkovtacz.Events.handleEquipAction(p, m.action());
            });
            ctx.get().setPacketHandled(true);
        }
    }
    // Client-side status (weight + body), filled by StatusSync on the client.
    public static volatile float clientWeightKg = -1;
    public static volatile float[] clientBodyHp = null;
    public static volatile int clientBleedMask = 0, clientFractureMask = 0, clientPainkillerTicks = 0;
    public record StatusSync(float weightKg, float[] hp, int bleedMask, int fractureMask, int painkillerTicks) {
        void encode(FriendlyByteBuf b) {
            b.writeFloat(weightKg);
            for (int i = 0; i < 7; i++) b.writeFloat(hp != null && i < hp.length ? hp[i] : 0);
            b.writeVarInt(bleedMask); b.writeVarInt(fractureMask); b.writeVarInt(painkillerTicks);
        }
        static StatusSync decode(FriendlyByteBuf b) {
            float w = b.readFloat(); float[] hp = new float[7];
            for (int i = 0; i < 7; i++) hp[i] = b.readFloat();
            return new StatusSync(w, hp, b.readVarInt(), b.readVarInt(), b.readVarInt());
        }
        static void handle(StatusSync m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                if (ctx.get().getDirection() == NetworkDirection.PLAY_TO_CLIENT) {
                    clientWeightKg = m.weightKg(); clientBodyHp = m.hp();
                    clientBleedMask = m.bleedMask(); clientFractureMask = m.fractureMask();
                    clientPainkillerTicks = m.painkillerTicks();
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }
    public static void sendStatus(ServerPlayer p, StatusSync m) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), m);
    }
}
