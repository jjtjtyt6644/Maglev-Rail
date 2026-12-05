package dev.maglevfix.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * The Maglev Phone: a little phone OS. Lock screen -> home screen with apps (Journeys, Live Map, Trains, Find station,
 * Alerts, Stats, Weather, Settings), a home bar, back navigation (Esc / right-click), notifications for trains about
 * to leave your station, and its own settings (wallpaper, 24h clock, sounds).
 */
public class PhoneScreen extends Screen {
    private static final int W = 196, H = 344;
    private static final int BODY = 0xFF111318, FRAME = 0xFF2A2E36, CARD = 0xF0161A22, CARD_HI = 0xF01D2230,
            TEXT = 0xFFE9EDF3, MUTED = 0xFF8D95A6, DIM = 0xFF5A6273, ACCENT = 0xFF3FA9FF, OK = 0xFF4CD787, EXP = 0xFFFF7A7A, WARN = 0xFFFFC23D;
    private static final int LOCK = -1, HOME = 0, JOURNEYS = 1, MAP = 2, TRAINS = 3, FIND = 4, ALERTS = 5, STATS = 6, WEATHER = 7, SETTINGS = 8, STATUS = 9;
    private static final String[] APPS = {"Journeys", "Live Map", "Trains", "Find", "Alerts", "Stats", "Weather", "Settings", "Service Status"};
    /** short names under the home-screen icons (the full name is on the app's title bar) */
    private static final String[] SHORT = {"Trips", "Map", "Trains", "Find", "Alerts", "Stats", "Weather", "Settings", "Status"};
    private static final String[] DESC = {"Departures from here + plan a trip", "Where every train is right now", "Every train and its next stops",
            "Compass to any station", "Wake me at my stop", "Your rides + achievements", "Time, weather, moon", "Wallpaper, clock, sounds", "Lines, service hours, night break"};
    private static final String[] GLYPH = {"⇄", "≡", "▶", "➤", "♪", "★", "☀", "⚙", "◉"};
    private static final int[] TINT = {0xFF2F7CF6, 0xFF14A38B, 0xFF7B5CF0, 0xFFF08A24, 0xFFE5484D, 0xFFE0B22E, 0xFF3BB0E8, 0xFF6B7280, 0xFF22B573};
    private static final int[][] WALLS = {{0xFF0B1A33, 0xFF04060B}, {0xFF2A0F3A, 0xFF07040B}, {0xFF0C2B24, 0xFF030806}, {0xFF33180B, 0xFF0A0503}, {0xFF1C1F26, 0xFF08090C}};

    // phone settings (kept in config/maglevrail-phone.properties)
    private static int wall = 0;
    private static boolean clock24 = true, clicks = true, loaded;

    private JsonObject d;
    private int app = LOCK, page = 0, sel = -1, findTarget = -1;
    private final int[] scroll = new int[STATUS + 1];
    private int contentH;
    private long lastRefresh, opened, appAt, bannerAt;
    private String banner = "", bannerKey = "";
    private final List<int[]> hits = new ArrayList<>();
    private final List<Runnable> acts = new ArrayList<>();
    private float k = 1f, slide;
    private int clipTop = Integer.MIN_VALUE, clipBot = Integer.MAX_VALUE;

    /** when the data came in: every time on the phone counts down live between the 2-second refreshes */
    private long dataAt = System.currentTimeMillis();

    /** seconds 'key' of a departure / route, minus the time since the data arrived (never below 0) */
    private long live(JsonObject r, String key) {
        if (!r.has(key)) return 0;
        return Math.max(0, r.get(key).getAsLong() - (System.currentTimeMillis() - dataAt) / 1000);
    }

    public PhoneScreen(String json) {
        super(Component.literal("Maglev Phone"));
        d = JsonParser.parseString(json).getAsJsonObject();
        opened = appAt = System.currentTimeMillis();
        loadSettings();
    }

    public void update(String json) {
        d = JsonParser.parseString(json).getAsJsonObject();
        dataAt = System.currentTimeMillis();
        // notification: a train is about to leave the station you're at
        JsonArray deps = arr(d, "departures");
        if (!deps.isEmpty()) {
            JsonObject r = deps.get(0).getAsJsonObject();
            long in = live(r, "in");
            boolean boarding = r.has("boarding") && r.get("boarding").getAsBoolean();
            String key = r.get("platform").getAsInt() + r.get("dest").getAsString() + (boarding ? "b" : "a");
            if ((boarding || in <= 45) && !key.equals(bannerKey)) {
                bannerKey = key;
                banner = "P" + r.get("platform").getAsInt() + " " + r.get("kind").getAsString() + " to " + r.get("dest").getAsString()
                        + (boarding ? " - boarding, leaves in " + secs(in) : " - arrives in " + secs(in));
                bannerAt = System.currentTimeMillis();
                if (clicks && minecraft != null) minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance
                        .forUI(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 1.8f, 0.35f));
            }
        }
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void renderBackground(GuiGraphics g, int mx, int my, float pt) {}

    @Override
    public void tick() {
        boolean lite = d.has("lite") && d.get("lite").getAsBoolean();
        if (System.currentTimeMillis() - lastRefresh > (lite ? 5000 : 2000) && minecraft != null && minecraft.player != null) {
            lastRefresh = System.currentTimeMillis();
            minecraft.player.connection.sendCommand("maglev phone");
        }
    }

    // ------------------------------------------------------------------ settings file
    private static java.nio.file.Path settingsFile() { return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("maglevrail-phone.properties"); }

    private static void loadSettings() {
        if (loaded) return;
        loaded = true;
        try (var in = java.nio.file.Files.newInputStream(settingsFile())) {
            java.util.Properties p = new java.util.Properties();
            p.load(in);
            wall = Math.max(0, Math.min(WALLS.length - 1, Integer.parseInt(p.getProperty("wallpaper", "0"))));
            clock24 = Boolean.parseBoolean(p.getProperty("clock24", "true"));
            clicks = Boolean.parseBoolean(p.getProperty("sounds", "true"));
        } catch (Exception ignored) {}
    }

    private static void saveSettings() {
        try {
            java.util.Properties p = new java.util.Properties();
            p.setProperty("wallpaper", String.valueOf(wall));
            p.setProperty("clock24", String.valueOf(clock24));
            p.setProperty("sounds", String.valueOf(clicks));
            java.nio.file.Files.createDirectories(settingsFile().getParent());
            try (var out = java.nio.file.Files.newOutputStream(settingsFile())) { p.store(out, "Maglev Phone"); }
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ drawing helpers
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

    private void text(GuiGraphics g, String s, int x, int y, int c) { g.drawString(font, s, x, y, c, false); }
    private void right(GuiGraphics g, String s, int x, int y, int c) { g.drawString(font, s, x - font.width(s), y, c, false); }
    private void centre(GuiGraphics g, String s, int x, int y, int c) { g.drawString(font, s, x - font.width(s) / 2, y, c, false); }

    private void big(GuiGraphics g, String s, int cx, int y, float scale, int c) {
        g.pose().pushPose();
        g.pose().translate(cx, y, 0);
        g.pose().scale(scale, scale, 1);
        g.drawString(font, s, -font.width(s) / 2, 0, c, false);
        g.pose().popPose();
    }

    private int para(GuiGraphics g, String s, int x, int y, int w, int c) {
        List<FormattedCharSequence> lines = font.split(Component.literal(s), w);
        for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), x, y + i * 10, c, false);
        return y + lines.size() * 10;
    }

    private void click(int x, int y, int w, int h, Runnable r) {
        int top = Math.max(y, clipTop), bot = Math.min(y + h, clipBot);
        if (bot > top) { hits.add(new int[]{x, top, w, bot - top}); acts.add(r); }
    }

    private static JsonArray arr(JsonObject o, String k) { return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray(); }
    private static String str(JsonObject o, String k) { return o.has(k) ? o.get(k).getAsString() : ""; }
    private static String clock(long sec) { return sec < 20 ? "now" : sec / 60 + ":" + String.format("%02d", sec % 60); }
    /** "45 s" / "2 min" - for sentences */
    private static String secs(long s) { return s < 90 ? Math.max(0, s) + " s" : Math.round(s / 60.0) + " min"; }

    private boolean running() { return !d.has("running") || d.get("running").getAsInt() > 0; }

    private void pill(GuiGraphics g, int x, int y, int platform, String kind) {
        boolean exp = kind.equalsIgnoreCase("express"), br = kind.equalsIgnoreCase("branch");
        String t = "P" + platform;
        rr(g, x, y, 18, 12, 4, exp ? 0xFF4A1C22 : br ? 0xFF2E2150 : 0xFF143A26);
        g.drawString(font, t, x + (18 - font.width(t)) / 2, y + 2, exp ? EXP : br ? 0xFFC3A8FF : OK, false);
    }

    private void go(int to) {
        app = to; page = 0; sel = -1; appAt = System.currentTimeMillis();
        if (to >= 0 && to < scroll.length) scroll[to] = 0;
        if (clicks && minecraft != null) minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance
                .forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 1.6f, 0.25f));
    }

    private void send(String cmd) { if (minecraft != null && minecraft.player != null) minecraft.player.connection.sendCommand(cmd); lastRefresh = 0; }

    private String time() {
        long dayTime = minecraft != null && minecraft.level != null ? minecraft.level.getDayTime() % 24000 : 0;
        int hh = (int) ((dayTime / 1000 + 6) % 24), mm = (int) (dayTime % 1000 * 60 / 1000);
        if (clock24) return String.format("%02d:%02d", hh, mm);
        return (hh % 12 == 0 ? 12 : hh % 12) + ":" + String.format("%02d", mm) + (hh < 12 ? " am" : " pm");
    }

    private long day() { return minecraft != null && minecraft.level != null ? minecraft.level.getDayTime() / 24000 + 1 : 1; }

    // ------------------------------------------------------------------ frame
    @Override
    public void render(GuiGraphics g, int rmx, int rmy, float pt) {
        hits.clear(); acts.clear();
        clipTop = Integer.MIN_VALUE; clipBot = Integer.MAX_VALUE;
        k = (float) Math.min(1.0, Math.min((height - 8) / (double) H, (width - 8) / (double) W));
        float t = Math.min(1, (System.currentTimeMillis() - opened) / 220f);
        slide = (1 - t) * (1 - t) * 40;
        g.fill(0, 0, width, height, 0x88050608);
        g.pose().pushPose();
        g.pose().translate(width / 2f, height / 2f + slide, 0);
        g.pose().scale(k, k, 1);
        g.pose().translate(-width / 2f, -height / 2f, 0);
        int mx = (int) ((rmx - width / 2.0) / k + width / 2.0), my = (int) ((rmy - height / 2.0 - slide) / k + height / 2.0);
        int x = (width - W) / 2, y = (height - H) / 2;
        // body, side buttons, screen with wallpaper
        rr(g, x - 3, y - 3, W + 6, H + 6, 22, FRAME);
        g.fill(x - 5, y + 70, x - 3, y + 96, FRAME); g.fill(x - 5, y + 104, x - 3, y + 130, FRAME); g.fill(x + W + 3, y + 84, x + W + 5, y + 120, FRAME);
        rr(g, x, y, W, H, 20, BODY);
        int sx = x + 7, sy = y + 7, sw = W - 14, sh = H - 14;
        int[] wp = WALLS[wall];
        for (int i = 0; i < sh; i++) {   // gradient wallpaper with rounded screen corners
            int r = 14, e = i < r ? i : sh - 1 - i < r ? sh - 1 - i : -1;
            int in = e < 0 ? 0 : (int) Math.round(r - Math.sqrt(Math.max(0, r * r - (r - e - 0.5) * (r - e - 0.5))));
            g.fill(sx + in, sy + i, sx + sw - in, sy + i + 1, mixc(wp[0], wp[1], i / (float) sh));
        }
        rr(g, x + W / 2 - 22, sy + 4, 44, 9, 5, 0xFF000000);           // camera pill
        rr(g, x + W / 2 - 2, sy + 6, 5, 5, 2, 0xFF141A2A);
        // status bar
        if (app != LOCK) text(g, time(), sx + 12, sy + 5, TEXT);
        String sig = "▂▄▆ 5G";
        right(g, sig, sx + sw - 34, sy + 5, TEXT);
        int bat = 100 - (int) ((System.currentTimeMillis() / 60000) % 60);   // slowly "drains", just for looks
        rr(g, sx + sw - 30, sy + 5, 18, 8, 2, 0x80FFFFFF);
        rr(g, sx + sw - 29, sy + 6, Math.max(1, 16 * bat / 100), 6, 1, bat < 20 ? EXP : OK);
        g.fill(sx + sw - 12, sy + 7, sx + sw - 11, sy + 11, 0x80FFFFFF);

        int top = sy + 20, bot = sy + sh - 16;
        float anim = Math.min(1, (System.currentTimeMillis() - appAt) / 160f);
        if (app == LOCK) lock(g, mx, my, sx, sy, sw, sh);
        else if (app == HOME) home(g, mx, my, sx, top, sw, bot);
        else {
            // app chrome: title bar with back arrow, scrolling body
            g.pose().pushPose();
            float sc = 0.92f + 0.08f * anim;
            g.pose().translate(sx + sw / 2f, top + (bot - top) / 2f, 0);
            g.pose().scale(sc, sc, 1);
            g.pose().translate(-(sx + sw / 2f), -(top + (bot - top) / 2f), 0);
            rr(g, sx + 2, top, sw - 4, bot - top, 10, 0xE00A0C11);
            text(g, "‹", sx + 10, top + 6, ACCENT);
            text(g, APPS[app - 1], sx + 20, top + 6, TEXT);
            Fit.text(g, font, DESC[app - 1], sx + 10, top + 18, sw - 20, DIM);
            click(sx + 2, top, 70, 18, () -> go(HOME));
            int bodyTop = top + 32;
            int view = bot - 4 - bodyTop;
            int max = Math.max(0, contentH - view);
            scroll[app] = Math.max(0, Math.min(max, scroll[app]));
            int by = bodyTop - scroll[app];
            clipTop = bodyTop; clipBot = bot - 4;
            g.enableScissor(sxS(sx + 2), syS(bodyTop), sxS(sx + sw - 2), syS(bot - 4));
            int end = switch (app) {
                case JOURNEYS -> journeys(g, mx, my, sx + 8, by, sw - 16);
                case MAP -> liveMap(g, sx + 8, by, sw - 16);
                case TRAINS -> trains(g, mx, my, sx + 8, by, sw - 16);
                case FIND -> find(g, mx, my, sx + 8, by, sw - 16);
                case ALERTS -> alerts(g, mx, my, sx + 8, by, sw - 16);
                case STATS -> stats(g, sx + 8, by, sw - 16);
                case WEATHER -> weather(g, sx + 8, by, sw - 16);
                case STATUS -> status(g, sx + 8, by, sw - 16);
                default -> settings(g, mx, my, sx + 8, by, sw - 16);
            };
            g.disableScissor();
            contentH = end - by + 6;
            if (max > 0) {
                int bh = Math.max(14, view * view / Math.max(1, contentH)), byy = bodyTop + (view - bh) * scroll[app] / max;
                rr(g, sx + sw - 6, byy, 2, bh, 1, 0x60FFFFFF);
            }
            clipTop = Integer.MIN_VALUE; clipBot = Integer.MAX_VALUE;
            g.pose().popPose();
        }
        // notification banner
        long age = System.currentTimeMillis() - bannerAt;
        if (!banner.isEmpty() && age < 5000 && app != LOCK) {
            float bt = age < 200 ? age / 200f : age > 4600 ? (5000 - age) / 400f : 1f;
            int byy = sy + 4 + (int) ((bt - 1) * 30);
            rr(g, sx + 6, byy, sw - 12, 26, 9, 0xF2262A33);
            rr(g, sx + 11, byy + 5, 16, 16, 5, TINT[0]);
            centre(g, GLYPH[0], sx + 19, byy + 9, TEXT);
            text(g, "Maglev Journeys", sx + 32, byy + 4, MUTED);
            Fit.text(g, font, banner, sx + 32, byy + 14, sw - 46, TEXT);
            click(sx + 6, byy, sw - 12, 26, () -> { bannerAt = 0; go(JOURNEYS); });
        }
        // home bar
        boolean onBar = mx >= x + W / 2 - 30 && mx < x + W / 2 + 30 && my >= sy + sh - 12 && my < sy + sh;
        rr(g, x + W / 2 - 24, sy + sh - 8, 48, 4, 2, onBar ? 0xFFFFFFFF : 0xB0FFFFFF);
        click(x + W / 2 - 36, sy + sh - 14, 72, 14, () -> { if (app != HOME) go(HOME); });
        g.pose().popPose();
    }

    private int sxS(double x) { return (int) Math.round((x - width / 2.0) * k + width / 2.0); }
    private int syS(double y) { return (int) Math.round((y - height / 2.0) * k + height / 2.0 + slide); }

    private static int mixc(int a, int b, float t) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bb = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bb;
    }

    // ------------------------------------------------------------------ service status
    private JsonObject svc() { return d.has("service") && d.get("service").isJsonObject() ? d.getAsJsonObject("service") : new JsonObject(); }
    private String svcState() { return str(svc(), "state"); }
    private int svcColour(String st) {
        return switch (st) { case "running" -> OK; case "night" -> 0xFF9C8CFF; case "stopped" -> EXP; case "building", "parked" -> WARN; default -> DIM; };
    }
    private String svcTitle(String st) {
        return switch (st) { case "running" -> "Good service"; case "night" -> "Night break"; case "stopped" -> "Stopped";
            case "building" -> "Under construction"; case "parked" -> "Not started"; default -> "No line"; };
    }
    /** "in 2 h 10 min" of game time, plus the real-world wait (1 game hour = 50 s) */
    private static String gameIn(long min) {
        String g = min >= 60 ? (min / 60) + " h " + (min % 60) + " min" : min + " min";
        long real = min * 50 / 60;
        return g + "  (" + (real >= 60 ? (real / 60) + " min" : real + " s") + " real)";
    }
    /** when the morning service starts ("06:00", or the server's own hours) */
    private String openAt() { JsonObject s = svc(); return s != null && s.has("open") ? s.get("open").getAsString() : "06:00"; }

    /** a card saying the service isn't normal right now; returns the y below it (or y when all is fine) */
    private int serviceNotice(GuiGraphics g, int x, int y, int w) {
        String st = svcState();
        if (st.isEmpty() || st.equals("running") || st.equals("none")) return y;
        int c = svcColour(st);
        String sub = st.equals("night") ? "Trains resume at " + openAt() + ", in " + gameIn(svc().get("changeMin").getAsLong()) : str(svc(), "text");
        int lines = font.split(Component.literal(sub), w - 20).size();
        int h = 18 + lines * 10 + 4;
        rr(g, x, y, w, h, 8, 0xF01B1830);
        rr(g, x, y, 3, h, 1, c);
        text(g, (st.equals("night") ? "☾ " : "⚠ ") + svcTitle(st), x + 9, y + 5, c);
        para(g, sub, x + 9, y + 16, w - 18, MUTED);
        return y + h + 6;
    }

    private int status(GuiGraphics g, int x, int y, int w) {
        JsonObject sv = svc();
        String st = svcState();
        int c = svcColour(st);
        // big status card
        rr(g, x, y, w, 50, 10, CARD);
        float pulse = 0.6f + 0.4f * (float) Math.abs(Math.sin(System.currentTimeMillis() / 500.0));
        rr(g, x + 9, y + 10, 10, 10, 5, st.equals("running") ? mixc(0xFF000000, c, pulse) : c);
        big(g, svcTitle(st), x + 24 + font.width(svcTitle(st)) * 3 / 4, y + 9, 1.4f, TEXT);
        Fit.text(g, font, str(sv, "text"), x + 9, y + 28, w - 18, MUTED);
        boolean night = sv.has("night") && sv.get("night").getAsBoolean();
        if (night && sv.has("changeMin"))
            Fit.text(g, font, (st.equals("night") ? "Morning service in " : "Last trains in ") + gameIn(sv.get("changeMin").getAsLong()), x + 9, y + 38, w - 18, DIM);
        y += 56;
        // service hours: a 24 h bar (06:00 on the left), service window in green, rush hours amber, now marker
        long openT = sv.has("openTicks") ? sv.get("openTicks").getAsLong() : 0, closeT = sv.has("closeTicks") ? sv.get("closeTicks").getAsLong() : 17000;
        text(g, "SERVICE HOURS", x + 2, y, DIM);
        String rush = str(sv, "rushText");
        right(g, night ? openAt() + " - " + (sv.has("close") ? str(sv, "close") : "23:00") : "all day", x + w - 2, y, MUTED);
        y += 11;
        rr(g, x, y, w, 8, 4, 0xFF232836);
        for (int i = 0; i < 48; i++) {   // half-hour slots across the Minecraft day
            long t0 = i * 500L;
            boolean open = !night || !(openT == closeT || (closeT < openT ? t0 >= closeT && t0 < openT : t0 >= closeT || t0 < openT));
            if (!open) continue;
            int x0 = x + w * i / 48, x1 = x + w * (i + 1) / 48;
            g.fill(x0, y + 1, x1, y + 7, 0xFF1F6E46);
        }
        long dt = sv.has("dayTicks") ? sv.get("dayTicks").getAsLong() : 0;
        int nx = x + (int) (w * dt / 24000.0);
        rr(g, nx - 1, y - 2, 3, 12, 1, TEXT);
        text(g, "06", x, y + 11, DIM); centre(g, "18", x + w / 2, y + 11, DIM); right(g, "06", x + w, y + 11, DIM);
        y += 22;
        if (!rush.isEmpty()) { Fit.text(g, font, (sv.has("rushNow") && sv.get("rushNow").getAsBoolean() ? "Rush hour now · " : "Rush hour ") + rush, x + 2, y, w - 4, sv.has("rushNow") && sv.get("rushNow").getAsBoolean() ? 0xFFFFC23D : DIM); y += 11; }
        y += 4;
        // every line
        JsonArray ls = arr(sv, "lines");
        text(g, ls.size() + (ls.size() == 1 ? " LINE" : " LINES"), x + 2, y, DIM);
        y += 11;
        for (JsonElement e : ls) {
            JsonObject l = e.getAsJsonObject();
            boolean br = l.has("branch") && l.get("branch").getAsBoolean();
            boolean bld = l.has("building") && l.get("building").getAsBoolean();
            String ls2 = bld ? "building" : st;
            rr(g, x, y, w, 30, 8, CARD);
            rr(g, x, y + 4, 3, 22, 1, br ? 0xFF9C7CFF : ACCENT);
            text(g, str(l, "name"), x + 8, y + 5, TEXT);
            String pf = "P" + str(l, "platforms");
            right(g, pf, x + w - 8, y + 5, br ? 0xFFC3A8FF : ACCENT);
            String to = str(l, "to");
            String info = (to.isEmpty() ? "" : "to " + to + "  ·  ") + l.get("stations").getAsInt() + " stops  ·  " + l.get("km").getAsDouble() + " km";
            Fit.text(g, font, info, x + 8, y + 17, w - 70, DIM);
            right(g, svcTitle(ls2), x + w - 8, y + 17, svcColour(ls2));
            y += 34;
        }
        return y;
    }

    // ------------------------------------------------------------------ lock + home
    private void lock(GuiGraphics g, int mx, int my, int sx, int sy, int sw, int sh) {
        int cx = sx + sw / 2;
        centre(g, "⚿", cx, sy + 24, MUTED);
        big(g, time(), cx, sy + 44, 3.2f, TEXT);
        centre(g, "Day " + day() + "  ·  Maglev Rail", cx, sy + 78, MUTED);
        // lock-screen notifications
        int ny = sy + 104;
        JsonArray deps = arr(d, "departures");
        String where = str(d, "where");
        rr(g, sx + 10, ny, sw - 20, 34, 10, 0xC0161A22);
        rr(g, sx + 16, ny + 6, 14, 14, 4, TINT[0]);
        centre(g, GLYPH[0], sx + 23, ny + 9, TEXT);
        text(g, "Journeys", sx + 36, ny + 5, MUTED);
        right(g, "now", sx + sw - 16, ny + 5, DIM);
        String line = deps.isEmpty() ? (where.isEmpty() ? "No trains running" : where) : depLine(deps.get(0).getAsJsonObject());
        Fit.text(g, font, line, sx + 36, ny + 18, sw - 52, TEXT);
        String svst = svcState();
        if (!svst.isEmpty() && !svst.equals("running") && !svst.equals("none")) {   // service notice
            ny += 40;
            rr(g, sx + 10, ny, sw - 20, 34, 10, 0xC0161A22);
            rr(g, sx + 16, ny + 6, 14, 14, 4, TINT[STATUS - 1]);
            centre(g, GLYPH[STATUS - 1], sx + 23, ny + 9, TEXT);
            text(g, "Service Status", sx + 36, ny + 5, MUTED);
            String sub = svst.equals("night") ? "Night break · back at " + openAt() : svcTitle(svst);
            Fit.text(g, font, sub, sx + 36, ny + 18, sw - 52, svcColour(svst));
        }
        String alert = str(d, "alert");
        if (!alert.isEmpty()) {
            ny += 40;
            rr(g, sx + 10, ny, sw - 20, 34, 10, 0xC0161A22);
            rr(g, sx + 16, ny + 6, 14, 14, 4, TINT[4]);
            centre(g, GLYPH[4], sx + 23, ny + 9, TEXT);
            text(g, "Alerts", sx + 36, ny + 5, MUTED);
            Fit.text(g, font, "Waking you at " + alert, sx + 36, ny + 18, sw - 52, TEXT);
        }
        float bob = (float) Math.sin(System.currentTimeMillis() / 300.0) * 2;
        centre(g, "˄", sx + sw / 2, sy + sh - 40 + (int) bob, MUTED);
        centre(g, "Click to unlock", sx + sw / 2, sy + sh - 30, MUTED);
        click(sx, sy, sw, sh, () -> go(HOME));
    }

    private String depLine(JsonObject r) {
        boolean b = r.has("boarding") && r.get("boarding").getAsBoolean();
        return "P" + r.get("platform").getAsInt() + " to " + r.get("dest").getAsString() + "  ·  " + (b ? "boarding, leaves " + secs(live(r, "in")) : "in " + secs(live(r, "in")));
    }

    private void home(GuiGraphics g, int mx, int my, int sx, int top, int sw, int bot) {
        // widget: where you are + the next train
        int wy = top + 6;
        rr(g, sx + 8, wy, sw - 16, 58, 12, 0xC0161A22);
        boolean onTrain = d.has("onTrain") && d.get("onTrain").getAsBoolean();
        text(g, onTrain ? "YOUR TRAIN" : "YOU ARE", sx + 16, wy + 7, onTrain ? ACCENT : DIM);
        String hs = svcState();
        if (!hs.isEmpty() && !hs.equals("none")) {   // service pill, top right of the widget
            String pl = svcTitle(hs);
            int pw = font.width(pl) + 14, px = sx + sw - 16 - pw;
            rr(g, px, wy + 5, pw, 11, 5, 0x60000000);
            rr(g, px + 4, wy + 8, 5, 5, 2, svcColour(hs));
            text(g, pl, px + 11, wy + 7, svcColour(hs));
            click(px, wy + 5, pw, 11, () -> go(STATUS));
        }
        Fit.text(g, font, str(d, "where"), sx + 16, wy + 18, sw - 32, TEXT);
        JsonArray deps = arr(d, "departures");
        String nx = onTrain ? str(d, "now") : deps.isEmpty() ? "No trains running" : "Next: " + depLine(deps.get(0).getAsJsonObject());
        Fit.text(g, font, nx, sx + 16, wy + 32, sw - 32, MUTED);
        String alert = str(d, "alert");
        if (!alert.isEmpty()) Fit.text(g, font, "♪ Alert: " + alert, sx + 16, wy + 44, sw - 32, WARN);
        click(sx + 8, wy, sw - 16, 58, () -> go(JOURNEYS));
        // app grid: 4 x 2
        int cols = 4, cell = (sw - 16) / cols, gy = wy + 72;
        for (int i = 0; i < APPS.length; i++) {
            int cx = sx + 8 + (i % cols) * cell + (cell - 30) / 2, cy = gy + (i / cols) * 50;
            boolean in = mx >= cx && my >= cy && mx < cx + 30 && my < cy + 30;
            int c = TINT[i];
            rr(g, cx, cy + (in ? -1 : 0), 30, 30, 9, in ? mixc(c, 0xFFFFFFFF, 0.15f) : c);
            big(g, GLYPH[i], cx + 15, cy + 8 + (in ? -1 : 0), 1.6f, 0xFFFFFFFF);
            String l = APPS[i];
            l = SHORT[i];
            float ls = Math.min(1f, (cell - 2) / (float) font.width(l));   // shrink a long name rather than cut it
            big(g, l, cx + 15, cy + 34, ls, TEXT);
            final int to = i + 1;
            click(cx - 4, cy - 2, 38, 44, () -> go(to));
            if (i == ALERTS - 1 && !alert.isEmpty()) { rr(g, cx + 24, cy - 3, 9, 9, 4, EXP); }
        }
        // dock
        int dy = bot - 40;
        rr(g, sx + 10, dy, sw - 20, 36, 12, 0x60FFFFFF & 0x50FFFFFF);
        int[] dock = {JOURNEYS, MAP, FIND, SETTINGS};
        int dc = (sw - 20) / dock.length;
        for (int i = 0; i < dock.length; i++) {
            int a = dock[i] - 1, cx = sx + 10 + i * dc + (dc - 26) / 2;
            rr(g, cx, dy + 5, 26, 26, 8, TINT[a]);
            big(g, GLYPH[a], cx + 13, dy + 12, 1.4f, 0xFFFFFFFF);
            final int to = dock[i];
            click(cx, dy + 5, 26, 26, () -> go(to));
        }
    }

    // ------------------------------------------------------------------ apps (each returns the y below its content)
    private int journeys(GuiGraphics g, int mx, int my, int x, int y, int w) {
        y = serviceNotice(g, x, y, w);
        boolean onTrain = d.has("onTrain") && d.get("onTrain").getAsBoolean();
        rr(g, x, y, w, 30, 8, CARD);
        text(g, onTrain ? "YOUR TRAIN" + (str(d, "now").isEmpty() ? "" : "  ·  " + str(d, "now").toUpperCase()) : "YOU ARE", x + 7, y + 5, onTrain ? ACCENT : DIM);
        Fit.text(g, font, str(d, "where"), x + 7, y + 17, w - 14, TEXT);
        y += 36;
        String[] tabs = {"Departures", "Plan trip"};
        int tw = (w - 4) / 2;
        for (int i = 0; i < 2; i++) {
            int tx = x + i * (tw + 4);
            boolean on = page == i;
            rr(g, tx, y, tw, 16, 8, on ? 0xFF0B3A66 : CARD);
            centre(g, tabs[i], tx + tw / 2, y + 4, on ? ACCENT : MUTED);
            final int pi = i;
            click(tx, y, tw, 16, () -> { page = pi; sel = -1; scroll[JOURNEYS] = 0; });
        }
        y += 22;
        if (page == 0) {
            String stn = str(d, "station");
            int ttw = font.width("▤ Timetable") + 12;
            Fit.text(g, font, "From " + stn, x, y, w - ttw - 6, MUTED);
            if (!stn.isEmpty()) {   // a printable / shareable timetable book for this station
                boolean tin = mx >= x + w - ttw && my >= y - 3 && mx < x + w && my < y + 11;
                rr(g, x + w - ttw, y - 3, ttw, 13, 6, tin ? 0xFF14507F : 0xFF0B3A66);
                centre(g, "▤ Timetable", x + w - ttw / 2, y, ACCENT);
                click(x + w - ttw, y - 3, ttw, 13, () -> send("maglev timetable " + stn));
            }
            y += 14;
            JsonArray deps = arr(d, "departures");
            if (deps.isEmpty()) return para(g, running() ? "No train is due here in the next few trips." : "No trains are running yet. An operator starts them with Start in the Maglev menu (N).", x, y, w, DIM);
            for (JsonElement e : deps) {
                JsonObject r = e.getAsJsonObject();
                boolean b = r.has("boarding") && r.get("boarding").getAsBoolean();
                long in = live(r, "in");
                rr(g, x, y, w, 28, 8, b ? 0xF0143A26 : CARD);
                pill(g, x + 5, y + 8, r.get("platform").getAsInt(), r.get("kind").getAsString());
                String due = b ? "leaves " + Math.max(0, in) / 60 + ":" + String.format("%02d", Math.max(0, in) % 60) : in < 20 ? "arriving" : "in " + clock(in);
                right(g, due, x + w - 6, y + 5, b ? OK : in < 45 ? WARN : TEXT);
                Fit.text(g, font, "to " + r.get("dest").getAsString(), x + 28, y + 5, w - 44 - font.width(due), TEXT);
                text(g, b ? "Boarding now on platform " + r.get("platform").getAsInt() : r.get("kind").getAsString() + " · platform " + r.get("platform").getAsInt(), x + 28, y + 16, b ? OK : DIM);
                y += 31;
            }
            return para(g, "Times count down live and get better after each trip.", x, y + 2, w, DIM);
        }
        Fit.text(g, font, "Where to?  Tap one to set a stop alert", x, y, w, MUTED);
        y += 12;
        JsonArray rs = arr(d, "routes");
        String alert = str(d, "alert");
        for (int i = 0; i < rs.size(); i++) {
            JsonObject r = rs.get(i).getAsJsonObject();
            boolean open = sel == i, has = r.has("platform");
            int h = has ? (open ? 48 : 32) : (open ? 34 : 20);
            boolean in = mx >= x && my >= y && mx < x + w && my < y + h;
            rr(g, x, y, w, h, 8, open || in ? CARD_HI : CARD);
            String to = r.get("to").getAsString();
            String t = has ? "arrive " + clock(live(r, "arrives")) : running() ? "-" : "no trains";
            Fit.text(g, font, "→ " + to, x + 6, y + 5, w - 18 - font.width(t), TEXT);
            right(g, t, x + w - 6, y + 5, has ? TEXT : DIM);
            final int idx = i;
            click(x, y, w, h, () -> sel = sel == idx ? -1 : idx);
            if (has) {   // always say how: which platform / train, when it leaves, how long
                long leaves = live(r, "leaves"), ride = live(r, "arrives") - leaves;
                pill(g, x + 6, y + 17, r.get("platform").getAsInt(), r.get("kind").getAsString());
                Fit.text(g, font, r.get("kind").getAsString() + " · leaves " + (leaves < 20 ? "now" : "in " + clock(leaves)) + " · " + Math.max(1, Math.round(ride / 60.0)) + " min ride",
                        x + 28, y + 19, w - 34, leaves < 60 ? WARN : MUTED);
                if (open) {
                    boolean set = alert.equals(to);
                    int bw = w - 12;
                    rr(g, x + 6, y + 32, bw, 13, 6, set ? 0xFF4A1C22 : 0xFF0B3A66);
                    centre(g, set ? "Cancel stop alert" : "♪ Wake me at " + to, x + 6 + bw / 2, y + 35, set ? EXP : ACCENT);
                    click(x + 6, y + 32, bw, 13, () -> send(set ? "maglev alert off" : "maglev alert " + to));
                }
            } else if (open) {
                text(g, running() ? "No train predicted yet - try again soon." : "No trains running yet.", x + 6, y + 21, DIM);
            }
            y += h + 4;
        }
        return y;
    }

    /** vertical line diagram like a rail app: stations top to bottom, trains as dots between them, you as a pin */
    private int liveMap(GuiGraphics g, int x, int y, int w) {
        JsonArray line = arr(d, "line");
        if (line.isEmpty()) { text(g, "No line yet.", x, y, DIM); return y + 10; }
        int step = 34, lx = x + 14;
        double u0 = line.get(0).getAsJsonObject().get("u").getAsDouble();
        double u1 = line.get(line.size() - 1).getAsJsonObject().get("u").getAsDouble();
        int y0 = y + 8, y1 = y0 + (line.size() - 1) * step;
        java.util.function.DoubleUnaryOperator py = u -> {   // piecewise between stations so spacing stays even
            for (int i = 0; i < line.size() - 1; i++) {
                double a = line.get(i).getAsJsonObject().get("u").getAsDouble(), b = line.get(i + 1).getAsJsonObject().get("u").getAsDouble();
                if (u <= b || i == line.size() - 2) return y0 + i * step + step * Math.max(0, Math.min(1, (u - a) / Math.max(1, b - a)));
            }
            return y0;
        };
        rr(g, lx - 2, y0, 4, y1 - y0, 2, 0xFF24364F);
        for (int i = 0; i < line.size(); i++) {
            JsonObject s = line.get(i).getAsJsonObject();
            int sy = y0 + i * step;
            rr(g, lx - 5, sy - 5, 11, 11, 5, 0xFFE6E8EE);
            rr(g, lx - 3, sy - 3, 7, 7, 3, 0xFF0B3A66);
            Fit.text(g, font, s.get("name").getAsString(), lx + 12, sy - 4, w - 40, TEXT);
        }
        long blink = System.currentTimeMillis() / 400 % 2;
        for (JsonElement e : arr(d, "pos")) {
            JsonObject t = e.getAsJsonObject();
            int ty = (int) py.applyAsDouble(t.get("u").getAsDouble());
            int p = t.get("platform").getAsInt();
            boolean ex = t.has("kind") ? t.get("kind").getAsString().equalsIgnoreCase("express") : p == 2;
            int col = ex ? EXP : t.get("v").getAsDouble() < 1 ? OK : ACCENT;
            int tx = x + w - 30 + (p - 1) * 9;
            rr(g, tx, ty - 4, 8, 8, 3, col);
            double dir = t.get("dir").getAsDouble();
            if (t.get("v").getAsDouble() >= 1 || blink == 0) text(g, dir > 0 ? "▾" : dir < 0 ? "▴" : "▪", tx + 1, ty - 4, 0xFF0B0C10);
            g.fill(lx + 3, ty, tx, ty + 1, 0x30FFFFFF);
        }
        if (d.has("onLine") && d.get("onLine").getAsBoolean()) {
            int my = (int) py.applyAsDouble(d.get("me").getAsDouble());
            rr(g, lx - 4, my - 4, 9, 9, 4, WARN);
        }
        y = y1 + 16;
        text(g, "■", x, y, ACCENT); text(g, "local", x + 9, y, MUTED);
        text(g, "■", x + 44, y, EXP); text(g, "express", x + 53, y, MUTED);
        text(g, "■", x + 100, y, WARN); text(g, "you", x + 109, y, MUTED);
        y += 12;
        return para(g, String.format("%.1f km · columns = platforms 1-3", (u1 - u0) / 1000), x, y, w, DIM);
    }

    private int trains(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonArray tl = arr(d, "trains");
        if (tl.isEmpty()) { text(g, "No trains running.", x, y, DIM); return y + 10; }
        for (int i = 0; i < tl.size(); i++) {
            JsonObject t = tl.get(i).getAsJsonObject();
            boolean open = sel == i;
            JsonArray sch = arr(t, "schedule");
            int h = open ? 34 + Math.min(6, sch.size()) * 10 : 34;
            rr(g, x, y, w, h, 8, open ? CARD_HI : CARD);
            pill(g, x + 5, y + 5, t.get("platform").getAsInt(), t.get("kind").getAsString());
            String title = t.has("label") ? t.get("label").getAsString() : "Train " + (i + 1);
            String kmh = t.get("kmh").getAsLong() + " km/h";
            Fit.text(g, font, title.replaceFirst("^P[0-9]+ ", ""), x + 28, y + 6, w - 40 - font.width(kmh), TEXT);   // the pill already says P1/P2/P3
            right(g, t.get("kmh").getAsLong() + " km/h", x + w - 6, y + 6, MUTED);
            Fit.text(g, font, t.get("state").getAsString(), x + 6, y + 21, w - 12, t.get("ok").getAsBoolean() ? MUTED : WARN);
            if (open) {
                int entry = t.get("entry").getAsInt();
                for (int q = 0; q < Math.min(6, sch.size()); q++) {
                    int idx = entry < 0 ? q : (entry + q) % sch.size();
                    text(g, (q == 0 ? "▶ " : "   ") + sch.get(idx).getAsString(), x + 10, y + 34 + q * 10, q == 0 ? ACCENT : MUTED);
                }
            }
            final int idx = i;
            click(x, y, w, h, () -> sel = sel == idx ? -1 : idx);
            y += h + 4;
        }
        return para(g, "Tap a train for its next stops.", x, y + 2, w, DIM);
    }

    /** compass to a station: arrow turns with you */
    private int find(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonArray line = d.has("places") ? arr(d, "places") : arr(d, "line");
        if (line.isEmpty() || minecraft == null || minecraft.player == null) { text(g, "No stations yet.", x, y, DIM); return y + 10; }
        var pl = minecraft.player;
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < line.size(); i++) {
            JsonObject s = line.get(i).getAsJsonObject();
            double dd = Math.hypot(s.get("x").getAsDouble() + 0.5 - pl.getX(), s.get("z").getAsDouble() + 0.5 - pl.getZ());
            if (dd < bd) { bd = dd; best = i; }
        }
        int ti = findTarget >= 0 && findTarget < line.size() ? findTarget : best;
        JsonObject s = line.get(ti).getAsJsonObject();
        double dx = s.get("x").getAsDouble() + 0.5 - pl.getX(), dz = s.get("z").getAsDouble() + 0.5 - pl.getZ();
        double dist = Math.hypot(dx, dz);
        float yawTo = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float rel = net.minecraft.util.Mth.wrapDegrees(yawTo - pl.getYRot());
        int cx = x + w / 2, cy = y + 56;
        rr(g, cx - 46, cy - 46, 92, 92, 46, 0xFF141822);
        rr(g, cx - 42, cy - 42, 84, 84, 42, 0xFF0B0E15);
        centre(g, "ahead", cx, cy - 40, DIM);
        g.pose().pushPose();
        g.pose().translate(cx, cy, 0);
        g.pose().mulPose(com.mojang.math.Axis.ZP.rotationDegrees(rel));
        int col = dist < 30 ? OK : ACCENT;
        g.fill(-2, -10, 2, 26, col);
        for (int i = 0; i < 12; i++) g.fill(-i, -32 + i * 2, i + 1, -30 + i * 2, col);   // arrow head
        g.pose().popPose();
        rr(g, cx - 3, cy - 3, 7, 7, 3, 0xFFE6E8EE);
        y += 110;
        centre(g, s.get("name").getAsString(), cx, y, TEXT);
        centre(g, dist < 30 ? "You're here!" : dist >= 1000 ? String.format("%.1f km", dist / 1000) : Math.round(dist) + " m", cx, y + 12, dist < 30 ? OK : MUTED);
        y += 30;
        text(g, "Pick a station:", x, y, MUTED);
        y += 12;
        for (int i = 0; i < line.size(); i++) {
            JsonObject e = line.get(i).getAsJsonObject();
            boolean on = i == ti;
            rr(g, x, y, w, 16, 7, on ? 0xFF0B3A66 : CARD);
            Fit.text(g, font, (i == best ? "• " : "") + e.get("name").getAsString(), x + 6, y + 4, w - 12, on ? ACCENT : TEXT);
            final int idx = i;
            click(x, y, w, 16, () -> findTarget = idx);
            y += 19;
        }
        return y;
    }

    private int alerts(GuiGraphics g, int mx, int my, int x, int y, int w) {
        String alert = str(d, "alert");
        rr(g, x, y, w, 40, 8, CARD);
        text(g, "STOP ALERT", x + 7, y + 6, DIM);
        Fit.text(g, font, alert.isEmpty() ? "Off" : "Waking you at " + alert, x + 7, y + 18, w - 14, alert.isEmpty() ? MUTED : WARN);
        if (!alert.isEmpty()) {
            rr(g, x + w - 40, y + 24, 34, 12, 6, 0xFF4A1C22);
            centre(g, "Off", x + w - 23, y + 26, EXP);
            click(x + w - 40, y + 24, 34, 12, () -> send("maglev alert off"));
        }
        y += 46;
        y = para(g, "Ride without watching: pick your stop and the phone warns you one stop before and when you arrive.", x, y, w, MUTED) + 6;
        for (JsonElement e : d.has("places") ? arr(d, "places") : arr(d, "line")) {
            String n = e.getAsJsonObject().get("name").getAsString();
            boolean on = n.equals(alert);
            rr(g, x, y, w, 18, 8, on ? 0xFF3A2A0B : CARD);
            Fit.text(g, font, (on ? "♪ " : "") + n, x + 7, y + 5, w - 14, on ? WARN : TEXT);
            click(x, y, w, 18, () -> send(on ? "maglev alert off" : "maglev alert " + n));
            y += 21;
        }
        return y;
    }

    private int stats(GuiGraphics g, int x, int y, int w) {
        JsonObject s = d.has("stats") ? d.getAsJsonObject("stats") : new JsonObject();
        if (!s.has("distance")) { text(g, "No rides yet.", x, y, DIM); return y + 10; }
        String[][] tiles = {
            {"Distance", String.format("%.1f km", s.get("distance").getAsDouble() / 1000)},
            {"Top speed", Math.round(s.get("top").getAsDouble() * 3.6) + " km/h"},
            {"Rides", String.valueOf(s.get("rides").getAsInt())},
            {"Stations", s.get("visited").getAsInt() + "/" + s.get("stations").getAsInt()},
        };
        int tw = (w - 4) / 2;
        for (int i = 0; i < 4; i++) {
            int tx = x + (i % 2) * (tw + 4), ty = y + (i / 2) * 40;
            rr(g, tx, ty, tw, 36, 8, CARD);
            text(g, tiles[i][0], tx + 7, ty + 6, DIM);
            Fit.text(g, font, tiles[i][1], tx + 7, ty + 20, tw - 14, TEXT);
        }
        y += 84;
        text(g, "Achievements", x, y, MUTED);
        y += 12;
        for (JsonElement e : arr(s, "achievements")) {
            JsonObject a = e.getAsJsonObject();
            boolean got = a.get("got").getAsBoolean();
            rr(g, x, y, w, 26, 8, got ? 0xFF16261C : CARD);
            text(g, got ? "★" : "☆", x + 6, y + 9, got ? WARN : DIM);
            Fit.text(g, font, a.get("title").getAsString(), x + 18, y + 4, w - 24, got ? TEXT : MUTED);
            Fit.text(g, font, a.get("desc").getAsString(), x + 18, y + 14, w - 24, DIM);
            y += 29;
        }
        return y;
    }

    private int weather(GuiGraphics g, int x, int y, int w) {
        var lvl = minecraft != null ? minecraft.level : null;
        if (lvl == null) return y;
        boolean thunder = lvl.isThundering(), rain = lvl.isRaining();
        long dt = lvl.getDayTime() % 24000;
        boolean night = dt >= 13000 && dt < 23000;
        String icon = thunder ? "⚡" : rain ? "☂" : night ? "☾" : "☀";
        String cond = thunder ? "Thunderstorm" : rain ? "Rain" : night ? "Clear night" : "Sunny";
        rr(g, x, y, w, 96, 10, CARD);
        big(g, icon, x + w / 2, y + 10, 3f, thunder ? WARN : rain ? ACCENT : night ? 0xFFCFD6FF : WARN);
        centre(g, cond, x + w / 2, y + 46, TEXT);
        big(g, time(), x + w / 2, y + 60, 2f, TEXT);
        centre(g, "Day " + day(), x + w / 2, y + 82, MUTED);
        y += 102;
        String[] moons = {"Full moon", "Waning gibbous", "Last quarter", "Waning crescent", "New moon", "Waxing crescent", "First quarter", "Waxing gibbous"};
        int phase = (int) ((lvl.getDayTime() / 24000) % 8);
        long toDawn = night ? (23000 - dt + 24000) % 24000 : 0, toDusk = !night ? (13000 - dt + 24000) % 24000 : 0;
        String[][] rows = {
            {"Moon", moons[phase]},
            {night ? "Sunrise in" : "Sunset in", (night ? toDawn : toDusk) / 1000 * 50 / 60 + " min"},
            {"Mobs out", night || thunder ? "Yes - stay on the train" : "No"},
            {"Line", rain || thunder ? "Running normally (indoor platforms)" : "Running normally"},
        };
        for (String[] r : rows) {
            rr(g, x, y, w, 18, 7, CARD);
            text(g, r[0], x + 7, y + 5, MUTED);
            Fit.text(g, font, r[1], x + 64, y + 5, w - 70, TEXT);
            y += 21;
        }
        return y;
    }

    private int settings(GuiGraphics g, int mx, int my, int x, int y, int w) {
        text(g, "Wallpaper", x, y, MUTED);
        y += 12;
        for (int i = 0; i < WALLS.length; i++) {
            int tx = x + i * 30;
            rr(g, tx, y, 26, 40, 6, i == wall ? ACCENT : 0xFF2A2E36);
            for (int q = 0; q < 36; q += 2) g.fill(tx + 2, y + 2 + q, tx + 24, y + 4 + q, mixc(WALLS[i][0], WALLS[i][1], q / 36f));
            final int idx = i;
            click(tx, y, 26, 40, () -> { wall = idx; saveSettings(); });
        }
        y += 50;
        y = toggle(g, x, y, w, "24-hour clock", clock24, () -> { clock24 = !clock24; saveSettings(); });
        y = toggle(g, x, y, w, "Sounds & alerts chime", clicks, () -> { clicks = !clicks; saveSettings(); });
        y += 6;
        rr(g, x, y, w, 52, 8, CARD);
        text(g, "About", x + 7, y + 6, DIM);
        text(g, "Maglev Phone", x + 7, y + 18, TEXT);
        text(g, "Maglev Rail v" + MaglevUpdater.installed(), x + 7, y + 30, MUTED);
        text(g, "Network: Maglev 5G", x + 7, y + 40, DIM);
        return y + 56;
    }

    private int toggle(GuiGraphics g, int x, int y, int w, String name, boolean on, Runnable r) {
        rr(g, x, y, w, 20, 8, CARD);
        text(g, name, x + 7, y + 6, TEXT);
        rr(g, x + w - 30, y + 4, 24, 12, 6, on ? OK : 0xFF2A2E38);
        rr(g, x + w - 28 + (on ? 12 : 0), y + 6, 8, 8, 4, 0xFFEFF1F5);
        click(x, y, w, 20, r);
        return y + 24;
    }

    // ------------------------------------------------------------------ input
    @Override
    public boolean mouseClicked(double rmx, double rmy, int button) {
        double mx = (rmx - width / 2.0) / k + width / 2.0, my = (rmy - height / 2.0 - slide) / k + height / 2.0;
        if (button == 1) { if (app > HOME) go(HOME); return true; }   // right-click = back
        for (int i = hits.size() - 1; i >= 0; i--) {   // last drawn = on top (banner, home bar)
            int[] h = hits.get(i);
            if (mx >= h[0] && my >= h[1] && mx < h[0] + h[2] && my < h[1] + h[3]) {
                if (clicks) Minecraft.getInstance().getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance
                        .forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 1.4f, 0.4f));
                acts.get(i).run();
                return true;
            }
        }
        return super.mouseClicked(rmx, rmy, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (app > HOME) scroll[app] = Math.max(0, scroll[app] - (int) Math.round(sy * 20));
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE && app > HOME) { go(HOME); return true; }   // Esc = back, then close
        return super.keyPressed(key, scan, mods);
    }
}
