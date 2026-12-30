package com.nekoyukke.tarkovtacz.item;

import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.gun.*;
import com.tacz.guns.api.item.IGun;
import net.minecraft.network.chat.Component;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import java.util.List;

public final class SimpleItems {
    private SimpleItems() {}

    /** Restores gun condition. Use with gun in offhand (or mainhand gun + kit in offhand handled by event). */
    public static class CleaningKit extends Item {
        public CleaningKit() { super(new Item.Properties().stacksTo(16)); }
        @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            ItemStack kit = player.getItemInHand(hand);
            ItemStack other = player.getItemInHand(hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
            if (IGun.getIGunOrNull(other) == null) return InteractionResultHolder.pass(kit);
            if (GunState.condition(other) >= 100 && GunState.heat(other) <= 0) return InteractionResultHolder.pass(kit);
            if (!level.isClientSide) {
                GunState.setCondition(other, GunState.condition(other) + 30);
                GunState.setHeat(other, 0);
                if (!player.getAbilities().instabuild) kit.shrink(1);
                player.displayClientMessage(Component.translatable("msg.tarkovtacz.cleaned", String.format("%.0f", GunState.condition(other))), true);
            }
            return InteractionResultHolder.sidedSuccess(kit, level.isClientSide);
        }
        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            tip.add(Component.translatable("tooltip.tarkovtacz.cleaning_kit"));
        }
    }

    /** Converts loose ammo in the other hand to one bullet-head type, at most
     *  one workbench batch per kit (kitConvertLimit) so kits cannot bypass
     *  the production cost of high-tier types. Excess stays unconverted. */
    public static class AmmoTypeKit extends Item {
        public final AmmoType type;
        public AmmoTypeKit(AmmoType type) { super(new Item.Properties().stacksTo(16)); this.type = type; }
        @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            ItemStack kit = player.getItemInHand(hand);
            ItemStack other = player.getItemInHand(hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
            if (!com.nekoyukke.tarkovtacz.Config.ENABLE_AMMO_TYPES.get())
                return InteractionResultHolder.pass(kit);
            var iAmmo = com.tacz.guns.api.item.IAmmo.getIAmmoOrNull(other);
            if (iAmmo == null || GunState.isExplosiveCaliber(String.valueOf(iAmmo.getAmmoId(other))))
                return InteractionResultHolder.pass(kit);
            var v = AmmoTypes.representativeOrNull(String.valueOf(iAmmo.getAmmoId(other)), type);
            if (v == null) { // this caliber has no such bullet type: do not consume, do not convert to another type
                if (!level.isClientSide)
                    player.displayClientMessage(Component.translatable("msg.tarkovtacz.no_such_type", type.id), true);
                return InteractionResultHolder.fail(kit);
            }
            if (!level.isClientSide) {
                String ammoId = String.valueOf(iAmmo.getAmmoId(other));
                if (GunState.ammoDefOf(other, ammoId).id().equals(v.id()))
                    return InteractionResultHolder.pass(kit); // already this type: do not consume
                // Named-ammo packs: conversion means changing the AmmoId to the
                // sibling named type; if that ammo does not exist, fail cleanly.
                String sibling = AmmoTypes.siblingAmmoId(ammoId, v.id());
                if (sibling != null && !sibling.equals(ammoId)
                        && com.tacz.guns.api.TimelessAPI.getCommonAmmoIndex(
                               new net.minecraft.resources.ResourceLocation(sibling)).isEmpty()) {
                    player.displayClientMessage(Component.translatable("msg.tarkovtacz.no_such_type", type.id), true);
                    return InteractionResultHolder.fail(kit);
                }
                int limit = AmmoTypes.kitConvertLimit(v);
                int converted = Math.min(other.getCount(), limit);
                if (converted < other.getCount()) {
                    ItemStack done = TarkovTacz.makeAmmoDef(ammoId, v, converted);
                    other.shrink(converted);
                    TarkovTacz.giveOrDrop(player, done);
                } else if (sibling != null && !sibling.equals(ammoId)) {
                    iAmmo.setAmmoId(other, new net.minecraft.resources.ResourceLocation(sibling));
                    GunState.setAmmoDef(other, v);
                } else {
                    GunState.setAmmoDef(other, v);
                }
                if (!player.getAbilities().instabuild) kit.shrink(1);
                player.displayClientMessage(Component.translatable("msg.tarkovtacz.ammo_converted", v.displayName(), converted), true);
            }
            return InteractionResultHolder.sidedSuccess(kit, level.isClientSide);
        }
        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            tip.add(Component.translatable("tooltip.tarkovtacz.ammo_kit", type.id));
        }
    }
}
