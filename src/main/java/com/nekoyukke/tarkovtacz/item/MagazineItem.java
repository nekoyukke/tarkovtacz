package com.nekoyukke.tarkovtacz.item;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.gun.*;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.*;
import net.minecraft.world.*;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import java.util.List;

public class MagazineItem extends Item {
    public MagazineItem() { super(new Item.Properties().stacksTo(1)); }
    // Forge patches Item.initializeClient in; no @Override so this also
    // compiles against plain official mappings in the manual pipeline.
    public void initializeClient(java.util.function.Consumer<net.minecraftforge.client.extensions.common.IClientItemExtensions> consumer) {
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
            () -> () -> com.nekoyukke.tarkovtacz.client.MagazineClientExtensions.register(consumer));
    }

    /** Real magazine name by family x capacity, from
     *  config/tarkovtacz/magazine_names.json (e.g. 6L31, MAG5-60).
     *  Loaded count is never in the name (mag-check spec); anvil custom
     *  names still win via ItemStack.getHoverName. */
    @Override public Component getName(ItemStack stack) {
        String fam = GunState.magFamily(stack);
        if (fam == null || fam.isEmpty()) return super.getName(stack);
        return Component.literal(MagazineNames.nameFor(fam, GunState.magCapacity(stack)));
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack mag = player.getItemInHand(hand);
        if (!Config.ENABLE_MAGAZINES.get()) return InteractionResultHolder.pass(mag);
        if (player.isShiftKeyDown()) { // unload one round
            if (!level.isClientSide) TarkovTacz.unloadOneRound(player, mag);
            return InteractionResultHolder.sidedSuccess(mag, level.isClientSide);
        }
        if (GunState.queueSize(mag) >= GunState.magCapacity(mag)) {
            if (!level.isClientSide) player.displayClientMessage(Component.translatable("msg.tarkovtacz.mag_full"), true);
            return InteractionResultHolder.fail(mag);
        }
        if (TarkovTacz.findLooseAmmoByCaliber(player, TarkovTacz.magCaliberKey(mag)) == null) {
            if (!level.isClientSide) player.displayClientMessage(Component.translatable("msg.tarkovtacz.no_loose_ammo"), true);
            return InteractionResultHolder.fail(mag);
        }
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(mag);
    }
    // Long use duration + onUseTick: holding right-click packs one round every
    // packTicksPerRound ticks until full / out of ammo / released.
    @Override public int getUseDuration(ItemStack stack) { return 72000; }
    @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.BOW; }
    @Override public void onUseTick(Level level, LivingEntity entity, ItemStack mag, int remainingTicks) {
        if (level.isClientSide || !(entity instanceof Player player)) return;
        int elapsed = getUseDuration(mag) - remainingTicks;
        int per = Math.max(1, Config.PACK_TICKS_PER_ROUND.get());
        if (elapsed <= 0 || elapsed % per != 0) return;
        if (TarkovTacz.packOneRound(player, mag)) {
            level.playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_END, SoundSource.PLAYERS, 0.5f, 1.4f);
            if (GunState.queueSize(mag) >= GunState.magCapacity(mag)
                    || TarkovTacz.findLooseAmmoByCaliber(player, TarkovTacz.magCaliberKey(mag)) == null)
                player.stopUsingItem();
        } else {
            player.stopUsingItem();
        }
    }
    @Override public ItemStack finishUsingItem(ItemStack mag, Level level, LivingEntity entity) {
        return mag;
    }
    @Override public void appendHoverText(ItemStack stack, Level level, List<Component> tip, TooltipFlag flag) {
        String fam = GunState.magFamily(stack);
        List<GunState.Round> q = GunState.queue(stack);
        tip.add(Component.translatable("tooltip.tarkovtacz.mag_family", MagazineNames.labelFor(fam)));
        String ammo = GunState.magAmmoId(stack);
        tip.add(Component.translatable("tooltip.tarkovtacz.mag_ammo", ammo == null ? "-" : ammo));
        boolean checked = GunState.peek(stack).getBoolean("checked");
        int rounds = GunState.queueSize(stack);
        if (checked || rounds == 0) tip.add(Component.translatable("tooltip.tarkovtacz.mag_count", rounds, GunState.magCapacity(stack)));
        else tip.add(Component.translatable("tooltip.tarkovtacz.mag_count_approx", approx(rounds, GunState.magCapacity(stack))));
        if (!q.isEmpty() && com.nekoyukke.tarkovtacz.Config.ENABLE_AMMO_TYPES.get())
            tip.add(Component.translatable("tooltip.tarkovtacz.next_round", q.get(0).def().displayName()));
        tip.add(Component.translatable("tooltip.tarkovtacz.condition", String.format("%.0f", GunState.condition(stack))));
        tip.add(Component.translatable("tooltip.tarkovtacz.mag_use"));
    }
    public static String approx(int n, int cap) {
        if (n == 0) return "0";
        double f = (double) n / Math.max(1, cap);
        return f < 0.34 ? "1/3" : f < 0.67 ? "1/2" : f < 0.99 ? "2/3+" : "full";
    }
}
