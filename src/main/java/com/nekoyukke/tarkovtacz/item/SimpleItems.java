package com.nekoyukke.tarkovtacz.item;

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
}
