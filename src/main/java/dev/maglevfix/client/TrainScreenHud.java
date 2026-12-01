package dev.maglevfix.client;

import dev.maglevfix.RidePayload;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** The in-train "TV": next stop, ETA, speed and a seat-belt style warning, top of the screen while riding. */
public final class TrainScreenHud {
    private static volatile RidePayload info;
    private static volatile long until;

    private TrainScreenHud() {}

    public static void receive(RidePayload p) {
        info = p;
        until = System.currentTimeMillis() + 1500;
    }

    public static void render(GuiGraphics g, DeltaTracker dt) {
        RidePayload p = info;
        Minecraft mc = Minecraft.getInstance();
        if (p == null || System.currentTimeMillis() > until || mc.options.hideGui) return;
        Font f = mc.font;
        int w = 200, h = 54, x = (g.guiWidth() - w) / 2, y = 6;
        // screen bezel + display
        g.fill(x - 2, y - 2, x + w + 2, y + h + 2, 0xFF1A1C22);
        g.fill(x, y, x + w, y + h, 0xF0060A12);
        g.fill(x, y, x + w, y + 11, 0xFF0B3A66);
        g.drawString(f, p.atStation() ? "NOW AT" : "NEXT STOP", x + 6, y + 2, 0xFF9FD3FF, false);
        String right = p.kmh() + " km/h";
        g.drawString(f, right, x + w - 6 - f.width(right), y + 2, 0xFFFFFFFF, false);
        // station name, larger
        g.pose().pushPose();
        g.pose().translate(x + 6, y + 15, 0);
        g.pose().scale(1.5f, 1.5f, 1f);
        g.drawString(f, f.plainSubstrByWidth(p.station(), (int) ((w - 12) / 1.5f)), 0, 0, 0xFF3FA9FF, false);
        g.pose().popPose();
        String sub;
        if (p.atStation()) sub = "Doors open - mind the gap";
        else if (p.etaSeconds() >= 0) sub = "Arriving in " + (p.etaSeconds() / 60) + ":" + String.format("%02d", p.etaSeconds() % 60);
        else sub = "";
        g.drawString(f, sub, x + 6, y + 30, 0xFFE6E8EE, false);
        // blinking warning strip
        boolean blink = (System.currentTimeMillis() / 600) % 2 == 0;
        int warnCol = p.atStation() ? 0xFF4CD787 : (blink ? 0xFFFFC23D : 0xFFB08528);
        String warn = p.atStation() ? "✔ Please let passengers off first" : "⚠ Please remain seated while moving";
        g.fill(x, y + h - 12, x + w, y + h, 0xFF101318);
        g.drawString(f, warn, x + (w - f.width(warn)) / 2, y + h - 10, warnCol, false);
    }
}
