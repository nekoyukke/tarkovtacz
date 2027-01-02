package com.nekoyukke.tarkovtacz.client;

import com.nekoyukke.tarkovtacz.grid.GridMath;
import com.nekoyukke.tarkovtacz.grid.GridStore;
import com.nekoyukke.tarkovtacz.grid.ItemSizes;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import java.util.List;

/** Shared grid drawing for the loadout screen, the single-container
 *  grid screen and the chest grid screen: cell backgrounds, placement
 *  footprints, the carried-item highlight and hover lookup. One place
 *  for the colours/geometry so the three screens cannot drift apart. */
@OnlyIn(Dist.CLIENT)
public final class GridRender {
    private GridRender() {}

    public static final int CELL = 18;
    public static final int CELL_BG = 0xFF1C242C;
    public static final int CELL_BG_DIM = 0xFF12181E;
    public static final int CELL_BORDER = 0xFF3A4652;
    public static final int CELL_BORDER_DIM = 0xFF232B33;
    public static final int PLACEMENT_BG = 0xFF2A3644;
    public static final int PLACEMENT_BORDER = 0xFF8AA0B4;
    public static final int RAW_BG = 0xFF33262E;
    public static final int UNKNOWN_FG = 0xFFAA88AA;

    /** Cell backgrounds for a cols x rows grid at (sx, sy); cells outside
     *  the usable dims (reserved-but-absent area) render dimmed. */
    public static void cells(GuiGraphics g, int sx, int sy, int cols, int rows,
                             int usableCols, int usableRows) {
        for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
            int cx = sx + x * CELL, cy = sy + y * CELL;
            boolean usable = x < usableCols && y < usableRows;
            g.fill(cx, cy, cx + 17, cy + 17, usable ? CELL_BG : CELL_BG_DIM);
            g.renderOutline(cx, cy, 17, 17, usable ? CELL_BORDER : CELL_BORDER_DIM);
        }
    }
    public static void cells(GuiGraphics g, int sx, int sy, int cols, int rows) {
        cells(g, sx, sy, cols, rows, cols, rows);
    }

    /** One placed stack: footprint block + centred icon. Raw (unknown
     *  item) placements render as a "?" cell with no icon. */
    public static void placement(GuiGraphics g, Font font, int sx, int sy,
                                 GridStore.Placement p) {
        if (p.isRaw()) {
            int cx = sx + p.x * CELL, cy = sy + p.y * CELL;
            g.fill(cx, cy, cx + 17, cy + 17, RAW_BG);
            g.drawString(font, "?", cx + 6, cy + 5, UNKNOWN_FG, false);
            return;
        }
        int[] s = ItemSizes.sizeOf(p.stack);
        footprint(g, font, sx, sy, GridMath.rect(p.x, p.y, s[0], s[1], p.rotated), p.stack);
    }

    /** Footprint block + centred icon for an explicit rect (chest grid
     *  placements carry their own rect). */
    public static void footprint(GuiGraphics g, Font font, int sx, int sy,
                                 GridMath.Rect r, ItemStack stack) {
        int cx = sx + r.x() * CELL, cy = sy + r.y() * CELL;
        int w = r.w() * CELL - 1, h = r.h() * CELL - 1;
        g.fill(cx, cy, cx + w, cy + h, PLACEMENT_BG);
        g.renderOutline(cx, cy, w, h, PLACEMENT_BORDER);
        int ix = cx + (w - 16) / 2, iy = cy + (h - 16) / 2;
        g.renderItem(stack, ix, iy);
        g.renderItemDecorations(font, stack, ix, iy);
    }

    /** Unsearched/unknown block: dark fill + centred "?". */
    public static void unknown(GuiGraphics g, Font font, int cx, int cy, int w, int h) {
        g.fill(cx, cy, cx + w, cy + h, 0xFF14181D);
        g.renderOutline(cx, cy, w, h, CELL_BORDER);
        g.drawString(font, "?", cx + (w - font.width("?")) / 2,
            cy + (h - 8) / 2, PLACEMENT_BORDER, false);
    }

    /** Carried-item footprint highlight, green when placeable. */
    public static void highlight(GuiGraphics g, int sx, int sy,
                                 GridMath.Rect cand, boolean ok) {
        int cx = sx + cand.x() * CELL, cy = sy + cand.y() * CELL;
        g.fill(cx, cy, cx + cand.w() * CELL - 1, cy + cand.h() * CELL - 1,
            ok ? 0x5533CC66 : 0x55CC3333);
    }

    /** Grid cell under the mouse, or null outside the usable dims.
     *  Floor, not truncation: clicks just left/above the grid must not
     *  map to cell 0. */
    public static int[] cellAt(int sx, int sy, int cols, int rows,
                               double mouseX, double mouseY) {
        int gx = (int) Math.floor((mouseX - sx) / CELL);
        int gy = (int) Math.floor((mouseY - sy) / CELL);
        return gx >= 0 && gy >= 0 && gx < cols && gy < rows
            ? new int[]{gx, gy} : null;
    }

    /** Placement covering a cell (for tooltips), raw ones skipped. */
    public static GridStore.Placement placementAt(List<GridStore.Placement> placements,
                                                  int cellX, int cellY) {
        for (GridStore.Placement p : placements) {
            if (p.isRaw()) continue;
            int[] s = ItemSizes.sizeOf(p.stack);
            if (GridMath.rect(p.x, p.y, s[0], s[1], p.rotated).contains(cellX, cellY))
                return p;
        }
        return null;
    }
}
