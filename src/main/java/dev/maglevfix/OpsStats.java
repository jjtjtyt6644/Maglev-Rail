package dev.maglevfix;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * The network dashboard (3.9): passengers boarding and arriving per station, and how punctual each platform's train
 * is (actual arrival against the time the boards showed when it left the stop before). Saved with the world.
 */
public final class OpsStats extends SavedData {
    /** a train counts as on time when it arrives at most this many seconds after the time the boards showed */
    static final int ON_TIME = 30;

    static final class Station { int boardings, arrivals, calls; }
    static final class Platform { int arrivals, onTime; double delaySum, worst; }

    private final Map<String, Station> stations = new HashMap<>();
    private final Map<Integer, Platform> platforms = new HashMap<>();
    private long since;   // game time the counting started

    public static OpsStats get(MinecraftServer s) {
        OpsStats o = s.overworld().getDataStorage().computeIfAbsent(new SavedData.Factory<>(OpsStats::new, OpsStats::load, null), "maglev_ops");
        if (o.since == 0) { o.since = Math.max(1, s.overworld().getGameTime()); o.setDirty(); }
        return o;
    }

    private Station st(String name) { return stations.computeIfAbsent(name, k -> new Station()); }

    void boarded(String station) { st(station).boardings++; setDirty(); }
    void arrived(String station) { st(station).arrivals++; setDirty(); }

    /** a train of platform 'track' reached 'station', 'delay' seconds after the predicted time (negative = early) */
    void trainArrived(int track, String station, double delay) {
        st(station).calls++;
        Platform p = platforms.computeIfAbsent(track, k -> new Platform());
        p.arrivals++;
        double late = Math.max(0, delay);
        p.delaySum += late;
        p.worst = Math.max(p.worst, late);
        if (delay <= ON_TIME) p.onTime++;
        setDirty();
    }

    void reset(MinecraftServer s) { stations.clear(); platforms.clear(); since = Math.max(1, s.overworld().getGameTime()); setDirty(); }

    /** everything the dashboard shows */
    JsonObject json(MinecraftServer s) {
        BuilderJob j = BuilderJob.of(s);
        JsonObject o = new JsonObject();
        int board = 0, arr = 0, trainArr = 0, onTime = 0;
        double delaySum = 0;
        JsonArray st = new JsonArray();
        java.util.List<Map.Entry<String, Station>> list = new java.util.ArrayList<>(stations.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue().boardings + b.getValue().arrivals, a.getValue().boardings + a.getValue().arrivals));
        for (var e : list) {
            board += e.getValue().boardings; arr += e.getValue().arrivals;
            JsonObject r = new JsonObject();
            r.addProperty("name", e.getKey());
            r.addProperty("boardings", e.getValue().boardings);
            r.addProperty("arrivals", e.getValue().arrivals);
            r.addProperty("calls", e.getValue().calls);
            st.add(r);
        }
        o.add("stations", st);
        JsonArray pl = new JsonArray();
        for (int k = 0; k < j.trackCount(); k++) {
            Platform p = platforms.get(k);
            JsonObject r = new JsonObject();
            r.addProperty("platform", k + 1);
            r.addProperty("kind", j.kind(k));
            r.addProperty("line", BuilderJob.lineName(k));
            r.addProperty("off", j.isOff(k));
            r.addProperty("arrivals", p == null ? 0 : p.arrivals);
            r.addProperty("onTime", p == null || p.arrivals == 0 ? -1 : Math.round(100.0 * p.onTime / p.arrivals));
            r.addProperty("avgDelay", p == null || p.arrivals == 0 ? 0 : Math.round(p.delaySum / p.arrivals));
            r.addProperty("worst", p == null ? 0 : Math.round(p.worst));
            if (p != null) { trainArr += p.arrivals; onTime += p.onTime; delaySum += p.delaySum; }
            pl.add(r);
        }
        o.add("platforms", pl);
        o.addProperty("boardings", board);
        o.addProperty("arrivals", arr);
        o.addProperty("trainArrivals", trainArr);
        o.addProperty("onTime", trainArr == 0 ? -1 : Math.round(100.0 * onTime / trainArr));
        o.addProperty("avgDelay", trainArr == 0 ? 0 : Math.round(delaySum / trainArr));
        o.addProperty("days", Math.max(0, (s.overworld().getGameTime() - since) / 24000.0));
        int rides = 0;
        for (RideStats.Player p : RideStats.get(s).all()) rides += p.rides;
        o.addProperty("rides", rides);
        return o;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CompoundTag st = new CompoundTag();
        stations.forEach((k, v) -> {
            CompoundTag t = new CompoundTag();
            t.putInt("B", v.boardings); t.putInt("A", v.arrivals); t.putInt("C", v.calls);
            st.put(k, t);
        });
        tag.put("Stations", st);
        CompoundTag pl = new CompoundTag();
        platforms.forEach((k, v) -> {
            CompoundTag t = new CompoundTag();
            t.putInt("N", v.arrivals); t.putInt("On", v.onTime); t.putDouble("Sum", v.delaySum); t.putDouble("Worst", v.worst);
            pl.put(String.valueOf(k), t);
        });
        tag.put("Platforms", pl);
        tag.putLong("Since", since);
        return tag;
    }

    private static OpsStats load(CompoundTag tag, HolderLookup.Provider registries) {
        OpsStats o = new OpsStats();
        CompoundTag st = tag.getCompound("Stations");
        for (String k : st.getAllKeys()) {
            CompoundTag t = st.getCompound(k);
            Station v = o.st(k);
            v.boardings = t.getInt("B"); v.arrivals = t.getInt("A"); v.calls = t.getInt("C");
        }
        CompoundTag pl = tag.getCompound("Platforms");
        for (String k : pl.getAllKeys()) {
            try {
                CompoundTag t = pl.getCompound(k);
                Platform v = new Platform();
                v.arrivals = t.getInt("N"); v.onTime = t.getInt("On"); v.delaySum = t.getDouble("Sum"); v.worst = t.getDouble("Worst");
                o.platforms.put(Integer.parseInt(k), v);
            } catch (NumberFormatException ignored) { }
        }
        o.since = tag.getLong("Since");
        return o;
    }
}
