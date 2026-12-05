package dev.maglevfix;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * A station timetable (3.9): a written book with the next departures from every platform in Minecraft time, service
 * hours, rush hours and how often trains come - and a chat link that copies the same text to paste and share.
 */
public final class Timetable {
    private Timetable() {}

    private static final int ROWS_PER_PAGE = 11, MAX_ROWS = 22;

    /** "14:05" for a moment 'sec' real seconds from now (Minecraft clock: 06:00 = tick 0, 20 ticks a second) */
    static String gameClock(long dayTicks, double sec) {
        long t = Math.floorMod(dayTicks + Math.round(sec * 20), 24000L);
        int h = (int) ((t / 1000 + 6) % 24), m = (int) (t % 1000 * 60 / 1000);
        return String.format("%02d:%02d", h, m);
    }

    /** one departure: when (seconds from now), towards which end */
    record Dep(double at, String towards) {}

    /** the next departures from 'station' on platform 'track', soonest first (none during the night break) */
    static List<Dep> departures(MinecraftServer s, BuilderJob j, int track, String station) throws Throwable {
        List<Dep> out = new ArrayList<>();
        BuilderJob.Station here = j.stationOn(track, station);
        if (here == null || j.isOff(track)) return out;
        List<BuilderJob.Station> line = j.mains(track);
        Map<Integer, List<List<Announcer.Stop>>> fut = Announcer.futureStops(s);
        long day = s.overworld().getDayTime() % 24000L;
        boolean nightOn = MaglevConfig.NIGHT.get();
        int wait = MaglevConfig.STATION_WAIT.get();
        for (List<Announcer.Stop> train : fut.getOrDefault(track, List.of())) {
            for (int i = 0; i + 1 < train.size(); i++) {
                Announcer.Stop st = train.get(i);
                if (!st.createName().equals(here.createName())) continue;
                double leaves = st.boarding() ? st.at() : st.at() + wait;
                if (nightOn && j.isNightTime(Math.floorMod(day + Math.round(leaves * 20), 24000L))) continue;
                String next = train.get(i + 1).createName();
                int nu = line.stream().filter(x -> x.createName().equals(next)).findFirst().map(j::su).orElse(j.su(here));
                out.add(new Dep(leaves, nu >= j.su(here) ? line.get(line.size() - 1).name : line.get(0).name));
            }
        }
        out.sort((a, b) -> Double.compare(a.at(), b.at()));
        return out;
    }

    /** average seconds between departures (all directions), or -1 */
    static double headway(List<Dep> deps) {
        if (deps.size() < 2) return -1;
        return (deps.get(deps.size() - 1).at() - deps.get(0).at()) / (deps.size() - 1);
    }

    /** "every 3 h 20 min" in Minecraft time (1 real second = 1.2 Minecraft minutes) */
    static String every(double sec) {
        int min = (int) Math.round(sec * 1.2);
        return min >= 60 ? (min / 60) + " h" + (min % 60 >= 5 ? " " + min % 60 + " min" : "") : Math.max(1, min) + " min";
    }

    public static int give(CommandSourceStack src, String wanted) {
        if (!(src.getEntity() instanceof ServerPlayer p)) { src.sendFailure(Component.literal("Players only.")); return 0; }
        MinecraftServer s = src.getServer();
        BuilderJob j = BuilderJob.of(s);
        if (j.mains(0).isEmpty()) { src.sendFailure(Component.literal("No maglev line yet.")); return 0; }
        String station = null;
        if (wanted != null && !wanted.isBlank()) {
            for (BuilderJob.Station st : j.stations) if (!st.twin && st.name.equalsIgnoreCase(wanted.trim())) { station = st.name; break; }
            if (station == null) { src.sendFailure(Component.literal("No station called " + wanted.trim() + ".")); return 0; }
        } else {   // the nearest station
            double best = Double.MAX_VALUE;
            for (BuilderJob.Station st : j.stations) {
                if (st.twin) continue;
                double d = p.distanceToSqr(st.x, st.y, st.z);
                if (d < best) { best = d; station = st.name; }
            }
        }
        List<List<String>> pages = new ArrayList<>();   // plain text, one list per page
        StringBuilder copy = new StringBuilder();
        long day = s.overworld().getDayTime() % 24000L;
        // page 1: the station, service hours, platforms
        List<String> first = new ArrayList<>();
        first.add("MAGLEV RAIL");
        first.add(station);
        first.add("Timetable from " + gameClock(day, 0));
        first.add("");
        first.add(MaglevConfig.NIGHT.get() ? "Service " + BuilderJob.hh(j.openHour) + "-" + BuilderJob.hh(j.closeHour) : "Service all day");
        if (j.rushOn) first.add("Rush " + BuilderJob.hh(j.rushAm) + "-" + BuilderJob.hh(j.rushAm + j.rushLen) + ", " + BuilderJob.hh(j.rushPm) + "-" + BuilderJob.hh(j.rushPm + j.rushLen));
        first.add("");
        List<int[]> plats = new ArrayList<>();
        List<List<Dep>> depsOf = new ArrayList<>();
        try {
            for (int k = 0; k < j.trackCount(); k++) {
                if (j.stationOn(k, station) == null) continue;
                List<Dep> d = departures(s, j, k, station);
                plats.add(new int[]{k});
                depsOf.add(d);
                double hw = headway(d);
                first.add("P" + (k + 1) + " " + j.kind(k) + (j.isOff(k) ? " - no service" : hw > 0 ? " - every " + every(hw) : ""));
            }
        } catch (Throwable e) {
            src.sendFailure(Component.literal("Couldn't read the trains: " + e.getClass().getSimpleName()));
            return 0;
        }
        first.add("");
        first.add("Minecraft time");
        pages.add(first);
        // a page (or two) per platform
        for (int i = 0; i < plats.size(); i++) {
            int k = plats.get(i)[0];
            List<Dep> d = depsOf.get(i);
            List<String> page = new ArrayList<>();
            page.add("Platform " + (k + 1) + " " + j.kind(k));
            page.add("");
            if (d.isEmpty()) page.add(j.isOff(k) ? "No service" : "No trains running - press Start in the Maglev menu");
            for (int r = 0; r < Math.min(MAX_ROWS, d.size()); r++) {
                if (page.size() >= ROWS_PER_PAGE + 2) { pages.add(page); page = new ArrayList<>(); page.add("Platform " + (k + 1) + " (more)"); page.add(""); }
                page.add(gameClock(day, d.get(r).at()) + " " + d.get(r).towards());
            }
            pages.add(page);
        }
        for (List<String> pg : pages) { for (String l : pg) copy.append(l).append('\n'); copy.append('\n'); }
        // the book
        List<Filterable<Component>> bookPages = new ArrayList<>();
        for (List<String> pg : pages) {
            MutableComponent c = Component.empty();
            for (int i = 0; i < pg.size(); i++) {
                String l = pg.get(i);
                boolean head = i == 0 || (pg == pages.get(0) && i == 1);
                c.append(Component.literal(l + (i + 1 < pg.size() ? "\n" : "")).withStyle(head ? Style.EMPTY.withBold(true).withColor(ChatFormatting.DARK_BLUE) : Style.EMPTY));
            }
            bookPages.add(Filterable.passThrough(c));
        }
        String title = ("Timetable " + station);
        if (title.length() > 32) title = title.substring(0, 32);
        ItemStack book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(title), "Maglev Rail", 0, bookPages, true));
        if (!p.getInventory().add(book)) p.drop(book, false);
        String text = copy.toString().trim();
        String name = station;
        src.sendSuccess(() -> Component.literal("📖 Timetable for ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(name).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
                .append(Component.literal(" is in your inventory  ").withStyle(ChatFormatting.AQUA))
                .append(Component.literal("[Copy text]").withStyle(Style.EMPTY.withColor(ChatFormatting.YELLOW)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, text))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Copy the timetable to paste it anywhere"))))), false);
        return 1;
    }
}
