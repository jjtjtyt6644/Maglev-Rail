package dev.maglevfix.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The Maglev window: sidebar with Line / Train / Stations / Settings, styled like Magma Client's menu.
 * Every button just runs a /maglev command (so the server checks permissions), then asks for fresh data.
 */
public class MaglevScreen extends Screen {
    private static final int W = 380, H = 236, SIDE = 100;
    private static final int WIN = 0xF20E1015, SIDEBG = 0xFF0B0C10, CARD = 0xFF14161C, CARD_HI = 0xFF1C1F27,
            BORDER = 0x22FFFFFF, TEXT = 0xFFE6E8EE, MUTED = 0xFF8B92A1, DIM = 0xFF5C6373,
            ACCENT = 0xFF3FA9FF, RED = 0xFFFF4D5A, OK = 0xFF4CD787;
    private static final String[] TABS = {"Line", "Train", "Stations", "Settings", "Guide", "Updates"};
    private static final String[] ICONS = {"◆", "▶", "⌂", "⚙", "?", "↻"};
    private static int tab = 0;

    private JsonObject data;
    private final List<Hit> hits = new ArrayList<>();
    private final List<EditBox> nameBoxes = new ArrayList<>();
    private int scroll = 0, wx, wy;
    private String toast = "";
    private long toastUntil;

    private record Hit(int x, int y, int w, int h, Runnable action) {
        boolean in(double mx, double my) { return mx >= x && my >= y && mx < x + w && my < y + h; }
    }

    public MaglevScreen(String json) {
        super(Component.literal("Maglev"));
        MaglevUpdater.checkAsync(false);
        this.data = JsonParser.parseString(json).getAsJsonObject();
    }

    public void update(String json) {
        this.data = JsonParser.parseString(json).getAsJsonObject();
        rebuild();
    }

    @Override
    protected void init() { rebuild(); }

    @Override
    public boolean isPauseScreen() { return false; }

    /** No vanilla blur: super.render() runs it AFTER our window is drawn, which blurred the whole UI. We dim the world ourselves. */
    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {}

    // ------------------------------------------------------------------ helpers
    private void cmd(String c, String msg) {
        if (minecraft == null || minecraft.player == null) return;
        minecraft.player.connection.sendCommand(c);
        minecraft.player.connection.sendCommand("maglev menu");
        if (msg != null) { toast = msg; toastUntil = System.currentTimeMillis() + 2500; }
    }

    private JsonObject obj(String k) { return data.has(k) ? data.getAsJsonObject(k) : new JsonObject(); }
    private JsonArray arr(String k) { return data.has(k) ? data.getAsJsonArray(k) : new JsonArray(); }
    private double num(JsonObject o, String k) { return o.has(k) ? o.get(k).getAsDouble() : 0; }

    private static void round(GuiGraphics g, int x, int y, int w, int h, int c) {   // cheap rounded rect
        g.fill(x + 2, y, x + w - 2, y + h, c);
        g.fill(x, y + 2, x + 2, y + h - 2, c);
        g.fill(x + w - 2, y + 2, x + w, y + h - 2, c);
        g.fill(x + 1, y + 1, x + 2, y + 2, c); g.fill(x + w - 2, y + 1, x + w - 1, y + 2, c);
        g.fill(x + 1, y + h - 2, x + 2, y + h - 1, c); g.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, c);
    }

    private void button(GuiGraphics g, int mx, int my, int x, int y, int w, int h, String label, int accent, Runnable r) {
        boolean hv = mx >= x && my >= y && mx < x + w && my < y + h;
        round(g, x, y, w, h, hv ? CARD_HI : CARD);
        g.fill(x + 2, y + h - 1, x + w - 2, y + h, hv ? accent : BORDER);
        g.drawString(font, label, x + (w - font.width(label)) / 2, y + (h - 8) / 2, hv ? accent : TEXT, false);
        hits.add(new Hit(x, y, w, h, r));
    }

    private void label(GuiGraphics g, String s, int x, int y, int c) { g.drawString(font, s, x, y, c, false); }

    private void section(GuiGraphics g, String s, int x, int y) { label(g, s.toUpperCase(), x, y, DIM); }

    // ------------------------------------------------------------------ layout
    private void rebuild() {
        clearWidgets();
        nameBoxes.clear();
        wx = (width - W) / 2; wy = (height - H) / 2;
        if (tab == 2) {   // station name boxes
            JsonArray st = arr("stations");
            int x = wx + SIDE + 14, y = wy + 40;
            for (int i = scroll; i < Math.min(st.size(), scroll + 6); i++) {
                JsonObject s = st.get(i).getAsJsonObject();
                EditBox box = new EditBox(font, x + 18, y + (i - scroll) * 30 + 4, 140, 16, Component.literal("name"));
                box.setMaxLength(32);
                box.setValue(s.get("name").getAsString());
                addRenderableWidget(box);
                nameBoxes.add(box);
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        hits.clear();
        g.fill(0, 0, width, height, 0x8C06070A);
        // window + sidebar
        round(g, wx - 1, wy - 1, W + 2, H + 2, 0x30000000);
        round(g, wx, wy, W, H, WIN);
        round(g, wx, wy, SIDE, H, SIDEBG);
        g.fill(wx + SIDE, wy, wx + SIDE + 1, wy + H, BORDER);
        label(g, "MAGLEV", wx + 14, wy + 12, ACCENT);
        label(g, "RAIL", wx + 14 + font.width("MAGLEV "), wy + 12, MUTED);
        for (int i = 0; i < TABS.length; i++) {
            int ty = wy + 36 + i * 22;
            boolean sel = tab == i, hv = mx >= wx + 6 && mx < wx + SIDE - 6 && my >= ty && my < ty + 18;
            if (sel || hv) round(g, wx + 6, ty, SIDE - 12, 18, sel ? 0x22FFFFFF : 0x10FFFFFF);
            if (sel) g.fill(wx + 6, ty + 4, wx + 8, ty + 14, ACCENT);
            label(g, ICONS[i], wx + 14, ty + 5, sel ? ACCENT : DIM);
            label(g, TABS[i], wx + 27, ty + 5, sel ? TEXT : MUTED);
            final int idx = i;
            hits.add(new Hit(wx + 6, ty, SIDE - 12, 18, () -> { tab = idx; scroll = 0; rebuild(); }));
        }
        label(g, "v" + MaglevUpdater.installed(), wx + 14, wy + H - 38, DIM);
        if (MaglevUpdater.state() == MaglevUpdater.State.AVAILABLE) label(g, "Update!", wx + 14 + font.width("v" + MaglevUpdater.installed()) + 6, wy + H - 38, OK);
        label(g, "N to open", wx + 14, wy + H - 26, DIM);
        label(g, "Esc to close", wx + 14, wy + H - 14, DIM);

        int cx = wx + SIDE + 14, cy = wy + 12, cw = W - SIDE - 28;
        label(g, TABS[tab], cx, cy, TEXT);
        switch (tab) {
            case 0 -> drawLine(g, mx, my, cx, cy + 20, cw);
            case 1 -> drawTrain(g, mx, my, cx, cy + 20, cw);
            case 2 -> drawStations(g, mx, my, cx, cy + 20, cw);
            case 3 -> drawSettings(g, mx, my, cx, cy + 20, cw);
            case 4 -> drawGuide(g, cx, cy + 20, cw);
            default -> drawUpdates(g, mx, my, cx, cy + 20, cw);
        }
        if (System.currentTimeMillis() < toastUntil) {
            int tw = font.width(toast) + 16;
            round(g, wx + W - tw - 10, wy + H - 22, tw, 14, CARD_HI);
            label(g, toast, wx + W - tw - 2, wy + H - 19, OK);
        }
        super.render(g, mx, my, pt);
    }

    private void drawLine(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonObject l = obj("line");
        boolean has = l.has("has") && l.get("has").getAsBoolean();
        int built = (int) num(l, "built"), left = (int) num(l, "left");
        round(g, x, y, w, 44, CARD);
        section(g, "Line", x + 8, y + 6);
        String status = !has ? "No line yet" : l.get("preparing").getAsBoolean() ? "Loading terrain for the station..."
                : left > 0 ? "Building... " + built + " blocks laid" : "Finished - " + built + " blocks (" + String.format("%.1f", built / 1000.0) + " km)";
        label(g, status, x + 8, y + 18, left > 0 ? ACCENT : TEXT);
        if (has) {   // progress bar
            float p = left > 0 ? built / (float) (built + left) : 1f;
            round(g, x + 8, y + 32, w - 16, 5, 0xFF2A2E38);
            if (p > 0) round(g, x + 8, y + 32, Math.max(4, (int) ((w - 16) * p)), 5, left > 0 ? ACCENT : OK);
        }
        int by = y + 54, bw = (w - 6) / 2;
        button(g, mx, my, x, by, bw, 20, "Build here", ACCENT, () -> cmd("maglev build", "Building..."));
        button(g, mx, my, x + bw + 6, by, bw, 20, "Extend +4 km", ACCENT, () -> cmd("maglev more", "Extending..."));
        button(g, mx, my, x, by + 26, bw, 20, left > 0 ? "Pause builder" : "Builder idle", RED, () -> cmd("maglev stop", "Paused"));
        button(g, mx, my, x + bw + 6, by + 26, bw, 20, "Repair line", ACCENT, () -> cmd("maglev check", "Checking line..."));
        label(g, "Build here: station + 4-car maglev where you stand,", x, by + 58, DIM);
        label(g, "then 8 km of line EAST on your south side.", x, by + 69, DIM);
        label(g, "Repair: stand next to the track first.", x, by + 84, DIM);
    }

    private void drawTrain(GuiGraphics g, int mx, int my, int x, int y, int w) {
        int bw = (w - 6) / 2;
        button(g, mx, my, x, y, bw, 22, "▶ Start / update autopilot", OK, () -> cmd("maglev start", "Starting..."));
        button(g, mx, my, x + bw + 6, y, bw, 22, "Get Autopilot item", ACCENT, () -> cmd("maglev autopilot", "Check your inventory"));
        int cy = y + 32;
        round(g, x, cy, w, 104, CARD);
        section(g, "Trains", x + 8, cy + 6);
        JsonArray tr = arr("trains");
        if (tr.isEmpty()) label(g, "No trains yet - press Start after building.", x + 8, cy + 20, MUTED);
        int i = 0;
        for (JsonElement e : tr) {
            if (i >= 7) break;
            String s = e.getAsString();
            label(g, font.plainSubstrByWidth(s, w - 16), x + 8, cy + 20 + i * 11, s.contains("NO CONDUCTOR") ? RED : TEXT);
            i++;
        }
        label(g, "Start assembles the train at Maglev West, or updates", x, cy + 112, DIM);
        label(g, "the autopilot on trains already running. Sit in a seat!", x, cy + 123, DIM);
        button(g, mx, my, x + w - 60, cy + 4, 56, 12, "refresh", ACCENT, () -> cmd("maglev menu", null));
    }

    private void drawStations(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonArray st = arr("stations");
        if (st.isEmpty()) { label(g, "No stations yet - build a line first.", x, y + 4, MUTED); return; }
        for (int i = scroll; i < Math.min(st.size(), scroll + 6); i++) {
            JsonObject s = st.get(i).getAsJsonObject();
            int ry = y + (i - scroll) * 30;
            round(g, x, ry, w, 26, CARD);
            label(g, String.valueOf(s.get("i").getAsInt()), x + 7, ry + 9, ACCENT);
            final int idx = s.get("i").getAsInt();
            final int boxIdx = i - scroll;
            button(g, mx, my, x + w - 92, ry + 4, 42, 18, "Rename", ACCENT, () -> {
                if (boxIdx < nameBoxes.size()) {
                    String n = nameBoxes.get(boxIdx).getValue().trim();
                    if (!n.isEmpty()) cmd("maglev rename " + idx + " " + n, "Renamed");
                }
            });
            String tp = "tp @s " + s.get("x").getAsInt() + " " + (s.get("y").getAsInt() + 1) + " " + s.get("z").getAsInt();
            button(g, mx, my, x + w - 46, ry + 4, 40, 18, "TP", ACCENT, () -> { cmd(tp, null); onClose(); });
        }
        if (st.size() > 6) label(g, "Scroll for more (" + st.size() + " stations)", x, y + 182, DIM);
        else label(g, "Trains on autopilot pick up new names by themselves.", x, y + 182, DIM);
    }

    private void drawSettings(GuiGraphics g, int mx, int my, int x, int y, int w) {
        JsonObject s = obj("settings");
        row(g, mx, my, x, y, w, "Top speed", fmt(num(s, "top")) + " b/s  (" + Math.round(num(s, "top") * 3.6) + " km/h)",
                "maglev speed ", num(s, "top"), new double[]{60, 100, 150, 200}, 10, 1000, 10);
        row(g, mx, my, x, y + 38, w, "Manual driving", fmt(num(s, "manual")) + " b/s",
                "maglev manualspeed ", num(s, "manual"), new double[]{20, 40, 60}, 5, 1000, 5);
        row(g, mx, my, x, y + 76, w, "Acceleration", fmt(num(s, "accel")) + " b/s²",
                "maglev accel ", num(s, "accel"), new double[]{3, 10, 25}, 1, 200, 1);
        row(g, mx, my, x, y + 114, w, "Stop time", fmt(num(s, "wait")) + " s at each station",
                "maglev wait ", num(s, "wait"), new double[]{10, 20, 30, 60}, 3, 600, 5);
        boolean boost = s.has("boost") && s.get("boost").getAsBoolean();
        round(g, x, y + 152, w, 26, CARD);
        label(g, "Speed boost for Create trains", x + 8, y + 161, TEXT);
        button(g, mx, my, x + w - 48, y + 156, 42, 18, boost ? "ON" : "OFF", boost ? OK : RED,
                () -> cmd("maglev boost " + !boost, boost ? "Boost off" : "Boost on"));
        label(g, "Running trains pick up the new stop time by themselves.", x, y + 184, DIM);
    }

    private void row(GuiGraphics g, int mx, int my, int x, int y, int w, String name, String value, String command,
                     double cur, double[] presets, double min, double max, double step) {
        round(g, x, y, w, 32, CARD);
        label(g, name, x + 8, y + 5, MUTED);
        label(g, value, x + 8, y + 18, TEXT);
        int bx = x + w - 6;
        for (int i = presets.length - 1; i >= 0; i--) {
            String l = fmt(presets[i]);
            int bw = font.width(l) + 10;
            bx -= bw + 3;
            double v = presets[i];
            button(g, mx, my, bx, y + 7, bw, 18, l, ACCENT, () -> cmd(command + fmt(v), name + " set"));
        }
        bx -= 22;
        button(g, mx, my, bx, y + 7, 18, 18, "+", ACCENT, () -> cmd(command + fmt(Math.min(max, cur + step)), null));
        bx -= 21;
        button(g, mx, my, bx, y + 7, 18, 18, "-", ACCENT, () -> cmd(command + fmt(Math.max(min, cur - step)), null));
    }

    private static final String[][] GUIDE = {
        {"1. Build", "Stand on open ground (higher = better view). Line tab -> Build here. The line goes EAST, south of you."},
        {"2. Wait", "Station + train appear, then the guideway builds itself (8 km, ~2 min). A new station every 2 km."},
        {"3. Start", "Train tab -> Start. The train assembles and drives itself between all stations, back and forth."},
        {"4. Ride", "Walk in through a door and SIT in a seat. Standing at 360 km/h = the train leaves you behind."},
        {"5. Drive", "Right-click the MIDDLE controls in a cab, W/S to drive. The autopilot pauses while you drive."},
        {"6. Tune", "Settings: speed, acceleration, stop time. Stations: rename + teleport. Line: repair gaps."},
        {"Doors", "Create train doors open by themselves while the train waits at a station."},
        {"Servers", "The server and every player need this mod + Create + Alex's Caves. Buttons need op."},
    };

    private void drawGuide(GuiGraphics g, int x, int y, int w) {
        int ty = y;
        for (String[] e : GUIDE) {
            label(g, e[0], x, ty, ACCENT);
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(e[1]), w - 52);
            for (int i = 0; i < lines.size(); i++) g.drawString(font, lines.get(i), x + 50, ty + i * 9, i == 0 ? TEXT : MUTED, false);
            ty += Math.max(1, lines.size()) * 9 + 3;
        }
    }

    private void drawUpdates(GuiGraphics g, int mx, int my, int x, int y, int w) {
        round(g, x, y, w, 58, CARD);
        section(g, "Version", x + 8, y + 6);
        label(g, "Installed: v" + MaglevUpdater.installed(), x + 8, y + 18, TEXT);
        String lat = MaglevUpdater.latest().isEmpty() ? "-" : "v" + MaglevUpdater.latest();
        label(g, "Latest on GitHub: " + lat, x + 8, y + 30, TEXT);
        MaglevUpdater.State st = MaglevUpdater.state();
        int c = st == MaglevUpdater.State.UP_TO_DATE || st == MaglevUpdater.State.READY ? OK
                : st == MaglevUpdater.State.ERROR ? RED : st == MaglevUpdater.State.AVAILABLE ? ACCENT : MUTED;
        label(g, MaglevUpdater.message(), x + 8, y + 42, c);
        if (st == MaglevUpdater.State.DOWNLOADING) {
            round(g, x + w - 108, y + 44, 100, 5, 0xFF2A2E38);
            round(g, x + w - 108, y + 44, Math.max(4, (int) (100 * MaglevUpdater.progress())), 5, ACCENT);
        }
        int by = y + 66, bw = (w - 6) / 2;
        button(g, mx, my, x, by, bw, 20, "Check now", ACCENT, () -> MaglevUpdater.checkAsync(true));
        if (st == MaglevUpdater.State.AVAILABLE)
            button(g, mx, my, x + bw + 6, by, bw, 20, "Download & install", OK, MaglevUpdater::downloadAsync);
        else
            button(g, mx, my, x + bw + 6, by, bw, 20, "Open releases page", ACCENT,
                    () -> net.minecraft.Util.getPlatform().openUri("https://github.com/" + MaglevUpdater.REPO + "/releases"));
        if (!MaglevUpdater.notes().isEmpty()) {
            label(g, "What's new:", x, by + 30, DIM);
            List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(MaglevUpdater.notes()), w);
            for (int i = 0; i < Math.min(5, lines.size()); i++) g.drawString(font, lines.get(i), x, by + 42 + i * 10, MUTED, false);
        }
        label(g, "Updates install when you close Minecraft. Servers: update the jar there too.", x, y + 182, DIM);
    }

    private static String fmt(double v) { return v == Math.floor(v) ? String.valueOf((long) v) : String.format("%.1f", v); }

    // ------------------------------------------------------------------ input
    @Override
    public boolean mouseClicked(double mx, double my, int button) {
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
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (tab == 2) {
            int n = arr("stations").size();
            int ns = Math.max(0, Math.min(Math.max(0, n - 6), scroll - (int) Math.signum(sy)));
            if (ns != scroll) { scroll = ns; rebuild(); }
            return true;
        }
        return super.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (MaglevClient.OPEN.matches(key, scan) && nameBoxes.stream().noneMatch(EditBox::isFocused)) { onClose(); return true; }
        return super.keyPressed(key, scan, mods);
    }
}
