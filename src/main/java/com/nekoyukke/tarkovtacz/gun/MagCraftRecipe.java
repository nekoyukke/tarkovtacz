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

/** Blank magazine frame(s) + 1 round of a caliber -> empty magazine of that caliber's default family. */
public class MagCraftRecipe extends ShapelessRecipe {
    public MagCraftRecipe(ResourceLocation id, String group, CraftingBookCategory cat, ItemStack result,
                          net.minecraft.core.NonNullList<Ingredient> ingredients) {
        super(id, group, cat, result, ingredients);
    }
    /** Default magazine family for a caliber, aligned with the gun-side
     *  FamilyTable estimation and the workbench magazine recipes. Calibers
     *  with no dedicated magwell fall back to the same generic family the
     *  gun-side estimator gives unknown guns of that caliber, so the result
     *  is always usable. */
    public static String familyForCaliber(String ammoId) {
        String cal = AmmoTypes.canonicalCaliber(ammoId);
        return switch (cal) {
            case "556x45", "300blk" -> "stanag";       // .300 BLK uses STANAG mags
            case "762x39" -> "ak762";
            case "545x39" -> "ak545";
            case "762x51", "68x51" -> "sr25";           // .308 / 6.8 Spear magwell
            case "762x54" -> "svd";
            case "9x39" -> "vss";
            case "57x28" -> "p90";
            case "46x30" -> "mp7";
            case "9x19" -> "mp5";
            case "45acp" -> "m1911";
            case "50ae" -> "deagle";
            case "127x55" -> "ash12";
            case "366tkm" -> "ak762";      // .366 TKM feeds from AK magazines
            case "9x21" -> "sr2";
            case "58x42" -> "qbz95";
            case "22lr" -> "sv99";
            case "50bmg" -> "ak50";
            default -> FamilyTable.genericFamily(ammoId);
        };
    }
    /** Two-frame variant for calibers shared by two common magwells:
     *  9x19 with 2 frames -> glock (1 frame -> mp5),
     *  .45 ACP with 2 frames -> ump (1 frame -> m1911). */
    public static String familyForCaliber(String ammoId, int blankCount) {
        String cal = AmmoTypes.canonicalCaliber(ammoId);
        if (blankCount >= 2 && cal.equals("9x19")) return "glock";
        if (blankCount >= 2 && cal.equals("45acp")) return "ump";
        return familyForCaliber(ammoId);
    }
    public static int defaultCapacity(String family) {
        return switch (family) {
            case "glock" -> 17; case "m1911", "deagle" -> 7; case "usp" -> 12; case "svd" -> 10;
            case "sr25", "scarh", "fal", "g3", "vss", "qsz92", "fn57", "ucp", "ash12" -> 20;
            case "mp443" -> 17; case "vks", "sv99", "vpo101" -> 10; case "ak50" -> 10;
            case "p90" -> 50;
            case "mp7" -> 40;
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
        int blanks = 0;
        for (int i = 0; i < inv.getContainerSize(); i++)
            if (inv.getItem(i).getItem() instanceof BlankMagazineItem) blanks++;
        String caliber = String.valueOf(IAmmo.getIAmmoOrNull(ammo).getAmmoId(ammo));
        String family = familyForCaliber(caliber, blanks);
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
