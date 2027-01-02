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

    /** Restores gun condition. Use with gun in the other hand; the
     *  gun-mainhand / kit-offhand Shift+right-click gesture (Events)
     *  funnels into the same clean() so the effect exists once. */
    public static class CleaningKit extends Item {
        public CleaningKit() { super(new Item.Properties().stacksTo(16)); }
        /** True when the gun actually needs cleaning. */
        public static boolean needsCleaning(ItemStack gun) {
            return GunState.condition(gun) < 100 || GunState.heat(gun) > 0;
        }
        /** Server-side clean: +30 condition, heat cleared, one kit used
         *  (creative exempt). Caller checks needsCleaning / sides. */
        public static void clean(Player player, ItemStack gun, ItemStack kit) {
            GunState.setCondition(gun, GunState.condition(gun) + 30);
            GunState.setHeat(gun, 0);
            if (!player.getAbilities().instabuild) kit.shrink(1);
            player.displayClientMessage(Component.translatable("msg.tarkovtacz.cleaned",
                String.format("%.0f", GunState.condition(gun))), true);
            player.getInventory().setChanged();
        }
        @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            ItemStack kit = player.getItemInHand(hand);
            ItemStack other = player.getItemInHand(hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
            if (IGun.getIGunOrNull(other) == null) return InteractionResultHolder.pass(kit);
            if (!needsCleaning(other)) return InteractionResultHolder.pass(kit);
            if (!level.isClientSide) clean(player, other, kit);
            return InteractionResultHolder.sidedSuccess(kit, level.isClientSide);
        }
        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            tip.add(Component.translatable("tooltip.tarkovtacz.cleaning_kit"));
        }
    }
}
