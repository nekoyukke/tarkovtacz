package com.nekoyukke.tarkovtacz.grid;

import java.util.ArrayList;
import java.util.List;

/** Pure grid placement logic (no Minecraft types) so it can be unit tested. */
public final class GridMath {
    private GridMath() {}
    public record Rect(int x, int y, int w, int h) {
        public boolean overlaps(Rect o) { return x < o.x + o.w && o.x < x + w && y < o.y + o.h && o.y < y + h; }
        public boolean contains(int px, int py) { return px >= x && px < x + w && py >= y && py < y + h; }
    }
    public static Rect rect(int x, int y, int w, int h, boolean rotated) {
        return rotated ? new Rect(x, y, h, w) : new Rect(x, y, w, h);
    }
    public static boolean canPlace(int cols, int rows, List<Rect> occupied, Rect candidate, int ignoreIndex) {
        if (candidate.x() < 0 || candidate.y() < 0 || candidate.x() + candidate.w() > cols || candidate.y() + candidate.h() > rows) return false;
        for (int i = 0; i < occupied.size(); i++) {
            if (i == ignoreIndex) continue;
            if (occupied.get(i).overlaps(candidate)) return false;
        }
        return true;
    }
    /**
     * Repair placements that became invalid (config size change, hand-edited NBT):
     * valid ones keep their spot, invalid ones are relocated to the first free
     * spot, and ones with nowhere to go become null (caller ejects them).
     * Rotation is encoded by swapping w/h in the returned rect.
     */
    public static List<Rect> repair(int cols, int rows, List<Rect> rects) {
        List<Rect> out = new ArrayList<>();
        List<Rect> placed = new ArrayList<>();
        for (Rect r : rects) {
            if (canPlace(cols, rows, placed, r, -1)) { out.add(r); placed.add(r); continue; }
            int[] spot = findSpot(cols, rows, placed, r.w(), r.h());
            if (spot == null) { out.add(null); continue; }
            Rect moved = rect(spot[0], spot[1], r.w(), r.h(), spot[2] == 1);
            out.add(moved); placed.add(moved);
        }
        return out;
    }
    /** @return {x,y,rotated?1:0} or null */
    public static int[] findSpot(int cols, int rows, List<Rect> occupied, int w, int h) {
        for (int rot = 0; rot <= 1; rot++) {
            if (rot == 1 && w == h) break;
            for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
                if (canPlace(cols, rows, occupied, rect(x, y, w, h, rot == 1), -1)) return new int[]{x, y, rot};
            }
        }
        return null;
    }
}
