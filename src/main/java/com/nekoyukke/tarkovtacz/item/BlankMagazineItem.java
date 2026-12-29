package com.nekoyukke.tarkovtacz.item;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import java.util.List;

public class BlankMagazineItem extends Item {
    public BlankMagazineItem() { super(new Item.Properties().stacksTo(16)); }
    @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
        tip.add(Component.translatable("tooltip.tarkovtacz.blank_magazine"));
    }
}
