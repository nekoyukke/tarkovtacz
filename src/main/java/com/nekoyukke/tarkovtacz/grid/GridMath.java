package com.nekoyukke.tarkovtacz.grid;

import java.util.ArrayList;
import java.util.List;

/** Pure grid placement logic (no Minecraft types) so it can be unit tested. */
public final class GridMath {
    private GridMath() {}
    /** Item footprints are config-clamped to 1..16; anything outside is
     *  corrupt input and must never be placed (defense in depth). */
    public static final int MAX_ITEM_DIM = 16;
    /** Grid dimensions: config containers cap at 32x32; allow headroom but
     *  never allocate an occupancy grid for absurd crafted dimensions. */
    public static final int MAX_GRID_DIM = 128;

    public record Rect(int x, int y, int w, int h) {
        public boolean overlaps(Rect o) {
            // long arithmetic: crafted w/h near Integer.MAX_VALUE must not
            // wrap around into a false "no overlap".
            return (long) x < (long) o.x + o.w && (long) o.x < (long) x + w
                && (long) y < (long) o.y + o.h && (long) o.y < (long) y + h;
        }
        public boolean contains(int px, int py) {
            return px >= x && (long) px < (long) x + w && py >= y && (long) py < (long) y + h;
        }
        public boolean validSize() {
            return w >= 1 && w <= MAX_ITEM_DIM && h >= 1 && h <= MAX_ITEM_DIM;
        }
    }
    public static Rect rect(int x, int y, int w, int h, boolean rotated) {
        return rotated ? new Rect(x, y, h, w) : new Rect(x, y, w, h);
    }
    private static boolean validGrid(int cols, int rows) {
        return cols >= 1 && cols <= MAX_GRID_DIM && rows >= 1 && rows <= MAX_GRID_DIM;
    }
    public static boolean canPlace(int cols, int rows, List<Rect> occupied, Rect candidate, int ignoreIndex) {
        if (!validGrid(cols, rows) || candidate == null || !candidate.validSize()) return false;
        if (candidate.x() < 0 || candidate.y() < 0
                || candidate.w() > cols - candidate.x()
                || candidate.h() > rows - candidate.y()) return false;
        for (int i = 0; i < occupied.size(); i++) {
            if (i == ignoreIndex || occupied.get(i) == null) continue;
            if (occupied.get(i).overlaps(candidate)) return false;
        }
        return true;
    }
    /**
     * Repair placements that became invalid (config size change, hand-edited NBT).
     * Two passes so a valid placement is never evicted by an invalid one that
     * happens to precede it: pass 1 keeps every placement that is already
     * in-bounds and non-overlapping exactly where it is; pass 2 relocates the
     * rest (rotation allowed) into whatever space remains. Only placements
     * that truly fit nowhere (or have a corrupt size) become null; the caller
     * ejects those to the player instead of losing them.
     * Rotation is encoded by swapping w/h in the returned rect.
     */
    public static List<Rect> repair(int cols, int rows, List<Rect> rects) {
        List<Rect> out = new ArrayList<>();
        for (int i = 0; i < rects.size(); i++) out.add(null);
        if (!validGrid(cols, rows)) return out;
        boolean[][] occ = new boolean[rows][cols];
        // Pass 1: keep valid placements in place.
        for (int i = 0; i < rects.size(); i++) {
            Rect r = rects.get(i);
            if (r != null && r.validSize() && fits(occ, cols, rows, r)) {
                out.set(i, r); mark(occ, r);
            }
        }
        // Pass 2: relocate the rest, largest first so big items are not
        // starved by small ones fragmenting the remaining space.
        List<Integer> pending = new ArrayList<>();
        for (int i = 0; i < rects.size(); i++)
            if (out.get(i) == null && rects.get(i) != null && rects.get(i).validSize()) pending.add(i);
        pending.sort((a, b) -> Integer.compare(
            rects.get(b).w() * rects.get(b).h(), rects.get(a).w() * rects.get(a).h()));
        for (int i : pending) {
            Rect r = rects.get(i);
            int[] spot = findSpotOcc(occ, cols, rows, r.w(), r.h());
            if (spot == null) continue; // stays null: caller ejects
            Rect moved = rect(spot[0], spot[1], r.w(), r.h(), spot[2] == 1);
            out.set(i, moved); mark(occ, moved);
        }
        return out;
    }
    private static boolean fits(boolean[][] occ, int cols, int rows, Rect r) {
        if (r.x() < 0 || r.y() < 0 || r.w() > cols - r.x() || r.h() > rows - r.y()) return false;
        for (int y = r.y(); y < r.y() + r.h(); y++)
            for (int x = r.x(); x < r.x() + r.w(); x++) if (occ[y][x]) return false;
        return true;
    }
    private static void mark(boolean[][] occ, Rect r) {
        for (int y = r.y(); y < r.y() + r.h(); y++)
            for (int x = r.x(); x < r.x() + r.w(); x++) occ[y][x] = true;
    }
    private static int[] findSpotOcc(boolean[][] occ, int cols, int rows, int w, int h) {
        if (w < 1 || w > MAX_ITEM_DIM || h < 1 || h > MAX_ITEM_DIM) return null;
        for (int rot = 0; rot <= 1; rot++) {
            if (rot == 1 && w == h) break;
            for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
                if (fits(occ, cols, rows, rect(x, y, w, h, rot == 1))) return new int[]{x, y, rot};
            }
        }
        return null;
    }
    /** Right-click half take (vanilla convention): ceil(count/2), 0 for empty. */
    public static int splitHalf(int count) {
        return count <= 0 ? 0 : (count + 1) / 2;
    }
    /** Right-click one-place: how many of carried may land on a target
     *  stack (targetCount 0 = empty cell): at most 1, never past max. */
    public static int placeOneAmount(int carriedCount, int targetCount, int maxStack) {
        if (carriedCount <= 0) return 0;
        int cap = Math.max(1, maxStack);
        return Math.min(1, Math.max(0, cap - Math.max(0, targetCount)));
    }
    /** @return {x,y,rotated?1:0} or null */
    public static int[] findSpot(int cols, int rows, List<Rect> occupied, int w, int h) {
        if (!validGrid(cols, rows)) return null;
        boolean[][] occ = new boolean[rows][cols];
        for (Rect r : occupied) {
            if (r == null) continue;
            int x0 = Math.max(0, r.x()), y0 = Math.max(0, r.y());
            // Clamp with long math so overflow sizes cannot wrap into range.
            int x1 = (int) Math.min(cols, Math.max(0L, (long) r.x() + r.w()));
            int y1 = (int) Math.min(rows, Math.max(0L, (long) r.y() + r.h()));
            for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) occ[y][x] = true;
        }
        return findSpotOcc(occ, cols, rows, w, h);
    }
}
