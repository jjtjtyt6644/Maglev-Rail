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
 * fade-in, live data. The window grows with the screen, and every page scrolls, so nothing has to be squeezed.
 * Every button runs a /maglev command (so the server checks permissions) and then asks for fresh data; the open
 * window also refreshes itself every 2 seconds.
 */
public class MaglevScreen extends Screen {
    private static final int SIDE = 116, R = 6, PAD = 10, GAP = 8, ROW = 22;
    private static final int T_BUILD = 0, T_TRAIN = 1, T_MAP = 2, T_STATIONS = 3, T_STATS = 4, T_SETTINGS = 5, T_GUIDE = 6, T_UPDATES = 7;
    private static final int WIN = 0xF70E1015, SIDEBG = 0xFF0B0C10, CARD = 0xFF14161C, CARD_HI = 0xFF1B1E26, INSET = 0xFF0F1116,
            BORDER = 0x18FFFFFF, TEXT = 0xFFE6E8EE, MUTED = 0xFF8B92A1, DIM = 0xFF5C6373,
            ACCENT = 0xFF3FA9FF, RED = 0xFFFF5A64, OK = 0xFF4CD787, WARN = 0xFFFFC23D;
    private static final String[] TABS = {"Build", "Trains", "Map", "Stations", "Stats", "Settings", "Guide", "Updates"};
    private static final String[] SUBS = {"Plan your line, preview, build", "Every train, its platform and schedule", "Live route map",
            "Rename and travel between stops", "Your rides and achievements", "Speed, colours, sounds and more", "How everything works", "Version and one-click updates"};
    private static final String[] ICONS = {"◆", "▶", "≡", "⌂", "★", "⚙", "?", "↻"};
    private static int tab = 0;
    private static final int[] pageScroll = new int[TABS.length];

    private JsonObject data;
    /** when the data arrived: times count down live between the 2-second refreshes */
    private long dataAt = System.currentTimeMillis();
    private static final net.minecraft.resources.ResourceLocation LOGO = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("maglevfix", "textures/gui/logo.png");
    private static final int LOCAL_C = 0xFF4CD787, EXPRESS_C = 0xFFFF5A64, BRANCH_C = 0xFFB58CFF;
    private final List<Hit> hits = new ArrayList<>();
    private final List<EditBox> nameBoxes = new ArrayList<>();
    private final List<EditBox> planBoxes = new ArrayList<>();
    private int selTrain = 0;
    private float k = 1f;   // auto-fit scale
    private int W = 430, H = 280;   // window size (grows with the screen)
    private long removeArmed;   // 'Remove line' needs a second click within 3 s
    private final Map<String, Float> hover = new HashMap<>();
    private int wx, wy;
    private int clipTop = Integer.MIN_VALUE, clipBot = Integer.MAX_VALUE, contentH;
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
        this.dataAt = System.currentTimeMillis();
    }

    public void update(String json) {
        int oldStations = data.has("plan") ? data.getAsJsonObject("plan").get("stations").getAsInt() : -1;
        int oldNames = stops().size();
        this.data = JsonParser.parseString(json).getAsJsonObject();
        this.dataAt = System.currentTimeMillis();
        if (tab == T_BUILD && planBoxes.stream().noneMatch(EditBox::isFocused)
                && (oldStations != obj("plan").get("stations").getAsInt() || planBoxes.isEmpty())) rebuild();
        if (tab == T_STATIONS && nameBoxes.stream().noneMatch(EditBox::isFocused)) {   // keep what's being typed
            if (oldNames != stops().size() || nameBoxes.isEmpty()) rebuild();
            else for (int i = 0; i < nameBoxes.size(); i++) nameBoxes.get(i).setValue(stops().get(i).getAsJsonObject().get("name").getAsString());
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

    private int opOnly(GuiGraphics g, int x, int y, int w, String what) {
        rr(g, x, y, w, 44, R, CARD);
        label(g, "⚿ Operators only", x + PAD, y + 9, WARN);
        Fit.text(g, font, what + " - ask a server operator. The Maglev Phone works for everyone.", x + PAD, y + 25, w - 2 * PAD, a(MUTED));
        return y + 44;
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

    /** a click area - only where it is visible (pages scroll under the header) */
    private void hit(int x, int y, int w, int h, Runnable r) {
        int top = Math.max(y, clipTop), bot = Math.min(y + h, clipBot);
        if (bot > top) hits.add(new Hit(x, top, w, bot - top, r));
    }

    private boolean over(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && my >= y && mx < x + w && my < y + h && my >= clipTop && my < clipBot;
    }

    private void button(GuiGraphics g, int mx, int my, int x, int y, int w, int h, String label, int accent, Runnable r) {
        boolean in = over(mx, my, x, y, w, h);
        float hv = hoverAnim(label + x + "," + y, in);
        rr(g, x, y, w, h, 5, mix(CARD_HI, mix(CARD_HI, accent, 0.18f), hv));
        rr(g, x, y + h - 2, w, 2, 1, mix(BORDER, accent, hv));
        String l = font.width(label) > w - 6 ? font.plainSubstrByWidth(label, w - 6) : label;
        g.drawString(font, l, x + (w - font.width(l)) / 2, y + (h - 8) / 2, a(mix(TEXT, accent, hv)), false);
        hit(x, y, w, h, r);
    }

    private void label(GuiGraphics g, String s, int x, int y, int c) { g.drawString(font, s, x, y, a(c), false); }

    private void section(GuiGraphics g, String s, int x, int y) { label(g, s.toUpperCase(), x, y, DIM); }

    private void dot(GuiGraphics g, int x, int y, int c) { rr(g, x, y, 5, 5, 2, c); }

    /** wrapped paragraph; returns the y below it */
    private int para(GuiGraphics g, String s, int x, int y, int w, int c) {
        List<FormattedCharSequence> lines = font.split(Component.literal(s), w);
        for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), x, y + i * 10, a(c), false);
        return y + lines.size() * 10;
    }

    /** "Label      [-]  value  [+]" inside a card */
    private void stepper(GuiGraphics g, int mx, int my, int x, int y, int w, String name, String value, Runnable minus, Runnable plus) {
        int vw = Math.max(36, font.width(value) + 12);
        int px = x + w - 20, vx = px - 4 - vw, nx = vx - 4 - 20;
        Fit.text(g, font, name, x, y + 6, nx - x - 6, a(MUTED));
        button(g, mx, my, nx, y, 20, 20, "-", ACCENT, minus);
        rr(g, vx, y, vw, 20, 5, INSET);
        label(g, value, vx + (vw - font.width(value)) / 2, y + 6, TEXT);
        button(g, mx, my, px, y, 20, 20, "+", ACCENT, plus);
    }

    /** put an edit box at (x, y) this frame; hidden when scrolled out of view */
    /** a rounded text field behind an edit box (blue ring while typing), then put the box inside it */
    private final int[] labelEnd = new int[2];
    /** shorten a map label to fit, with "..." */
    private String fitName(String n, int max) {
        if (max <= 0 || font.width(n) <= max) return n;
        return font.plainSubstrByWidth(n, Math.max(0, max - font.width("..."))) + "...";
    }

    private void field(GuiGraphics g, EditBox box, int x, int y, int w, int h) {
        boolean f = box.isFocused();
        if (f) rr(g, x - 1, y - 1, w + 2, h + 2, 5, ACCENT);
        rr(g, x, y, w, h, 4, f ? 0xFF0C1A2B : INSET);
        placeBox(box, x + 5, y + (h - 8) / 2, w - 10);
    }

    private void placeBox(EditBox box, int x, int y, int w) {
        box.setX(x); box.setY(y); box.setWidth(w);
        box.visible = y >= clipTop && y + box.getHeight() <= clipBot;
        if (!box.visible && box.isFocused()) box.setFocused(false);
    }

    // ------------------------------------------------------------------ layout
    private void size() {
        W = Math.max(430, Math.min(600, width - 20));
        H = Math.max(280, Math.min(380, height - 20));
        wx = (width - W) / 2;
    }

    private void rebuild() {
        clearWidgets();
        nameBoxes.clear();
        planBoxes.clear();
        size();
        if (tab == T_BUILD && data.has("plan")) {
            for (JsonElement n : obj("plan").getAsJsonArray("names")) {
                EditBox box = new EditBox(font, 0, -100, 100, 14, Component.literal("station"));
                box.setMaxLength(32);
                box.setBordered(false);   // drawn by us: rounded, with a focus ring
                box.setTextColor(TEXT);
                box.setValue(n.getAsString());
                addRenderableWidget(box);
                planBoxes.add(box);
            }
        }
        if (tab == T_STATIONS) {
            for (JsonElement e : stops()) {
                EditBox box = new EditBox(font, 0, -100, 140, 16, Component.literal("name"));
                box.setMaxLength(32);
                box.setBordered(false);   // drawn by us: rounded, with a focus ring
                box.setTextColor(TEXT);
                box.setValue(e.getAsJsonObject().get("name").getAsString());
                addRenderableWidget(box);
                nameBoxes.add(box);
            }
        }
    }

    @Override
    public void tick() {
        long now = System.currentTimeMillis();   // live data while open (not while typing a name)
        boolean lite = obj("settings").has("lite") && obj("settings").get("lite").getAsBoolean();
        if (now - lastRefresh > (lite ? 5000 : 2000) && tab <= T_STATS && nameBoxes.stream().noneMatch(EditBox::isFocused)
                && planBoxes.stream().noneMatch(EditBox::isFocused)
                && minecraft != null && minecraft.player != null) {
            lastRefresh = now;
            minecraft.player.connection.sendCommand("maglev menu");
        }
    }

    /** Scale the whole window down so it always fits (big GUI scale / small screens). */
    private double mapX(double mx) { return (mx - width / 2.0) / k + width / 2.0; }
    private double mapY(double my) { return (my - height / 2.0) / k + height / 2.0; }
    private int toScreenX(double x) { return (int) Math.round((x - width / 2.0) * k + width / 2.0); }
    private int toScreenY(double y) { return (int) Math.round((y - height / 2.0) * k + height / 2.0); }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        size();
        k = (float) Math.min(1.0, Math.min((height - 8) / (double) H, (width - 8) / (double) W));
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
        clipTop = Integer.MIN_VALUE; clipBot = Integer.MAX_VALUE;
        int slide = (int) ((1 - open) * 8);
        wy = (height - H) / 2 + slide;

        // shadow + window
        for (int i = 4; i >= 1; i--) rr(g, wx - i, wy - i + 2, W + i * 2, H + i * 2, R + i, 0x16000000);
        rr(g, wx, wy, W, H, R, WIN);
        rr(g, wx, wy, SIDE, H, R, SIDEBG);
        g.fill(wx + SIDE - R, wy, wx + SIDE, wy + H, a(SIDEBG));
        g.fill(wx + SIDE, wy + 8, wx + SIDE + 1, wy + H - 8, a(BORDER));

        // brand: the logo + name
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
        com.mojang.blaze3d.systems.RenderSystem.setShaderColor(1f, 1f, 1f, open);
        g.blit(LOGO, wx + 11, wy + 10, 0, 0, 24, 24, 24, 24);   // 48 px pixel art drawn at 24: crisp at any GUI scale
        com.mojang.blaze3d.systems.RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        label(g, "Maglev", wx + 40, wy + 13, TEXT);
        label(g, "Rail", wx + 40, wy + 23, ACCENT);

        // tabs
        int tabH = Math.min(24, (H - 110) / TABS.length);
        for (int i = 0; i < TABS.length; i++) {
            int ty = wy + 46 + i * tabH;
            boolean sel = tab == i, in = over(mx, my, wx + 8, ty, SIDE - 16, tabH - 2);
            float hv = hoverAnim("tab" + i, in || sel);
            if (hv > 0.01f) rr(g, wx + 8, ty, SIDE - 16, tabH - 2, 5, mix(0x00FFFFFF, sel ? 0x1FFFFFFF : 0x0FFFFFFF, hv));
            if (sel) rr(g, wx + 8, ty + 5, 2, tabH - 12, 1, ACCENT);
            int ly = ty + (tabH - 2 - 8) / 2;
            label(g, ICONS[i], wx + 17, ly, sel ? ACCENT : mix(DIM, MUTED, hv));
            label(g, TABS[i], wx + 31, ly, sel ? TEXT : mix(MUTED, TEXT, hv * 0.6f));
            final int idx = i;
            hit(wx + 8, ty, SIDE - 16, tabH - 2, () -> { tab = idx; rebuild(); });
        }

        // footer: version pill + update badge
        String v = "v" + MaglevUpdater.installed();
        rr(g, wx + 14, wy + H - 42, font.width(v) + 10, 13, 6, CARD_HI);
        label(g, v, wx + 19, wy + H - 39, MUTED);
        if (MaglevUpdater.state() == MaglevUpdater.State.AVAILABLE) {
            int bx = wx + 28 + font.width(v);
            rr(g, bx, wy + H - 42, font.width("update") + 10, 13, 6, 0xFF143A26);
            label(g, "update", bx + 5, wy + H - 39, OK);
            hit(bx, wy + H - 42, font.width("update") + 10, 13, () -> { tab = T_UPDATES; rebuild(); });
        }
        label(g, font.plainSubstrByWidth("N / Esc to close", SIDE - 24), wx + 14, wy + H - 22, DIM);

        // page header
        int cx = wx + SIDE + 18, cy = wy + 14, cw = W - SIDE - 36;
        label(g, TABS[tab], cx, cy, TEXT);
        label(g, font.plainSubstrByWidth(SUBS[tab], cw - font.width(TABS[tab]) - 10), cx + font.width(TABS[tab]) + 10, cy, DIM);
        g.fill(cx, cy + 15, cx + cw, cy + 16, a(BORDER));

        // page body: scrolls inside its own area
        int top = cy + 24, bot = wy + H - 10, view = bot - top;
        int maxScroll = Math.max(0, contentH - view);
        pageScroll[tab] = Math.max(0, Math.min(maxScroll, pageScroll[tab]));
        int y0 = top - pageScroll[tab];
        clipTop = top; clipBot = bot;
        g.enableScissor(toScreenX(cx - 4), toScreenY(top), toScreenX(cx + cw + 4), toScreenY(bot));
        int end = switch (tab) {
            case T_BUILD -> drawBuild(g, mx, my, cx, y0, cw);
            case T_TRAIN -> drawTrains(g, mx, my, cx, y0, cw);
            case T_MAP -> drawMap(g, cx, y0, cw);
            case T_STATIONS -> drawStations(g, mx, my, cx, y0, cw);
            case T_STATS -> drawStats(g, cx, y0, cw);
            case T_SETTINGS -> drawSettings(g, mx, my, cx, y0, cw);
            case T_GUIDE -> drawGuide(g, cx, y0, cw);
            default -> drawUpdates(g, mx, my, cx, y0, cw);
        };
        g.disableScissor();
        contentH = end - y0 + 6;
        // soft fade at the edges + scrollbar when the page is taller than the window
        if (maxScroll > 0) {
            if (pageScroll[tab] > 0) for (int i = 0; i < 8; i++) g.fill(cx - 4, top + i, cx + cw + 4, top + i + 1, a(((int) (0xE0 * (1 - i / 8f)) << 24) | 0x0E1015));
            if (pageScroll[tab] < maxScroll) for (int i = 0; i < 8; i++) g.fill(cx - 4, bot - 1 - i, cx + cw + 4, bot - i, a(((int) (0xE0 * (1 - i / 8f)) << 24) | 0x0E1015));
            int barH = Math.max(18, view * view / Math.max(1, contentH));
            int barY = top + (view - barH) * pageScroll[tab] / maxScroll;
            rr(g, wx + W - 9, top, 3, view, 1, 0x14FFFFFF);
            rr(g, wx + W - 9, barY, 3, barH, 1, 0x60FFFFFF);
        }
        clipTop = Integer.MIN_VALUE; clipBot = Integer.MAX_VALUE;

        // toast
        long age = now - toastAt;
        if (age < 2600 && !toast.isEmpty()) {
            float t = age < 150 ? age / 150f : age > 2300 ? (2600 - age) / 300f : 1f;
            int tw = font.width(toast) + 22, tx = wx + SIDE + (W - SIDE - tw) / 2, ty = wy + H - 26 - (int) (t * 4);
            float keep = open;
            open = keep * t;
            rr(g, tx, ty, tw, 16, 8, 0xF01B1E26);
            dot(g, tx + 7, ty + 5, toastColor);
            label(g, toast, tx + 16, ty + 4, TEXT);
            open = keep;
        }
        super.render(g, mx, my, pt);
    }

    // ------------------------------------------------------------------ pages (each returns the y below its content)
    private void savePlanNames() {
        JsonArray names = obj("plan").getAsJsonArray("names");
        for (int i = 0; i < Math.min(planBoxes.size(), names.size()); i++) {
            String v = planBoxes.get(i).getValue().trim();
            if (!v.isEmpty() && !v.equals(names.get(i).getAsString()) && minecraft != null && minecraft.player != null)
                minecraft.player.connection.sendCommand("maglev plan name " + (i + 1) + " " + v);
        }
    }

    private boolean hasLine() { JsonObject l = obj("line"); return l.has("has") && l.get("has").getAsBoolean(); }
    private long rebuildArmed;

    private int drawBuild(GuiGraphics g, int mx, int my, int x, int y, int w) {
        if (!op()) return opOnly(g, x, y, w, "Planning and building lines");
        if (hasLine()) y = drawLine(g, mx, my, x, y, w) + 18;   // after building: edit the line first
        y = drawPlan(g, mx, my, x, y, w);
        if (!hasLine()) {
            rr(g, x, y + 4, w, 26, R, CARD);
            label(g, "No line yet - set it up above and press Build here.", x + PAD, y + 13, MUTED);
            y += 30;
        }
        return y;
    }

    private int drawPlan(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonObject plan = obj("plan");
        int km = plan.has("km") ? plan.get("km").getAsInt() : 8, n = plan.has("stations") ? plan.get("stations").getAsInt() : 5;
        int cars = plan.has("cars") ? plan.get("cars").getAsInt() : 4;
        // plan card: 2 x 2 settings
        section(g, hasLine() ? "Plan a new line  ·  for Rebuild or another spot" : "Plan your line", x, y);
        y += 12;
        int half = (w - 3 * PAD) / 2, c1 = x + PAD, c2 = x + 2 * PAD + half;
        rr(g, x, y, w, PAD * 2 + 20 * 3 + GAP * 2, R, CARD);
        int r1 = y + PAD, r2 = r1 + 20 + GAP, r3 = r2 + 20 + GAP;
        stepper(g, mx, my, c1, r1, half, "Length", km + " km",
                () -> cmd("maglev plan km " + Math.max(1, km - 1), null), () -> cmd("maglev plan km " + Math.min(256, km + 1), null));
        stepper(g, mx, my, c2, r1, half, "Stations", String.valueOf(n),
                () -> { savePlanNames(); cmd("maglev plan stations " + Math.max(2, n - 1), null); },
                () -> { savePlanNames(); cmd("maglev plan stations " + Math.min(200, n + 1), null); });
        stepper(g, mx, my, c1, r2, half, half > 200 ? "Train cars" : "Cars", String.valueOf(cars),
                () -> cmd("maglev plan cars " + Math.max(2, cars - 1), null), () -> cmd("maglev plan cars " + Math.min(8, cars + 1), null));
        String dir = plan.has("dir") ? plan.get("dir").getAsString() : "facing";
        String[] dirs = {"facing", "east", "south", "west", "north"};
        int di = java.util.Arrays.asList(dirs).indexOf(dir);
        String next = dirs[(Math.max(0, di) + 1) % dirs.length];
        String dl = dir.equals("facing") ? "Way I face" : Character.toUpperCase(dir.charAt(0)) + dir.substring(1);
        label(g, "Direction", c2, r2 + 6, MUTED);
        int dbw = Math.min(half - font.width("Direction") - 12, 92);
        button(g, mx, my, c2 + half - dbw, r2, dbw, 20, "→ " + dl, ACCENT, () -> { savePlanNames(); cmd("maglev plan dir " + next, null); });
        boolean curves = !plan.has("curves") || plan.get("curves").getAsBoolean();
        label(g, "Curves", c1, r3 + 6, MUTED);
        if (half > 170) Fit.text(g, font, curves ? "left & right between stations" : "dead straight", c1 + 48, r3 + 6, half - 48 - 34, a(DIM));
        toggle(g, mx, my, c1 + half - 26, r3 + 4, curves, () -> cmd("maglev plan curves " + !curves, curves ? "Straight line" : "Line will curve"));
        int nTr = plan.has("trains") ? plan.get("trains").getAsInt() : 5;   // 3 main-line trains + one per branch
        stepper(g, mx, my, c2, r3, half, half > 230 ? "Trains  " + (nTr > 3 ? "(" + (nTr - 3) + " branch" + (nTr > 4 ? "es)" : ")") : "(main only)") : "Trains", String.valueOf(nTr),
                () -> cmd("maglev plan trains " + Math.max(3, nTr - 1), null), () -> cmd("maglev plan trains " + Math.min(16, nTr + 1), null));
        y += PAD * 2 + 20 * 3 + GAP * 2 + 14;

        // the service plan: local / express per platform, branches per side, where they split off, their stations
        if (plan.has("express")) y = drawServices(g, mx, my, x, y, w, plan, km, n);

        // station names: 2 columns of edit boxes
        section(g, "Stations  ·  click a name to change it", x, y);
        y += 12;
        JsonArray at = plan.has("at") ? plan.getAsJsonArray("at") : new JsonArray();
        int colW = (w - GAP) / 2;
        for (int i = 0; i < planBoxes.size(); i++) {
            int bx = x + (i % 2) * (colW + GAP), by = y + (i / 2) * (ROW + 6);
            rr(g, bx, by, colW, ROW, R, CARD);
            rr(g, bx + 5, by + 5, 12, 12, 6, 0xFF0B3A66);
            String num = String.valueOf(i + 1);
            label(g, num, bx + 11 - font.width(num) / 2, by + 7, ACCENT);
            String d = i < at.size() ? String.format("%.1f km", at.get(i).getAsDouble()) : "";
            label(g, d, bx + colW - 8 - font.width(d), by + 7, DIM);
            field(g, planBoxes.get(i), bx + 22, by + 3, colW - 32 - font.width("00.0 km"), ROW - 6);
        }
        y += ((planBoxes.size() + 1) / 2) * (ROW + 6) + 4;
        String err = plan.has("error") ? plan.get("error").getAsString() : "";
        if (!err.isEmpty()) y = para(g, "⚠ " + err, x, y, w, WARN);
        else y = para(g, "Builds " + (dir.equals("facing") ? "the way you face" : dir.toUpperCase()) + " from where you stand, on your right. "
                + cars + "-car trains, " + nTr + " platforms at the interchange"
                + (plan.has("services") ? ": " + plan.get("services").getAsString() + "." : "."), x, y, w, DIM);
        y += GAP;
        int bw = (w - 2 * GAP) / 3;
        button(g, mx, my, x, y, bw, ROW, "Save names", ACCENT, () -> { savePlanNames(); notify("Names saved", OK); });
        button(g, mx, my, x + bw + GAP, y, bw, ROW, "Preview route", ACCENT, () -> { savePlanNames(); cmd("maglev plan preview", "Look around - glowing line!"); onClose(); });
        button(g, mx, my, x + 2 * (bw + GAP), y, bw, ROW, "Build here", OK, () -> { savePlanNames(); cmd("maglev build", "Building..."); });
        y += ROW + 16;

        return y - 16;
    }

    private static boolean bit(int mask, int k) { return (mask >> k & 1) != 0; }

    /**
     * Services: pick local or express for each main-line platform, how many branches go left and right, where they
     * split off the main line, and how many stations (and km) each branch gets - with a live diagram of the plan.
     */
    private int drawServices(GuiGraphics g, int mx, int my, int x, int y, int w, JsonObject plan, int km, int n) {
        int ex = plan.get("express").getAsInt(), left = plan.get("left").getAsInt(), right = plan.get("right").getAsInt();
        int split = plan.get("split").getAsInt(), bStops = plan.get("branchStops").getAsInt(), bKm = plan.get("branchKm").getAsInt();
        int maxBr = plan.has("maxBranches") ? plan.get("maxBranches").getAsInt() : 13;
        section(g, "Services  ·  which trains run where", x, y);
        y += 12;
        int half = (w - 3 * PAD) / 2, c1 = x + PAD, c2 = x + 2 * PAD + half;
        int mapH = serviceMapHeight(left, right);
        int h = PAD + mapH + 8 + 20 + GAP + (20 + GAP) * 3 - GAP + PAD;
        rr(g, x, y, w, h, R, CARD);
        int cy = y + PAD;
        drawServiceMap(g, x + PAD, cy, w - 2 * PAD, mapH, plan, km, n, ex, left, right, split, bStops);
        cy += mapH + 8;
        // main-line platforms: click to switch local <-> express
        label(g, "Main line", c1, cy + 6, MUTED);
        int chipX = c1 + font.width("Main line") + 10, chipW = Math.max(52, (x + w - PAD - chipX - 2 * 6) / 3);
        for (int k = 0; k < 3; k++) {
            boolean e = bit(ex, k);
            int bx = chipX + k * (chipW + 6);
            String lbl = "P" + (k + 1) + "  " + (e ? "Express" : "Local");
            boolean in = over(mx, my, bx, cy, chipW, 20);
            float hv = hoverAnim("svc" + k, in);
            int col = e ? EXPRESS_C : LOCAL_C;
            rr(g, bx, cy, chipW, 20, 5, mix(mix(CARD_HI, col, 0.16f), mix(CARD_HI, col, 0.3f), hv));
            dot(g, bx + 6, cy + 8, col);
            Fit.text(g, font, lbl, bx + 15, cy + 6, chipW - 19, a(e ? 0xFFFFB0B0 : 0xFFB4F5CF));
            final int p = k + 1;
            hit(bx, cy, chipW, 20, () -> cmd("maglev plan express " + p + " " + !e, "Platform " + p + ": " + (e ? "local - stops everywhere" : "express - skips every other stop")));
        }
        cy += 20 + GAP;
        stepper(g, mx, my, c1, cy, half, "Branches left", String.valueOf(left),
                () -> cmd("maglev plan left " + Math.max(0, left - 1), null),
                () -> { if (left + right >= maxBr) notify("Up to " + maxBr + " branches (16 trains)", WARN); else cmd("maglev plan left " + (left + 1), null); });
        stepper(g, mx, my, c2, cy, half, "Branches right", String.valueOf(right),
                () -> cmd("maglev plan right " + Math.max(0, right - 1), null),
                () -> { if (left + right >= maxBr) notify("Up to " + maxBr + " branches (16 trains)", WARN); else cmd("maglev plan right " + (right + 1), null); });
        cy += 20 + GAP;
        String sp = split >= 1000 ? String.format("%.2f km", split / 1000.0) : split + " m";
        stepper(g, mx, my, c1, cy, half, half > 200 ? "Branches split after" : "Split after", sp,
                () -> cmd("maglev plan split " + Math.max(320, split - 128), null), () -> cmd("maglev plan split " + Math.min(4096, split + 128), null));
        stepper(g, mx, my, c2, cy, half, half > 200 ? "Stations per branch" : "Branch stops", String.valueOf(bStops),
                () -> cmd("maglev plan branchstops " + Math.max(2, bStops - 1), null), () -> cmd("maglev plan branchstops " + Math.min(24, bStops + 1), null));
        cy += 20 + GAP;
        int autoKm = Math.max(2, km * 3 / 4);
        stepper(g, mx, my, c1, cy, half, "Branch length", bKm <= 0 ? "Auto" : bKm + " km",
                () -> cmd("maglev plan branchkm " + (bKm <= 2 ? 0 : bKm - 1), bKm <= 2 ? "Branch length: automatic" : null),
                () -> cmd("maglev plan branchkm " + Math.min(256, bKm <= 0 ? autoKm : bKm + 1), null));
        Fit.text(g, font, left + right == 0 ? "No branches: 3 main-line trains only" : "Each branch grows to fit its stations", c2, cy + 6, half, a(DIM));
        return y + h + 14;
    }

    private static int serviceMapHeight(int left, int right) { return 30 + 3 * 4 + Math.max(1, left) * 4 + Math.max(1, right) * 4 + 2 * 18; }

    /** the plan as a little metro map: main-line platforms (local green / express red), branches peeling off left and right */
    private void drawServiceMap(GuiGraphics g, int x, int y, int w, int h, JsonObject plan, int km, int n, int ex, int left, int right, int split, int bStops) {
        rr(g, x, y, w, h, 5, INSET);
        JsonArray at = plan.has("at") ? plan.getAsJsonArray("at") : new JsonArray();
        JsonArray names = plan.has("names") ? plan.getAsJsonArray("names") : new JsonArray();
        double len = Math.max(1, km * 1000.0);
        int lx = x + 12, rx = x + w - 12, top = y + 18, bottom = y + h - 18;
        int mainY = top + 18 + Math.max(1, left) * 4;   // first main track; left branches sit above it, right ones below
        java.util.function.DoubleUnaryOperator px = u -> lx + (rx - lx) * Math.max(0, Math.min(1, u / len));
        // branches: alongside the main line, then a right-angle bend away (outer ones bend first, so none cross)
        for (int side = 0; side < 2; side++) {
            int count = side == 0 ? left : right;
            for (int lane = 0; lane < count; lane++) {
                int outer = count - 1 - lane;
                int ly = side == 0 ? mainY - 4 * (lane + 1) : mainY + 8 + 4 * (lane + 1);
                int bx = (int) px.applyAsDouble(split + 128.0 * outer) + 3 * outer;
                int endY = side == 0 ? top : bottom;
                g.fill(lx, ly, bx + 2, ly + 2, a(BRANCH_C));
                g.fill(bx, Math.min(ly, endY), bx + 2, Math.max(ly, endY) + 2, a(BRANCH_C));
                for (int q = 1; q < bStops; q++) {   // its stations, spread along the part that bends away
                    int sy = ly + (endY - ly) * q / Math.max(1, bStops - 1);
                    rr(g, bx - 1, sy - 1, 4, 4, 2, q == bStops - 1 ? 0xFFE6E8EE : 0xFFD8C6FF);
                }
            }
        }
        // the 3 main-line platforms
        for (int k = 0; k < 3; k++) {
            int ty = mainY + 4 * k, col = bit(ex, k) ? EXPRESS_C : LOCAL_C;
            g.fill(lx, ty, rx, ty + 2, a(col));
            for (int i = 0; i < at.size(); i++) {   // stops: an express passes every other middle station
                boolean end = i == 0 || i == at.size() - 1, stops = end || !bit(ex, k) || i % 2 == 0;
                if (!stops) continue;
                int sx = (int) px.applyAsDouble(at.get(i).getAsDouble() * 1000);
                rr(g, sx - 1, ty - 1, 4, 4, 2, 0xFFE6E8EE);
            }
        }
        // labels: the interchange and the end of the line, and the legend
        String first = names.isEmpty() ? "Interchange" : names.get(0).getAsString(), last = names.isEmpty() ? "" : names.get(names.size() - 1).getAsString();
        label(g, fitName(first, (w - 24) / 2), x + 6, y + 5, TEXT);
        String l2 = fitName(last, (w - 24) / 2);
        label(g, l2, x + w - 6 - font.width(l2), y + 5, MUTED);
        int gx = x + 6, gy = y + h - 12;
        dot(g, gx, gy + 1, LOCAL_C); label(g, "local", gx + 8, gy, DIM); gx += 8 + font.width("local") + 10;
        dot(g, gx, gy + 1, EXPRESS_C); label(g, "express", gx + 8, gy, DIM); gx += 8 + font.width("express") + 10;
        dot(g, gx, gy + 1, BRANCH_C); label(g, "branch", gx + 8, gy, DIM);
        String sum = (3 + left + right) + " trains";
        label(g, sum, x + w - 6 - font.width(sum), gy, MUTED);
    }

    /** Edit your line: live train size, add stations, extend, repair, stop/resume, rebuild, remove */
    private int drawLine(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonObject plan = obj("plan"), l = obj("line");
        boolean prep = l.has("preparing") && l.get("preparing").getAsBoolean();
        int built = (int) num(l, "built"), left = (int) num(l, "left");
        boolean removing = data.has("removing") && data.get("removing").getAsBoolean();
        boolean fin = plan.has("finished") && plan.get("finished").getAsBoolean();
        boolean halted = plan.has("halted") && plan.get("halted").getAsBoolean();
        int stations = arr("stations").size(), trains = arr("trainList").size();
        section(g, fin ? "Edit your line" : "Building your line", x, y);
        y += 12;
        JsonObject pg = l.has("progress") ? l.getAsJsonObject("progress") : new JsonObject();
        JsonArray steps = pg.has("steps") ? pg.getAsJsonArray("steps") : new JsonArray();
        boolean showSteps = !fin && !removing && !steps.isEmpty();
        int stepsH = showSteps ? steps.size() * 20 + 30 : 0;
        int h = PAD * 2 + 26 + stepsH + (20 + GAP) * 3 + 2;
        rr(g, x, y, w, h, R, CARD);
        String status = removing ? "Removing..." : prep ? "Loading terrain..." : !fin ? (pg.has("now") ? pg.get("now").getAsString() : "Building")
                : String.format("%.1f km  ·  %d stations  ·  %d trains%s", built / 1000.0, stations, trains, halted ? "  ·  stopped" : "");
        if (showSteps) {   // leave room for the "% · time left" on the right
            int room = w - 2 * PAD - font.width("100%  ·  about 99 min left") - 10;
            if (font.width(status) > room) status = font.plainSubstrByWidth(status, room - font.width("...")) + "...";
        }
        label(g, status, x + PAD, y + PAD, !fin ? ACCENT : halted ? WARN : TEXT);
        rr(g, x + PAD, y + PAD + 13, w - 2 * PAD, 4, 2, INSET);
        float p = fin ? 1f : built / (float) Math.max(1, built + left);
        if (showSteps) {   // overall: average of the steps
            double sum = 0;
            for (JsonElement e : steps) sum += e.getAsJsonObject().get("frac").getAsDouble();
            p = (float) (sum / steps.size());
        }
        rr(g, x + PAD, y + PAD + 13, Math.max(4, (int) ((w - 2 * PAD) * p)), 4, 2, fin ? OK : ACCENT);
        if (showSteps) {   // the build checklist: what's done, what's being built now, what's next
            int eta = pg.has("eta") ? pg.get("eta").getAsInt() : 0;
            String etaText = String.format("%d%%  ·  about %s left", Math.round(p * 100), eta >= 90 ? Math.round(eta / 60.0) + " min" : Math.max(5, eta) + " s");
            label(g, etaText, x + w - PAD - font.width(etaText), y + PAD, MUTED);
            int sy = y + PAD + 26;
            long blink = System.currentTimeMillis() / 450 % 2;
            for (JsonElement e : steps) {
                JsonObject st = e.getAsJsonObject();
                String state = st.get("state").getAsString();
                boolean done = state.equals("done"), act = state.equals("active");
                rr(g, x + PAD, sy, w - 2 * PAD, 18, 5, act ? 0xFF16202E : INSET);
                if (done) { rr(g, x + PAD + 5, sy + 4, 10, 10, 5, OK); label(g, "✔", x + PAD + 6, sy + 5, 0xFF0B0C10); }
                else if (act) rr(g, x + PAD + 5, sy + 4, 10, 10, 5, blink == 0 ? ACCENT : 0xFF2A6FB0);
                else rr(g, x + PAD + 6, sy + 5, 8, 8, 4, 0xFF2A2E38);
                String nm = st.get("name").getAsString(), det = st.get("detail").getAsString();
                int nameW = Math.min(font.width(nm), (w - 2 * PAD) / 2 - 10);
                Fit.text(g, font, nm, x + PAD + 20, sy + 5, nameW, a(done ? MUTED : act ? TEXT : DIM));
                Fit.text(g, font, det, x + PAD + 30 + nameW, sy + 5, w - 2 * PAD - 40 - nameW, a(act ? ACCENT : DIM));
                if (act) {   // this step's own progress
                    double f = st.get("frac").getAsDouble();
                    rr(g, x + PAD + 20, sy + 15, (int) ((w - 2 * PAD - 26) * f), 2, 1, ACCENT);
                }
                sy += 20;
            }
        }
        int half = (w - 3 * PAD) / 2, c1 = x + PAD, c2 = x + 2 * PAD + half;
        int r1 = y + PAD + 26 + stepsH, r2 = r1 + 20 + GAP, r3 = r2 + 20 + GAP;
        // row 1: train length (live) + stations
        int lc = plan.has("lineCars") ? plan.get("lineCars").getAsInt() : 4, maxC = plan.has("maxCars") ? plan.get("maxCars").getAsInt() : 8;
        stepper(g, mx, my, c1, r1, half, fin || half > 220 ? "Train cars" + (fin ? "" : "  (when built)") : "Cars", String.valueOf(lc),
                () -> { if (!fin) notify("Wait until the line is finished", WARN); else if (lc > 2) cmd("maglev cars " + (lc - 1), "Trains: " + (lc - 1) + " cars"); },
                () -> { if (!fin) notify("Wait until the line is finished", WARN); else if (lc < maxC) cmd("maglev cars " + (lc + 1), "Trains: " + (lc + 1) + " cars - platforms grow to fit"); else notify("Stations are too close for longer trains here", WARN); });
        int ab = (half - 8) / 2;
        button(g, mx, my, c2, r1, ab, 20, font.width("+ Add station") + 8 <= ab ? "+ Add station" : "+ Station", OK, () -> cmd("maglev addstation", "Adding a station at the end"));
        button(g, mx, my, c2 + ab + 8, r1, ab, 20, "+4 km", ACCENT, () -> cmd("maglev more", "Extending 4 km"));
        // row 2: running the trains
        int qb = (w - 2 * PAD - 3 * 6) / 4;
        button(g, mx, my, c1, r2, qb, 20, "▶ Start", OK, () -> { if (fin) cmd("maglev start", "Starting"); else notify("Trains can start once the line is finished", WARN); });
        button(g, mx, my, c1 + (qb + 6), r2, qb, 20, halted ? "Resume" : "■ Stop all", halted ? OK : RED, () -> cmd(halted ? "maglev resume" : "maglev halt", halted ? "Trains resumed" : "All trains stopped - they stay stopped"));
        button(g, mx, my, c1 + 2 * (qb + 6), r2, qb, 20, "↺ To start", WARN, () -> cmd("maglev return", "Trains returning to the first station"));
        button(g, mx, my, c1 + 3 * (qb + 6), r2, qb, 20, "Repair", ACCENT, () -> cmd("maglev check", "Checking the line"));
        // row 3: big changes (click twice)
        boolean rArm = System.currentTimeMillis() - rebuildArmed < 3000, dArm = System.currentTimeMillis() - removeArmed < 3000;
        int bb = (w - 2 * PAD - 6) / 2;
        button(g, mx, my, c1, r3, bb, 20, rArm ? "Sure? Click again" : font.width("⟳ Rebuild (delete + build again)") + 8 <= bb ? "⟳ Rebuild (delete + build again)" : "⟳ Rebuild", WARN, () -> {
            if (System.currentTimeMillis() - rebuildArmed < 3000) { rebuildArmed = 0; cmd("maglev rebuild confirm", "Rebuilding the whole line"); }
            else { rebuildArmed = System.currentTimeMillis(); notify("Deletes all tracks + trains, then builds again with the plan below", WARN); }
        });
        button(g, mx, my, c1 + bb + 6, r3, bb, 20, dArm ? "Sure? Click again" : "✖ Remove line", RED, () -> {
            if (System.currentTimeMillis() - removeArmed < 3000) { removeArmed = 0; cmd("maglev remove confirm", "Removing the line"); }
            else { removeArmed = System.currentTimeMillis(); notify("Click Remove again to delete the line", WARN); }
        });
        y += h + 6;
        return para(g, "Rename stations in the Stations tab. Speed and stop time are in Settings - all of it changes running trains straight away.", x, y, w, DIM);
    }

    private void toggle(GuiGraphics g, int mx, int my, int x, int y, boolean on, Runnable r) {
        float kk = hoverAnim("tg" + x + "," + y, on);
        rr(g, x, y, 24, 12, 6, mix(0xFF2A2E38, OK, kk));
        rr(g, x + 2 + (int) (12 * kk), y + 2, 8, 8, 4, 0xFFEFF1F5);
        hit(x - 4, y - 4, 32, 20, r);
    }

    private int drawTrains(GuiGraphics g, int mx, int my, int x, int y, int w) {
        if (op()) {
            int bw = (w - 3 * 6) / 4;
            JsonObject pl = obj("plan");
            boolean fin = !pl.has("finished") || pl.get("finished").getAsBoolean();
            button(g, mx, my, x, y, bw, ROW, fin ? "▶ Start" : "Building...", fin ? OK : DIM,
                    () -> { if (fin) cmd("maglev start", "Starting..."); else notify("Trains can start once the line is finished", WARN); });
            button(g, mx, my, x + (bw + 6), y, bw, ROW, "■ Stop all", RED, () -> cmd("maglev halt", "All trains stopping"));
            button(g, mx, my, x + 2 * (bw + 6), y, bw, ROW, "Resume", ACCENT, () -> cmd("maglev resume", "Trains resumed"));
            button(g, mx, my, x + 3 * (bw + 6), y, bw, ROW, "↺ To start", WARN, () -> cmd("maglev return", "Trains returning to the first station"));
            y += ROW + 14;
        }
        JsonArray tl = arr("trainList");
        if (tl.isEmpty()) {
            JsonObject pl = obj("plan");
            int waiting = pl.has("trains") ? pl.get("trains").getAsInt() : 0;
            String msg = hasLine() && waiting > 0 ? waiting + " trains are waiting at Maglev Interchange - press Start once the line is finished."
                    : "No trains yet - build a line, then press Start.";
            int lines = font.split(Component.literal(msg), w - 2 * PAD).size();
            rr(g, x, y, w, 14 + lines * 10 + 6, R, CARD);
            para(g, msg, x + PAD, y + 10, w - 2 * PAD, MUTED);
            return y + 14 + lines * 10 + 6;
        }
        section(g, tl.size() + " train" + (tl.size() == 1 ? "" : "s") + "  ·  click one for its stops", x, y);
        y += 12;
        selTrain = Math.min(selTrain, tl.size() - 1);
        for (int i = 0; i < tl.size(); i++) {
            JsonObject t = tl.get(i).getAsJsonObject();
            boolean sel = i == selTrain, ok = t.get("ok").getAsBoolean();
            boolean in = over(mx, my, x, y, w, 32);
            rr(g, x, y, w, 32, R, sel ? CARD_HI : in ? mix(CARD, CARD_HI, 0.5f) : CARD);
            if (sel) rr(g, x, y + 7, 2, 18, 1, ACCENT);
            boolean express = t.get("kind").getAsString().equalsIgnoreCase("express"), branch = t.get("kind").getAsString().equalsIgnoreCase("branch");
            dot(g, x + PAD, y + 8, !ok ? WARN : t.get("kmh").getAsLong() > 0 ? ACCENT : OK);
            label(g, "Train " + (i + 1), x + PAD + 10, y + 6, TEXT);
            String tag = "P" + t.get("platform").getAsInt() + " " + t.get("kind").getAsString().toUpperCase();
            int tx = x + PAD + 16 + font.width("Train 00"), tw = font.width(tag) + 10;
            rr(g, tx, y + 4, tw, 12, 4, express ? 0xFF4A1C22 : branch ? 0xFF2E2150 : 0xFF143A26);
            label(g, tag, tx + 5, y + 6, express ? 0xFFFF8A8A : branch ? 0xFFC3A8FF : 0xFF8AF0B8);
            String kmh = t.get("kmh").getAsLong() + " km/h";
            label(g, kmh, x + w - PAD - font.width(kmh), y + 6, MUTED);
            String st = t.get("state").getAsString() + (t.has("km") ? String.format("   ·   %.1f km along", t.get("km").getAsDouble()) : "");
            Fit.text(g, font, st, x + PAD + 10, y + 19, w - 2 * PAD - 10, a(MUTED));
            final int idx = i;
            hit(x, y, w, 32, () -> selTrain = idx);
            y += 32 + 6;
        }
        // stops of the selected train (click a station to make this train stop there / skip it)
        JsonObject t = tl.get(selTrain).getAsJsonObject();
        int plat = t.get("platform").getAsInt();
        y += 8;
        section(g, "Train " + (selTrain + 1) + " stops" + (op() ? "  ·  click to stop / skip" : ""), x, y);
        y += 12;
        JsonArray stns = arr("stations");
        if (plat > 3) {   // a branch train: every station of its own branch (in order), so its stops can be edited too
            stns = new JsonArray();
            for (JsonElement be : arr("branches")) {
                JsonObject b = be.getAsJsonObject();
                if (b.has("platform") && b.get("platform").getAsInt() == plat) stns = b.getAsJsonArray("stations");
            }
            if (stns.isEmpty()) for (JsonElement e : t.getAsJsonArray("schedule")) {   // older server: just its stops
                boolean dup = false;
                for (JsonElement q : stns) if (q.getAsJsonObject().get("name").getAsString().equals(e.getAsString())) dup = true;
                if (!dup) { JsonObject o = new JsonObject(); o.addProperty("name", e.getAsString()); stns.add(o); }
            }
        }
        JsonArray pat = data.has("pattern") ? data.getAsJsonArray("pattern") : new JsonArray();
        JsonArray row = pat.size() >= plat ? pat.get(plat - 1).getAsJsonArray() : new JsonArray();
        JsonArray sched = t.getAsJsonArray("schedule");
        int entry = t.get("entry").getAsInt();
        String nextStop = entry >= 0 && entry < sched.size() ? sched.get(entry).getAsString() : "";
        int sx = x;
        for (int i = 0; i < stns.size(); i++) {
            String n = stns.get(i).getAsJsonObject().get("name").getAsString();
            boolean stops = i < row.size() && row.get(i).getAsBoolean(), end = i == 0 || i == stns.size() - 1;
            String lbl = (stops ? "✔ " : "✘ ") + n;
            int cwid = Math.min(w, font.width(lbl) + 14);
            if (sx + cwid > x + w) { sx = x; y += 16 + 5; }
            boolean isNext = n.equals(nextStop);
            rr(g, sx, y, cwid, 16, 5, isNext ? 0xFF0B3A66 : stops ? 0xFF143A26 : CARD);
            Fit.text(g, font, lbl, sx + 7, y + 4, cwid - 10, a(isNext ? ACCENT : stops ? OK : DIM));
            if (op() && !end) {
                final int si = i + 1;
                final boolean now = stops;
                hit(sx, y, cwid, 16, () -> cmd("maglev schedule " + plat + " " + si + (now ? " skip" : " stop"), (now ? "Skipping " : "Stopping at ") + n));
            }
            sx += cwid + 5;
        }
        y += 16 + 10;
        dot(g, x, y + 2, ACCENT); label(g, "next stop", x + 8, y, DIM);
        dot(g, x + 66, y + 2, OK); label(g, "stops", x + 74, y, DIM);
        dot(g, x + 116, y + 2, DIM); label(g, "passes through", x + 124, y, DIM);
        return y + 10;
    }

    /** every stop on every line (falls back to the main line for older servers) */
    private JsonArray stops() { return data.has("allStops") ? arr("allStops") : arr("stations"); }

    private int drawStations(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonArray st = stops();
        if (st.isEmpty()) { label(g, "No stations yet - build a line first.", x, y + 4, MUTED); return y + 14; }
        label(g, st.size() + (st.size() == 1 ? " stop on " : " stops on ") + (data.has("branches") ? arr("branches").size() + 1 : 1) + " lines  ·  click a name to edit it, then Save", x, y, DIM);
        y += 14;
        String lastLine = "";
        for (int i = 0; i < st.size(); i++) {
            JsonObject s = st.get(i).getAsJsonObject();
            String line = s.has("line") ? s.get("line").getAsString() : "Main line";
            if (!line.equals(lastLine)) {   // a header per line: Main line / Left branch / Right branch ...
                lastLine = line;
                y += 4;
                boolean main = line.startsWith("Main");
                rr(g, x, y + 1, 4, 10, 2, main ? ACCENT : 0xFFB58CFF);
                label(g, line.toUpperCase() + (main ? "  ·  platforms 1-3" : s.has("platform") ? "  ·  platform " + s.get("platform").getAsInt() + "  (from the interchange)" : ""), x + 9, y + 2, main ? ACCENT : 0xFFC3A8FF);
                y += 16;
            }
            rr(g, x, y, w, 30, R, CARD);
            rr(g, x + 8, y + 8, 14, 14, 7, 0xFF0B3A66);
            String num = String.valueOf(s.get("i").getAsInt());
            label(g, num, x + 15 - font.width(num) / 2, y + 11, ACCENT);
            // [name field ........][arrival time | Save][TP] - one shared slot for the time and the Save button
            int slot = 60, tpW = op() ? 40 : 0;
            int boxW = Math.max(80, w - 30 - 8 - slot - tpW - 8);
            EditBox nb = i < nameBoxes.size() ? nameBoxes.get(i) : null;
            if (nb != null) field(g, nb, x + 30, y + 6, boxW, 18);
            int sx = x + 30 + boxW + 6;
            final int idx = s.get("i").getAsInt();
            String cur = s.get("name").getAsString();
            boolean edited = nb != null && !nb.getValue().trim().isEmpty() && !nb.getValue().trim().equals(cur);
            if (edited && op()) {
                button(g, mx, my, sx, y + 5, slot - 4, 20, "Save", OK, () -> cmd("maglev rename " + idx + " " + nb.getValue().trim(), "Renamed"));
            } else {
                String eta = s.has("eta") ? s.get("eta").getAsString() : "";
                if (s.has("etaSec")) {   // count down live between refreshes
                    long sec = s.get("etaSec").getAsLong();
                    eta = sec < 0 ? "-" : sec == 0 ? "train here" : liveClock(sec);
                }
                if (!eta.isEmpty() && !eta.equals("-")) Fit.text(g, font, eta, sx, y + 11, slot - 4, a(eta.startsWith("train") ? OK : eta.equals("arriving") ? WARN : MUTED));
            }
            String tp = "tp @s " + s.get("x").getAsInt() + " " + (s.get("y").getAsInt() + 1) + " " + s.get("z").getAsInt();
            if (op()) button(g, mx, my, x + w - 46, y + 5, 40, 20, "TP", ACCENT, () -> { cmd(tp, null); onClose(); });
            y += 30 + 6;
        }
        y += 6;
        button(g, mx, my, x, y, 150, ROW, "Add all to Xaero map", ACCENT, () -> cmd("maglev xaero", "Click the stations in chat"));
        label(g, "Running trains pick up new names.", x + 160, y + 7, DIM);
        return y + ROW;
    }

    private int drawSettings(GuiGraphics g, int mx, int my, int x, int y, int w) {
        if (!op()) return opOnly(g, x, y, w, "Changing settings");
        JsonObject s = obj("settings");
        section(g, "Driving", x, y);
        y += 12;
        y = row(g, mx, my, x, y, w, "Top speed", fmt(num(s, "top")) + " b/s  ·  " + Math.round(num(s, "top") * 3.6) + " km/h",
                "maglev speed ", num(s, "top"), new double[]{60, 100, 150, 200}, 10, 1000, 10);
        y = row(g, mx, my, x, y, w, "Manual driving", fmt(num(s, "manual")) + " b/s",
                "maglev manualspeed ", num(s, "manual"), new double[]{20, 40, 60}, 5, 1000, 5);
        y = row(g, mx, my, x, y, w, "Acceleration", fmt(num(s, "accel")) + " b/s²",
                "maglev accel ", num(s, "accel"), new double[]{3, 10, 25}, 1, 200, 1);
        y = row(g, mx, my, x, y, w, "Stop time", fmt(num(s, "wait")) + " s at each station",
                "maglev wait ", num(s, "wait"), new double[]{10, 20, 30, 60}, 3, 600, 5);
        // colour scheme for new trains
        y += 8;
        section(g, "Train colour  ·  for trains you build next", x, y);
        y += 12;
        String cur = s.has("colour") ? s.get("colour").getAsString() : "classic";
        String[] names = {"classic", "scarlet", "emerald", "sunset", "midnight"};
        int[] cols = {0xFF2A4DB0, 0xFFC8303A, 0xFF2E9E4A, 0xFFE07A1F, 0xFF22A6B8};
        int cx = x;
        for (int i = 0; i < names.length; i++) {
            String n = names[i];
            int bw = font.width(n) + 24;
            if (cx + bw > x + w) { cx = x; y += ROW + 6; }
            boolean sel = n.equals(cur), in = over(mx, my, cx, y, bw, ROW);
            float hv = hoverAnim("col" + n, in || sel);
            rr(g, cx, y, bw, ROW, 5, mix(CARD, mix(CARD_HI, cols[i], 0.35f), hv));
            dot(g, cx + 8, y + 8, cols[i]);
            label(g, n, cx + 17, y + 7, sel ? TEXT : MUTED);
            hit(cx, y, bw, ROW, () -> cmd("maglev colour " + n, "New trains: " + n));
            cx += bw + 6;
        }
        y += ROW + 14;
        // switches: 2 columns
        section(g, "Options", x, y);
        y += 12;
        String[][] sw = {{"boost", "Speed boost", "maglev boost "}, {"sounds", "Sounds", "maglev toggle sounds"},
                {"autoseat", "Auto-seat riders", "maglev toggle autoseat"}, {"screens", "Info screens", "maglev toggle screens"},
                {"protect", "Explosion-proof line", "maglev toggle protect"}, {"lite", "Lite mode (less CPU)", "maglev toggle lite"}, {"night", "Night break 23:00-06:00", "maglev toggle night"}};
        int colW = (w - GAP) / 2;
        for (int i = 0; i < sw.length; i++) {
            String[] e = sw[i];
            int sx = x + (i % 2) * (colW + GAP), sy = y + (i / 2) * (ROW + 6);
            boolean on = s.has(e[0]) && s.get(e[0]).getAsBoolean();
            rr(g, sx, sy, colW, ROW, R, CARD);
            label(g, e[1], sx + PAD, sy + 7, TEXT);
            int tx = sx + colW - PAD - 24, ty = sy + 5;
            float kk = hoverAnim("sw" + e[0], on);
            rr(g, tx, ty, 24, 12, 6, mix(0xFF2A2E38, OK, kk));
            rr(g, tx + 2 + (int) (12 * kk), ty + 2, 8, 8, 4, 0xFFEFF1F5);
            String c = e[0].equals("boost") ? e[2] + !on : e[2];
            hit(sx, sy, colW, ROW, () -> cmd(c, e[1] + (on ? " off" : " on")));
        }
        y += ((sw.length + 1) / 2) * (ROW + 6) + 4;
        return para(g, "Changes apply straight away, also to trains that are running.", x, y, w, DIM);
    }

    private int row(GuiGraphics g, int mx, int my, int x, int y, int w, String name, String value, String command,
                    double cur, double[] presets, double min, double max, double step) {
        int h = 34;
        rr(g, x, y, w, h, R, CARD);
        label(g, name, x + PAD, y + 7, MUTED);
        label(g, value, x + PAD, y + 19, TEXT);
        int bx = x + w - PAD;
        for (int i = presets.length - 1; i >= 0; i--) {
            String l = fmt(presets[i]);
            int bw = font.width(l) + 14;
            bx -= bw;
            double v = presets[i];
            boolean sel = Math.abs(cur - v) < 1e-6;
            button(g, mx, my, bx, y + 7, bw, 20, l, sel ? OK : ACCENT, () -> cmd(command + fmt(v), name + " set to " + fmt(v)));
            bx -= 4;
        }
        bx -= 30;
        button(g, mx, my, bx, y + 7, 20, 20, "+", ACCENT, () -> cmd(command + fmt(Math.min(max, cur + step)), null));
        bx -= 24;
        button(g, mx, my, bx, y + 7, 20, 20, "-", ACCENT, () -> cmd(command + fmt(Math.max(min, cur - step)), null));
        return y + h + 6;
    }

    private static final String[][] GUIDE = {
        {"1  Build", "Stand on open ground (higher = better view). Build tab: pick length, stations, train cars and direction, then Build here."},
        {"2  Wait", "The station and trains appear, then the guideway builds itself. Stations are added along the way."},
        {"3  Start", "Trains > Start. Every platform's train drives itself between the stations, back and forth."},
        {"4  Ride", "Walk in through a door and sit down. Above 30 b/s you're seated automatically."},
        {"5  Drive", "Right-click the MIDDLE controls in a cab, W/S to drive. The autopilot pauses while you drive."},
        {"6  Tune", "Settings: speed, acceleration, stop time. Stations: rename and teleport."},
        {"Services", "Build tab > Services: local or express for platforms 1-3, branches to the left and right, where they split off and how many stations each gets. The diagram shows the plan."},
        {"Stops", "Trains tab: pick a train (branch trains too) and click a station to make it stop there or pass through."},
        {"Phone", "Every player gets a Maglev Phone: live departures, trip planner, line map and alerts."},
        {"Safe", "The line is explosion-proof: creepers, TNT and withers can't break it (switch in Settings)."},
        {"Servers", "Server and players need this mod + Create + Alex's Caves. The buttons need op."},
    };

    private int drawGuide(GuiGraphics g, int x, int y, int w) {
        for (String[] e : GUIDE) {
            label(g, e[0], x, y, ACCENT);
            int end = para(g, e[1], x + 64, y, w - 64, TEXT);
            y = Math.max(end, y + 10) + 8;
        }
        return y;
    }

    private int drawUpdates(GuiGraphics g, int mx, int my, int x, int y, int w) {
        rr(g, x, y, w, 64, R, CARD);
        section(g, "Version", x + PAD, y + 9);
        label(g, "Installed  v" + MaglevUpdater.installed(), x + PAD, y + 22, TEXT);
        String lat = MaglevUpdater.latest().isEmpty() ? "-" : "v" + MaglevUpdater.latest();
        label(g, "Latest on GitHub  " + lat, x + PAD, y + 34, TEXT);
        MaglevUpdater.State st = MaglevUpdater.state();
        int c = st == MaglevUpdater.State.UP_TO_DATE || st == MaglevUpdater.State.READY ? OK
                : st == MaglevUpdater.State.ERROR ? RED : st == MaglevUpdater.State.AVAILABLE ? ACCENT : MUTED;
        dot(g, x + PAD, y + 50, c);
        label(g, font.plainSubstrByWidth(MaglevUpdater.message(), w - (st == MaglevUpdater.State.DOWNLOADING ? 140 : 30)), x + PAD + 10, y + 48, c);
        if (st == MaglevUpdater.State.DOWNLOADING) {
            rr(g, x + w - 110, y + 49, 100, 6, 3, INSET);
            rr(g, x + w - 110, y + 49, Math.max(6, (int) (100 * MaglevUpdater.progress())), 6, 3, ACCENT);
        }
        int by = y + 72, bw = (w - GAP) / 2;
        button(g, mx, my, x, by, bw, ROW, "Check now", ACCENT, () -> MaglevUpdater.checkAsync(true));
        if (st == MaglevUpdater.State.AVAILABLE)
            button(g, mx, my, x + bw + GAP, by, bw, ROW, "Download & install", OK, MaglevUpdater::downloadAsync);
        else
            button(g, mx, my, x + bw + GAP, by, bw, ROW, "Open releases page", ACCENT,
                    () -> net.minecraft.Util.getPlatform().openUri("https://github.com/" + MaglevUpdater.REPO + "/releases"));
        y = by + ROW + 14;
        if (!MaglevUpdater.notes().isEmpty()) {
            section(g, "What's new", x, y);
            y = para(g, MaglevUpdater.notes(), x, y + 12, w, MUTED) + 8;
        }
        return para(g, "Updates install when you close Minecraft.", x, y, w, DIM);
    }

    private int drawMap(GuiGraphics g, int x, int y, int w) {
        JsonObject m = obj("map");
        JsonArray st = arr("stations");
        if (!m.has("west") || st.isEmpty()) { label(g, "No line yet - build one on the Build tab.", x, y + 4, MUTED); return y + 14; }
        double west = m.get("west").getAsDouble(), east = Math.max(west + 1, m.get("east").getAsDouble());
        int mh = 140;
        rr(g, x, y, w, mh, R, INSET);
        int lx = x + 22, rx = x + w - 22, ly = y + mh / 2;
        java.util.function.DoubleUnaryOperator px = v -> lx + (rx - lx) * Math.max(0, Math.min(1, (v - west) / (east - west)));
        rr(g, lx, ly - 2, rx - lx, 4, 2, 0xFF24364F);
        for (int kk = 0; kk <= (int) ((east - west) / 1000); kk++) {
            int tx = (int) px.applyAsDouble(west + kk * 1000.0);
            g.fill(tx, ly + 4, tx + 1, ly + 7, a(0x40FFFFFF));
            int every = (east - west) > 16000 ? 4 : 2;
            if (kk % every == 0) { String t = kk + " km"; label(g, t, tx - font.width(t) / 2, ly + 34, DIM); }
        }
        labelEnd[0] = labelEnd[1] = Integer.MIN_VALUE / 2;
        for (int i = 0; i < st.size(); i++) {
            JsonObject s = st.get(i).getAsJsonObject();
            int sx = (int) px.applyAsDouble(s.has("u") ? s.get("u").getAsDouble() : s.get("x").getAsDouble());
            rr(g, sx - 4, ly - 4, 9, 9, 4, 0xFFE6E8EE);
            rr(g, sx - 2, ly - 2, 5, 5, 2, 0xFF0B3A66);
            String n = s.get("name").getAsString();
            if (i + 2 < st.size()) {   // labels alternate above/below: keep clear of the next one on the same side
                JsonObject s2 = st.get(i + 2).getAsJsonObject();
                int gap = (int) px.applyAsDouble(s2.has("u") ? s2.get("u").getAsDouble() : s2.get("x").getAsDouble()) - sx - 8;
                n = fitName(n, gap);
            }
            int nw = font.width(n), ny = i % 2 == 0 ? ly - 24 : ly + 16;
            int nx = Math.max(Math.max(x + 4, labelEnd[i % 2] + 6), Math.min(x + w - 4 - nw, sx - nw / 2));
            labelEnd[i % 2] = nx + nw;
            label(g, n, nx, ny, TEXT);
            g.fill(sx, i % 2 == 0 ? ly - 14 : ly + 5, sx + 1, i % 2 == 0 ? ly - 5 : ly + 14, a(0x40FFFFFF));
        }
        JsonArray tr = m.has("trains") ? m.getAsJsonArray("trains") : new JsonArray();
        long blink = System.currentTimeMillis() / 400 % 2;
        for (JsonElement e : tr) {
            JsonObject t = e.getAsJsonObject();
            int tx = (int) px.applyAsDouble(t.get("x").getAsDouble());
            double dir = t.get("dir").getAsDouble(), v = t.get("v").getAsDouble();
            int col = v < 1 ? OK : ACCENT;
            rr(g, tx - 7, ly - 15, 15, 8, 3, col);
            String arrow = dir > 0 ? "▶" : dir < 0 ? "◀" : "■";
            if (v >= 1 || blink == 0) label(g, arrow, tx - 3, ly - 15, 0xFF0B0C10);
        }
        y += mh + 10;
        dot(g, x, y + 2, ACCENT); label(g, "moving", x + 8, y, MUTED);
        dot(g, x + 60, y + 2, OK); label(g, "at a station", x + 68, y, MUTED);
        String tot = tr.size() + " train" + (tr.size() == 1 ? "" : "s") + "  ·  " + String.format("%.1f km", (east - west) / 1000);
        label(g, tot, x + w - font.width(tot), y, MUTED);
        y += 16;
        String from = st.get(0).getAsJsonObject().get("name").getAsString(), to = st.get(st.size() - 1).getAsJsonObject().get("name").getAsString();
        int i = 0;
        for (JsonElement e : tr) {
            JsonObject t = e.getAsJsonObject();
            double v = t.get("v").getAsDouble(), dir = t.get("dir").getAsDouble();
            rr(g, x, y, w, 20, R, CARD);
            label(g, "Train " + (i + 1), x + PAD, y + 6, TEXT);
            String line = (v < 1 ? "stopped" : "to " + (dir > 0 ? to : from) + "  ·  " + Math.round(v * 3.6) + " km/h")
                    + "  ·  " + String.format("%.1f km", (t.get("x").getAsDouble() - west) / 1000) + " from " + from;
            Fit.text(g, font, line, x + PAD + 50, y + 6, w - 2 * PAD - 50, a(MUTED));
            y += 24;
            i++;
        }
        // the branches: one small line each, with its stops and trains
        JsonArray brs = data.has("branches") ? arr("branches") : new JsonArray();
        if (!brs.isEmpty()) { y += 8; section(g, "Branches from the interchange", x, y); y += 14; }
        for (JsonElement be : brs) {
            JsonObject b = be.getAsJsonObject();
            double len = Math.max(1, b.get("len").getAsDouble()), built = b.get("built").getAsDouble();
            int bh = 54;
            rr(g, x, y, w, bh, R, INSET);
            label(g, b.get("name").getAsString(), x + PAD, y + 6, 0xFFC3A8FF);
            int blx = x + 18, brx = x + w - 18, bly = y + 32;
            java.util.function.DoubleUnaryOperator bpx = v -> blx + (brx - blx) * Math.max(0, Math.min(1, v / len));
            rr(g, blx, bly - 2, brx - blx, 4, 2, 0xFF2A2440);
            if (built > 0 && built < len) rr(g, blx, bly - 2, (int) (bpx.applyAsDouble(built) - blx), 4, 2, 0xFF6B4FB0);   // still being laid
            else if (built >= len) rr(g, blx, bly - 2, brx - blx, 4, 2, 0xFF4A3880);
            JsonArray bst = b.getAsJsonArray("stations");
            labelEnd[0] = labelEnd[1] = Integer.MIN_VALUE / 2;
            for (int q = 0; q < bst.size(); q++) {
                JsonObject bs = bst.get(q).getAsJsonObject();
                int sx = (int) bpx.applyAsDouble(bs.get("u").getAsDouble());
                rr(g, sx - 4, bly - 4, 9, 9, 4, 0xFFE6E8EE);
                rr(g, sx - 2, bly - 2, 5, 5, 2, 0xFF4A3880);
                String n = bs.get("name").getAsString();
                if (q + 2 < bst.size()) n = fitName(n, (int) bpx.applyAsDouble(bst.get(q + 2).getAsJsonObject().get("u").getAsDouble()) - sx - 8);
                int nw = font.width(n), ny = q % 2 == 0 ? bly + 8 : bly - 17;
                int nx = Math.max(Math.max(x + 4, labelEnd[q % 2] + 6), Math.min(x + w - 4 - nw, sx - nw / 2));
                labelEnd[q % 2] = nx + nw;
                label(g, n, nx, ny, TEXT);
            }
            for (JsonElement te : b.getAsJsonArray("trains")) {
                JsonObject t = te.getAsJsonObject();
                int tx = (int) bpx.applyAsDouble(t.get("x").getAsDouble());
                double v = t.get("v").getAsDouble(), dir = t.get("dir").getAsDouble();
                rr(g, tx - 7, bly - 13, 15, 8, 3, v < 1 ? OK : 0xFFB58CFF);
                label(g, dir > 0 ? "▶" : dir < 0 ? "◀" : "■", tx - 3, bly - 13, 0xFF0B0C10);
            }
            if (bst.size() < 2) label(g, "being built...", x + w - PAD - font.width("being built..."), y + 6, DIM);
            y += bh + 6;
        }
        return y;
    }

    private int drawStats(GuiGraphics g, int x, int y, int w) {
        JsonObject s = obj("stats");
        if (!s.has("distance")) { label(g, "No rides yet - hop on a train!", x, y + 4, MUTED); return y + 14; }
        String[][] cards = {
            {"Distance", String.format("%.1f km", s.get("distance").getAsDouble() / 1000)},
            {"Top speed", Math.round(s.get("top").getAsDouble() * 3.6) + " km/h"},
            {"Rides", String.valueOf(s.get("rides").getAsInt())},
            {"Stations", s.get("visited").getAsInt() + " / " + s.get("stations").getAsInt()},
        };
        int per = w >= 360 ? 4 : 2, cw = (w - (per - 1) * GAP) / per;
        for (int i = 0; i < 4; i++) {
            int cx = x + (i % per) * (cw + GAP), cy = y + (i / per) * (44 + GAP);
            rr(g, cx, cy, cw, 44, R, CARD);
            label(g, cards[i][0], cx + PAD, cy + 9, DIM);
            label(g, cards[i][1], cx + PAD, cy + 25, TEXT);
        }
        y += (4 / per) * (44 + GAP) + 8;
        section(g, "Achievements", x, y);
        y += 12;
        JsonArray ach = s.getAsJsonArray("achievements");
        int aw = (w - GAP) / 2;
        for (int i = 0; i < ach.size(); i++) {
            JsonObject a = ach.get(i).getAsJsonObject();
            boolean got = a.get("got").getAsBoolean();
            int ax = x + (i % 2) * (aw + GAP), ay = y + (i / 2) * (30 + 6);
            rr(g, ax, ay, aw, 30, R, got ? 0xFF16261C : CARD);
            label(g, got ? "★" : "☆", ax + 8, ay + 6, got ? WARN : DIM);
            label(g, font.plainSubstrByWidth(a.get("title").getAsString(), aw - 28), ax + 20, ay + 6, got ? TEXT : MUTED);
            label(g, font.plainSubstrByWidth(a.get("desc").getAsString(), aw - 28), ax + 20, ay + 17, DIM);
        }
        return y + ((ach.size() + 1) / 2) * 36;
    }

    /** "next 1:23" counting down from when the data came in (never below "arriving") */
    private String liveClock(long sec) {
        long left = sec - (System.currentTimeMillis() - dataAt) / 1000;
        if (left <= 15) return "arriving";
        return "next " + left / 60 + ":" + String.format("%02d", left % 60);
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
        pageScroll[tab] = Math.max(0, pageScroll[tab] - (int) Math.round(sy * 28));
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (MaglevClient.OPEN.matches(key, scan) && nameBoxes.stream().noneMatch(EditBox::isFocused) && planBoxes.stream().noneMatch(EditBox::isFocused)) { onClose(); return true; }
        return super.keyPressed(key, scan, mods);
    }
}
