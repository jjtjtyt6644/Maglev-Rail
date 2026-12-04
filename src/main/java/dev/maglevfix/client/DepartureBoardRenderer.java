package dev.maglevfix.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.maglevfix.board.DepartureBoardBlock;
import dev.maglevfix.board.DepartureBoardBlockEntity;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;

/** Draws the departure board screen (both faces), like a station LED board. */
public class DepartureBoardRenderer implements BlockEntityRenderer<DepartureBoardBlockEntity> {
    private static final int LIGHT = 0xF000F0;
    private final Font font;

    public DepartureBoardRenderer(BlockEntityRendererProvider.Context ctx) { this.font = ctx.getFont(); }

    @Override
    public void render(DepartureBoardBlockEntity be, float pt, PoseStack ps, MultiBufferSource buf, int light, int overlay) {
        boolean big = be.getBlockState().getValue(DepartureBoardBlock.BIG);
        Direction facing = be.getBlockState().getValue(DepartureBoardBlock.FACING);
        for (int side = 0; side < 2; side++) {
            ps.pushPose();
            ps.translate(0.5, 0.5, 0.5);
            ps.mulPose(Axis.YP.rotationDegrees(-facing.toYRot() + (side == 1 ? 180 : 0)));
            ps.translate(0, 0, 0.51);   // just in front of the block centre plane
            float scale = big ? 0.045f : 0.018f;
            ps.scale(scale, -scale, scale);
            draw(be, big, ps.last().pose(), buf);
            ps.popPose();
        }
    }

    private void draw(DepartureBoardBlockEntity be, boolean big, Matrix4f m, MultiBufferSource buf) {
        int w = big ? 300 : 160, rowH = 11;
        int rows = big ? Math.max(3, be.rows.size()) : 1;
        int h = 14 + rows * rowH + 4;
        float x0 = -w / 2f, y0 = -h / 2f;
        quad(buf, m, x0 - 3, y0 - 3, x0 + w + 3, y0 + h + 3, 0xFF1A1C22);   // bezel
        quad(buf, m, x0, y0, x0 + w, y0 + h, 0xFF05070C);                  // screen
        quad(buf, m, x0, y0, x0 + w, y0 + 12, 0xFF0B3A66);                  // header band
        String head = big ? "DEPARTURES  ·  " + be.title.toUpperCase() : "PLATFORM  ·  " + be.title.toUpperCase();
        text(buf, m, head, x0 + 4, y0 + 2, 0xFF9FD3FF);
        if (big) {
            float hy = y0 + 2;
            text(buf, m, "PLAT", x0 + w - 104, hy, 0xFF9FD3FF);
            text(buf, m, "DUE", x0 + w - 60, hy, 0xFF9FD3FF);
        }
        if (be.rows.isEmpty()) { text(buf, m, "No service", x0 + 4, y0 + 16, 0xFF8B92A1); return; }
        if (be.rows.size() == 1 && be.rows.get(0).startsWith("!")) {   // a notice instead of departures (night break)
            String[] c = be.rows.get(0).substring(1).split("	", -1);
            text(buf, m, c[0], x0 + (w - font.width(c[0])) / 2f, y0 + 16, 0xFFFFB347);
            if (c.length > 1 && big) text(buf, m, c[1], x0 + (w - font.width(c[1])) / 2f, y0 + 16 + rowH, 0xFFE6E8EE);
            else if (c.length > 1) { /* small board: one line only */ }
            return;
        }
        for (int i = 0; i < Math.min(rows, be.rows.size()); i++) {
            String[] c = be.rows.get(i).split("\t", -1);
            if (c.length < 4) continue;
            float y = y0 + 16 + i * rowH;
            boolean express = c[0].equalsIgnoreCase("express");
            int kindCol = express ? 0xFFFF6B6B : c[0].equalsIgnoreCase("branch") ? 0xFFC3A8FF : 0xFF6EF0A8;
            boolean now = c[3].startsWith("boarding") || c[3].equals("arriving");
            int dueCol = now ? 0xFFFFE14D : c[3].equals("-") || c[3].equals("no service") ? 0xFF5C6373 : 0xFFFFB347;
            if (big) {
                text(buf, m, c[0].toUpperCase(), x0 + 4, y, kindCol);
                fitText(buf, m, c[1], x0 + 58, y, w - 170, 0xFFE6E8EE);
                text(buf, m, c[2], x0 + w - 96, y, 0xFFFFFFFF);
                text(buf, m, c[3], x0 + w - 60, y, dueCol);
            } else {
                fitText(buf, m, c[0].toUpperCase() + "  → " + c[1], x0 + 4, y, w - 12 - font.width(c[3]), kindCol);
                text(buf, m, c[3], x0 + w - 4 - font.width(c[3]), y, dueCol);
            }
        }
    }

    /** shrink (to 60%) before cutting, so long station names stay readable */
    private void fitText(MultiBufferSource buf, Matrix4f m, String s, float x, float y, int maxW, int col) {
        int w = font.width(s);
        if (w <= maxW) { text(buf, m, s, x, y, col); return; }
        float k = Math.max(0.6f, maxW / (float) w);
        String t = w * k > maxW ? font.plainSubstrByWidth(s, (int) (maxW / k) - font.width("..")) + ".." : s;
        Matrix4f m2 = new Matrix4f(m).translate(x, y + (1 - k) * 4, 0).scale(k, k, 1);
        text(buf, m2, t, 0, 0, col);
    }

    private void text(MultiBufferSource buf, Matrix4f m, String s, float x, float y, int col) {
        font.drawInBatch(s, x, y, col, false, m, buf, Font.DisplayMode.POLYGON_OFFSET, 0, LIGHT);
    }

    private static void quad(MultiBufferSource buf, Matrix4f m, float x1, float y1, float x2, float y2, int argb) {
        VertexConsumer vc = buf.getBuffer(RenderType.textBackground());
        vc.addVertex(m, x1, y1, 0).setColor(argb).setLight(LIGHT);
        vc.addVertex(m, x1, y2, 0).setColor(argb).setLight(LIGHT);
        vc.addVertex(m, x2, y2, 0).setColor(argb).setLight(LIGHT);
        vc.addVertex(m, x2, y1, 0).setColor(argb).setLight(LIGHT);
    }

    @Override
    public boolean shouldRenderOffScreen(DepartureBoardBlockEntity be) { return true; }

    @Override
    public int getViewDistance() { return 96; }

    @Override
    public AABB getRenderBoundingBox(DepartureBoardBlockEntity be) { return new AABB(be.getBlockPos()).inflate(8); }
}
