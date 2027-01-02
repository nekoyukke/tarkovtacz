package com.nekoyukke.tarkovtacz.client;

import com.nekoyukke.tarkovtacz.grid.GridMath;
import com.nekoyukke.tarkovtacz.grid.GridStore;
import com.nekoyukke.tarkovtacz.grid.ItemSizes;
import com.nekoyukke.tarkovtacz.grid.LoadoutMenu;
import com.nekoyukke.tarkovtacz.grid.Nesting;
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

/** Loadout screen, left to right: character column (weapon/quick,
 *  armor, offhand, equip slots), centre tab panel (gear rig/backpack,
 *  stash, mail with an unread-count badge), right column (pockets,
 *  secure pouch, crafting). No overflow section. Grid/tab clicks send
 *  intent to the server (LoadoutClick/LoadoutTab, which also gates
 *  hidden-panel clicks); rendering reads the synced section dummies. */
@OnlyIn(Dist.CLIENT)
public class LoadoutScreen extends AbstractContainerScreen<LoadoutMenu> {
    private boolean rotated;
    private int tab;
    @SuppressWarnings("unchecked")
    private final List<GridStore.Placement>[] cached = new List[LoadoutMenu.SECTION_COUNT];

    public LoadoutScreen(LoadoutMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        imageWidth = menu.imageWidth;
        imageHeight = menu.imageHeight;
        inventoryLabelY = -1000; // sections carry their own labels
        titleLabelY = 4;
        for (int i = 0; i < cached.length; i++) cached[i] = List.of();
        tab = menu.activeTab();
    }

    private Component sectionLabel(int section) {
        return Component.translatable(switch (section) {
            case LoadoutMenu.SECTION_POCKETS -> "screen.tarkovtacz.pockets";
            case LoadoutMenu.SECTION_RIG -> "screen.tarkovtacz.rig";
            case LoadoutMenu.SECTION_BACKPACK -> "screen.tarkovtacz.backpack";
            case LoadoutMenu.SECTION_STASH -> "screen.tarkovtacz.stash";
            default -> "screen.tarkovtacz.pouch";
        });
    }

    private int[] visibleTabs() {
        int n = 0;
        for (boolean b : menu.tabAvailable) if (b) n++;
        int[] out = new int[n];
        int i = 0;
        for (int t = 0; t < menu.tabAvailable.length; t++)
            if (menu.tabAvailable[t]) out[i++] = t;
        return out;
    }
    /** Tab button rect {x,y,w,h} in screen coords, or null. */
    private int[] tabRect(int which) {
        int[] tabs = visibleTabs();
        if (tabs.length < 2 || menu.centerW <= 0) return null;
        int w = (menu.centerW - (tabs.length - 1) * 2) / tabs.length;
        for (int i = 0; i < tabs.length; i++)
            if (tabs[i] == which)
                return new int[]{leftPos + menu.centerX + i * (w + 2),
                    topPos + menu.tabY, w, 15};
        return null;
    }
    private Component tabLabel(int which) {
        return Component.translatable(switch (which) {
            case LoadoutMenu.TAB_STASH -> "screen.tarkovtacz.stash";
            case LoadoutMenu.TAB_MAIL -> "screen.tarkovtacz.tab_mail";
            default -> "screen.tarkovtacz.tab_gear";
        });
    }
    private void renderTabs(GuiGraphics g) {
        for (int which : visibleTabs()) {
            int[] r = tabRect(which);
            if (r == null) continue;
            boolean active = which == tab;
            g.fill(r[0], r[1], r[0] + r[2], r[1] + r[3],
                active ? 0xFF2A3644 : 0xFF161D24);
            g.renderOutline(r[0], r[1], r[2], r[3],
                active ? 0xFF8AA0B4 : 0xFF3A4652);
            Component label = tabLabel(which);
            g.drawString(font, label, r[0] + (r[2] - font.width(label)) / 2,
                r[1] + 4, active ? 0xFFE8EEF4 : 0xFF8A94A0, false);
            if (which == LoadoutMenu.TAB_MAIL && menu.mailTotal() > 0) {
                String badge = menu.mailTotal() > 99 ? "99+" : String.valueOf(menu.mailTotal());
                int bw = font.width(badge) + 4;
                g.fill(r[0] + r[2] - bw, r[1] - 4, r[0] + r[2], r[1] + 6, 0xFFB03A2E);
                g.drawString(font, badge, r[0] + r[2] - bw + 2, r[1] - 3, 0xFFFFFFFF, false);
            }
        }
    }
    @Override protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        int x0 = leftPos, y0 = topPos;
        g.fill(x0, y0, x0 + imageWidth, y0 + imageHeight, 0xE0101418);
        g.renderOutline(x0, y0, imageWidth, imageHeight, 0xFF3A4652);
        // column dividers + area labels (left character / centre tabs /
        // right pockets+pouch+craft)
        if (menu.centerW > 0)
            g.fill(x0 + menu.centerX - 7, y0 + 12, x0 + menu.centerX - 6,
                y0 + imageHeight - 8, 0xFF232B33);
        g.fill(x0 + menu.rightX - 7, y0 + 12, x0 + menu.rightX - 6,
            y0 + imageHeight - 8, 0xFF232B33);
        g.drawString(font, Component.translatable("screen.tarkovtacz.weapons_quick"),
            x0 + 8, y0 + menu.hotbarY - 11, 0xFFB8C4D0, false);
        g.drawString(font, Component.translatable("screen.tarkovtacz.armor"),
            x0 + 8, y0 + menu.armorY - 11, 0xFFB8C4D0, false);
        g.drawString(font, Component.translatable("screen.tarkovtacz.crafting"),
            x0 + menu.craftX, y0 + menu.craftY - 11, 0xFFB8C4D0, false);
        renderTabs(g);
        // equip slots (rig / backpack): caption inside when empty
        for (int i = 0; i < 2; i++) {
            int cx = x0 + menu.equipX[i], cy = y0 + menu.armorY;
            g.renderOutline(cx - 1, cy - 1, 18, 18, 0xFFC9A44A);
            if (menu.equipStack(i).isEmpty())
                g.drawString(font, i == 0 ? "RIG" : "BP", cx + 1, cy + 5, 0xFF8A94A0, false);
        }
        if (menu.mailEnabled && tab == LoadoutMenu.TAB_MAIL) {
            Component mailLabel = Component.translatable("screen.tarkovtacz.mail", menu.mailTotal());
            g.drawString(font, mailLabel, x0 + menu.mailX, y0 + menu.mailY - 11, 0xFFB8C4D0, false);
            if (menu.mailTotal() > LoadoutMenu.MAIL_SLOTS)
                g.drawString(font, "+" + (menu.mailTotal() - LoadoutMenu.MAIL_SLOTS),
                    x0 + menu.mailX + font.width(mailLabel) + 4, y0 + menu.mailY - 11, 0xFFCCAA55, false);
        }
        if (menu.mailEnabled && tab == LoadoutMenu.TAB_MAIL) {
            for (int i = 0; i < LoadoutMenu.MAIL_SLOTS; i++) {
                int cx = x0 + menu.mailX + (i % LoadoutMenu.MAIL_COLS) * LoadoutMenu.CELL;
                int cy = y0 + menu.mailY + (i / LoadoutMenu.MAIL_COLS) * LoadoutMenu.CELL;
                g.fill(cx, cy, cx + 17, cy + 17, 0xFF1C242C);
                g.renderOutline(cx, cy, 17, 17, 0xFF3A4652);
            }
        }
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
            if (!LoadoutMenu.sectionVisibleInTab(section, tab)) {
                cached[section] = List.of(); continue;
            }
            int cols = menu.sectionCols[section], rows = menu.sectionRows[section];
            int sx = x0 + menu.sectionX[section], sy = y0 + menu.sectionY[section];
            if (cols <= 0 || rows <= 0) { cached[section] = List.of(); continue; }
            boolean present = menu.sectionPresent(section);
            g.drawString(font, sectionLabel(section), sx, sy - 11,
                present ? 0xFFB8C4D0 : 0xFF5A646E, false);
            int[] actual = menu.actualDims(section);
            for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
                int cx = sx + x * LoadoutMenu.CELL, cy = sy + y * LoadoutMenu.CELL;
                boolean usable = x < actual[0] && y < actual[1];
                g.fill(cx, cy, cx + 17, cy + 17, usable ? 0xFF1C242C : 0xFF12181E);
                g.renderOutline(cx, cy, 17, 17, usable ? 0xFF3A4652 : 0xFF232B33);
            }
            ItemStack container = menu.sectionStack(section);
            List<GridStore.Placement> placements =
                container.isEmpty() ? List.of() : GridStore.load(container);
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
            if (!carried.isEmpty() && cell != null) {
                int[] s = ItemSizes.sizeOf(carried);
                GridMath.Rect cand = GridMath.rect(cell[0], cell[1], s[0], s[1], rotated);
                boolean ok = GridMath.canPlace(actual[0], actual[1], GridStore.rects(placements), cand, -1)
                    && Nesting.canPlaceInGrid(LoadoutMenu.sectionKind(section), carried, Nesting.siccEnabled());
                int cx = sx + cand.x() * LoadoutMenu.CELL, cy = sy + cand.y() * LoadoutMenu.CELL;
                g.fill(cx, cy, cx + cand.w() * LoadoutMenu.CELL - 1, cy + cand.h() * LoadoutMenu.CELL - 1,
                    ok ? 0x5533CC66 : 0x55CC3333);
            }
        }
    }
    private int[] cellAt(int section, double mouseX, double mouseY) {
        int gx = (int) Math.floor((mouseX - leftPos - menu.sectionX[section]) / LoadoutMenu.CELL);
        int gy = (int) Math.floor((mouseY - topPos - menu.sectionY[section]) / LoadoutMenu.CELL);
        int[] actual = menu.actualDims(section);
        return gx >= 0 && gy >= 0 && gx < actual[0] && gy < actual[1]
            ? new int[]{gx, gy} : null;
    }
    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 1) {
            // Right-click split on grid sections only (half take / one place).
            for (int section = 0; section < LoadoutMenu.SECTION_COUNT; section++) {
                if (!LoadoutMenu.sectionVisibleInTab(section, tab)) continue;
                int[] cell = cellAt(section, mouseX, mouseY);
                if (cell != null) {
                    Net.CHANNEL.sendToServer(new Net.LoadoutClick(section, cell[0], cell[1], rotated, hasShiftDown(), 1));
                    return true;
                }
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (button == 0) {
            for (int which : visibleTabs()) {
                int[] r = tabRect(which);
                if (r != null && mouseX >= r[0] && mouseX < r[0] + r[2]
                        && mouseY >= r[1] && mouseY < r[1] + r[3]) {
                    if (which != tab) {
                        tab = which;
                        Net.CHANNEL.sendToServer(new Net.LoadoutTab(tab));
                    }
                    return true;
                }
            }
            for (int i = 0; i < 2; i++) {
                int cx = leftPos + menu.equipX[i], cy = topPos + menu.armorY;
                if (mouseX >= cx - 1 && mouseX < cx + 17 && mouseY >= cy - 1 && mouseY < cy + 17) {
                    Net.CHANNEL.sendToServer(new Net.LoadoutClick(
                        LoadoutMenu.SECTION_EQUIP, i, 0, false, hasShiftDown(), 0));
                    return true;
                }
            }
            if (menu.mailEnabled && tab == LoadoutMenu.TAB_MAIL) {
                int gx = (int) Math.floor((mouseX - leftPos - menu.mailX) / LoadoutMenu.CELL);
                int gy = (int) Math.floor((mouseY - topPos - menu.mailY) / LoadoutMenu.CELL);
                if (gx >= 0 && gx < LoadoutMenu.MAIL_COLS && gy >= 0 && gy < LoadoutMenu.MAIL_ROWS) {
                    Net.CHANNEL.sendToServer(new Net.LoadoutClick(
                        LoadoutMenu.SECTION_MAIL, gy * LoadoutMenu.MAIL_COLS + gx, 0, false, hasShiftDown(), 0));
                    return true;
                }
            }
            for (int section = 0; section < LoadoutMenu.SECTION_COUNT; section++) {
                if (!LoadoutMenu.sectionVisibleInTab(section, tab)) continue;
                int[] cell = cellAt(section, mouseX, mouseY);
                if (cell != null) {
                    Net.CHANNEL.sendToServer(new Net.LoadoutClick(section, cell[0], cell[1], rotated, hasShiftDown(), 0));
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
        if (menu.mailEnabled && tab == LoadoutMenu.TAB_MAIL) {
            // Mail dummies are offscreen slots (hidden tab must not
            // show through), so items render manually here.
            for (int i = 0; i < LoadoutMenu.MAIL_SLOTS; i++) {
                ItemStack ms = menu.mailStack(i);
                if (ms.isEmpty()) continue;
                int cx = leftPos + menu.mailX + (i % LoadoutMenu.MAIL_COLS) * LoadoutMenu.CELL;
                int cy = topPos + menu.mailY + (i / LoadoutMenu.MAIL_COLS) * LoadoutMenu.CELL;
                g.renderItem(ms, cx, cy);
                g.renderItemDecorations(font, ms, cx, cy);
                if (!ms.hasTag()) continue;
                if (ms.getTag().getBoolean("tarkovtacz_mail_raw"))
                    g.drawString(font, "?", cx + 6, cy + 5, 0xFFAA88AA, false);
                else if (ms.getTag().getBoolean("tarkovtacz_mail_expired"))
                    g.drawString(font, "!", cx + 12, cy + 1, 0xFFFFAA33, false);
            }
        }
        if (menu.getCarried().isEmpty()) {
            for (int section = 0; section < LoadoutMenu.SECTION_COUNT; section++) {
                if (!LoadoutMenu.sectionVisibleInTab(section, tab)) continue;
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
        if (menu.mailEnabled && tab == LoadoutMenu.TAB_MAIL && menu.getCarried().isEmpty()) {
            int gx = (int) Math.floor((mouseX - leftPos - menu.mailX) / LoadoutMenu.CELL);
            int gy = (int) Math.floor((mouseY - topPos - menu.mailY) / LoadoutMenu.CELL);
            if (gx >= 0 && gx < LoadoutMenu.MAIL_COLS && gy >= 0 && gy < LoadoutMenu.MAIL_ROWS) {
                ItemStack ms = menu.mailStack(gy * LoadoutMenu.MAIL_COLS + gx);
                if (!ms.isEmpty()) {
                    if (ms.hasTag() && ms.getTag().getBoolean("tarkovtacz_mail_raw"))
                        g.renderTooltip(font, Component.translatable("screen.tarkovtacz.mail_unknown"), mouseX, mouseY);
                    else if (ms.hasTag() && ms.getTag().getBoolean("tarkovtacz_mail_expired"))
                        g.renderTooltip(font, java.util.List.of(ms.getHoverName(),
                            Component.translatable("screen.tarkovtacz.mail_expired")),
                            java.util.Optional.empty(), mouseX, mouseY);
                    else g.renderTooltip(font, ms, mouseX, mouseY);
                    return;
                }
            }
        }
        renderTooltip(g, mouseX, mouseY);
    }
}
