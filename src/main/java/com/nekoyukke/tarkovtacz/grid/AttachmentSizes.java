package com.nekoyukke.tarkovtacz.grid;

import com.nekoyukke.tarkovtacz.Config;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Extra grid width from a gun's installed attachments (a suppressor makes
 * the gun one cell longer, etc.). Pure table logic is separated from the
 * TaCZ lookup so it can be unit tested without Minecraft registries.
 *
 * Table format (Config.ATTACHMENT_SIZE_BONUS): "<typeOrKeyword>=<cells>".
 * Type keys are muzzle/stock/scope/grip/laser/extended_mag. Any other key
 * is a keyword matched as a substring of the attachment id path; the longest
 * matching keyword wins over the type entry (so suppressor=1 beats muzzle=0,
 * and suppressor=0 would beat muzzle=1). Later lines override earlier ones.
 * Built-in (non-removable) attachments are not counted: their length is
 * already part of the gun's base footprint.
 *
 * ItemSizes integration (parent): add {@link #cacheKeyPart} to the size
 * cache key for guns, and apply {@link #applyBonus} to the profile/type
 * base size. Config SIZE_OVERRIDES should stay final (no bonus) as the
 * explicit escape hatch. A gun already placed in a grid that grows via a
 * config change is handled by GridMenu.sanitize -> GridMath.repair
 * (relocate, else eject to inventory/drop; never trapped or lost), but
 * sanitize only runs on grid click / shift-click, so the open screen can
 * render an overflowing footprint until the first interaction.
 */
public final class AttachmentSizes {
    private AttachmentSizes() {}

    /** Mirrors the Config.ATTACHMENT_SIZE_BONUS default. */
    public static final List<String> DEFAULT_LINES =
        List.of("suppressor=1", "silencer=1", "long=1", "barrel=1", "muzzle=0", "stock=0");

    private static final Set<String> TYPE_KEYS =
        Set.of("scope", "muzzle", "stock", "grip", "laser", "extended_mag", "none");
    private static final AttachmentType[] COUNTED = {
        AttachmentType.SCOPE, AttachmentType.MUZZLE, AttachmentType.STOCK,
        AttachmentType.GRIP, AttachmentType.LASER, AttachmentType.EXTENDED_MAG
    };

    // ---------- pure table logic ----------

    /** Parse "<key>=<cells>" lines; invalid lines skipped, cells clamped to
     *  [-2, 4] per attachment, keys lowercased. */
    public static Map<String, Integer> parseBonusTable(List<? extends String> lines) {
        Map<String, Integer> table = new LinkedHashMap<>();
        if (lines == null) return table;
        for (String line : lines) {
            if (line == null) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            if (key.isEmpty()) continue;
            try {
                int cells = Integer.parseInt(line.substring(eq + 1).trim());
                table.put(key, Math.max(-2, Math.min(4, cells)));
            } catch (NumberFormatException ignored) { /* skip malformed line */ }
        }
        return table;
    }

    public static boolean isEmptyAttachmentId(String attachmentId) {
        return attachmentId == null || attachmentId.isBlank()
            || attachmentId.equals("empty") || attachmentId.endsWith(":empty");
    }

    /**
     * Width bonus for one installed attachment. Keyword beats the type
     * entry; no match = 0. Keywords match whole id tokens (split on
     * '_'/'-') or a token prefix, never a bare substring: "long" matches
     * long_barrel / longbarrel but not belong_x, and long_suppressor
     * counts once (longest keyword wins), not long+suppressor stacked.
     */
    public static int bonusFor(AttachmentType type, String attachmentId, Map<String, Integer> table) {
        if (type == null || type == AttachmentType.NONE || table == null || table.isEmpty()) return 0;
        if (isEmptyAttachmentId(attachmentId)) return 0;
        String path = attachmentId.substring(attachmentId.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT);
        String[] tokens = path.split("[_\\-]+");
        String bestKey = null;
        for (String key : table.keySet()) {
            if (TYPE_KEYS.contains(key)) continue;
            boolean hit = false;
            for (String token : tokens) if (token.equals(key) || token.startsWith(key)) { hit = true; break; }
            if (hit && (bestKey == null || key.length() > bestKey.length())) bestKey = key;
        }
        if (bestKey != null) return table.get(bestKey);
        return table.getOrDefault(type.name().toLowerCase(Locale.ROOT), 0);
    }

    /** New {w,h} with the width bonus applied; base is never mutated (it may
     *  be a cached/shared array from ItemSizes or Profile). */
    public static int[] applyBonus(int[] base, int bonus) {
        int w = Math.max(1, Math.min(16, base[0] + bonus));
        return new int[]{w, base[1]};
    }

    // ---------- current table (override > config > default) ----------

    private record Parsed(List<String> lines, Map<String, Integer> table, int fingerprint) {}
    private static volatile List<String> overrideLines;
    private static volatile Parsed cached;

    /** Test/manual override of the bonus table; null restores config/default. */
    public static void setTableOverride(List<String> lines) {
        overrideLines = lines == null ? null : List.copyOf(lines);
        cached = null;
    }

    private static Parsed current() {
        List<String> lines = overrideLines;
        if (lines == null) {
            try { lines = List.copyOf(Config.ATTACHMENT_SIZE_BONUS.get()); }
            catch (RuntimeException e) { lines = DEFAULT_LINES; } // config not loaded yet
        }
        Parsed p = cached;
        if (p == null || !p.lines().equals(lines)) {
            p = new Parsed(lines, parseBonusTable(lines), lines.hashCode());
            cached = p;
        }
        return p;
    }
    /** The table currently in effect (unmodifiable view semantics: do not mutate). */
    public static Map<String, Integer> currentTable() { return current().table(); }
    public static int bonusFor(AttachmentType type, String attachmentId) {
        return bonusFor(type, attachmentId, current().table());
    }

    // ---------- gun lookup ----------

    /** Total width bonus from all installed attachments, clamped to [-2, 6]. */
    public static int widthBonus(ItemStack gunStack, Map<String, Integer> table) {
        IGun gun = IGun.getIGunOrNull(gunStack);
        if (gun == null) return 0;
        int sum = 0;
        for (AttachmentType type : COUNTED) {
            ResourceLocation id;
            try {
                id = gun.getAttachmentId(gunStack, type);
                // Built-in attachments (e.g. VSS integral suppressor) are
                // already part of the gun's base footprint: never counted.
                ResourceLocation builtin = gun.getBuiltInAttachmentId(gunStack, type);
                if (id != null && id.equals(builtin)) continue;
            } catch (RuntimeException e) { continue; } // corrupt attachment NBT: treat as none
            sum += bonusFor(type, id == null ? null : id.toString(), table);
        }
        return Math.max(-2, Math.min(6, sum));
    }
    public static int widthBonus(ItemStack gunStack) { return widthBonus(gunStack, current().table()); }

    /** Convenience: base footprint with this gun's attachment bonus applied. */
    public static int[] sizedWithAttachments(int[] base, ItemStack gunStack) {
        return applyBonus(base, widthBonus(gunStack));
    }

    /**
     * Cache-key fragment for ItemSizes: bonus-table fingerprint plus every
     * installed attachment id in fixed type order. Both parts are required:
     * without the ids, installing a suppressor hits the stale cached size;
     * without the fingerprint, editing the config table does. Empty string
     * for non-guns.
     */
    public static String cacheKeyPart(ItemStack gunStack) {
        IGun gun = IGun.getIGunOrNull(gunStack);
        if (gun == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(current().fingerprint());
        for (AttachmentType type : COUNTED) {
            sb.append('|');
            try {
                ResourceLocation id = gun.getAttachmentId(gunStack, type);
                sb.append(id == null ? "-" : id.toString());
            } catch (RuntimeException e) { sb.append('-'); }
        }
        return sb.toString();
    }
}
