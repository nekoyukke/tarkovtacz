package com.nekoyukke.tarkovtacz.client;

import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;

import java.util.function.Consumer;

/** Client-only item extensions for magazine items (3D renderer). */
@OnlyIn(Dist.CLIENT)
public final class MagazineClientExtensions {
    private MagazineClientExtensions() {}

    public static void register(Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new IClientItemExtensions() {
            @Override
            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                return MagazineRenderer.get();
            }
        });
    }
}
