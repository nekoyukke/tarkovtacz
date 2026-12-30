package com.nekoyukke.tarkovtacz.item;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import java.util.List;

public class BlankMagazineItem extends Item {
    public BlankMagazineItem() { super(new Item.Properties().stacksTo(16)); }
    // Forge patches Item.initializeClient in; no @Override so this also
    // compiles against plain official mappings in the manual pipeline.
    public void initializeClient(java.util.function.Consumer<net.minecraftforge.client.extensions.common.IClientItemExtensions> consumer) {
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
            () -> () -> com.nekoyukke.tarkovtacz.client.MagazineClientExtensions.register(consumer));
    }
    @Override public void appendHoverText(ItemStack s, Level l, List<Component> tip, TooltipFlag f) {
        tip.add(Component.translatable("tooltip.tarkovtacz.blank_magazine"));
    }
}
