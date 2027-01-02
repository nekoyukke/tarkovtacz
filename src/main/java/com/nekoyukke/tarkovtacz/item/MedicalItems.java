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

    public static final int DEFAULT_BANDAGE_USE_TICKS = 40;       // 2s (EFT bandage)
    public static final int DEFAULT_SPLINT_USE_TICKS = 100;       // 5s
    public static final int DEFAULT_PAINKILLER_USE_TICKS = 40;    // 2s
    public static final int DEFAULT_PAINKILLER_DURATION_TICKS = 2400; // 2min
    public static final int DEFAULT_MEDKIT_USE_TICKS = 40;        // 2s (EFT AI-2)
    public static final int DEFAULT_MEDKIT_MAX_CHARGES = 100; // AI-2 HP pool (EFT)
    public static final float DEFAULT_MEDKIT_HEAL_PER_CHARGE = 50f; // max per use (EFT)

    public static volatile int bandageUseTicks = DEFAULT_BANDAGE_USE_TICKS;
    public static volatile int splintUseTicks = DEFAULT_SPLINT_USE_TICKS;
    public static volatile int painkillerUseTicks = DEFAULT_PAINKILLER_USE_TICKS;
    public static volatile int painkillerDurationTicks = DEFAULT_PAINKILLER_DURATION_TICKS;
    public static volatile int medkitUseTicks = DEFAULT_MEDKIT_USE_TICKS;
    public static volatile int medkitMaxCharges = DEFAULT_MEDKIT_MAX_CHARGES;
    public static volatile float medkitHealPerCharge = DEFAULT_MEDKIT_HEAL_PER_CHARGE;
    public static volatile int tourniquetUseTicks = 60;  // 3s (EFT CAT)
    public static volatile int cmsUseTicks = 320;        // 16s (EFT CMS)
    public static volatile int cmsMaxUses = 3;
    public static volatile double cmsCapMin = 0.25, cmsCapMax = 0.45;

    private static void msg(Player p, String key, Object... args) {
        p.displayClientMessage(Component.translatable(key, args), true);
    }

    /** True for this mod's medical items (bandage/tourniquet/splint/
     *  painkiller/medkit/CMS). */
    public static boolean isMedical(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getItem() instanceof MedicalItem;
    }
    /**
     * Cancel an in-progress treatment. Nothing is consumed at use start
     * (effect + item/pool/uses are spent in finishUsingItem only), so
     * stopping the use is a clean cancel with no refund bookkeeping.
     * Returns true when a medical use was actually cancelled.
     */
    public static boolean cancelUse(Player player) {
        if (player == null || !player.isUsingItem() || !isMedical(player.getUseItem()))
            return false;
        player.stopUsingItem();
        return true;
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
            // Charge-based items are stacksTo(1); a crafted/given count>1
            // stack would duplicate its pool/uses when one is consumed.
            if (!consumeWholeItem() && stack.getCount() > 1 && !player.getAbilities().instabuild) {
                ItemStack excess = stack.copy(); excess.setCount(stack.getCount() - 1);
                stack.setCount(1);
                com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, excess);
            }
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

    /** Stops LIGHT bleeding only (EFT bandage; heavy needs a tourniquet). */
    public static class BandageItem extends MedicalItem {
        public BandageItem() { super(8); }
        @Override protected int useTicks() { return bandageUseTicks; }
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) { return body.anyLightBleeding(); }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.no_bleeding"; }
        @Override protected SoundEvent sound() { return SoundEvents.WOOL_PLACE; }
        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            BodyHealth.Part part = body.worstBleedingPart(1, false);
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
     * AI-2 medkit (EFT): HP pool (default 100), up to medkitHealPerCharge
     * (default 50) restored per use, drawn from the pool. Pool lives in
     * stack NBT "tarkovtacz_pool"; a fresh stack is full. Old v1.4 stacks
     * with "tarkovtacz_charges" migrate at 25 HP per old charge.
     * Blacked-out parts are not healed; bleeding is not stopped (EFT).
     */
    public static class MedkitItem extends MedicalItem {
        public static final String POOL_KEY = "tarkovtacz_pool";
        public static final String CHARGES_KEY = "tarkovtacz_charges"; // v1.4 migration

        public MedkitItem() { super(1); }
        @Override protected int useTicks() { return medkitUseTicks; }
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) {
            return pool(stack) > 0 && body.hasHealableDamage();
        }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.nothing_to_heal"; }
        @Override protected SoundEvent sound() { return SoundEvents.BONE_MEAL_USE; }
        @Override protected boolean consumeWholeItem() { return false; }

        public static int pool(ItemStack stack) {
            int max = Math.max(0, medkitMaxCharges);
            if (stack == null || stack.isEmpty() || !stack.hasTag()) return max;
            // Stored pool is not clamped to the current config cap:
            // lowering medkitCharges must not permanently erase pool.
            if (stack.getTag().contains(POOL_KEY))
                return Math.max(0, Math.min(1_000_000, stack.getTag().getInt(POOL_KEY)));
            if (stack.getTag().contains(CHARGES_KEY))
                return Math.max(0, Math.min(1_000_000, stack.getTag().getInt(CHARGES_KEY) * 25));
            return max;
        }

        public static void setPool(ItemStack stack, int pool) {
            stack.getOrCreateTag().putInt(POOL_KEY,
                Math.max(0, Math.min(1_000_000, pool)));
            stack.getTag().remove(CHARGES_KEY);
        }

        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            float budget = Math.min(medkitHealPerCharge, pool(stack));
            BodyHealth.HealResult r = body.healMostDamaged(budget);
            if (r.part() == null || r.healed() <= 0) return false;
            if (!player.getAbilities().instabuild) {
                int left = pool(stack) - (int) Math.ceil(r.healed());
                if (left <= 0) stack.shrink(1);
                else setPool(stack, left);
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
            int maxPool = synced ? com.nekoyukke.tarkovtacz.net.Net.clientMedkitMaxCharges
                : Math.max(0, medkitMaxCharges);
            tip.add(Component.translatable("tooltip.tarkovtacz.medkit_ai2",
                String.format("%.0f", heal)));
            tip.add(Component.translatable("tooltip.tarkovtacz.medkit_charges",
                pool(s), maxPool));
        }
    }

    /** Tourniquet (EFT CAT/Esmarch): stops HEAVY bleeding only, leaves a
     *  fresh wound. Single use. */
    public static class TourniquetItem extends MedicalItem {
        public TourniquetItem() { super(4); }
        @Override protected int useTicks() { return tourniquetUseTicks; }
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) { return body.anyHeavyBleeding(); }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.no_heavy_bleeding"; }
        @Override protected SoundEvent sound() { return SoundEvents.WOOL_PLACE; }
        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            BodyHealth.Part part = body.worstBleedingPart(2, true);
            if (part == null || !body.stopBleeding(part)) return false;
            msg(player, "msg.tarkovtacz.tourniquet_used", Component.translatable(part.langKey()));
            return true;
        }
        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            tip.add(Component.translatable("tooltip.tarkovtacz.tourniquet"));
        }
    }

    /**
     * CMS surgical kit (EFT): restores a blacked limb/stomach to 1 HP with
     * max-HP cap rolled to cmsCapMin..cmsCapMax of original. 3 uses, 16s.
     * Uses live in stack NBT "tarkovtacz_uses"; fresh stack is full.
     */
    public static class CmsItem extends MedicalItem {
        public static final String USES_KEY = "tarkovtacz_uses";
        public CmsItem() { super(1); }
        @Override protected int useTicks() { return cmsUseTicks; }
        @Override protected boolean canUse(BodyHealth body, ItemStack stack) {
            return uses(stack) > 0 && body.firstBlackedOperablePart() != null;
        }
        @Override protected String failMsgKey() { return "msg.tarkovtacz.no_blacked_part"; }
        @Override protected SoundEvent sound() { return SoundEvents.BONE_MEAL_USE; }
        @Override protected boolean consumeWholeItem() { return false; }

        public static int uses(ItemStack stack) {
            int max = Math.max(0, cmsMaxUses);
            if (stack == null || stack.isEmpty() || !stack.hasTag()
                    || !stack.getTag().contains(USES_KEY)) return max;
            // Not clamped to current cap (config lowering must not erase uses).
            return Math.max(0, Math.min(1_000_000, stack.getTag().getInt(USES_KEY)));
        }

        @Override protected boolean applyEffect(Player player, BodyHealth body, ItemStack stack) {
            BodyHealth.Part part = body.firstBlackedOperablePart();
            if (part == null) return false;
            double lo = Math.min(cmsCapMin, cmsCapMax), hi = Math.max(cmsCapMin, cmsCapMax);
            double frac = lo + Math.random() * Math.max(0, hi - lo);
            float cap = body.surgery(part, frac);
            if (cap < 0) return false;
            if (!player.getAbilities().instabuild) {
                int left = uses(stack) - 1;
                if (left <= 0) stack.shrink(1);
                else stack.getOrCreateTag().putInt(USES_KEY, left);
            }
            msg(player, "msg.tarkovtacz.cms_used", Component.translatable(part.langKey()),
                String.format("%.0f", cap));
            return true;
        }

        @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
            tip.add(Component.translatable("tooltip.tarkovtacz.cms"));
            tip.add(Component.translatable("tooltip.tarkovtacz.cms_uses", uses(s), Math.max(0, cmsMaxUses)));
        }
    }
}
