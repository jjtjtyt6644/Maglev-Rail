package dev.maglevfix.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Text that always fits: shrinks long text (down to 60%) before it ever cuts it, so "Azure Junction" stays whole. */
public final class Fit {
    private Fit() {}

    public static void text(GuiGraphics g, Font f, String s, float x, float y, int maxW, int color) {
        int w = f.width(s);
        if (w <= maxW) { g.drawString(f, s, (int) x, (int) y, color, false); return; }
        float k = Math.max(0.6f, maxW / (float) w);
        String t = w * k > maxW ? f.plainSubstrByWidth(s, (int) (maxW / k) - f.width("..")) + ".." : s;
        g.pose().pushPose();
        g.pose().translate(x, y + (1 - k) * 4, 0);
        g.pose().scale(k, k, 1);
        g.drawString(f, t, 0, 0, color, false);
        g.pose().popPose();
    }
}
