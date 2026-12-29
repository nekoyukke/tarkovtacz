package com.nekoyukke.tarkovtacz.gun;

import com.google.gson.JsonObject;
import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.item.BlankMagazineItem;
import com.tacz.guns.api.item.IAmmo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import java.util.Locale;

/** Blank magazine frame + 1 round of a caliber -> empty magazine of that caliber's default family. */
public class MagCraftRecipe extends ShapelessRecipe {
    public MagCraftRecipe(ResourceLocation id, String group, CraftingBookCategory cat, ItemStack result,
                          net.minecraft.core.NonNullList<Ingredient> ingredients) {
        super(id, group, cat, result, ingredients);
    }
    public static String familyForCaliber(String ammoId) {
        String cal = ammoId == null ? "" : ammoId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (cal.contains("556")) return "stanag";
        if (cal.contains("762x39")) return "ak762";
        if (cal.contains("545")) return "ak545";
        if (cal.contains("308") || cal.contains("762x51")) return "sr25";
        if (cal.contains("762x54")) return "svd";
        if (cal.contains("9x39")) return "vss";
        if (cal.contains("57x28")) return "p90";
        if (cal.contains("9mm") || cal.contains("9x19")) return "mp5";
        if (cal.contains("45acp") || cal.contains("45")) return "m1911";
        return FamilyTable.genericFamily(ammoId);
    }
    public static int defaultCapacity(String family) {
        return switch (family) {
            case "glock" -> 17; case "m1911" -> 7; case "usp" -> 12; case "svd" -> 10;
            case "sr25", "scarh", "fal", "g3", "vss" -> 20; case "p90" -> 50;
            default -> 30;
        };
    }
    private ItemStack findAmmo(CraftingContainer inv) {
        boolean hasBlank = false; ItemStack ammo = ItemStack.EMPTY;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem() instanceof BlankMagazineItem) hasBlank = true;
            if (IAmmo.getIAmmoOrNull(s) != null) ammo = s;
        }
        return hasBlank ? ammo : ItemStack.EMPTY;
    }
    @Override public boolean matches(CraftingContainer inv, Level level) {
        return super.matches(inv, level) && !findAmmo(inv).isEmpty();
    }
    @Override public ItemStack assemble(CraftingContainer inv, RegistryAccess access) {
        ItemStack ammo = findAmmo(inv);
        if (ammo.isEmpty()) return ItemStack.EMPTY;
        String caliber = String.valueOf(IAmmo.getIAmmoOrNull(ammo).getAmmoId(ammo));
        String family = familyForCaliber(caliber);
        return TarkovTacz.makeMagazine(family, defaultCapacity(family));
    }
    @Override public RecipeSerializer<?> getSerializer() { return TarkovTacz.MAG_CRAFT_SERIALIZER.get(); }
    public static class Serializer implements RecipeSerializer<MagCraftRecipe> {
        @Override public MagCraftRecipe fromJson(ResourceLocation id, JsonObject json) {
            ShapelessRecipe base = RecipeSerializer.SHAPELESS_RECIPE.fromJson(id, json);
            return new MagCraftRecipe(id, base.getGroup(), base.category(), base.getResultItem(RegistryAccess.EMPTY), base.getIngredients());
        }
        @Nullable @Override public MagCraftRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            ShapelessRecipe base = RecipeSerializer.SHAPELESS_RECIPE.fromNetwork(id, buf);
            if (base == null) return null;
            return new MagCraftRecipe(id, base.getGroup(), base.category(), base.getResultItem(RegistryAccess.EMPTY), base.getIngredients());
        }
        @Override public void toNetwork(FriendlyByteBuf buf, MagCraftRecipe recipe) {
            RecipeSerializer.SHAPELESS_RECIPE.toNetwork(buf, recipe);
        }
    }
}
