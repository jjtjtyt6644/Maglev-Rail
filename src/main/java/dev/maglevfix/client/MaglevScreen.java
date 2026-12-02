package dev.maglevfix.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * The Maglev window (press N): sidebar + pages, styled like Magma Client's menu - rounded cards, smooth hover,
 * fade-in, live data. Every button runs a /maglev command (so the server checks permissions) and then asks for
 * fresh data; the open window also refreshes itself every 2 seconds.
 */
public class MaglevScreen extends Screen {
    private static final int W = 410, H = 272, SIDE = 108, R = 6;
    private static final int T_BUILD = 0, T_TRAIN = 1, T_MAP = 2, T_STATIONS = 3, T_STATS = 4, T_SETTINGS = 5, T_GUIDE = 6, T_UPDATES = 7;
    private static final int WIN = 0xF70E1015, SIDEBG = 0xFF0B0C10, CARD = 0xFF14161C, CARD_HI = 0xFF1B1E26, INSET = 0xFF0F1116,
            BORDER = 0x18FFFFFF, TEXT = 0xFFE6E8EE, MUTED = 0xFF8B92A1, DIM = 0xFF5C6373,
            ACCENT = 0xFF3FA9FF, RED = 0xFFFF5A64, OK = 0xFF4CD787, WARN = 0xFFFFC23D;
    private static final String[] TABS = {"Build", "Trains", "Map", "Stations", "Stats", "Settings", "Guide", "Updates"};
    private static final String[] SUBS = {"Plan your line, preview, build", "Every train, its platform and schedule", "Live route map",
            "Rename and travel between stops", "Your rides and achievements", "Speed, colours, sounds and more", "How everything works", "Version and one-click updates"};
    private static final String[] ICONS = {"\u25C6", "\u25B6", "\u2261", "\u2302", "\u2605", "\u2699", "?", "\u21BB"};
    private static int tab = 0;

    private JsonObject data;
    private final List<Hit> hits = new ArrayList<>();
    private final List<EditBox> nameBoxes = new ArrayList<>();
    private final List<EditBox> planBoxes = new ArrayList<>();
    private int selTrain = 0;
    private float k = 1f;   // auto-fit scale
    private long removeArmed;   // 'Remove line' needs a second click within 3 s
    private final Map<String, Float> hover = new HashMap<>();
    private int scroll = 0, wx, wy;
    private float open = 0f;            // 0..1 fade/slide-in
    private long lastFrame, lastRefresh;
    private String toast = "";
    private int toastColor = OK;
    private long toastAt;

    private record Hit(int x, int y, int w, int h, Runnable action) {
        boolean in(double mx, double my) { return mx >= x && my >= y && mx < x + w && my < y + h; }
    }

    public MaglevScreen(String json) {
        super(Component.literal("Maglev"));
        MaglevUpdater.checkAsync(false);
        this.data = JsonParser.parseString(json).getAsJsonObject();
    }

    public void update(String json) {
        int oldStations = data.has("plan") ? data.getAsJsonObject("plan").get("stations").getAsInt() : -1;
        this.data = JsonParser.parseString(json).getAsJsonObject();
        if (tab == T_BUILD && planBoxes.stream().noneMatch(EditBox::isFocused)
                && (oldStations != obj("plan").get("stations").getAsInt() || planBoxes.isEmpty())) rebuild();
        if (tab == T_STATIONS) {   // keep what's being typed into the name boxes
            boolean typing = nameBoxes.stream().anyMatch(EditBox::isFocused);
            if (!typing) rebuild();
        }
    }

    @Override
    protected void init() { rebuild(); lastRefresh = System.currentTimeMillis(); }

    @Override
    public boolean isPauseScreen() { return false; }

    /** No vanilla blur (it was drawn over the window). We dim the world ourselves. */
    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {}

    // ------------------------------------------------------------------ helpers
    private void cmd(String c, String msg) {
        if (minecraft == null || minecraft.player == null) return;
        minecraft.player.connection.sendCommand(c);
        minecraft.player.connection.sendCommand("maglev menu");
        if (msg != null) notify(msg, OK);
    }

    private void notify(String msg, int color) { toast = msg; toastColor = color; toastAt = System.currentTimeMillis(); }

    private JsonObject obj(String k) { return data.has(k) ? data.getAsJsonObject(k) : new JsonObject(); }
    private JsonArray arr(String k) { return data.has(k) ? data.getAsJsonArray(k) : new JsonArray(); }
    private double num(JsonObject o, String k) { return o.has(k) ? o.get(k).getAsDouble() : 0; }
    /** operators can change things; everyone else gets a read-only window (and the phone) */
    private boolean op() { return !data.has("op") || data.get("op").getAsBoolean(); }

    private void opOnly(GuiGraphics g, int x, int y, int w, String what) {
        rr(g, x, y, w, 40, R, CARD);
        label(g, "\u26BF Operators only", x + 10, y + 8, WARN);
        Fit.text(g, font, what + " - ask a server operator. The Maglev Phone works for everyone.", x + 10, y + 22, w - 20, a(MUTED));
    }

    /** colour with the window's fade applied */
    private int a(int argb) { return ((int) (((argb >>> 24) & 0xFF) * open) << 24) | (argb & 0xFFFFFF); }

    private static int mix(int c1, int c2, float t) {
        int r = (int) (((c1 >> 16) & 0xFF) * (1 - t) + ((c2 >> 16) & 0xFF) * t);
        int gg = (int) (((c1 >> 8) & 0xFF) * (1 - t) + ((c2 >> 8) & 0xFF) * t);
        int b = (int) ((c1 & 0xFF) * (1 - t) + (c2 & 0xFF) * t);
        int al = (int) (((c1 >>> 24) & 0xFF) * (1 - t) + ((c2 >>> 24) & 0xFF) * t);
        return (al << 24) | (r << 16) | (gg << 8) | b;
    }

    /** Rounded rectangle with radius r (drawn as horizontal spans so the corners are actually round). */
    private void rr(GuiGraphics g, int x, int y, int w, int h, int r, int c) {
        c = a(c);
        r = Math.min(r, Math.min(w, h) / 2);
        g.fill(x, y + r, x + w, y + h - r, c);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = (int) Math.round(r - Math.sqrt(Math.max(0, r * r - dy * dy)));
            g.fill(x + inset, y + i, x + w - inset, y + i + 1, c);
            g.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, c);
        }
    }

    private float hoverAnim(String key, boolean on) {
        float v = hover.getOrDefault(key, 0f);
        v = on ? Math.min(1f, v + 0.2f) : Math.max(0f, v - 0.12f);
        hover.put(key, v);
        return v;
    }

    private void button(GuiGraphics g, int mx, int my, int x, int y, int w, int h, String label, int accent, Runnable r) {
        boolean in = mx >= x && my >= y && mx < x + w && my < y + h;
        float hv = hoverAnim(label + x + "," + y, in);
        rr(g, x, y, w, h, 4, mix(CARD_HI, mix(CARD_HI, accent, 0.18f), hv));
        rr(g, x, y + h - 2, w, 2, 1, mix(BORDER, accent, hv));
        g.drawString(font, label, x + (w - font.width(label)) / 2, y + (h - 8) / 2, a(mix(TEXT, accent, hv)), false);
        hits.add(new Hit(x, y, w, h, r));
    }

    private void label(GuiGraphics g, String s, int x, int y, int c) { g.drawString(font, s, x, y, a(c), false); }

    private void section(GuiGraphics g, String s, int x, int y) { label(g, s.toUpperCase(), x, y, DIM); }

    private void dot(GuiGraphics g, int x, int y, int c) { rr(g, x, y, 5, 5, 2, c); }

    // ------------------------------------------------------------------ layout
    private void rebuild() {
        clearWidgets();
        nameBoxes.clear();
        planBoxes.clear();
        wx = (width - W) / 2; wy = (height - H) / 2;
        if (tab == T_BUILD && data.has("plan")) {   // station name boxes of the plan, 3 columns
            JsonArray names = obj("plan").getAsJsonArray("names");
            int x = wx + SIDE + 16, y = wy + 36 + 40, cw = (W - SIDE - 32 - 8) / 3;
            for (int i = 0; i < names.size(); i++) {
                EditBox box = new EditBox(font, x + (i % 3) * (cw + 4) + 14, y + (i / 3) * 22, cw - 14, 14, Component.literal("station"));
                box.setMaxLength(32);
                box.setValue(names.get(i).getAsString());
                addRenderableWidget(box);
                planBoxes.add(box);
            }
        }
        if (tab == T_STATIONS) {
            JsonArray st = arr("stations");
            int x = wx + SIDE + 16, y = wy + 44;
            for (int i = scroll; i < Math.min(st.size(), scroll + 6); i++) {
                JsonObject s = st.get(i).getAsJsonObject();
                EditBox box = new EditBox(font, x + 22, y + (i - scroll) * 31 + 6, 130, 16, Component.literal("name"));
                box.setMaxLength(32);
                box.setBordered(true);
                box.setValue(s.get("name").getAsString());
                addRenderableWidget(box);
                nameBoxes.add(box);
            }
        }
    }

    @Override
    public void tick() {
        long now = System.currentTimeMillis();   // live data while open (not while typing a name)
        if (now - lastRefresh > 2000 && tab <= T_STATS && nameBoxes.stream().noneMatch(EditBox::isFocused)
                && planBoxes.stream().noneMatch(EditBox::isFocused)
                && minecraft != null && minecraft.player != null) {
            lastRefresh = now;
            minecraft.player.connection.sendCommand("maglev menu");
        }
    }

    /** Scale the whole window down so it always fits (big GUI scale / small screens). */
    private double mapX(double mx) { return (mx - width / 2.0) / k + width / 2.0; }
    private double mapY(double my) { return (my - height / 2.0) / k + height / 2.0; }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        k = (float) Math.min(1.0, Math.min((height - 10) / (double) H, (width - 10) / (double) W));
        g.fill(0, 0, width, height, a(0x99050608));
        g.pose().pushPose();
        g.pose().translate(width / 2f, height / 2f, 0);
        g.pose().scale(k, k, 1);
        g.pose().translate(-width / 2f, -height / 2f, 0);
        renderInner(g, (int) mapX(mx), (int) mapY(my), pt);
        g.pose().popPose();
    }

    private void renderInner(GuiGraphics g, int mx, int my, float pt) {
        long now = System.currentTimeMillis();
        open = Math.min(1f, open + (lastFrame == 0 ? 0 : (now - lastFrame) / 160f));
        lastFrame = now;
        hits.clear();
        int slide = (int) ((1 - open) * 8);
        wy = (height - H) / 2 + slide;

        // shadow + window
        for (int i = 4; i >= 1; i--) rr(g, wx - i, wy - i + 2, W + i * 2, H + i * 2, R + i, 0x16000000);
        rr(g, wx, wy, W, H, R, WIN);
        rr(g, wx, wy, SIDE, H, R, SIDEBG);
        g.fill(wx + SIDE - R, wy, wx + SIDE, wy + H, a(SIDEBG));
        g.fill(wx + SIDE, wy + 8, wx + SIDE + 1, wy + H - 8, a(BORDER));

        // brand
        rr(g, wx + 12, wy + 12, 16, 16, 4, ACCENT);
        label(g, "◆", wx + 16, wy + 16, 0xFF0B0C10);
        label(g, "Maglev", wx + 33, wy + 12, TEXT);
        label(g, "Rail", wx + 33, wy + 21, MUTED);

        // tabs
        for (int i = 0; i < TABS.length; i++) {
            int ty = wy + 40 + i * 20;
            boolean sel = tab == i, in = mx >= wx + 6 && mx < wx + SIDE - 6 && my >= ty && my < ty + 18;
            float hv = hoverAnim("tab" + i, in || sel);
            if (hv > 0.01f) rr(g, wx + 6, ty, SIDE - 12, 18, 4, mix(0x00FFFFFF, sel ? 0x1FFFFFFF : 0x0FFFFFFF, hv));
            if (sel) rr(g, wx + 6, ty + 4, 2, 10, 1, ACCENT);
            label(g, ICONS[i], wx + 15, ty + 5, sel ? ACCENT : mix(DIM, MUTED, hv));
            label(g, TABS[i], wx + 28, ty + 5, sel ? TEXT : mix(MUTED, TEXT, hv * 0.6f));
            final int idx = i;
            hits.add(new Hit(wx + 6, ty, SIDE - 12, 18, () -> { tab = idx; scroll = 0; rebuild(); }));
        }

        // footer: version pill + update badge
        String v = "v" + MaglevUpdater.installed();
        rr(g, wx + 12, wy + H - 40, font.width(v) + 10, 12, 6, CARD_HI);
        label(g, v, wx + 17, wy + H - 38, MUTED);
        if (MaglevUpdater.state() == MaglevUpdater.State.AVAILABLE) {
            int bx = wx + 26 + font.width(v);
            rr(g, bx, wy + H - 40, font.width("update") + 10, 12, 6, 0xFF143A26);
            label(g, "update", bx + 5, wy + H - 38, OK);
            hits.add(new Hit(bx, wy + H - 40, font.width("update") + 10, 12, () -> { tab = T_UPDATES; rebuild(); }));
        }
        label(g, font.plainSubstrByWidth("N / Esc to close", SIDE - 20), wx + 12, wy + H - 22, DIM);

        // page header
        int cx = wx + SIDE + 16, cy = wy + 12, cw = W - SIDE - 32;
        label(g, TABS[tab], cx, cy, TEXT);
        label(g, SUBS[tab], cx + font.width(TABS[tab]) + 8, cy, DIM);
        g.fill(cx, cy + 14, cx + cw, cy + 15, a(BORDER));
        int y0 = cy + 24;
        switch (tab) {
            case T_BUILD -> drawBuild(g, mx, my, cx, y0, cw);
            case T_TRAIN -> drawTrains(g, mx, my, cx, y0, cw);
            case T_MAP -> drawMap(g, mx, my, cx, y0, cw);
            case T_STATIONS -> drawStations(g, mx, my, cx, y0 + 8, cw);
            case T_STATS -> drawStats(g, cx, y0, cw);
            case T_SETTINGS -> drawSettings(g, mx, my, cx, y0, cw);
            case T_GUIDE -> drawGuide(g, cx, y0, cw);
            default -> drawUpdates(g, mx, my, cx, y0, cw);
        }

        // toast
        long age = now - toastAt;
        if (age < 2600 && !toast.isEmpty()) {
            float t = age < 150 ? age / 150f : age > 2300 ? (2600 - age) / 300f : 1f;
            int tw = font.width(toast) + 22, tx = wx + SIDE + (W - SIDE - tw) / 2, ty = wy + H - 22 - (int) (t * 4);
            float keep = open;
            open = keep * t;
            rr(g, tx, ty, tw, 15, 7, 0xF01B1E26);
            dot(g, tx + 7, ty + 5, toastColor);
            label(g, toast, tx + 16, ty + 4, TEXT);
            open = keep;
        }
        super.render(g, mx, my, pt);
    }

    // ------------------------------------------------------------------ pages
    private void savePlanNames() {
        JsonArray names = obj("plan").getAsJsonArray("names");
        for (int i = 0; i < Math.min(planBoxes.size(), names.size()); i++) {
            String v = planBoxes.get(i).getValue().trim();
            if (!v.isEmpty() && !v.equals(names.get(i).getAsString()) && minecraft != null && minecraft.player != null)
                minecraft.player.connection.sendCommand("maglev plan name " + (i + 1) + " " + v);
        }
    }

    private void drawBuild(GuiGraphics g, int mx, int my, int x, int y, int w) {
        if (!op()) { opOnly(g, x, y, w, "Planning and building lines"); return; }
        JsonObject plan = obj("plan");
        int km = plan.has("km") ? plan.get("km").getAsInt() : 8, n = plan.has("stations") ? plan.get("stations").getAsInt() : 5;
        // length + stations
        rr(g, x, y, w, 30, R, CARD);
        label(g, "Length", x + 10, y + 11, MUTED);
        button(g, mx, my, x + 52, y + 6, 18, 18, "-", ACCENT, () -> cmd("maglev plan km " + Math.max(1, km - 1), null));
        String kt = km + " km";
        label(g, kt, x + 76 + (30 - font.width(kt)) / 2, y + 11, TEXT);
        button(g, mx, my, x + 110, y + 6, 18, 18, "+", ACCENT, () -> cmd("maglev plan km " + Math.min(64, km + 1), null));
        label(g, "Stations", x + 146, y + 11, MUTED);
        button(g, mx, my, x + 192, y + 6, 18, 18, "-", ACCENT, () -> { savePlanNames(); cmd("maglev plan stations " + Math.max(2, n - 1), null); });
        label(g, String.valueOf(n), x + 216 + (12 - font.width(String.valueOf(n))) / 2, y + 11, TEXT);
        button(g, mx, my, x + 232, y + 6, 18, 18, "+", ACCENT, () -> { savePlanNames(); cmd("maglev plan stations " + Math.min(12, n + 1), null); });
        // direction: click to cycle facing -> east -> south -> west -> north
        String dir = plan.has("dir") ? plan.get("dir").getAsString() : "facing";
        String[] dirs = {"facing", "east", "south", "west", "north"};
        int di = java.util.Arrays.asList(dirs).indexOf(dir);
        String next = dirs[(Math.max(0, di) + 1) % dirs.length];
        String dl = dir.equals("facing") ? "Way I face" : Character.toUpperCase(dir.charAt(0)) + dir.substring(1);
        int dx = x + 262, dw = Math.max(60, w - 262 - 6);
        button(g, mx, my, dx, y + 6, dw, 18, "→ " + dl, ACCENT, () -> { savePlanNames(); cmd("maglev plan dir " + next, null); });
        // station names (edit boxes are widgets) + where each one will be
        section(g, "Stations (click a name to change it)", x, y + 36);
        JsonArray at = plan.has("at") ? plan.getAsJsonArray("at") : new JsonArray();
        int cw = (w - 8) / 3;
        for (int i = 0; i < planBoxes.size(); i++) {
            int bx = x + (i % 3) * (cw + 4), by = y + 46 + (i / 3) * 22;
            rr(g, bx, by - 2, cw, 18, 4, CARD);
            label(g, String.valueOf(i + 1), bx + 4, by + 3, ACCENT);
            if (i < at.size()) {
                String d = String.format("%.1fk", at.get(i).getAsDouble());
                label(g, d, bx + cw - 2 - font.width(d), by + 18 - 8, DIM);
            }
        }
        int rowsUsed = (planBoxes.size() + 2) / 3;
        int by = y + 50 + rowsUsed * 22;
        String err = plan.has("error") ? plan.get("error").getAsString() : "";
        if (!err.isEmpty()) label(g, font.plainSubstrByWidth("\u26A0 " + err, w), x, by, WARN);
        else label(g, font.plainSubstrByWidth("Builds " + (plan.has("dir") && !plan.get("dir").getAsString().equals("facing") ? plan.get("dir").getAsString().toUpperCase() : "the way you face") + " from where you stand, on your right. 3 platforms per station.", w), x, by, DIM);
        int bw = (w - 8) / 3;
        button(g, mx, my, x, by + 12, bw, 20, "Save names", ACCENT, () -> { savePlanNames(); notify("Names saved", OK); });
        button(g, mx, my, x + bw + 4, by + 12, bw, 20, "Preview route", ACCENT, () -> { savePlanNames(); cmd("maglev plan preview", "Look around - glowing line!"); onClose(); });
        button(g, mx, my, x + 2 * (bw + 4), by + 12, bw, 20, "Build here", OK, () -> { savePlanNames(); cmd("maglev build", "Building..."); });
        // the current line
        JsonObject l = obj("line");
        boolean has = l.has("has") && l.get("has").getAsBoolean();
        boolean prep = l.has("preparing") && l.get("preparing").getAsBoolean();
        int built = (int) num(l, "built"), left = (int) num(l, "left");
        int ly = by + 40;
        rr(g, x, ly, w, 26, R, CARD);
        boolean removing = data.has("removing") && data.get("removing").getAsBoolean();
        String status = removing ? "Removing the line..." : !has ? "No line yet" : prep ? "Loading terrain..." : left > 0 ? String.format("Building %.1f km", built / 1000.0) : String.format("Line: %.1f km", built / 1000.0);
        label(g, status, x + 8, ly + 5, left > 0 ? ACCENT : TEXT);
        rr(g, x + 8, ly + 17, 90, 4, 2, INSET);
        if (has) { float p = left > 0 ? built / (float) (built + left) : 1f; rr(g, x + 8, ly + 17, Math.max(4, (int) (90 * p)), 4, 2, left > 0 ? ACCENT : OK); }
        int sb = 44;
        boolean armed = System.currentTimeMillis() - removeArmed < 3000;
        button(g, mx, my, x + w - 4 * (sb + 3) - 3, ly + 4, sb, 18, armed ? "Sure?" : "Remove", RED, () -> {
            if (System.currentTimeMillis() - removeArmed < 3000) { removeArmed = 0; cmd("maglev remove confirm", "Removing the line"); }
            else { removeArmed = System.currentTimeMillis(); notify("Click Remove again to delete the line", WARN); }
        });
        button(g, mx, my, x + w - 3 * (sb + 3) - 3, ly + 4, sb, 18, "+4 km", ACCENT, () -> cmd("maglev more", "Extending..."));
        button(g, mx, my, x + w - 2 * (sb + 3) - 3, ly + 4, sb, 18, "Pause", RED, () -> cmd("maglev stop", "Paused"));
        button(g, mx, my, x + w - (sb + 3) - 3, ly + 4, sb, 18, "Repair", ACCENT, () -> cmd("maglev check", "Checking..."));
    }

    private void drawTrains(GuiGraphics g, int mx, int my, int x, int y, int w) {
        int cy = y;
        if (op()) {
            int bw = (w - 9) / 4;
            button(g, mx, my, x, y, bw, 20, "\u25B6 Start", OK, () -> cmd("maglev start", "Starting..."));
            button(g, mx, my, x + (bw + 3), y, bw, 20, "\u25A0 Stop all", RED, () -> cmd("maglev halt", "All trains stopping"));
            button(g, mx, my, x + 2 * (bw + 3), y, bw, 20, "Resume", ACCENT, () -> cmd("maglev resume", "Trains resumed"));
            button(g, mx, my, x + 3 * (bw + 3), y, bw, 20, "\u21BA To start", WARN, () -> cmd("maglev return", "Trains returning to the first station"));
            cy += 26;
        }
        JsonArray tl = arr("trainList");
        if (tl.isEmpty()) {
            rr(g, x, cy, w, 30, R, CARD);
            label(g, "No trains yet - build a line, then Start all trains.", x + 10, cy + 11, MUTED);
            return;
        }
        selTrain = Math.min(selTrain, tl.size() - 1);
        int visible = 3;
        for (int i = scroll; i < Math.min(tl.size(), scroll + visible); i++) {
            JsonObject t = tl.get(i).getAsJsonObject();
            boolean sel = i == selTrain, ok = t.get("ok").getAsBoolean();
            int ry = cy + (i - scroll) * 27;
            boolean in = mx >= x && my >= ry && mx < x + w && my < ry + 24;
            rr(g, x, ry, w, 24, R, sel ? CARD_HI : in ? mix(CARD, CARD_HI, 0.5f) : CARD);
            if (sel) rr(g, x, ry + 5, 2, 14, 1, ACCENT);
            boolean express = t.get("kind").getAsString().equalsIgnoreCase("express");
            dot(g, x + 8, ry + 5, !ok ? WARN : t.get("kmh").getAsLong() > 0 ? ACCENT : OK);
            label(g, "Train " + (i + 1), x + 18, ry + 3, TEXT);
            String tag = "P" + t.get("platform").getAsInt() + " " + t.get("kind").getAsString().toUpperCase();
            int tw = font.width(tag) + 8;
            rr(g, x + 66, ry + 2, tw, 10, 3, express ? 0xFF4A1C22 : 0xFF143A26);
            label(g, tag, x + 70, ry + 3, express ? 0xFFFF8A8A : 0xFF8AF0B8);
            String kmh = t.get("kmh").getAsLong() + " km/h";
            label(g, kmh, x + w - 8 - font.width(kmh), ry + 3, MUTED);
            String st = t.get("state").getAsString() + (t.has("km") ? String.format("   \u00B7   %.1f km", t.get("km").getAsDouble()) : "");
            Fit.text(g, font, st, x + 18, ry + 13, w - 26, a(MUTED));
            final int idx = i;
            hits.add(new Hit(x, ry, w, 24, () -> selTrain = idx));
        }
        if (tl.size() > visible) label(g, "scroll for more", x + w - font.width("scroll for more"), cy + visible * 27 - 3, DIM);
        // stops of the selected train (click a station to make this train stop there / skip it)
        JsonObject t = tl.get(selTrain).getAsJsonObject();
        int plat = t.get("platform").getAsInt();
        int sy = cy + Math.min(visible, tl.size()) * 27 + 4;
        section(g, "Train " + (selTrain + 1) + " stops" + (op() ? "  (click to stop/skip)" : ""), x, sy);
        JsonArray stns = arr("stations");
        JsonArray pat = data.has("pattern") ? data.getAsJsonArray("pattern") : new JsonArray();
        JsonArray row = pat.size() >= plat ? pat.get(plat - 1).getAsJsonArray() : new JsonArray();
        JsonArray sched = t.getAsJsonArray("schedule");
        int entry = t.get("entry").getAsInt();
        String nextStop = entry >= 0 && entry < sched.size() ? sched.get(entry).getAsString() : "";
        int sx = x, line = sy + 11;
        for (int i = 0; i < stns.size(); i++) {
            String n = stns.get(i).getAsJsonObject().get("name").getAsString();
            boolean stops = i < row.size() && row.get(i).getAsBoolean(), end = i == 0 || i == stns.size() - 1;
            String lbl = (stops ? "\u2714 " : "\u2718 ") + n;
            int cwid = Math.min(w, font.width(lbl) + 10);
            if (sx + cwid > x + w) { sx = x; line += 14; }
            if (line > wy + H - 28) break;
            boolean isNext = n.equals(nextStop);
            rr(g, sx, line, cwid, 12, 4, isNext ? 0xFF0B3A66 : stops ? 0xFF143A26 : CARD);
            Fit.text(g, font, lbl, sx + 5, line + 2, cwid - 8, a(isNext ? ACCENT : stops ? OK : DIM));
            if (op() && !end) {
                final int si = i + 1;
                final boolean now = stops;
                hits.add(new Hit(sx, line, cwid, 12, () -> cmd("maglev schedule " + plat + " " + si + (now ? " skip" : " stop"), (now ? "Skipping " : "Stopping at ") + n)));
            }
            sx += cwid + 3;
        }
    }

    private void drawStations(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonArray st = arr("stations");
        if (st.isEmpty()) { label(g, "No stations yet - build a line first.", x, y + 4, MUTED); return; }
        for (int i = scroll; i < Math.min(st.size(), scroll + 6); i++) {
            JsonObject s = st.get(i).getAsJsonObject();
            int ry = y + (i - scroll) * 31 - 8;
            rr(g, x, ry, w, 27, R, CARD);
            rr(g, x + 6, ry + 7, 13, 13, 6, 0xFF0B3A66);
            String num = String.valueOf(s.get("i").getAsInt());
            label(g, num, x + 13 - font.width(num) / 2, ry + 10, ACCENT);
            String eta = s.has("eta") ? s.get("eta").getAsString() : "-";
            label(g, eta, x + 160, ry + 10, eta.startsWith("train") ? OK : MUTED);
            final int idx = s.get("i").getAsInt();
            final int boxIdx = i - scroll;
            button(g, mx, my, x + w - 96, ry + 4, 46, 19, "Rename", ACCENT, () -> {
                if (boxIdx < nameBoxes.size()) {
                    String n = nameBoxes.get(boxIdx).getValue().trim();
                    if (!n.isEmpty()) cmd("maglev rename " + idx + " " + n, "Renamed");
                }
            });
            String tp = "tp @s " + s.get("x").getAsInt() + " " + (s.get("y").getAsInt() + 1) + " " + s.get("z").getAsInt();
            button(g, mx, my, x + w - 46, ry + 4, 42, 19, "TP", ACCENT, () -> { cmd(tp, null); onClose(); });
        }
        button(g, mx, my, x + w - 118, wy + H - 28, 118, 18, "Add all to Xaero map", ACCENT, () -> cmd("maglev xaero", "Click the stations in chat"));
        label(g, st.size() > 6 ? "Scroll for more (" + st.size() + ")" : "Names update trains by themselves.", x, wy + H - 22, DIM);
    }

    private void drawSettings(GuiGraphics g, int mx, int my, int x, int y, int w) {
        if (!op()) { opOnly(g, x, y, w, "Changing settings"); return; }
        JsonObject s = obj("settings");
        row(g, mx, my, x, y, w, "Top speed", fmt(num(s, "top")) + " b/s  \u00B7  " + Math.round(num(s, "top") * 3.6) + " km/h",
                "maglev speed ", num(s, "top"), new double[]{60, 100, 150, 200}, 10, 1000, 10);
        row(g, mx, my, x, y + 31, w, "Manual driving", fmt(num(s, "manual")) + " b/s",
                "maglev manualspeed ", num(s, "manual"), new double[]{20, 40, 60}, 5, 1000, 5);
        row(g, mx, my, x, y + 62, w, "Acceleration", fmt(num(s, "accel")) + " b/s\u00B2",
                "maglev accel ", num(s, "accel"), new double[]{3, 10, 25}, 1, 200, 1);
        row(g, mx, my, x, y + 93, w, "Stop time", fmt(num(s, "wait")) + " s at each station",
                "maglev wait ", num(s, "wait"), new double[]{10, 20, 30, 60}, 3, 600, 5);
        // colour scheme for new trains
        rr(g, x, y + 124, w, 28, R, CARD);
        label(g, "Train colour", x + 10, y + 134, MUTED);
        String cur = s.has("colour") ? s.get("colour").getAsString() : "classic";
        String[] names = {"classic", "scarlet", "emerald", "sunset", "midnight"};
        int[] cols = {0xFF2A4DB0, 0xFFC8303A, 0xFF2E9E4A, 0xFFE07A1F, 0xFF22A6B8};
        int cx = x + 84;
        for (int i = 0; i < names.length; i++) {
            String n = names[i];
            int bw = font.width(n) + 16;
            boolean sel = n.equals(cur), in = mx >= cx && my >= y + 129 && mx < cx + bw && my < y + 147;
            float hv = hoverAnim("col" + n, in || sel);
            rr(g, cx, y + 129, bw, 18, 4, mix(CARD_HI, mix(CARD_HI, cols[i], 0.35f), hv));
            dot(g, cx + 5, y + 136, cols[i]);
            label(g, n, cx + 12, y + 134, sel ? TEXT : MUTED);
            hits.add(new Hit(cx, y + 129, bw, 18, () -> cmd("maglev colour " + n, "New trains: " + n)));
            cx += bw + 3;
        }
        // switches
        rr(g, x, y + 155, w, 28, R, CARD);
        String[][] sw = {{"boost", "Speed boost", "maglev boost "}, {"sounds", "Sounds", "maglev toggle sounds"},
                {"autoseat", "Auto-seat", "maglev toggle autoseat"}, {"screens", "Info screens", "maglev toggle screens"}};
        int sx = x + 10;
        for (String[] e : sw) {
            boolean on = s.has(e[0]) && s.get(e[0]).getAsBoolean();
            label(g, e[1], sx, y + 165, TEXT);
            int tx = sx + font.width(e[1]) + 5, ty = y + 162;
            float k = hoverAnim("sw" + e[0], on);
            rr(g, tx, ty, 22, 12, 6, mix(0xFF2A2E38, OK, k));
            rr(g, tx + 2 + (int) (10 * k), ty + 2, 8, 8, 4, 0xFFEFF1F5);
            String c = e[0].equals("boost") ? e[2] + !on : e[2];
            hits.add(new Hit(sx, ty - 2, tx + 22 - sx, 16, () -> cmd(c, e[1] + (on ? " off" : " on"))));
            sx = tx + 30;
        }
        label(g, "Colour applies to trains you build next. Other changes are instant.", x, wy + H - 22, DIM);
    }

    private void row(GuiGraphics g, int mx, int my, int x, int y, int w, String name, String value, String command,
                     double cur, double[] presets, double min, double max, double step) {
        rr(g, x, y, w, 28, R, CARD);
        label(g, name, x + 10, y + 4, MUTED);
        label(g, value, x + 10, y + 15, TEXT);
        int bx = x + w - 6;
        for (int i = presets.length - 1; i >= 0; i--) {
            String l = fmt(presets[i]);
            int bw = font.width(l) + 10;
            bx -= bw + 3;
            double v = presets[i];
            boolean sel = Math.abs(cur - v) < 1e-6;
            button(g, mx, my, bx, y + 5, bw, 18, l, sel ? OK : ACCENT, () -> cmd(command + fmt(v), name + " set to " + fmt(v)));
        }
        bx -= 22;
        button(g, mx, my, bx, y + 5, 18, 18, "+", ACCENT, () -> cmd(command + fmt(Math.min(max, cur + step)), null));
        bx -= 21;
        button(g, mx, my, bx, y + 5, 18, 18, "-", ACCENT, () -> cmd(command + fmt(Math.max(min, cur - step)), null));
    }

    private static final String[][] GUIDE = {
        {"1  Build", "Stand on open ground (higher = better view). Line > Build here. The line goes EAST, south of you."},
        {"2  Wait", "The station and train appear, then the guideway builds itself (8 km, ~2 min). A station every 2 km."},
        {"3  Start", "Train > Start autopilot. The train drives itself between all stations, back and forth."},
        {"4  Ride", "Walk in through a door and sit down. Above 30 b/s you're seated automatically."},
        {"5  Drive", "Right-click the MIDDLE controls in a cab, W/S to drive. The autopilot pauses while you drive."},
        {"6  Tune", "Settings: speed, acceleration, stop time. Stations: rename and teleport."},
        {"Screens", "Riding: next stop + arrival time on top. Platforms: when the next train comes and where it is."},
        {"Servers", "Server and players need this mod + Create + Alex's Caves. The buttons need op."},
    };

    private void drawGuide(GuiGraphics g, int x, int y, int w) {
        int ty = y;
        for (String[] e : GUIDE) {
            if (ty > wy + H - 30) break;
            label(g, e[0], x, ty, ACCENT);
            List<FormattedCharSequence> lines = font.split(Component.literal(e[1]), w - 54);
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), x + 54, ty + i * 9, a(i == 0 ? TEXT : MUTED), false);
            ty += Math.max(1, lines.size()) * 9 + 4;
        }
    }

    private void drawUpdates(GuiGraphics g, int mx, int my, int x, int y, int w) {
        rr(g, x, y, w, 60, R, CARD);
        section(g, "Version", x + 10, y + 8);
        label(g, "Installed  v" + MaglevUpdater.installed(), x + 10, y + 21, TEXT);
        String lat = MaglevUpdater.latest().isEmpty() ? "-" : "v" + MaglevUpdater.latest();
        label(g, "Latest on GitHub  " + lat, x + 10, y + 33, TEXT);
        MaglevUpdater.State st = MaglevUpdater.state();
        int c = st == MaglevUpdater.State.UP_TO_DATE || st == MaglevUpdater.State.READY ? OK
                : st == MaglevUpdater.State.ERROR ? RED : st == MaglevUpdater.State.AVAILABLE ? ACCENT : MUTED;
        dot(g, x + 10, y + 47, c);
        label(g, font.plainSubstrByWidth(MaglevUpdater.message(), w - (st == MaglevUpdater.State.DOWNLOADING ? 140 : 30)), x + 20, y + 45, c);
        if (st == MaglevUpdater.State.DOWNLOADING) {
            rr(g, x + w - 110, y + 46, 100, 6, 3, INSET);
            rr(g, x + w - 110, y + 46, Math.max(6, (int) (100 * MaglevUpdater.progress())), 6, 3, ACCENT);
        }
        int by = y + 68, bw = (w - 6) / 2;
        button(g, mx, my, x, by, bw, 22, "Check now", ACCENT, () -> MaglevUpdater.checkAsync(true));
        if (st == MaglevUpdater.State.AVAILABLE)
            button(g, mx, my, x + bw + 6, by, bw, 22, "Download & install", OK, MaglevUpdater::downloadAsync);
        else
            button(g, mx, my, x + bw + 6, by, bw, 22, "Open releases page", ACCENT,
                    () -> net.minecraft.Util.getPlatform().openUri("https://github.com/" + MaglevUpdater.REPO + "/releases"));
        if (!MaglevUpdater.notes().isEmpty()) {
            section(g, "What's new", x, by + 32);
            List<FormattedCharSequence> lines = font.split(Component.literal(MaglevUpdater.notes()), w);
            int maxLines = Math.max(0, (wy + H - 32 - (by + 44)) / 10);
            for (int i = 0; i < Math.min(maxLines, lines.size()); i++) g.drawString(font, lines.get(i), x, by + 44 + i * 10, a(MUTED), false);
        }
        label(g, font.plainSubstrByWidth("Updates install when you close Minecraft.", w), x, wy + H - 22, DIM);
    }

    private void drawMap(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonObject m = obj("map");
        JsonArray st = arr("stations");
        if (!m.has("west") || st.isEmpty()) { label(g, "No line yet - build one on the Line tab.", x, y + 4, MUTED); return; }
        double west = m.get("west").getAsDouble(), east = Math.max(west + 1, m.get("east").getAsDouble());
        rr(g, x, y, w, 130, R, INSET);
        int lx = x + 18, rx = x + w - 18, ly = y + 64;
        java.util.function.DoubleUnaryOperator px = v -> lx + (rx - lx) * Math.max(0, Math.min(1, (v - west) / (east - west)));
        // the line
        rr(g, lx, ly - 2, rx - lx, 4, 2, 0xFF24364F);
        // km ticks
        for (int k = 0; k <= (int) ((east - west) / 1000); k++) {
            int tx = (int) px.applyAsDouble(west + k * 1000.0);
            g.fill(tx, ly + 4, tx + 1, ly + 7, a(0x40FFFFFF));
            if (k % 2 == 0) { String t = k + " km"; label(g, t, tx - font.width(t) / 2, ly + 30, DIM); }
        }
        // stations
        for (int i = 0; i < st.size(); i++) {
            JsonObject s = st.get(i).getAsJsonObject();
            int sx = (int) px.applyAsDouble(s.has("u") ? s.get("u").getAsDouble() : s.get("x").getAsDouble());
            rr(g, sx - 4, ly - 4, 9, 9, 4, 0xFFE6E8EE);
            rr(g, sx - 2, ly - 2, 5, 5, 2, 0xFF0B3A66);
            String n = s.get("name").getAsString();
            int nw = font.width(n), ny = i % 2 == 0 ? ly - 20 : ly + 12;
            int nx = Math.max(x + 4, Math.min(x + w - 4 - nw, sx - nw / 2));
            label(g, n, nx, ny, TEXT);
            g.fill(sx, i % 2 == 0 ? ly - 10 : ly + 5, sx + 1, i % 2 == 0 ? ly - 5 : ly + 10, a(0x40FFFFFF));
        }
        // trains (live)
        JsonArray tr = m.has("trains") ? m.getAsJsonArray("trains") : new JsonArray();
        long blink = System.currentTimeMillis() / 400 % 2;
        for (JsonElement e : tr) {
            JsonObject t = e.getAsJsonObject();
            int tx = (int) px.applyAsDouble(t.get("x").getAsDouble());
            double dir = t.get("dir").getAsDouble(), v = t.get("v").getAsDouble();
            int col = v < 1 ? OK : ACCENT;
            rr(g, tx - 6, ly - 13, 13, 7, 3, col);
            String arrow = dir > 0 ? "\u25B6" : dir < 0 ? "\u25C0" : "\u25A0";
            if (v >= 1 || blink == 0) label(g, arrow, tx - 3, ly - 14, 0xFF0B0C10);
        }
        // legend + train list
        int ly2 = y + 140;
        dot(g, x, ly2 + 2, ACCENT); label(g, "moving", x + 8, ly2, MUTED);
        dot(g, x + 56, ly2 + 2, OK); label(g, "at a station", x + 64, ly2, MUTED);
        label(g, tr.size() + " train" + (tr.size() == 1 ? "" : "s") + " on the line  \u00B7  " + String.format("%.1f km", (east - west) / 1000), x + w - font.width(tr.size() + " trains on the line  \u00B7  00.0 km") , ly2, MUTED);
        int i = 0;
        for (JsonElement e : tr) {
            if (i >= 3) break;
            JsonObject t = e.getAsJsonObject();
            double v = t.get("v").getAsDouble(), dir = t.get("dir").getAsDouble();
            String line = "Train " + (i + 1) + ":  " + (v < 1 ? "stopped" : (dir > 0 ? "eastbound" : "westbound") + "  " + Math.round(v * 3.6) + " km/h")
                    + "  \u00B7  " + String.format("%.1f km", (t.get("x").getAsDouble() - west) / 1000) + " from " + (st.isEmpty() ? "the start" : st.get(0).getAsJsonObject().get("name").getAsString());
            label(g, line, x, ly2 + 14 + i * 11, TEXT);
            i++;
        }
    }

    private void drawStats(GuiGraphics g, int x, int y, int w) {
        JsonObject s = obj("stats");
        if (!s.has("distance")) { label(g, "No rides yet - hop on a train!", x, y + 4, MUTED); return; }
        String[][] cards = {
            {"Distance", String.format("%.1f km", s.get("distance").getAsDouble() / 1000)},
            {"Top speed", Math.round(s.get("top").getAsDouble() * 3.6) + " km/h"},
            {"Rides", String.valueOf(s.get("rides").getAsInt())},
            {"Stations", s.get("visited").getAsInt() + " / " + s.get("stations").getAsInt()},
        };
        int cw = (w - 9) / 4;
        for (int i = 0; i < 4; i++) {
            int cx = x + i * (cw + 3);
            rr(g, cx, y, cw, 36, R, CARD);
            label(g, cards[i][0], cx + 7, y + 6, DIM);
            label(g, cards[i][1], cx + 7, y + 20, TEXT);
        }
        section(g, "Achievements", x, y + 46);
        JsonArray ach = s.getAsJsonArray("achievements");
        int ay = y + 58;
        for (int i = 0; i < ach.size(); i++) {
            JsonObject a = ach.get(i).getAsJsonObject();
            boolean got = a.get("got").getAsBoolean();
            int col = i % 2, row = i / 2, ax = x + col * (w / 2 + 2), aw = w / 2 - 2;
            rr(g, ax, ay + row * 26, aw, 23, 5, got ? 0xFF16261C : CARD);
            label(g, got ? "\u2605" : "\u2606", ax + 6, ay + row * 26 + 3, got ? WARN : DIM);
            label(g, a.get("title").getAsString(), ax + 18, ay + row * 26 + 3, got ? TEXT : MUTED);
            label(g, font.plainSubstrByWidth(a.get("desc").getAsString(), aw - 22), ax + 18, ay + row * 26 + 13, DIM);
        }
    }

    private static String fmt(double v) { return v == Math.floor(v) ? String.valueOf((long) v) : String.format("%.1f", v); }

    // ------------------------------------------------------------------ input
    @Override
    public boolean mouseClicked(double rmx, double rmy, int button) {
        double mx = mapX(rmx), my = mapY(rmy);
        if (button == 0) {
            for (Hit h : new ArrayList<>(hits)) {
                if (h.in(mx, my)) {
                    Minecraft.getInstance().getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance
                            .forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1f));
                    h.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int b) { return super.mouseReleased(mapX(mx), mapY(my), b); }

    @Override
    public boolean mouseDragged(double mx, double my, int b, double dx, double dy) { return super.mouseDragged(mapX(mx), mapY(my), b, dx / k, dy / k); }

    @Override
    public boolean mouseScrolled(double rmx, double rmy, double sx, double sy) {
        double mx = mapX(rmx), my = mapY(rmy);
        if (tab == T_TRAIN) {
            int n = arr("trainList").size();
            scroll = Math.max(0, Math.min(Math.max(0, n - 4), scroll - (int) Math.signum(sy)));
            return true;
        }
        if (tab == T_STATIONS) {
            int n = arr("stations").size();
            int ns = Math.max(0, Math.min(Math.max(0, n - 6), scroll - (int) Math.signum(sy)));
            if (ns != scroll) { scroll = ns; rebuild(); }
            return true;
        }
        return super.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (MaglevClient.OPEN.matches(key, scan) && nameBoxes.stream().noneMatch(EditBox::isFocused) && planBoxes.stream().noneMatch(EditBox::isFocused)) { onClose(); return true; }
        return super.keyPressed(key, scan, mods);
    }
}
