package com.nekoyukke.tarkovtacz.gun;

import com.google.gson.JsonObject;
import com.nekoyukke.tarkovtacz.item.MagazineItem;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** Empty magazine + material -> larger capacity magazine (family/condition preserved). Loaded mags rejected. */
public class MagUpgradeRecipe extends ShapelessRecipe {
    private final int capacity;
    public MagUpgradeRecipe(ResourceLocation id, String group, CraftingBookCategory cat, ItemStack result,
                            net.minecraft.core.NonNullList<Ingredient> ingredients, int capacity) {
        super(id, group, cat, result, ingredients);
        this.capacity = capacity;
    }
    private ItemStack findMag(CraftingContainer inv) {
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem() instanceof MagazineItem) return s;
        }
        return ItemStack.EMPTY;
    }
    /** Upgrade only upward and never past the family capacity cap. */
    public static boolean canUpgrade(String family, int current, int target, int familyCap) {
        return current < target && target <= familyCap;
    }
    @Override public boolean matches(CraftingContainer inv, Level level) {
        if (!super.matches(inv, level)) return false;
        ItemStack mag = findMag(inv);
        return !mag.isEmpty() && GunState.queue(mag).isEmpty()
            && canUpgrade(GunState.magFamily(mag), GunState.magCapacity(mag), capacity,
                          Profile.familyCap(GunState.magFamily(mag)));
    }
    @Override public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
        ItemStack mag = findMag(inv);
        if (mag.isEmpty()) return ItemStack.EMPTY;
        ItemStack out = mag.copy(); out.setCount(1);
        GunState.tag(out).putInt("capacity", capacity);
        GunState.tag(out).putBoolean("checked", true);
        return out;
    }
    @Override public RecipeSerializer<?> getSerializer() { return com.nekoyukke.tarkovtacz.TarkovTacz.MAG_UPGRADE_SERIALIZER.get(); }

    public static class Serializer implements RecipeSerializer<MagUpgradeRecipe> {
        @Override public MagUpgradeRecipe fromJson(ResourceLocation id, JsonObject json) {
            ShapelessRecipe base = RecipeSerializer.SHAPELESS_RECIPE.fromJson(id, json);
            int cap = GsonHelper.getAsInt(json, "capacity", 40);
            return new MagUpgradeRecipe(id, base.getGroup(), base.category(), base.getResultItem(RegistryAccess.EMPTY), base.getIngredients(), cap);
        }
        @Nullable @Override public MagUpgradeRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            ShapelessRecipe base = RecipeSerializer.SHAPELESS_RECIPE.fromNetwork(id, buf);
            if (base == null) return null;
            return new MagUpgradeRecipe(id, base.getGroup(), base.category(), base.getResultItem(RegistryAccess.EMPTY), base.getIngredients(), buf.readVarInt());
        }
        @Override public void toNetwork(FriendlyByteBuf buf, MagUpgradeRecipe recipe) {
            RecipeSerializer.SHAPELESS_RECIPE.toNetwork(buf, recipe);
            buf.writeVarInt(recipe.capacity);
        }
    }
}
