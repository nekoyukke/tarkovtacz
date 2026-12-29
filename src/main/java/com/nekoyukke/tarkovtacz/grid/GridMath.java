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
            if (i == ignoreIndex || occupied.get(i) == null) continue;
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
        boolean[][] occ = new boolean[Math.max(0, rows)][Math.max(0, cols)];
        for (Rect r : rects) {
            if (fits(occ, cols, rows, r)) { out.add(r); mark(occ, r); continue; }
            int[] spot = findSpotOcc(occ, cols, rows, r.w(), r.h());
            if (spot == null) { out.add(null); continue; }
            Rect moved = rect(spot[0], spot[1], r.w(), r.h(), spot[2] == 1);
            out.add(moved); mark(occ, moved);
        }
        return out;
    }
    private static boolean fits(boolean[][] occ, int cols, int rows, Rect r) {
        if (r.x() < 0 || r.y() < 0 || r.x() + r.w() > cols || r.y() + r.h() > rows) return false;
        for (int y = r.y(); y < r.y() + r.h(); y++)
            for (int x = r.x(); x < r.x() + r.w(); x++) if (occ[y][x]) return false;
        return true;
    }
    private static void mark(boolean[][] occ, Rect r) {
        for (int y = r.y(); y < r.y() + r.h(); y++)
            for (int x = r.x(); x < r.x() + r.w(); x++) occ[y][x] = true;
    }
    private static int[] findSpotOcc(boolean[][] occ, int cols, int rows, int w, int h) {
        for (int rot = 0; rot <= 1; rot++) {
            if (rot == 1 && w == h) break;
            for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
                if (fits(occ, cols, rows, rect(x, y, w, h, rot == 1))) return new int[]{x, y, rot};
            }
        }
        return null;
    }
    /** @return {x,y,rotated?1:0} or null */
    public static int[] findSpot(int cols, int rows, List<Rect> occupied, int w, int h) {
        boolean[][] occ = new boolean[Math.max(0, rows)][Math.max(0, cols)];
        for (Rect r : occupied) {
            int x0 = Math.max(0, r.x()), y0 = Math.max(0, r.y());
            int x1 = Math.min(cols, r.x() + r.w()), y1 = Math.min(rows, r.y() + r.h());
            for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) occ[y][x] = true;
        }
        return findSpotOcc(occ, cols, rows, w, h);
    }
}
