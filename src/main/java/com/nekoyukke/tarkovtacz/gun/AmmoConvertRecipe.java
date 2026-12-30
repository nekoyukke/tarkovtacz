package com.nekoyukke.tarkovtacz.gun;

import com.google.gson.JsonObject;
import com.tacz.guns.api.item.IAmmo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** ammo (any caliber, NBT preserved) + material -> same ammo with a bullet-head type. */
public class AmmoConvertRecipe extends ShapelessRecipe {
    private final AmmoType type;
    public AmmoConvertRecipe(ResourceLocation id, String group, CraftingBookCategory cat, ItemStack result,
                             net.minecraft.core.NonNullList<Ingredient> ingredients, AmmoType type) {
        super(id, group, cat, result, ingredients);
        this.type = type;
    }
    @Override public boolean matches(CraftingContainer inv, Level level) {
        if (!com.nekoyukke.tarkovtacz.Config.LEGACY_CRAFTING_RECIPES.get()) return false;
        if (!super.matches(inv, level)) return false;
        if (!com.nekoyukke.tarkovtacz.Config.ENABLE_AMMO_TYPES.get()) return false;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            IAmmo a = IAmmo.getIAmmoOrNull(s);
            if (a != null && !GunState.isExplosiveCaliber(String.valueOf(a.getAmmoId(s)))) {
                var v = AmmoTypes.representativeOrNull(String.valueOf(a.getAmmoId(s)), type);
                if (v == null) continue;
                String sibling = AmmoTypes.siblingAmmoId(String.valueOf(a.getAmmoId(s)), v.id());
                if (sibling == null || sibling.equals(String.valueOf(a.getAmmoId(s)))
                        || com.tacz.guns.api.TimelessAPI.getCommonAmmoIndex(
                               new ResourceLocation(sibling)).isPresent()) return true;
            }
        }
        return false;
    }
    @Override public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (IAmmo.getIAmmoOrNull(s) != null) {
                String caliber = String.valueOf(IAmmo.getIAmmoOrNull(s).getAmmoId(s));
                var v = AmmoTypes.representativeOrNull(caliber, type);
                if (v == null) return ItemStack.EMPTY;
                ItemStack out = com.nekoyukke.tarkovtacz.TarkovTacz.makeAmmoDef(caliber, v, 1);
                return out;
            }
        }
        return ItemStack.EMPTY;
    }
    @Override public RecipeSerializer<?> getSerializer() { return com.nekoyukke.tarkovtacz.TarkovTacz.AMMO_CONVERT_SERIALIZER.get(); }

    public static class Serializer implements RecipeSerializer<AmmoConvertRecipe> {
        @Override public AmmoConvertRecipe fromJson(ResourceLocation id, JsonObject json) {
            ShapelessRecipe base = RecipeSerializer.SHAPELESS_RECIPE.fromJson(id, json);
            AmmoType type = AmmoType.byId(GsonHelper.getAsString(json, "ammo_type", "fmj"));
            return new AmmoConvertRecipe(id, base.getGroup(), base.category(), base.getResultItem(RegistryAccess.EMPTY), base.getIngredients(), type);
        }
        @Nullable @Override public AmmoConvertRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            ShapelessRecipe base = RecipeSerializer.SHAPELESS_RECIPE.fromNetwork(id, buf);
            if (base == null) return null;
            AmmoType type = AmmoType.byId(buf.readUtf());
            return new AmmoConvertRecipe(id, base.getGroup(), base.category(), base.getResultItem(RegistryAccess.EMPTY), base.getIngredients(), type);
        }
        @Override public void toNetwork(FriendlyByteBuf buf, AmmoConvertRecipe recipe) {
            RecipeSerializer.SHAPELESS_RECIPE.toNetwork(buf, recipe);
            buf.writeUtf(recipe.type.id);
        }
    }
}
