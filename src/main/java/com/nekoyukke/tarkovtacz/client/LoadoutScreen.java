package com.nekoyukke.tarkovtacz.client;

import com.nekoyukke.tarkovtacz.grid.GridMath;
import com.nekoyukke.tarkovtacz.grid.GridStore;
import com.nekoyukke.tarkovtacz.grid.ItemSizes;
import com.nekoyukke.tarkovtacz.grid.LoadoutMenu;
import com.nekoyukke.tarkovtacz.net.Net;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;
import java.util.List;

/** Loadout screen: weapon/quick slots, armor, pockets/rig/backpack/pouch
 *  grids, crafting and the migration overflow. Grid clicks send intent to
 *  the server (LoadoutClick); rendering reads the synced section dummies. */
@OnlyIn(Dist.CLIENT)
public class LoadoutScreen extends AbstractContainerScreen<LoadoutMenu> {
    private boolean rotated;
    @SuppressWarnings("unchecked")
    private final List<GridStore.Placement>[] cached = new List[LoadoutMenu.SECTION_COUNT];

    public LoadoutScreen(LoadoutMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        imageWidth = menu.imageWidth;
        imageHeight = menu.imageHeight;
        inventoryLabelY = -1000; // sections carry their own labels
        titleLabelY = 4;
        for (int i = 0; i < cached.length; i++) cached[i] = List.of();
    }

    private Component sectionLabel(int section) {
        return Component.translatable(switch (section) {
            case LoadoutMenu.SECTION_POCKETS -> "screen.tarkovtacz.pockets";
            case LoadoutMenu.SECTION_RIG -> "screen.tarkovtacz.rig";
            case LoadoutMenu.SECTION_BACKPACK -> "screen.tarkovtacz.backpack";
            default -> "screen.tarkovtacz.pouch";
        });
    }

    @Override protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        int x0 = leftPos, y0 = topPos;
        g.fill(x0, y0, x0 + imageWidth, y0 + imageHeight, 0xE0101418);
        g.renderOutline(x0, y0, imageWidth, imageHeight, 0xFF3A4652);
        // area labels
        g.drawString(font, Component.translatable("screen.tarkovtacz.weapons_quick"),
            x0 + 8, y0 + menu.hotbarY - 11, 0xFFB8C4D0, false);
        g.drawString(font, Component.translatable("screen.tarkovtacz.armor"),
            x0 + 8, y0 + menu.armorY - 11, 0xFFB8C4D0, false);
        g.drawString(font, Component.translatable("screen.tarkovtacz.crafting"),
            x0 + 8, y0 + menu.craftY - 11, 0xFFB8C4D0, false);
        g.drawString(font, Component.translatable("screen.tarkovtacz.overflow"),
            x0 + 8, y0 + menu.overflowY - 11, 0xFF8A94A0, false);
        // weapon/quick slot frames: weapon slots get a distinct outline
        for (int c = 0; c < 9; c++) {
            int cx = x0 + menu.hotbarX + c * LoadoutMenu.CELL, cy = y0 + menu.hotbarY;
            g.fill(cx, cy, cx + 17, cy + 17, c <= 2 ? 0xFF2A2E1C : 0xFF1C242C);
            g.renderOutline(cx, cy, 17, 17, c <= 2 ? 0xFFC9A44A : 0xFF3A4652);
            g.drawString(font, String.valueOf(c + 1), cx + 1, cy + 1, 0xFF8A94A0, false);
        }
        for (var slot : menu.slots) {
            if (slot.x < 0) continue;
            if (slot.y == menu.hotbarY && slot.x >= menu.hotbarX && slot.x < menu.hotbarX + 9 * LoadoutMenu.CELL)
                continue; // hotbar frames drawn above
            g.fill(x0 + slot.x - 1, y0 + slot.y - 1, x0 + slot.x + 17, y0 + slot.y + 17, 0xFF1C242C);
            g.renderOutline(x0 + slot.x - 1, y0 + slot.y - 1, 18, 18, 0xFF3A4652);
        }
        // grid sections
        for (int section = 0; section < LoadoutMenu.SECTION_COUNT; section++) {
            int cols = menu.sectionCols[section], rows = menu.sectionRows[section];
            int sx = x0 + menu.sectionX[section], sy = y0 + menu.sectionY[section];
            g.drawString(font, sectionLabel(section), sx, sy - 11, 0xFFB8C4D0, false);
            if (cols <= 0 || rows <= 0) continue;
            for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
                int cx = sx + x * LoadoutMenu.CELL, cy = sy + y * LoadoutMenu.CELL;
                g.fill(cx, cy, cx + 17, cy + 17, 0xFF1C242C);
                g.renderOutline(cx, cy, 17, 17, 0xFF3A4652);
            }
            ItemStack container = menu.sectionStack(section);
            List<GridStore.Placement> placements =
                container.isEmpty() && section != LoadoutMenu.SECTION_POCKETS
                    ? List.of() : GridStore.load(container);
            cached[section] = placements;
            for (GridStore.Placement p : placements) {
                if (p.isRaw()) {
                    int cx = sx + p.x * LoadoutMenu.CELL, cy = sy + p.y * LoadoutMenu.CELL;
                    g.fill(cx, cy, cx + 17, cy + 17, 0xFF33262E);
                    g.drawString(font, "?", cx + 6, cy + 5, 0xFFAA88AA, false);
                    continue;
                }
                int[] s = ItemSizes.sizeOf(p.stack);
                GridMath.Rect r = GridMath.rect(p.x, p.y, s[0], s[1], p.rotated);
                int cx = sx + r.x() * LoadoutMenu.CELL, cy = sy + r.y() * LoadoutMenu.CELL;
                g.fill(cx, cy, cx + r.w() * LoadoutMenu.CELL - 1, cy + r.h() * LoadoutMenu.CELL - 1, 0xFF2A3644);
                g.renderOutline(cx, cy, r.w() * LoadoutMenu.CELL - 1, r.h() * LoadoutMenu.CELL - 1, 0xFF8AA0B4);
                int ix = cx + (r.w() * LoadoutMenu.CELL - 16) / 2;
                int iy = cy + (r.h() * LoadoutMenu.CELL - 16) / 2;
                g.renderItem(p.stack, ix, iy);
                g.renderItemDecorations(font, p.stack, ix, iy);
            }
            // carried footprint highlight
            ItemStack carried = menu.getCarried();
            int[] cell = cellAt(section, mouseX, mouseY);
            if (!carried.isEmpty() && cell != null
                    && !(carried.getItem() instanceof com.nekoyukke.tarkovtacz.item.ContainerItem)) {
                int[] s = ItemSizes.sizeOf(carried);
                GridMath.Rect cand = GridMath.rect(cell[0], cell[1], s[0], s[1], rotated);
                boolean ok = GridMath.canPlace(cols, rows, GridStore.rects(placements), cand, -1);
                int cx = sx + cand.x() * LoadoutMenu.CELL, cy = sy + cand.y() * LoadoutMenu.CELL;
                g.fill(cx, cy, cx + cand.w() * LoadoutMenu.CELL - 1, cy + cand.h() * LoadoutMenu.CELL - 1,
                    ok ? 0x5533CC66 : 0x55CC3333);
            }
        }
    }
    private int[] cellAt(int section, double mouseX, double mouseY) {
        int gx = (int) Math.floor((mouseX - leftPos - menu.sectionX[section]) / LoadoutMenu.CELL);
        int gy = (int) Math.floor((mouseY - topPos - menu.sectionY[section]) / LoadoutMenu.CELL);
        return gx >= 0 && gy >= 0 && gx < menu.sectionCols[section] && gy < menu.sectionRows[section]
            ? new int[]{gx, gy} : null;
    }
    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            for (int section = 0; section < LoadoutMenu.SECTION_COUNT; section++) {
                int[] cell = cellAt(section, mouseX, mouseY);
                if (cell != null) {
                    Net.CHANNEL.sendToServer(new Net.LoadoutClick(section, cell[0], cell[1], rotated, hasShiftDown()));
                    return true;
                }
            }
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
        if (menu.getCarried().isEmpty()) {
            for (int section = 0; section < LoadoutMenu.SECTION_COUNT; section++) {
                int[] cell = cellAt(section, mouseX, mouseY);
                if (cell == null) continue;
                for (GridStore.Placement p : cached[section]) {
                    if (p.isRaw()) continue;
                    int[] s = ItemSizes.sizeOf(p.stack);
                    if (GridMath.rect(p.x, p.y, s[0], s[1], p.rotated).contains(cell[0], cell[1])) {
                        g.renderTooltip(font, p.stack, mouseX, mouseY);
                        return;
                    }
                }
            }
        }
        renderTooltip(g, mouseX, mouseY);
    }
}
