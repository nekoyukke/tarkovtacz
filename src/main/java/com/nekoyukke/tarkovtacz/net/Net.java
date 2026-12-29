package com.nekoyukke.tarkovtacz.net;

import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.grid.GridMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.*;
import net.minecraftforge.network.simple.SimpleChannel;

public final class Net {
    private static final String VERSION = "2";
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation(TarkovTacz.MODID, "main"), () -> VERSION, VERSION::equals, VERSION::equals);
    private Net() {}
    public static void register() {
        int id = 0;
        CHANNEL.registerMessage(id++, GridClick.class, GridClick::encode, GridClick::decode, GridClick::handle);
        CHANNEL.registerMessage(id++, ClearJam.class, (m, b) -> {}, b -> new ClearJam(), ClearJam::handle);
        CHANNEL.registerMessage(id++, MagCheck.class, (m, b) -> {}, b -> new MagCheck(), MagCheck::handle);
        CHANNEL.registerMessage(id++, MagReload.class, (m, b) -> {}, b -> new MagReload(), MagReload::handle);
        CHANNEL.registerMessage(id++, AmmoVariantsSync.class, AmmoVariantsSync::encode, AmmoVariantsSync::decode, AmmoVariantsSync::handle);
    }
    public static void sendVariants(ServerPlayer p, String json) {
        if (json == null || json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > com.nekoyukke.tarkovtacz.gun.AmmoVariants.MAX_JSON_BYTES) return;
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), new AmmoVariantsSync(json));
    }
    public static void broadcastVariants(String json) {
        if (json == null || json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > com.nekoyukke.tarkovtacz.gun.AmmoVariants.MAX_JSON_BYTES) return;
        CHANNEL.send(PacketDistributor.ALL.noArg(), new AmmoVariantsSync(json));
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
    public record AmmoVariantsSync(String json) {
        void encode(FriendlyByteBuf b) { b.writeUtf(json, 262144); }
        static AmmoVariantsSync decode(FriendlyByteBuf b) { return new AmmoVariantsSync(b.readUtf(262144)); }
        static void handle(AmmoVariantsSync m, java.util.function.Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                if (ctx.get().getDirection() == NetworkDirection.PLAY_TO_CLIENT)
                    com.nekoyukke.tarkovtacz.gun.AmmoVariants.applyServerJson(m.json());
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
}
