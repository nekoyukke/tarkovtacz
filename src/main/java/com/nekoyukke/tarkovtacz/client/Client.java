package com.nekoyukke.tarkovtacz.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.grid.*;
import com.nekoyukke.tarkovtacz.gun.*;
import com.nekoyukke.tarkovtacz.net.Net;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.*;
import net.minecraftforge.client.event.*;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.lwjgl.glfw.GLFW;
import java.util.List;

@OnlyIn(Dist.CLIENT)
public final class Client {
    public static final KeyMapping CLEAR_JAM = new KeyMapping("key.tarkovtacz.clear_jam", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_U, "key.categories.tarkovtacz");
    public static final KeyMapping MAG_CHECK = new KeyMapping("key.tarkovtacz.mag_check", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Y, "key.categories.tarkovtacz");
    public static final KeyMapping OPEN_RIG = new KeyMapping("key.tarkovtacz.open_rig", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_N, "key.categories.tarkovtacz");
    public static final KeyMapping OPEN_BACKPACK = new KeyMapping("key.tarkovtacz.open_backpack", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, "key.categories.tarkovtacz");
    public static final KeyMapping CANCEL_MEDICAL = new KeyMapping("key.tarkovtacz.cancel_medical", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_X, "key.categories.tarkovtacz");
    private Client() {}
    @SubscribeEvent public static void keys(RegisterKeyMappingsEvent e) { e.register(CLEAR_JAM); e.register(MAG_CHECK); e.register(OPEN_RIG); e.register(OPEN_BACKPACK); e.register(CANCEL_MEDICAL); }
    @SubscribeEvent public static void screens(FMLClientSetupEvent e) { e.enqueueWork(() -> {
        // MenuScreens.register is private in Mojang mappings (widened by Forge AT in dev);
        // reflection keeps this compiling against plain official mappings too.
        try {
            java.lang.reflect.Method m = null;
            for (java.lang.reflect.Method mm : MenuScreens.class.getDeclaredMethods())
                // production name is SRG (m_96206_); match by signature, not name
                if (mm.getParameterCount() == 2 && java.lang.reflect.Modifier.isStatic(mm.getModifiers())
                    && mm.getParameterTypes()[0].getSimpleName().equals("MenuType")
                    && mm.getParameterTypes()[1].isInterface()) m = mm;
            if (m == null) throw new IllegalStateException("MenuScreens.register not found");
            m.setAccessible(true);
            Class<?> ctorType = m.getParameterTypes()[1];
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(Client.class.getClassLoader(),
                new Class<?>[]{ctorType}, (pr, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "toString" -> "tarkovtacz GridScreen constructor";
                            case "hashCode" -> System.identityHashCode(pr);
                            case "equals" -> pr == args[0];
                            default -> null;
                        };
                    }
                    if (args[0] instanceof ChestGridMenu cm)
                        return new ChestGridScreen(cm, (Inventory) args[1], (Component) args[2]);
                    if (args[0] instanceof LoadoutMenu lm)
                        return new LoadoutScreen(lm, (Inventory) args[1], (Component) args[2]);
                    return new GridScreen((GridMenu) args[0], (Inventory) args[1], (Component) args[2]);
                });
            m.invoke(null, TarkovTacz.GRID_MENU.get(), proxy);
            m.invoke(null, TarkovTacz.CHEST_MENU.get(), proxy);
            m.invoke(null, TarkovTacz.LOADOUT_MENU.get(), proxy);
            ChestGridScreen.clickSender = (x, y, shift, button) -> Net.CHANNEL.sendToServer(new Net.ChestClick(x, y, shift, button));
        } catch (Exception ex) { throw new RuntimeException(ex); }
    }); }
    @SubscribeEvent public static void overlays(RegisterGuiOverlaysEvent e) {
        e.registerAbove(VanillaGuiOverlay.HOTBAR.id(), "tarkovtacz_hud", (gui, g, partial, w, h) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.options.hideGui) return;
            drawStatusHud(gui, g, w, h);
            if (Net.clientWeaponSlots) {
                // Weapon slot labels above hotbar slots 1/2/3 (primary,
                // primary, sidearm); quick slots 4-9 need no label.
                String[] labels = {"1", "2", "3"};
                int hotbarX = w / 2 - 91;
                for (int i = 0; i < 3; i++) {
                    ItemStack s = mc.player.getInventory().getItem(i);
                    String text = labels[i] + (s.isEmpty() ? " -" : "");
                    g.drawString(mc.font, text, hotbarX + i * 20 + 2, h - 52,
                        mc.player.getInventory().selected == i ? 0xFFC9A44A : 0xFF8A94A0, true);
                }
            }
            ItemStack gun = mc.player.getMainHandItem();
            if (IGun.getIGunOrNull(gun) == null) return;
            GunState.Round head = GunState.headRound(gun); // head only: no full queue decode per frame
            boolean jamOn = Net.useSyncedConfig() ? Net.clientEnableJam
                : com.nekoyukke.tarkovtacz.Config.ENABLE_JAM.get();
            String jam = jamOn ? GunState.jam(gun) : null;
            boolean checked = GunState.peek(gun).getBoolean("checked");
            int total = TarkovTacz.totalRounds(gun);
            int cap = GunState.magCapacityInGun(gun);
            // standardCapacity, not raw ammo_amount: gunpacks like Tacz from
            // Tarkov put the real standard capacity in
            // extended_mag_ammo_amount[0] (base is a short magazine, often 10)
            if (cap <= 0) cap = TarkovTacz.standardCapacity(gun);
            String count = checked ? String.valueOf(total)
                : "~" + com.nekoyukke.tarkovtacz.item.MagazineItem.approx(total, Math.max(1, cap));
            boolean typesOn = Net.useSyncedConfig() ? Net.clientEnableAmmoTypes
                : com.nekoyukke.tarkovtacz.Config.ENABLE_AMMO_TYPES.get();
            String next = head == null || !typesOn
                ? "-" : head.def().shortName();
            // Fire mode normally lives in TaCZ's gun HUD; when that overlay
            // is hidden, show it here so the information is not lost.
            String fireMode = "";
            if (hideTaczGunHud()) {
                var fm = IGun.getIGunOrNull(gun).getFireMode(gun);
                if (fm != null) fireMode = fm.name() + "  ";
            }
            String text = jam != null ? "JAM: " + jam + " [U]"
                : fireMode + count + "  " + next + "  cond " + String.format("%.0f", GunState.condition(gun));
            int color = jam != null ? 0xFF5555 : 0xFFFFFF;
            g.drawString(mc.font, text, w - mc.font.width(text) - 8, h - 28, color, true);
        });
    }
    private static void drawStatusHud(Object gui, GuiGraphics g, int w, int h) {
        Minecraft mc = Minecraft.getInstance();
        // Medical treatment progress + cancel hint (movement does not
        // interrupt; only the explicit key does).
        if (mc.player != null && mc.player.isUsingItem()
                && com.nekoyukke.tarkovtacz.item.MedicalItems.isMedical(mc.player.getUseItem())
                && (Net.useSyncedConfig() ? Net.clientEnableMedicalCancel
                    : com.nekoyukke.tarkovtacz.Config.ENABLE_MEDICAL_CANCEL.get())) {
            int duration = Math.max(1, mc.player.getUseItem().getUseDuration());
            float progress = 1f - (float) mc.player.getUseItemRemainingTicks() / duration;
            int barW = 80, barX = w / 2 - barW / 2, barY = h - 72;
            g.fill(barX - 1, barY - 1, barX + barW + 1, barY + 6, 0xAA000000);
            g.fill(barX, barY, barX + (int) (barW * Math.max(0f, Math.min(1f, progress))), barY + 5, 0xFF66CC88);
            Component hint = Component.translatable("hud.tarkovtacz.cancel_medical",
                CANCEL_MEDICAL.getTranslatedKeyMessage());
            g.drawString(mc.font, hint, w / 2 - mc.font.width(hint) / 2, barY + 8, 0xFFFFFFFF, true);
        }
        int y = h - 42;
        if (Net.clientWeightKg >= 0) {
            String text = String.format("%.1f kg", Net.clientWeightKg);
            int color = Net.clientWeightKg >= Net.clientWeightHardKg ? 0xFF5555
                : Net.clientWeightKg >= Net.clientWeightSoftKg ? 0xFFCC55 : 0xAAAAAA;
            g.drawString(mc.font, text, w - mc.font.width(text) - 8, y, color, true);
            y -= 11;
        }
        float[] hp = Net.clientBodyHp;
        if (hp != null && hp.length == 7 && hp[0] >= 0) { // hp[0] < 0: limb system disabled
            String[] labels = {"HD", "TH", "ST", "AL", "AR", "LL", "LR"};
            float[] max = {35, 85, 70, 60, 60, 65, 65};
            StringBuilder sb = new StringBuilder();
            boolean anyDamage = false;
            for (int i = 0; i < 7; i++) {
                if (hp[i] < max[i] - 0.5) anyDamage = true;
                sb.append(labels[i]).append(hp[i] > 0 ? Math.max(1, (int) Math.floor(hp[i])) : 0);
                if ((Net.clientHeavyBleedMask & (1 << i)) != 0) sb.append("~~");
                else if ((Net.clientBleedMask & (1 << i)) != 0) sb.append("~");
                if ((Net.clientFractureMask & (1 << i)) != 0) sb.append("x");
                if (i < 6) sb.append(" ");
            }
            if (Net.clientPainkillerTicks > 0) sb.append(" PK").append(Net.clientPainkillerTicks / 20).append("s");
            else if (Net.clientInPain) sb.append(" PAIN");
            if (anyDamage || Net.clientBleedMask != 0 || Net.clientFractureMask != 0) {
                String text = sb.toString();
                int color = Net.clientBleedMask != 0 ? 0xFF7777 : 0xFFCC88;
                g.drawString(mc.font, text, w - mc.font.width(text) - 8, y, color, true);
            }
        }
    }
    // --- TaCZ gun HUD suppression (config: hideTaczGunHud) ---
    // TaCZ's overlay shows the exact remaining count at all times, which
    // defeats the magazine check. Cancel only that one overlay
    // (tacz:tac_gun_hud_overlay) in RenderGuiOverlayEvent.Pre; crosshair,
    // heat bar, kill amount and interact text are separate TaCZ overlays
    // and stay. This mod's HUD above remains (approximate until checked,
    // exact after, plus fire mode). No mixin; unknown/absent overlay ids
    // simply never match. TaCZ's own render.GunHUDEnable option is left
    // untouched so turning this config off restores TaCZ's HUD as-is.
    private static boolean hideTaczGunHud() {
        try { return com.nekoyukke.tarkovtacz.Config.HIDE_TACZ_GUN_HUD.get(); }
        catch (Exception e) { return false; } // client config not loaded yet
    }
    @SubscribeEvent public static void onRenderGuiOverlayPre(RenderGuiOverlayEvent.Pre e) {
        if (!hideTaczGunHud()) return;
        var id = e.getOverlay().id();
        if (ArcanaCompat.isTaczGunHudOverlay(id.getNamespace(), id.getPath()))
            e.setCanceled(true);
    }
    // --- Arcana ammo-switch UI suppression (config: disableArcanaAmmoSwitchUi) ---
    // Arcana has no config toggle for its switch wheel and its skill system
    // needs the dev build, so the supported lever left is its key mapping:
    // unbind it on this client while enabled, remember the original key in
    // config/tarkovtacz/arcana-switch-key-original.txt, and restore it when
    // the config is turned off. No mixin, no Arcana dependency: the mapping
    // is found by translation key and simply absent without Arcana.
    private static KeyMapping arcanaSwitchKey = null;
    private static boolean arcanaSwitchKeySearched = false;
    private static java.nio.file.Path arcanaKeyStore() {
        return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
            .resolve("tarkovtacz").resolve("arcana-switch-key-original.txt");
    }
    private static void suppressArcanaSwitchUi(Minecraft mc) {
        boolean disable;
        try { disable = com.nekoyukke.tarkovtacz.Config.DISABLE_ARCANA_AMMO_SWITCH_UI.get(); }
        catch (Exception e) { return; } // client config not loaded yet
        if (arcanaSwitchKey == null) {
            if (arcanaSwitchKeySearched) return;
            arcanaSwitchKeySearched = true;
            for (KeyMapping km : mc.options.keyMappings)
                if (ArcanaCompat.isSwitchAmmoKeyName(km.getName())) { arcanaSwitchKey = km; break; }
            if (arcanaSwitchKey == null) return; // Arcana absent: nothing to do
        }
        java.nio.file.Path store = arcanaKeyStore();
        if (disable) {
            while (arcanaSwitchKey.consumeClick()) { /* drop queued presses */ }
            if (!arcanaSwitchKey.isUnbound()) {
                try {
                    java.nio.file.Files.createDirectories(store.getParent());
                    java.nio.file.Files.writeString(store, arcanaSwitchKey.saveString());
                } catch (Exception ignored) { /* restore just will not survive restart */ }
                arcanaSwitchKey.setKey(InputConstants.UNKNOWN);
                KeyMapping.resetMapping();
            }
        } else if (java.nio.file.Files.exists(store)) {
            // Restore only if still unbound; if the user rebound it manually
            // while disabled, their binding wins and the stored one is stale.
            try {
                if (arcanaSwitchKey.isUnbound()) {
                    String original = java.nio.file.Files.readString(store).trim();
                    if (!original.isEmpty()) {
                        arcanaSwitchKey.setKey(InputConstants.getKey(original));
                        KeyMapping.resetMapping();
                    }
                }
                java.nio.file.Files.deleteIfExists(store);
            } catch (Exception ignored) { }
        }
    }
    /** Inventory overhaul: E opens the loadout screen instead of the
     *  vanilla inventory. The server flag arrives via StatusSync; creative
     *  inventory is a different screen class and stays vanilla. When the
     *  overhaul is off this never fires and vanilla behavior is untouched. */
    @SubscribeEvent public static void onScreenOpening(ScreenEvent.Opening e) {
        if (!Net.clientInventoryOverhaul
                && !(Net.clientConfigSynced && (Net.clientEnableStash || Net.clientEnableMail))) return;
        Minecraft mc = Minecraft.getInstance();
        // Creative/spectator keep vanilla inventory (loadout is survival UI).
        if (mc.player == null || mc.player.getAbilities().instabuild || mc.player.isSpectator()) return;
        if (e.getScreen() instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen) {
            e.setCanceled(true);
            Net.CHANNEL.sendToServer(new Net.OpenLoadout());
        }
    }
    private static boolean reloadKeyWasDown = false;
    private static long magReloadUntilTick = -1;
    @SubscribeEvent public static void onLogin(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn e) {
        reloadKeyWasDown = false; magReloadUntilTick = -1; // gameTime differs per world: stale timers must not suppress animation
    }
    @SubscribeEvent public static void onLogout(net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingOut e) {
        reloadKeyWasDown = false; magReloadUntilTick = -1;
        AmmoTypes.restoreLocal(); // server-synced definitions must not leak into singleplayer
        com.nekoyukke.tarkovtacz.gun.MagazineNames.restoreLocal();
        com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.restoreLocal();
        Net.clientWeightKg = -1; Net.clientBodyHp = null; Net.clientBleedMask = 0; Net.clientFractureMask = 0;
        Net.clientHeavyBleedMask = 0; Net.clientInPain = false;
        Net.clientPainkillerTicks = 0;
        Net.clientEquippedRig = ItemStack.EMPTY; Net.clientEquippedBackpack = ItemStack.EMPTY;
        Net.clientInventoryOverhaul = false; Net.clientWeaponSlots = false;
        Net.clientConfigSynced = false; Net.clientPrimaryTypes = null;
        Net.clientSidearmTypes = null; Net.clientMagScope = null;
        Net.clientPockets = ItemStack.EMPTY;
        Net.clientEnableMedicalCancel = true; Net.clientEnableStash = true;
        Net.clientEnableMail = true; Net.clientOffhandAllowGuns = false;
        Net.clientEnableSiccCase = true;
        Net.clientMedkitHeal = -1; Net.clientMedkitMaxCharges = -1; Net.clientPainkillerDurationTicks = -1;
    }
    @SubscribeEvent public static void clientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        suppressArcanaSwitchUi(Minecraft.getInstance());
        while (CLEAR_JAM.consumeClick()) Net.CHANNEL.sendToServer(new Net.ClearJam());
        while (MAG_CHECK.consumeClick()) Net.CHANNEL.sendToServer(new Net.MagCheck());
        boolean shift = Minecraft.getInstance().player != null && Minecraft.getInstance().player.isShiftKeyDown();
        while (OPEN_RIG.consumeClick()) Net.CHANNEL.sendToServer(new Net.EquipAction(shift ? 2 : 0));
        while (OPEN_BACKPACK.consumeClick()) Net.CHANNEL.sendToServer(new Net.EquipAction(shift ? 3 : 1));
        while (CANCEL_MEDICAL.consumeClick()) {
            Minecraft mc0 = Minecraft.getInstance();
            if (mc0.player != null && mc0.player.isUsingItem()
                    && com.nekoyukke.tarkovtacz.item.MedicalItems.isMedical(mc0.player.getUseItem())) {
                mc0.player.stopUsingItem(); // local stop: no consume on either side
                Net.CHANNEL.sendToServer(new Net.CancelMedical());
                // Right-click still held must not instantly restart the
                // treatment: clear the use key's down state until the
                // next physical press.
                mc0.options.keyUse.setDown(false);
            }
        }
        // Magazine-only reload: TaCZ refuses to start a reload (no animation, no
        // packet) when the player carries no loose ammo, because canReload only
        // looks for loose ammo / ammo boxes. Detect the reload key edge here,
        // play TaCZ's own reload animation + sound, and let the server validate
        // and perform the magazine swap. When loose ammo IS carried, TaCZ's
        // normal path already animates and reaches the server, so do nothing.
        Minecraft mc = Minecraft.getInstance();
        boolean down = mc.screen == null && mc.player != null
            && com.tacz.guns.client.input.ReloadKey.RELOAD_KEY.isDown();
        boolean pressed = down && !reloadKeyWasDown;
        reloadKeyWasDown = down;
        if (!pressed || mc.player == null || mc.level == null) return;
        var player = mc.player;
        ItemStack gun = player.getMainHandItem();
        if (IGun.getIGunOrNull(gun) == null || player.getAbilities().instabuild) return;
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) return;
        boolean magazinesOn = Net.useSyncedConfig() ? Net.clientEnableMagazines
            : com.nekoyukke.tarkovtacz.Config.ENABLE_MAGAZINES.get();
        boolean magazineFeed = magazinesOn
            && prof.magazine && "magazine".equals(prof.feed);
        String caliber0 = TarkovTacz.indexOf(gun).map(i -> String.valueOf(i.getGunData().getAmmoId())).orElse(null);
        if (prof.explosive || GunState.isExplosiveCaliber(caliber0)) return; // server never tasks explosives
        if (GunState.jam(gun) != null) return;
        String caliber = TarkovTacz.indexOf(gun).map(i -> String.valueOf(i.getGunData().getAmmoId())).orElse(null);
        boolean hasLoose = false, hasMag = false, hasStoredLoose = false;
        // Mirror the server's MagSearch scope exactly: pockets always,
        // carried containers / worn rig+backpack per magazineSearchScope
        // (equipped contents arrive via StatusSync), secure pouch never.
        // Loose ammo only counts in pockets: TaCZ's canReload cannot see
        // container contents, so container loose ammo must not suppress
        // the magazine path.
        MagSearch.Scope scope = MagSearch.Scope.fromConfig();
        java.util.List<ItemStack> pockets = new java.util.ArrayList<>(player.getInventory().items);
        pockets.add(player.getOffhandItem());
        java.util.List<ItemStack> magScan = new java.util.ArrayList<>(pockets);
        if (Net.clientPockets != null && !Net.clientPockets.isEmpty())
            for (var pl : GridStore.load(Net.clientPockets)) magScan.add(pl.stack);
        if (scope.includesCarried())
            for (ItemStack s : pockets)
                if (s.getItem() instanceof com.nekoyukke.tarkovtacz.item.ContainerItem ci && !ci.secure)
                    for (var pl : GridStore.load(s)) magScan.add(pl.stack);
        if (scope.includesEquipped())
            for (ItemStack worn : new ItemStack[]{Net.clientEquippedRig, Net.clientEquippedBackpack})
                if (worn != null && worn.getItem() instanceof com.nekoyukke.tarkovtacz.item.ContainerItem)
                    for (var pl : GridStore.load(worn)) magScan.add(pl.stack);
        for (ItemStack s : pockets) {
            var a = com.tacz.guns.api.item.IAmmo.getIAmmoOrNull(s);
            if (a != null && a.isAmmoOfGun(gun, s)) hasLoose = true;
            if (s.getItem() instanceof com.tacz.guns.api.item.IAmmoBox box
                    && box.getAmmoCount(s) > 0 && box.isAmmoBoxOfGun(gun, s)) hasLoose = true;
        }
        for (ItemStack s : magScan) {
            if (s.getItem() instanceof com.nekoyukke.tarkovtacz.item.MagazineItem
                    && !GunState.queue(s).isEmpty()
                    && FamilyTable.fits(GunState.magFamily(s), GunState.magAmmoId(s), false, prof.family, caliber))
                hasMag = true;
            var a = com.tacz.guns.api.item.IAmmo.getIAmmoOrNull(s);
            if (a != null && a.isAmmoOfGun(gun, s)) hasStoredLoose = true;
            if (s.getItem() instanceof com.tacz.guns.api.item.IAmmoBox box
                    && box.getAmmoCount(s) > 0 && box.isAmmoBoxOfGun(gun, s)) hasStoredLoose = true;
        }
        // Magazine feed: packet when TaCZ cannot start (no inventory
        // loose) but a fitting magazine or stored loose fallback exists.
        // Internal feed: packet only when loose ammo exists solely in
        // pockets/containers (TaCZ path handles inventory loose itself).
        if (hasLoose) return;
        if (magazineFeed ? !(hasMag || hasStoredLoose) : !hasStoredLoose) return;
        long now = mc.level.getGameTime();
        Net.CHANNEL.sendToServer(new Net.MagReload());
        if (now < magReloadUntilTick) return; // double-tap: server fast-reloads, keep animation running
        double seconds = TarkovTacz.indexOf(gun).map(i -> {
            var feed = i.getGunData().getReloadData().getFeed();
            return (double) (TarkovTacz.totalRounds(gun) == 0 ? feed.getEmptyTime() : feed.getTacticalTime());
        }).orElse(2.0);
        magReloadUntilTick = now + Math.max(10, Math.round(seconds * 20 * prof.reloadMul));
        com.tacz.guns.api.TimelessAPI.getGunDisplay(gun).ifPresent(display -> {
            display.getAnimationStateMachine().trigger("reload");
            com.tacz.guns.client.sound.SoundPlayManager.playReloadSound(player, display, TarkovTacz.totalRounds(gun) > 0);
        });
    }

    public static class GridScreen extends AbstractContainerScreen<GridMenu> {
        private boolean rotated;
        private List<GridStore.Placement> cachedPlacements = List.of(); // parsed once per frame in renderBg
        public GridScreen(GridMenu menu, Inventory inv, Component title) {
            super(menu, inv, title);
            imageWidth = menu.imageWidth(); imageHeight = menu.imageHeight();
            inventoryLabelY = imageHeight - 94;
        }
        @Override protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
            int x0 = leftPos, y0 = topPos;
            g.fill(x0, y0, x0 + imageWidth, y0 + imageHeight, 0xE0101418);
            // title/inventory labels are drawn by renderLabels; drawing
            // them here too double-rendered the title.
            // grid cells
            for (int y = 0; y < menu.rows; y++) for (int x = 0; x < menu.cols; x++) {
                int cx = x0 + GridMenu.GRID_X + x * GridMenu.CELL, cy = y0 + GridMenu.GRID_Y + y * GridMenu.CELL;
                g.fill(cx, cy, cx + 17, cy + 17, 0xFF1C242C);
                g.renderOutline(cx, cy, 17, 17, 0xFF3A4652);
            }
            ItemStack container = menu.containerStack();
            List<GridStore.Placement> placements = GridStore.load(container);
            cachedPlacements = placements;
            for (GridStore.Placement p : placements) {
                int[] s = ItemSizes.sizeOf(p.stack);
                GridMath.Rect r = GridMath.rect(p.x, p.y, s[0], s[1], p.rotated);
                int cx = x0 + GridMenu.GRID_X + r.x() * GridMenu.CELL, cy = y0 + GridMenu.GRID_Y + r.y() * GridMenu.CELL;
                g.fill(cx, cy, cx + r.w() * GridMenu.CELL - 1, cy + r.h() * GridMenu.CELL - 1, 0xFF2A3644);
                g.renderOutline(cx, cy, r.w() * GridMenu.CELL - 1, r.h() * GridMenu.CELL - 1, 0xFF8AA0B4);
                g.renderItem(p.stack, cx + (r.w() * GridMenu.CELL - 16) / 2, cy + (r.h() * GridMenu.CELL - 16) / 2);
                g.renderItemDecorations(font, p.stack, cx + (r.w() * GridMenu.CELL - 16) / 2, cy + (r.h() * GridMenu.CELL - 16) / 2);
            }
            // carried footprint highlight
            ItemStack carried = menu.getCarried();
            int[] cell = cellAt(mouseX, mouseY);
            if (!carried.isEmpty() && cell != null) {
                int[] s = ItemSizes.sizeOf(carried);
                GridMath.Rect cand = GridMath.rect(cell[0], cell[1], s[0], s[1], rotated);
                boolean ok = GridMath.canPlace(menu.cols, menu.rows, GridStore.rects(placements), cand, -1)
                    && Nesting.canPlaceInGrid(Nesting.kindOfContainer(container), carried, Nesting.siccEnabled());
                int cx = x0 + GridMenu.GRID_X + cand.x() * GridMenu.CELL, cy = y0 + GridMenu.GRID_Y + cand.y() * GridMenu.CELL;
                g.fill(cx, cy, cx + cand.w() * GridMenu.CELL - 1, cy + cand.h() * GridMenu.CELL - 1, ok ? 0x5533CC66 : 0x55CC3333);
            }
            // player slot backgrounds
            for (var slot : menu.slots) g.fill(x0 + slot.x - 1, y0 + slot.y - 1, x0 + slot.x + 17, y0 + slot.y + 17, 0xFF1C242C);
        }
        private int[] cellAt(double mouseX, double mouseY) {
            // floor, not truncation: clicks just left/above the grid must not map to cell 0
            int gx = (int) Math.floor((mouseX - leftPos - GridMenu.GRID_X) / GridMenu.CELL);
            int gy = (int) Math.floor((mouseY - topPos - GridMenu.GRID_Y) / GridMenu.CELL);
            return gx >= 0 && gy >= 0 && gx < menu.cols && gy < menu.rows ? new int[]{gx, gy} : null;
        }
        @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
            int[] cell = cellAt(mouseX, mouseY);
            if (cell != null && (button == 0 || button == 1)) {
                Net.CHANNEL.sendToServer(new Net.GridClick(cell[0], cell[1], rotated, hasShiftDown(), button));
                return true;
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }
        @Override public boolean keyPressed(int key, int scan, int mods) {
            if (key == GLFW.GLFW_KEY_R) { rotated = !rotated; return true; }
            return super.keyPressed(key, scan, mods);
        }
        @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
            renderBackground(g);
            super.render(g, mouseX, mouseY, partial);
            int[] cell = cellAt(mouseX, mouseY);
            if (cell != null && menu.getCarried().isEmpty()) {
                for (GridStore.Placement p : cachedPlacements) {
                    if (p.isRaw()) continue; // unknown item: preserved cell, no tooltip
                    int[] s = ItemSizes.sizeOf(p.stack);
                    if (GridMath.rect(p.x, p.y, s[0], s[1], p.rotated).contains(cell[0], cell[1])) {
                        g.renderTooltip(font, p.stack, mouseX, mouseY); break;
                    }
                }
            } else renderTooltip(g, mouseX, mouseY);
        }
    }
}
