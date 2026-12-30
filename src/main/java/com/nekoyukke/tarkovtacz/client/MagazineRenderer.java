package com.nekoyukke.tarkovtacz.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.gun.GunState;
import com.nekoyukke.tarkovtacz.item.BlankMagazineItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * 3D magazine item renderer (Forge custom item renderer, no mixin).
 *
 * The body is a short stack of boxes following a curved spine, so family
 * and capacity read as shape: pistol magazines are slim and nearly
 * straight, AK magazines sweep more, 40/60-rounders are longer, and
 * 75/100-round drums are bulkier. A loaded magazine shows a cartridge in
 * the feed lips; an empty one shows the dark mouth and follower. The side
 * witness strip shows the fill level, quantized to the magazine-check
 * buckets while unchecked so it does not leak the exact count.
 *
 * Geometry is ~30 boxes with no per-frame allocation beyond the pose
 * stack the caller already provides; queue length is read from the NBT
 * list size, never decoded.
 */
@OnlyIn(Dist.CLIENT)
public final class MagazineRenderer extends BlockEntityWithoutLevelRenderer {
    private static MagazineRenderer instance;

    // Near-white vanilla texture tinted per-vertex: gives the entity
    // lighting model without shipping a dedicated 3D texture.
    private static final ResourceLocation BODY_TEXTURE =
        new ResourceLocation("minecraft", "textures/block/white_concrete.png");
    private static final ResourceLocation MAG_TEXTURE =
        new ResourceLocation("tarkovtacz", "textures/item/magazine.png");
    private static final ResourceLocation BLANK_TEXTURE =
        new ResourceLocation("tarkovtacz", "textures/item/blank_magazine.png");

    private MagazineRenderer(BlockEntityRenderDispatcher dispatcher, EntityModelSet models) {
        super(dispatcher, models);
    }

    public static MagazineRenderer get() {
        if (instance == null) {
            Minecraft mc = Minecraft.getInstance();
            instance = new MagazineRenderer(mc.getBlockEntityRenderDispatcher(), mc.getEntityModels());
        }
        return instance;
    }

    private static boolean enabled() {
        try { return Config.RENDER_MAGAZINE_3D.get(); }
        catch (Exception e) { return false; } // client config not loaded yet: 2D is the default
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack pose,
                             MultiBufferSource buffers, int packedLight, int packedOverlay) {
        boolean blank = stack.getItem() instanceof BlankMagazineItem;
        if (!enabled()) {
            renderFlat(buffers, pose, blank ? BLANK_TEXTURE : MAG_TEXTURE, packedLight, packedOverlay);
            return;
        }
        VertexConsumer vc = buffers.getBuffer(RenderType.entitySolid(BODY_TEXTURE));
        drawMagazine(vc, pose, stack, blank, packedLight, packedOverlay);
    }

    private void drawMagazine(VertexConsumer vc, PoseStack pose, ItemStack stack, boolean blank,
                              int light, int overlay) {
        String family = blank ? "" : GunState.magFamily(stack);
        int capacity = blank ? 30 : GunState.magCapacity(stack);
        int count = blank ? 0 : GunState.queueSize(stack);
        boolean checked = GunState.peek(stack).getBoolean("checked");
        double condition = blank ? 100.0 : GunState.condition(stack);
        MagazineRenderMath.Shape shape = MagazineRenderMath.shape(family, capacity, blank);
        double fill = MagazineRenderMath.indicatorFraction(count, capacity, checked);

        // Fit into the item cube against a fixed 60-round reference length,
        // so capacity really reads as length (a 30-rounder is visibly
        // shorter than a 60-rounder instead of both filling the cube).
        double referenceLength = shape.length()
            / MagazineRenderMath.lengthScale(capacity) * 1.32;
        double scale = Math.min(0.94 / (shape.width() + shape.curve() + 0.06),
                                0.96 / (referenceLength + 0.24));
        double w = shape.width() * scale;
        double d = shape.depth() * scale;
        double len = shape.length() * scale;
        double curve = shape.curve() * scale;
        double top = 0.80;
        double x0 = 0.5 - curve / 2.0;

        int body = worn(shape.bodyColor(), condition);
        int accent = worn(shape.accentColor(), condition);
        int rib = shade(body, 0.82);
        double straight = shape.straightFraction();

        if (shape.drum()) {
            drawDrum(vc, pose, shape, family, count, fill, blank,
                     w, d, len, x0, top, body, accent, rib, condition, light, overlay);
            return;
        }

        int segments = 8;
        for (int i = 0; i < segments; i++) {
            double t = (i + 0.5) / segments;
            double cx = x0 + MagazineRenderMath.spineOffset(curve, straight, t);
            double cy = top - len * t;
            float angle = (float) MagazineRenderMath.spineAngleDeg(curve, straight, len, t);
            double segH = len / segments * 1.10;
            box(vc, pose, cx, cy, 0.5, w, segH, d, angle, body, light, overlay);
            if (!blank) {
                boolean filled = count > 0 && (1.0 - t) <= fill + 1e-9;
                // Witness strip/window on the front face, filled from the
                // base up. Translucent polymer bodies get a wider window.
                double stripW = shape.window() ? w * 0.34 : Math.max(0.035, w * 0.13);
                double stripX = shape.window() ? cx : cx - w * 0.30;
                int strip = filled ? 0xD8A84E : 0x1C1E20;
                box(vc, pose, stripX, cy, 0.5 + d / 2.0 + 0.004,
                    stripW, segH * 0.92, 0.008, angle, strip, light, overlay);
                // Witness holes down the other side: brass shows through
                // where a round sits at that height, dark where it does
                // not. Same quantized fill as the strip, so unchecked
                // magazines leak nothing extra.
                if (i % 2 == 1) {
                    int hole = filled ? shape.caseColor() : 0x141618;
                    box(vc, pose, cx + w * 0.32, cy, 0.5 + d / 2.0 + 0.004,
                        Math.max(0.032, w * 0.13), segH * 0.42, 0.008, angle, hole, light, overlay);
                }
            }
            // Horizontal ribs between segments (smooth 9mm/pistol sticks
            // get fewer, ribbed rifle bodies get the full set).
            boolean ribbed = !shape.pistol()
                && !family.equals("mp5") && !family.equals("mp9") && !family.equals("pp2000");
            if (i > 0 && i % 2 == 0 && (ribbed || i == 4)) {
                double rt = (double) i / segments;
                double rx = x0 + MagazineRenderMath.spineOffset(curve, straight, rt);
                double ry = top - len * rt;
                float rAngle = (float) MagazineRenderMath.spineAngleDeg(curve, straight, len, rt);
                box(vc, pose, rx, ry, 0.5, w * 1.05, 0.020, d * 1.05, rAngle, rib, light, overlay);
            }
        }

        // Baseplate with an engraved line and the capacity band. Pistol
        // magazines get a thicker rubber base pad instead.
        double bx = x0 + curve;
        double by = top - len;
        float baseAngle = (float) MagazineRenderMath.spineAngleDeg(curve, straight, len, 1.0);
        if (shape.pistol()) {
            box(vc, pose, bx, by - 0.026, 0.5, w * 1.16, 0.062, d * 1.18, baseAngle, accent, light, overlay);
        } else {
            box(vc, pose, bx, by - 0.018, 0.5, w * 1.10, 0.045, d * 1.12, baseAngle, accent, light, overlay);
        }
        box(vc, pose, bx, by - 0.018, 0.5 + d * 0.56 + 0.004, w * 0.92, 0.016, 0.008,
            baseAngle, worn(shape.baseStripeColor(), condition), light, overlay);

        drawFeedEnd(vc, pose, shape, family, count, blank,
                    x0, top, w, d, accent, rib, light, overlay);
    }

    /** Feed neck, lip rails with inward claws, and cartridge or follower. */
    private void drawFeedEnd(VertexConsumer vc, PoseStack pose,
                             MagazineRenderMath.Shape shape, String family,
                             int count, boolean blank, double x0, double top,
                             double w, double d, int accent, int rib,
                             int light, int overlay) {
        box(vc, pose, x0, top + 0.030, 0.5, w * 0.74, 0.085, d * 0.82, 0, accent, light, overlay);
        // Lip rails plus thinner claws angled in over the cartridge.
        int lipMetal = shade(rib, 1.18);
        box(vc, pose, x0 - w * 0.24, top + 0.082, 0.5, w * 0.20, 0.035, d * 0.86, 0, rib, light, overlay);
        box(vc, pose, x0 + w * 0.24, top + 0.082, 0.5, w * 0.20, 0.035, d * 0.86, 0, rib, light, overlay);
        box(vc, pose, x0 - w * 0.155, top + 0.104, 0.5, w * 0.13, 0.016, d * 0.80, -14, lipMetal, light, overlay);
        box(vc, pose, x0 + w * 0.155, top + 0.104, 0.5, w * 0.13, 0.016, d * 0.80, 14, lipMetal, light, overlay);

        if (count > 0) {
            // Cartridge in the feed lips: rim band, case, shoulder, tip.
            // 5.45 reads slimmer/longer, 9mm shorter and blunter, .50 AE
            // and 12.7 stubby and fat.
            double cw = w * 0.40;
            double cd = d * 0.52;
            double caseH = 0.078, tipW = 0.72, tipH = 0.042;
            if (family.equals("ak545")) { cw *= 0.86; caseH = 0.095; tipW = 0.58; tipH = 0.055; }
            else if (family.equals("mp5") || family.equals("mp9") || family.equals("pp2000")
                    || family.equals("glock") || family.equals("mp443") || family.equals("qsz92")) {
                caseH = 0.062; tipW = 0.86; tipH = 0.034;
            } else if (family.equals("deagle") || family.equals("ash12") || family.equals("ak50")) {
                cw *= 1.18; caseH = 0.070; tipW = 0.82; tipH = 0.040;
            } else if (family.equals("fn57") || family.equals("mp7") || family.equals("ucp")) {
                cw *= 0.78; caseH = 0.088; tipW = 0.55; tipH = 0.050;
            }
            double y = top + 0.058;
            box(vc, pose, x0, y + 0.007, 0.5, cw * 1.08, 0.014, cd * 1.06, 0,
                shade(shape.caseColor(), 0.78), light, overlay); // rim/extractor groove
            box(vc, pose, x0, y + 0.014 + caseH / 2, 0.5, cw, caseH, cd, 0,
                shape.caseColor(), light, overlay);
            box(vc, pose, x0, y + 0.014 + caseH + 0.008, 0.5, cw * 0.84, 0.016, cd * 0.88, 0,
                shade(shape.caseColor(), 1.10), light, overlay); // shoulder/neck
            box(vc, pose, x0, y + 0.030 + caseH + tipH / 2, 0.5, cw * tipW, tipH, cd * 0.78, 0,
                shape.tipColor(), light, overlay);
            box(vc, pose, x0, y + 0.030 + caseH + tipH + 0.015, 0.5, cw * tipW * 0.55, 0.030, cd * 0.46, 0,
                shade(shape.tipColor(), 0.88), light, overlay);
        } else {
            // Empty: dark mouth with the follower plate and its centre
            // ridge sitting up in the lips.
            box(vc, pose, x0, top + 0.076, 0.5, w * 0.56, 0.018, d * 0.62, 0, 0x101214, light, overlay);
            if (!blank) {
                box(vc, pose, x0, top + 0.088, 0.5, w * 0.46, 0.014, d * 0.50, 0,
                    shape.followerColor(), light, overlay);
                box(vc, pose, x0, top + 0.098, 0.5, w * 0.20, 0.010, d * 0.34, 0,
                    shade(shape.followerColor(), 1.15), light, overlay);
            }
        }
    }

    /**
     * Drum magazine: horizontal chord slices give a round silhouette
     * instead of a fat box, with a hub cap, a feed tower on top and the
     * capacity band around the rim. The witness window is a short arc
     * segment on the front face, same quantized fill as the strip.
     */
    private void drawDrum(VertexConsumer vc, PoseStack pose,
                          MagazineRenderMath.Shape shape, String family,
                          int count, double fill, boolean blank,
                          double w, double d, double len, double x0, double top,
                          int body, int accent, int rib, double condition, int light, int overlay) {
        double r = Math.min(w, len) * 0.52;
        double cx = 0.5, cy = top - r - 0.02;
        int slices = 7;
        for (int i = 0; i < slices; i++) {
            double t = (i + 0.5) / slices;              // 0 top .. 1 bottom
            double yy = (t - 0.5) * 2.0;                // -1..1
            double chord = 2.0 * r * Math.sqrt(Math.max(0.02, 1.0 - yy * yy));
            double sliceH = (2.0 * r / slices) * 1.08;
            box(vc, pose, cx, cy - yy * r, 0.5, chord, sliceH, d, 0, body, light, overlay);
        }
        // Rim band + hub cap on the front face.
        box(vc, pose, cx, cy, 0.5 + d / 2.0 + 0.004, r * 1.72, 0.020, 0.008, 0,
            worn(shape.baseStripeColor(), condition), light, overlay);
        box(vc, pose, cx, cy, 0.5 + d / 2.0 + 0.010, r * 0.52, r * 0.52, 0.020, 0, accent, light, overlay);
        box(vc, pose, cx, cy, 0.5 + d / 2.0 + 0.024, r * 0.20, r * 0.20, 0.016, 0, rib, light, overlay);
        // Witness window: filled fraction of a short vertical slot.
        if (!blank && count > 0) {
            double slotH = r * 1.1;
            box(vc, pose, cx + r * 0.62, cy - slotH / 2 + slotH * fill / 2,
                0.5 + d / 2.0 + 0.004, Math.max(0.030, r * 0.14), slotH * fill, 0.008, 0,
                0xD8A84E, light, overlay);
        }
        // Feed tower rising from the top of the drum.
        drawFeedEnd(vc, pose, shape, family, count, blank,
                    cx, cy + r - 0.045, w * 0.62, d * 0.80, accent, rib, light, overlay);
    }

    /** Low condition dulls and browns the finish. */
    private static int worn(int rgb, double condition) {
        if (condition >= 70) return rgb;
        double f = Math.max(0.0, Math.min(1.0, (70.0 - condition) / 70.0));
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        r = (int) (r + (122 - r) * f * 0.45);
        g = (int) (g + (84 - g) * f * 0.45);
        b = (int) (b + (52 - b) * f * 0.45);
        return (r << 16) | (g << 8) | b;
    }

    private static int shade(int rgb, double f) {
        int r = Math.min(255, (int) (((rgb >> 16) & 0xFF) * f));
        int g = Math.min(255, (int) (((rgb >> 8) & 0xFF) * f));
        int b = Math.min(255, (int) ((rgb & 0xFF) * f));
        return (r << 16) | (g << 8) | b;
    }

    /** Axis-aligned (optionally Z-rotated) box centred at cx,cy,cz. */
    private static void box(VertexConsumer vc, PoseStack pose, double cx, double cy, double cz,
                            double sx, double sy, double sz, float angleDeg, int rgb,
                            int light, int overlay) {
        pose.pushPose();
        pose.translate(cx, cy, cz);
        if (angleDeg != 0) pose.mulPose(Axis.ZP.rotationDegrees(angleDeg));
        Matrix4f m = pose.last().pose();
        Matrix3f n = pose.last().normal();
        float x0 = (float) (-sx / 2), x1 = (float) (sx / 2);
        float y0 = (float) (-sy / 2), y1 = (float) (sy / 2);
        float z0 = (float) (-sz / 2), z1 = (float) (sz / 2);
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        // front (+z), back (-z), right (+x), left (-x), top (+y), bottom (-y)
        quad(vc, m, n, light, overlay, r, g, b, 1.00f, 0, 0, 1,
             x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        quad(vc, m, n, light, overlay, r, g, b, 0.72f, 0, 0, -1,
             x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0);
        quad(vc, m, n, light, overlay, r, g, b, 0.84f, 1, 0, 0,
             x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1);
        quad(vc, m, n, light, overlay, r, g, b, 0.84f, -1, 0, 0,
             x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
        quad(vc, m, n, light, overlay, r, g, b, 1.08f, 0, 1, 0,
             x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0);
        quad(vc, m, n, light, overlay, r, g, b, 0.60f, 0, -1, 0,
             x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
        pose.popPose();
    }

    private static void quad(VertexConsumer vc, Matrix4f m, Matrix3f n, int light, int overlay,
                             int r, int g, int b, float shade, float nx, float ny, float nz,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz) {
        int cr = Math.min(255, (int) (r * shade));
        int cg = Math.min(255, (int) (g * shade));
        int cb = Math.min(255, (int) (b * shade));
        vertex(vc, m, n, light, overlay, cr, cg, cb, nx, ny, nz, ax, ay, az, 0, 1);
        vertex(vc, m, n, light, overlay, cr, cg, cb, nx, ny, nz, bx, by, bz, 1, 1);
        vertex(vc, m, n, light, overlay, cr, cg, cb, nx, ny, nz, cx, cy, cz, 1, 0);
        vertex(vc, m, n, light, overlay, cr, cg, cb, nx, ny, nz, dx, dy, dz, 0, 0);
    }

    private static void vertex(VertexConsumer vc, Matrix4f m, Matrix3f n, int light, int overlay,
                               int r, int g, int b, float nx, float ny, float nz,
                               float x, float y, float z, float u, float v) {
        vc.vertex(m, x, y, z).color(r, g, b, 255).uv(u, v)
          .overlayCoords(overlay).uv2(light).normal(n, nx, ny, nz).endVertex();
    }

    /** Config-off fallback: the original flat 2D sprite. */
    private static void renderFlat(MultiBufferSource buffers, PoseStack pose, ResourceLocation texture,
                                   int light, int overlay) {
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(texture));
        Matrix4f m = pose.last().pose();
        Matrix3f n = pose.last().normal();
        // Slight thickness offset pairs so the sprite is visible from both sides.
        for (float z : new float[]{0.5f, 0.499f}) {
            vertex(vc, m, n, light, overlay, 255, 255, 255, 0, 0, 1, 0.04f, 0.04f, z, 0, 1);
            vertex(vc, m, n, light, overlay, 255, 255, 255, 0, 0, 1, 0.96f, 0.04f, z, 1, 1);
            vertex(vc, m, n, light, overlay, 255, 255, 255, 0, 0, 1, 0.96f, 0.96f, z, 1, 0);
            vertex(vc, m, n, light, overlay, 255, 255, 255, 0, 0, 1, 0.04f, 0.96f, z, 0, 0);
        }
    }
}
