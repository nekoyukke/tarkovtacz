package com.nekoyukke.tarkovtacz.client;

import com.nekoyukke.tarkovtacz.grid.ChestGridMenu;
import com.nekoyukke.tarkovtacz.grid.GridMath;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import java.util.List;

/**
 * Screen for ChestGridMenu: searched items render normally, unsearched ones
 * are dark blocks with "?" (no icon, no tooltip details), overflow items sit
 * in the strip below the grid. Clicks only send intent; the server decides.
 *
 * Integration (parent):
 *  - register screen for the chest_grid MenuType (same reflection pattern as
 *    Client.screens, constructor ChestGridScreen::new);
 *  - wire clickSender to the new Net packet, e.g.
 *      ChestGridScreen.clickSender = (x, y, shift, button) ->
 *          Net.CHANNEL.sendToServer(new Net.ChestClick(x, y, shift, button));
 *    TODO(parent): Net.ChestClick does not exist yet; until wired, clicks
 *    are dropped here instead of referencing a missing class.
 */
@OnlyIn(Dist.CLIENT)
public class ChestGridScreen extends AbstractContainerScreen<ChestGridMenu> {
    /** Click intent: cellX in [0,cols), cellY in [0,rows+STRIP_ROWS)
     *  (strip rows encode overflow ordinal, see ChestGridMenu). */
    public interface ClickSender { void send(int cellX, int cellY, boolean shift, int button); }
    public static volatile ClickSender clickSender;

    private List<ChestGridMenu.Placement> cachedPlacements = List.of();

    public ChestGridScreen(ChestGridMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        imageWidth = menu.imageWidth();
        imageHeight = menu.imageHeight();
        inventoryLabelY = menu.invY() - 11;
    }

    @Override protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        int x0 = leftPos, y0 = topPos, cell = ChestGridMenu.CELL;
        g.fill(x0, y0, x0 + imageWidth, y0 + imageHeight, 0xE0101418);
        // title drawn by renderLabels (custom container name included)
        // Search status, top right; progress bar under the title.
        int revealed = menu.revealedCount(), total = menu.totalCount();
        String status = menu.isFullySearched()
            ? "Searched"
            : "Searching " + revealed + "/" + total;
        g.drawString(font, status, x0 + imageWidth - 8 - font.width(status), y0 + 5,
            menu.isFullySearched() ? 0xFF9FB4C8 : 0xFFE8C86A, false);
        int barW = menu.cols * cell - 1;
        int barX = x0 + ChestGridMenu.GRID_X, barY = y0 + 14;
        g.fill(barX, barY, barX + barW, barY + 2, 0xFF1C242C);
        int filled = menu.isFullySearched() ? barW : barW * menu.searchProgressPermille() / 1000;
        if (filled > 0) g.fill(barX, barY, barX + filled, barY + 2, 0xFFE8C86A);
        // Grid cells.
        for (int y = 0; y < menu.rows; y++) for (int x = 0; x < menu.cols; x++) {
            int cx = x0 + ChestGridMenu.GRID_X + x * cell, cy = y0 + ChestGridMenu.GRID_Y + y * cell;
            g.fill(cx, cy, cx + 17, cy + 17, 0xFF1C242C);
            g.renderOutline(cx, cy, 17, 17, 0xFF3A4652);
        }
        List<ChestGridMenu.Placement> placements = menu.placements();
        cachedPlacements = placements;
        int overflowTotal = 0;
        for (ChestGridMenu.Placement p : placements) {
            if (p.rect() == null) { overflowTotal++; continue; }
            GridMath.Rect r = p.rect();
            int cx = x0 + ChestGridMenu.GRID_X + r.x() * cell;
            int cy = y0 + ChestGridMenu.GRID_Y + r.y() * cell;
            int w = r.w() * cell - 1, h = r.h() * cell - 1;
            if (menu.isRevealed(p.slot())) {
                ItemStack stack = menu.stackAt(p.slot());
                g.fill(cx, cy, cx + w, cy + h, 0xFF2A3644);
                g.renderOutline(cx, cy, w, h, 0xFF8AA0B4);
                int ix = cx + (w - 16) / 2, iy = cy + (h - 16) / 2;
                g.renderItem(stack, ix, iy);
                g.renderItemDecorations(font, stack, ix, iy);
            } else {
                drawUnknown(g, cx, cy, w, h);
            }
        }
        // Overflow strip.
        int stripCap = menu.cols * ChestGridMenu.STRIP_ROWS;
        int pages = menu.stripPages();
        String stripLabel = "Overflow" + (pages > 1
            ? "  page " + (menu.stripPage() + 1) + "/" + pages + "   < >" : "");
        g.drawString(font, stripLabel, x0 + ChestGridMenu.GRID_X, y0 + menu.stripLabelY(), 0xFF9FB4C8, false);
        for (int y = 0; y < ChestGridMenu.STRIP_ROWS; y++) for (int x = 0; x < menu.cols; x++) {
            int cx = x0 + ChestGridMenu.GRID_X + x * cell, cy = y0 + menu.stripY() + y * cell;
            g.fill(cx, cy, cx + 17, cy + 17, 0xFF181E26);
            g.renderOutline(cx, cy, 17, 17, 0xFF2E3947);
        }
        int seen = 0;
        int pageStart = menu.stripPage() * stripCap;
        for (ChestGridMenu.Placement p : placements) {
            if (p.rect() != null) continue;
            int ordinal = seen++ - pageStart;
            if (ordinal < 0) continue;
            if (ordinal >= stripCap) break;
            int cx = x0 + ChestGridMenu.GRID_X + (ordinal % menu.cols) * cell;
            int cy = y0 + menu.stripY() + (ordinal / menu.cols) * cell;
            if (menu.isRevealed(p.slot())) {
                ItemStack stack = menu.stackAt(p.slot());
                g.fill(cx, cy, cx + 17, cy + 17, 0xFF2A3644);
                g.renderOutline(cx, cy, 17, 17, 0xFF8AA0B4);
                g.renderItem(stack, cx, cy);
                g.renderItemDecorations(font, stack, cx, cy);
            } else {
                drawUnknown(g, cx, cy, 17, 17);
            }
        }
        // Player slot backgrounds (container slots are offscreen, skip them).
        for (var slot : menu.slots) {
            if (slot.x < 0) continue;
            g.fill(x0 + slot.x - 1, y0 + slot.y - 1, x0 + slot.x + 17, y0 + slot.y + 17, 0xFF1C242C);
        }
    }

    private void drawUnknown(GuiGraphics g, int cx, int cy, int w, int h) {
        g.fill(cx, cy, cx + w, cy + h, 0xFF14181D);
        g.renderOutline(cx, cy, w, h, 0xFF3A4652);
        String q = "?";
        g.drawString(font, q, cx + (w - font.width(q)) / 2, cy + (h - 8) / 2, 0xFF8AA0B4, false);
    }

    /** @return {cellX, cellY} with cellY in [0, rows+STRIP_ROWS), or null. */
    private int[] cellAt(double mouseX, double mouseY) {
        int cell = ChestGridMenu.CELL;
        int gx = (int) Math.floor((mouseX - leftPos - ChestGridMenu.GRID_X) / cell);
        if (gx < 0 || gx >= menu.cols) return null;
        int gy = (int) Math.floor((mouseY - topPos - ChestGridMenu.GRID_Y) / cell);
        if (gy >= 0 && gy < menu.rows) return new int[]{gx, gy};
        int sy = (int) Math.floor((mouseY - topPos - menu.stripY()) / cell);
        if (sy >= 0 && sy < ChestGridMenu.STRIP_ROWS) return new int[]{gx, menu.rows + sy};
        return null;
    }

    private ChestGridMenu.Placement placementAt(int[] cellPos) {
        if (cellPos == null) return null;
        if (cellPos[1] < menu.rows) {
            for (ChestGridMenu.Placement p : cachedPlacements)
                if (p.rect() != null && p.rect().contains(cellPos[0], cellPos[1])) return p;
            return null;
        }
        int ordinal = menu.stripPage() * menu.stripCapacity()
            + (cellPos[1] - menu.rows) * menu.cols + cellPos[0];
        int seen = 0;
        for (ChestGridMenu.Placement p : cachedPlacements) {
            if (p.rect() != null) continue;
            if (seen++ == ordinal) return p;
        }
        return null;
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // Overflow page buttons in the strip label row ("< >" at its end).
        if (button == 0 && menu.stripPages() > 1) {
            int labelY = topPos + menu.stripLabelY();
            if (mouseY >= labelY && mouseY < labelY + 10) {
                String label = "Overflow  page " + (menu.stripPage() + 1) + "/" + menu.stripPages() + "   ";
                int ltX = leftPos + ChestGridMenu.GRID_X + font.width(label);
                ClickSender sender = clickSender;
                if (sender != null && mouseX >= ltX && mouseX < ltX + font.width("<"))
                    { sender.send(-1, 0, false, 0); return true; }
                if (sender != null && mouseX >= ltX + font.width("< ")
                        && mouseX < ltX + font.width("< >"))
                    { sender.send(-2, 0, false, 0); return true; }
            }
        }
        int[] cellPos = cellAt(mouseX, mouseY);
        if (cellPos != null && (button == 0 || button == 1)) {
            ClickSender sender = clickSender;
            if (sender != null) sender.send(cellPos[0], cellPos[1], hasShiftDown(), button);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderBackground(g);
        super.render(g, mouseX, mouseY, partial);
        ChestGridMenu.Placement hovered = placementAt(cellAt(mouseX, mouseY));
        if (hovered != null && menu.getCarried().isEmpty()) {
            if (menu.isRevealed(hovered.slot()))
                g.renderTooltip(font, menu.stackAt(hovered.slot()), mouseX, mouseY);
            else
                g.renderTooltip(font, Component.literal("Unsearched item"), mouseX, mouseY);
        } else {
            renderTooltip(g, mouseX, mouseY);
        }
    }
}
