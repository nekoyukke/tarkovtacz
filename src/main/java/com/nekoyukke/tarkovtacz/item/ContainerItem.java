package com.nekoyukke.tarkovtacz.item;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.grid.GridMenu;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraftforge.network.NetworkHooks;
import java.util.List;
import java.util.UUID;

public class ContainerItem extends Item {
    /** Config key in item_sizes.json "containers" (e.g. "backpack"). */
    public final String kind;
    // Registration defaults, used only when the config entry is absent or
    // the config is broken, so stored contents are never squeezed out.
    private final int defaultCols, defaultRows;
    public final boolean secure;
    /** Equip slot this container fits: "rig", "backpack", or null (pouch).
     *  Size variants (small/medium/large) share the slot of their kind. */
    public final String equipKind;
    /** SICC case: the one container allowed inside the secure pouch. */
    public final boolean sicc;
    public ContainerItem(String kind, int cols, int rows, boolean secure) {
        this(kind, cols, rows, secure, equipKindOf(kind, secure));
    }
    /** Equip slot for a container kind; size variants share their kind's slot.
     *  Pouch and SICC case are never worn. */
    public static String equipKindOf(String kind, boolean secure) {
        if (secure || "sicc_case".equals(kind)) return null;
        return kind.startsWith("chest_rig") ? "rig" : "backpack";
    }
    public ContainerItem(String kind, int cols, int rows, boolean secure, String equipKind) {
        super(new Item.Properties().stacksTo(1));
        this.kind = kind; this.defaultCols = cols; this.defaultRows = rows; this.secure = secure;
        this.equipKind = equipKind;
        this.sicc = "sicc_case".equals(kind);
    }
    /** Grid dimensions from config/tarkovtacz/item_sizes.json. */
    public int cols() {
        int[] s = com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.container(kind);
        return s == null ? defaultCols : s[0];
    }
    public int rows() {
        int[] s = com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.container(kind);
        return s == null ? defaultRows : s[1];
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        // Shift+right-click: wear rig/backpack (swap with currently worn
        // one). With enableEquip=false the gesture falls through to opening
        // the grid instead (worn containers stay worn and can be removed
        // with Shift+N/B; magazine search ignores the equipped scope).
        if (player.isShiftKeyDown() && Config.ENABLE_EQUIP.get() && Config.ENABLE_GRID.get()
                && com.nekoyukke.tarkovtacz.player.PlayerData.isEquippable(stack)) {
            if (!level.isClientSide && player instanceof ServerPlayer sp
                    && com.nekoyukke.tarkovtacz.player.PlayerData.swapWithHand(sp, hand)) {
                sp.displayClientMessage(Component.translatable("msg.tarkovtacz.equipped", stack.getHoverName()), true);
                com.nekoyukke.tarkovtacz.Events.syncStatus(sp);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        if (!Config.ENABLE_GRID.get()) return InteractionResultHolder.pass(stack);
        if (!level.isClientSide && player instanceof ServerPlayer sp) {
            if (stack.getCount() > 1) { // corrupt stack: open one, return the rest
                ItemStack excess = stack.copy(); excess.setCount(stack.getCount() - 1);
                stack.setCount(1);
                com.nekoyukke.tarkovtacz.Events.giveOrOverflow(sp, excess);
            }
            // Reissue every open: copied stacks (creative pick-block etc.) share the old UUID
            // and would open whichever duplicate the menu scan finds first.
            stack.getOrCreateTag().putUUID("tarkovtacz_uuid", UUID.randomUUID());
            UUID uuid = stack.getTag().getUUID("tarkovtacz_uuid");
            NetworkHooks.openScreen(sp, new SimpleMenuProvider(
                (id, inv, p) -> new GridMenu(id, inv, hand, uuid, cols(), rows()),
                stack.getHoverName()), buf -> { buf.writeEnum(hand); buf.writeUUID(uuid); buf.writeVarInt(cols()); buf.writeVarInt(rows()); buf.writeByte(-1); });
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }
    @Override public void appendHoverText(ItemStack stack, Level level, List<Component> tip, TooltipFlag flag) {
        tip.add(Component.translatable("tooltip.tarkovtacz.grid_size", cols(), rows()));
        if (secure) tip.add(Component.translatable("tooltip.tarkovtacz.secure"));
        if (sicc) tip.add(Component.translatable("tooltip.tarkovtacz.sicc_case"));
        if (com.nekoyukke.tarkovtacz.player.PlayerData.isEquippable(stack))
            tip.add(Component.translatable("tooltip.tarkovtacz.equip_hint"));
    }
}
