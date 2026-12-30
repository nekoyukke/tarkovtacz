package com.nekoyukke.tarkovtacz.item;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.health.BodyHealth;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Medical items acting on {@link BodyHealth} (stored in player
 * persistentData under BodyHealth.KEY). Class definitions only — the parent
 * registers them, suggested ids: bandage, splint, painkiller, medkit_ai2.
 *
 * Use is hold-right-click: use duration ticks, effect applied server-side
 * in finishUsingItem, item consumed only when the effect actually applied.
 * Usability is gated on the server only (the client has no synced body
 * state yet, so it always plays the use animation; once the parent syncs
 * BodyHealth to the client for the HUD, canUse can gate both sides).
 *
 * Tunables are volatile statics with DEFAULT_* constants so the parent can
 * drive them from Config on load/reload without editing this file.
 */
public final class MedicalItems {
    private MedicalItems() {}

    public static final int DEFAULT_BANDAGE_USE_TICKS = 60;       // 3s
    public static final int DEFAULT_SPLINT_USE_TICKS = 100;       // 5s
    public static final int DEFAULT_PAINKILLER_USE_TICKS = 40;    // 2s
    public static final int DEFAULT_PAINKILLER_DURATION_TICKS = 2400; // 2min
    public static final int DEFAULT_MEDKIT_USE_TICKS = 80;        // 4s
    public static final int DEFAULT_MEDKIT_MAX_CHARGES = 5;
    public static final float DEFAULT_MEDKIT_HEAL_PER_CHARGE = 25f;

    public static volatile int bandageUseTicks = DEFAULT_BANDAGE_USE_TICKS;
    public static volatile int splintUseTicks = DEFAULT_SPLINT_USE_TICKS;
    public static volatile int painkillerUseTicks = DEFAULT_PAINKILLER_USE_TICKS;
    public static volatile int painkillerDurationTicks = DEFAULT_PAINKILLER_DURATION_TICKS;
    public static volatile int medkitUseTicks = DEFAULT_MEDKIT_USE_TICKS;
    public static volatile int medkitMaxCharges = DEFAULT_MEDKIT_MAX_CHARGES;
    public static volatile float medkitHealPerCharge = DEFAULT_MEDKIT_HEAL_PER_CHARGE;

    private static void msg(Player p, String key, Object... args) {
        p.displayClientMessage(Component.translatable(key, args), true);
    }

    private abstract static class MedicalItem extends Item {
        protected MedicalItem(int stackSize) { super(new Item.Properties().stacksTo(stackSize)); }

        protected abstract int useTicks();
        protected abstract boolean canUse(BodyHealth body, ItemStack stack);
        /** Lang key sent when canUse fails, or null for silent fail. */
        protected abstract String failMsgKey();
        /** Apply the effect (server only). Return true when it did something. */
        protected abstract boolean applyEffect(Player player, BodyHealth body, ItemStack stack);
        protected abstract SoundEvent sound();
        protected UseAnim anim() { return UseAnim.BOW; }
        /** Medkit overrides: consumption is charge-based, handled in finishUsingItem. */
        protected boolean consumeWholeItem() { return true; }

        @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            ItemStack stack = player.getItemInHand(hand);
            if (!Config.ENABLE_LIMB_DAMAGE.get() || player.isSpectator())
                return InteractionResultHolder.fail(stack);
            if (!level.isClientSide) {
                BodyHealth body = BodyHealth.load(player);
                if (!canUse(body, stack)) {
                    if (failMsgKey() != null) msg(player, failMsgKey());
                    return InteractionResultHolder.fail(stack);
                }
            }
            player.startUsingItem(hand);
            return InteractionResultHolder.consume(stack);
        }

        @Override public int getUseDuration(ItemStack stack) { return Math.max(1, useTicks()); }
        @Override public UseAnim getUseAnimation(ItemStack stack) { return anim(); }

        @Override public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
            if (level.isClientSide || !(entity instanceof Player player)) return stack;
            if (!Config.ENABLE_LIMB_DAMAGE.get() || player.isSpectator() || !player.isAlive()) return stack;
            BodyHealth body = BodyHealth.load(player);
            if (!canUse(body, stack) || !applyEffect(player, body, stack)) {
                if (failMsgKey() != null) msg(player, failMsgKey());
                return stack;
            }
            BodyHealth.save(player, body);
            if (player instanceof net.minecraft.server.level.ServerPlayer sp)
                com.nekoyukke.tarkovtacz.Events.syncStatus(sp); // HUD must not lag the treatment
            level.playSound(null, player.blockPosition(), sound(), SoundSource.PLAYERS, 0.7f, 1.0f);
            if (!player.getAbilities().instabuild && consumeWholeItem()) stack.shrink(1);
            return stack;
        }
    }

    /** Stops bleeding on the worst bleeding part (thorax first). */
    public static class BandageItem extends MedicalItem {
        public BandageItem() { super(8); }
        @Override protected int useTicks() { return bandageUseTicks; }
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) { return body.anyBleeding(); }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.no_bleeding"; }
        @Override protected SoundEvent sound() { return SoundEvents.WOOL_PLACE; }
        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            BodyHealth.Part part = body.worstBleedingPart();
            if (part == null || !body.stopBleeding(part)) return false;
            msg(player, "msg.tarkovtacz.bandage_used", Component.translatable(part.langKey()));
            return true;
        }
        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            tip.add(Component.translatable("tooltip.tarkovtacz.bandage"));
        }
    }

    /** Heals one fracture, legs before arms. Does not restore blacked-out HP. */
    public static class SplintItem extends MedicalItem {
        public SplintItem() { super(4); }
        @Override protected int useTicks() { return splintUseTicks; }
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) { return body.hasSplintableFracture(); }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.no_fracture"; }
        @Override protected SoundEvent sound() { return SoundEvents.STONE_PLACE; }
        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            BodyHealth.Part part = body.firstFracturedPart();
            if (part == null || !body.healFracture(part)) return false;
            msg(player, "msg.tarkovtacz.splint_used", Component.translatable(part.langKey()));
            return true;
        }
        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            tip.add(Component.translatable("tooltip.tarkovtacz.splint"));
        }
    }

    /**
     * Suppresses fracture/blacked-limb penalties while active
     * (BodyHealth.limbSpeedMultiplier / aimSwayMultiplier). Always usable,
     * including pre-medding before a fight. Parent must tick the countdown
     * (BodyHealth.tickPainkiller + save) or store an expiry instead.
     */
    public static class PainkillerItem extends MedicalItem {
        public PainkillerItem() { super(8); }
        @Override protected int useTicks() { return painkillerUseTicks; }
        /** Re-dosing while most of the previous dose remains only wastes
         *  the item (applyPainkiller takes the max): refuse above 75%. */
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) {
            return body.painkillerTicks() < painkillerDurationTicks * 3 / 4;
        }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.painkiller_active"; }
        @Override protected SoundEvent sound() { return SoundEvents.GENERIC_DRINK; }
        @Override protected UseAnim anim() { return UseAnim.DRINK; }
        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            int remaining = body.applyPainkiller(painkillerDurationTicks);
            msg(player, "msg.tarkovtacz.painkiller_used", remaining / 20);
            return true;
        }
        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            int ticks = l != null && l.isClientSide
                && com.nekoyukke.tarkovtacz.net.Net.clientPainkillerDurationTicks > 0
                ? com.nekoyukke.tarkovtacz.net.Net.clientPainkillerDurationTicks : painkillerDurationTicks;
            tip.add(Component.translatable("tooltip.tarkovtacz.painkiller", ticks / 20));
        }
    }

    /**
     * AI-2 style medkit: each charge heals the most-damaged healable part.
     * Charges live in stack NBT "tarkovtacz_charges"; a fresh stack (no tag)
     * is full. Blacked-out parts are not healed.
     */
    public static class MedkitItem extends MedicalItem {
        public static final String CHARGES_KEY = "tarkovtacz_charges";

        public MedkitItem() { super(1); }
        @Override protected int useTicks() { return medkitUseTicks; }
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) {
            return charges(stack) > 0 && body.hasHealableDamage();
        }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.nothing_to_heal"; }
        @Override protected SoundEvent sound() { return SoundEvents.BONE_MEAL_USE; }
        @Override protected boolean consumeWholeItem() { return false; }

        public static int charges(ItemStack stack) {
            if (stack == null || stack.isEmpty() || !stack.hasTag()
                    || !stack.getTag().contains(CHARGES_KEY))
                return Math.max(0, medkitMaxCharges);
            return Math.max(0, Math.min(Math.max(0, medkitMaxCharges),
                stack.getTag().getInt(CHARGES_KEY)));
        }

        public static void setCharges(ItemStack stack, int charges) {
            stack.getOrCreateTag().putInt(CHARGES_KEY,
                Math.max(0, Math.min(Math.max(0, medkitMaxCharges), charges)));
        }

        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            BodyHealth.HealResult r = body.healMostDamaged(medkitHealPerCharge);
            if (r.part() == null || r.healed() <= 0) return false;
            if (!player.getAbilities().instabuild) {
                int left = charges(stack) - 1;
                if (left <= 0) stack.shrink(1);
                else setCharges(stack, left);
            }
            msg(player, "msg.tarkovtacz.medkit_used",
                Component.translatable(r.part().langKey()),
                String.format("%.0f", r.healed()));
            return true;
        }

        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            boolean synced = l != null && l.isClientSide
                && com.nekoyukke.tarkovtacz.net.Net.clientMedkitMaxCharges > 0;
            float heal = synced ? com.nekoyukke.tarkovtacz.net.Net.clientMedkitHeal : medkitHealPerCharge;
            int maxCharges = synced ? com.nekoyukke.tarkovtacz.net.Net.clientMedkitMaxCharges
                : Math.max(0, medkitMaxCharges);
            tip.add(Component.translatable("tooltip.tarkovtacz.medkit_ai2",
                String.format("%.0f", heal)));
            tip.add(Component.translatable("tooltip.tarkovtacz.medkit_charges",
                charges(s), maxCharges));
        }
    }
}
