package dev.maglevfix.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** The Maglev Phone: a journey planner app - where you are, departures, and how to get anywhere on the line. */
public class PhoneScreen extends Screen {
    private static final int W = 176, H = 290;
    private static final int BODY = 0xFF111318, SCREEN = 0xFF0A0C11, CARD = 0xFF161A22, CARD_HI = 0xFF1D2230,
            TEXT = 0xFFE9EDF3, MUTED = 0xFF8D95A6, DIM = 0xFF5A6273, ACCENT = 0xFF3FA9FF, OK = 0xFF4CD787, EXP = 0xFFFF7A7A, WARN = 0xFFFFC23D;
    private JsonObject d;
    private int page = 0, scroll = 0, sel = -1;
    private long lastRefresh, opened;
    private final List<int[]> hits = new ArrayList<>();
    private final List<Runnable> acts = new ArrayList<>();
    private float k = 1f;

    public PhoneScreen(String json) {
        super(Component.literal("Maglev Phone"));
        d = JsonParser.parseString(json).getAsJsonObject();
        opened = System.currentTimeMillis();
    }

    public void update(String json) { d = JsonParser.parseString(json).getAsJsonObject(); }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void renderBackground(GuiGraphics g, int mx, int my, float pt) {}

    @Override
    public void tick() {
        if (System.currentTimeMillis() - lastRefresh > 2000 && minecraft != null && minecraft.player != null) {
            lastRefresh = System.currentTimeMillis();
            minecraft.player.connection.sendCommand("maglev phone");
        }
    }

    private void rr(GuiGraphics g, int x, int y, int w, int h, int r, int c) {
        r = Math.min(r, Math.min(w, h) / 2);
        g.fill(x, y + r, x + w, y + h - r, c);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int in = (int) Math.round(r - Math.sqrt(Math.max(0, r * r - dy * dy)));
            g.fill(x + in, y + i, x + w - in, y + i + 1, c);
            g.fill(x + in, y + h - 1 - i, x + w - in, y + h - i, c);
        }
    }

    private void click(int x, int y, int w, int h, Runnable r) { hits.add(new int[]{x, y, w, h}); acts.add(r); }

    private static String clock(long sec) { return sec < 20 ? "now" : sec / 60 + ":" + String.format("%02d", sec % 60); }

    @Override
    public void render(GuiGraphics g, int rmx, int rmy, float pt) {
        hits.clear(); acts.clear();
        k = (float) Math.min(1.0, Math.min((height - 8) / (double) H, (width - 8) / (double) W));
        float slide = Math.max(0, 1 - (System.currentTimeMillis() - opened) / 180f);
        g.fill(0, 0, width, height, 0x88050608);
        g.pose().pushPose();
        g.pose().translate(width / 2f, height / 2f + slide * 30, 0);
        g.pose().scale(k, k, 1);
        g.pose().translate(-width / 2f, -height / 2f, 0);
        int mx = (int) ((rmx - width / 2.0) / k + width / 2.0), my = (int) ((rmy - height / 2.0) / k + height / 2.0);
        int x = (width - W) / 2, y = (height - H) / 2;
        // phone body + screen
        rr(g, x - 3, y - 3, W + 6, H + 6, 18, 0xFF2A2E36);
        rr(g, x, y, W, H, 16, BODY);
        rr(g, x + 6, y + 8, W - 12, H - 22, 10, SCREEN);
        rr(g, x + W / 2 - 18, y + 3, 36, 3, 1, 0xFF22262E);             // speaker
        rr(g, x + W / 2 - 14, y + H - 10, 28, 4, 2, 0xFF3A3F4A);        // home bar
        int sx = x + 12, sw = W - 24, top = y + 14;
        // status bar
        long dayTime = minecraft != null && minecraft.level != null ? minecraft.level.getDayTime() % 24000 : 0;
        int hh = (int) ((dayTime / 1000 + 6) % 24), mm = (int) (dayTime % 1000 * 60 / 1000);
        g.drawString(font, String.format("%02d:%02d", hh, mm), sx, top, MUTED, false);
        g.drawString(font, "▲▲ 5G", sx + sw - font.width("▲▲ 5G"), top, MUTED, false);
        // app header
        g.drawString(font, "Maglev Journeys", sx, top + 14, ACCENT, false);
        String where = d.has("where") ? d.get("where").getAsString() : "";
        rr(g, sx, top + 26, sw, 26, 6, CARD);
        boolean onTrain = d.has("onTrain") && d.get("onTrain").getAsBoolean();
        String cap = onTrain ? "YOUR TRAIN" + (d.has("now") && !d.get("now").getAsString().isEmpty() ? "  ·  " + d.get("now").getAsString().toUpperCase() : "") : "YOU ARE";
        Fit.text(g, font, cap, sx + 6, top + 29, sw - 12, onTrain ? ACCENT : DIM);
        Fit.text(g, font, where, sx + 6, top + 39, sw - 12, TEXT);
        // tabs
        String[] tabs = {"Departures", "Plan trip"};
        int tw = (sw - 4) / 2;
        for (int i = 0; i < 2; i++) {
            int tx = sx + i * (tw + 4);
            boolean on = page == i;
            rr(g, tx, top + 56, tw, 14, 7, on ? 0xFF0B3A66 : CARD);
            g.drawString(font, tabs[i], tx + (tw - font.width(tabs[i])) / 2, top + 59, on ? ACCENT : MUTED, false);
            final int pi = i;
            click(tx, top + 56, tw, 14, () -> { page = pi; scroll = 0; sel = -1; });
        }
        int ly = top + 76, bottom = y + H - 18;
        if (page == 0) departures(g, mx, my, sx, ly, sw, bottom);
        else routes(g, mx, my, sx, ly, sw, bottom);
        g.pose().popPose();
        if (minecraft != null) { lastMx = mx; lastMy = my; }
    }

    private int lastMx, lastMy;

    private void pill(GuiGraphics g, int x, int y, int platform, String kind) {
        boolean exp = kind.equalsIgnoreCase("express");
        String t = "P" + platform;
        rr(g, x, y, 16, 11, 3, exp ? 0xFF4A1C22 : 0xFF143A26);
        g.drawString(font, t, x + (16 - font.width(t)) / 2, y + 2, exp ? EXP : OK, false);
    }

    private void departures(GuiGraphics g, int mx, int my, int x, int y, int w, int bottom) {
        String st = d.has("station") ? d.get("station").getAsString() : "";
        Fit.text(g, font, "From " + st, x, y, w, MUTED);
        JsonArray deps = d.has("departures") ? d.getAsJsonArray("departures") : new JsonArray();
        if (deps.isEmpty()) { g.drawString(font, "No trains running.", x, y + 14, DIM, false); return; }
        int ry = y + 12;
        for (int i = scroll; i < deps.size() && ry + 26 <= bottom; i++) {
            JsonObject r = deps.get(i).getAsJsonObject();
            rr(g, x, ry, w, 24, 6, CARD);
            pill(g, x + 5, ry + 6, r.get("platform").getAsInt(), r.get("kind").getAsString());
            long in = r.get("in").getAsLong();
            String due = clock(in);
            g.drawString(font, due, x + w - 6 - font.width(due), ry + 4, in < 20 ? WARN : TEXT, false);
            Fit.text(g, font, r.get("dest").getAsString(), x + 26, ry + 4, w - 36 - font.width(due), TEXT);
            g.drawString(font, r.get("kind").getAsString() + " · platform " + r.get("platform").getAsInt(), x + 26, ry + 14, DIM, false);
            ry += 27;
        }
    }

    private void routes(GuiGraphics g, int mx, int my, int x, int y, int w, int bottom) {
        Fit.text(g, font, "Where to?", x, y, w, MUTED);
        JsonArray rs = d.has("routes") ? d.getAsJsonArray("routes") : new JsonArray();
        int ry = y + 12;
        for (int i = scroll; i < rs.size() && ry + 20 <= bottom; i++) {
            JsonObject r = rs.get(i).getAsJsonObject();
            boolean open = sel == i, has = r.has("platform");
            int h = open ? 46 : 20;
            boolean in = mx >= x && my >= ry && mx < x + w && my < ry + h;
            rr(g, x, ry, w, h, 6, open || in ? CARD_HI : CARD);
            Fit.text(g, font, "→ " + r.get("to").getAsString(), x + 6, ry + 6, w - 60, TEXT);
            String t = has ? "arr " + clock(r.get("arrives").getAsLong()) : "no train";
            g.drawString(font, t, x + w - 6 - font.width(t), ry + 6, has ? MUTED : DIM, false);
            if (open && has) {
                pill(g, x + 6, ry + 19, r.get("platform").getAsInt(), r.get("kind").getAsString());
                Fit.text(g, font, "Go to platform " + r.get("platform").getAsInt() + " · " + r.get("kind").getAsString(), x + 26, ry + 21, w - 32, ACCENT);
                long ride = r.get("arrives").getAsLong() - r.get("leaves").getAsLong();
                Fit.text(g, font, "Leaves " + clock(r.get("leaves").getAsLong()) + " · ride " + Math.max(1, ride / 60) + " min", x + 6, ry + 33, w - 12, MUTED);
            } else if (open) {
                g.drawString(font, "No direct train right now.", x + 6, ry + 21, DIM, false);
            }
            final int idx = i;
            click(x, ry, w, h, () -> sel = sel == idx ? -1 : idx);
            ry += h + 3;
        }
    }

    @Override
    public boolean mouseClicked(double rmx, double rmy, int button) {
        double mx = (rmx - width / 2.0) / k + width / 2.0, my = (rmy - height / 2.0) / k + height / 2.0;
        for (int i = 0; i < hits.size(); i++) {
            int[] h = hits.get(i);
            if (mx >= h[0] && my >= h[1] && mx < h[0] + h[2] && my < h[1] + h[3]) {
                Minecraft.getInstance().getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance
                        .forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 1.4f, 0.4f));
                acts.get(i).run();
                return true;
            }
        }
        return super.mouseClicked(rmx, rmy, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        int n = page == 0 ? (d.has("departures") ? d.getAsJsonArray("departures").size() : 0) : (d.has("routes") ? d.getAsJsonArray("routes").size() : 0);
        scroll = Math.max(0, Math.min(Math.max(0, n - 3), scroll - (int) Math.signum(sy)));
        return true;
    }
}
