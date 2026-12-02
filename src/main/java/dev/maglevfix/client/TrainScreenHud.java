package dev.maglevfix.client;

import dev.maglevfix.ScreenPayload;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Passenger-information screen (top of the screen): on the train and on platforms. Fades in/out smoothly. */
public final class TrainScreenHud {
    private static volatile ScreenPayload info;
    private static volatile long lastPacket;
    private static float alpha;
    private static long lastFrame;

    private TrainScreenHud() {}

    public static void receive(ScreenPayload p) {
        info = p;
        lastPacket = System.currentTimeMillis();
    }

    private static int a(int argb, float k) { return ((int) (((argb >>> 24) & 0xFF) * k) << 24) | (argb & 0xFFFFFF); }

    public static void render(GuiGraphics g, DeltaTracker dt) {
        long now = System.currentTimeMillis();
        float step = Math.min(1f, (now - lastFrame) / 200f);
        lastFrame = now;
        boolean live = info != null && now - lastPacket < 4000;   // stays up through short lag; fades after 4 s silence
        alpha = live ? Math.min(1f, alpha + step) : Math.max(0f, alpha - step);
        ScreenPayload p = info;
        Minecraft mc = Minecraft.getInstance();
        if (p == null || alpha <= 0.01f || mc.options.hideGui) return;
        Font f = mc.font;
        int w = 220, h = 58, x = (g.guiWidth() - w) / 2, y = 6;
        boolean platform = p.kind() >= 2;
        int band = platform ? 0xFF1B5E3A : 0xFF0B3A66, title = platform ? 0xFF9FF0C4 : 0xFF9FD3FF, big = platform ? 0xFF6EF0A8 : 0xFF3FA9FF;
        g.fill(x - 2, y - 2, x + w + 2, y + h + 2, a(0xFF1A1C22, alpha));
        g.fill(x, y, x + w, y + h, a(0xF0060A12, alpha));
        g.fill(x, y, x + w, y + 11, a(band, alpha));
        Fit.text(g, f, p.header(), x + 6, y + 2, w - 12, a(title, alpha));
        float bs = Math.min(1.5f, (w - 12) / (float) Math.max(1, f.width(p.big())));   // shrink long names, never cut them
        g.pose().pushPose();
        g.pose().translate(x + 6, y + 15 + (1.5f - bs) * 4, 0);
        g.pose().scale(bs, bs, 1f);
        g.drawString(f, p.big(), 0, 0, a(big, alpha), false);
        g.pose().popPose();
        Fit.text(g, f, p.sub(), x + 6, y + 31, w - 12, a(0xFFE6E8EE, alpha));
        boolean blink = (now / 600) % 2 == 0;
        int warnCol = switch (p.kind()) {
            case 1, 4 -> 0xFF4CD787;
            case 3 -> blink ? 0xFFFFE14D : 0xFFB0962A;
            default -> blink ? 0xFFFFC23D : 0xFFB08528;
        };
        g.fill(x, y + h - 13, x + w, y + h, a(0xFF101318, alpha));
        String warn = f.plainSubstrByWidth(p.warn(), w - 8);
        g.drawString(f, warn, x + (w - f.width(warn)) / 2, y + h - 10, a(warnCol, alpha), false);
    }
}
