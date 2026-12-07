package dev.maglevfix;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

/** Builds the Maglev window's data and sends it (or falls back to the chat menu for players without the mod). */
public final class MaglevData {
    private MaglevData() {}

    public static int open(net.minecraft.commands.CommandSourceStack src) {
        if (src.getEntity() instanceof ServerPlayer p && p.connection.hasChannel(MenuPayload.TYPE)) {
            JsonObject o = json(src.getServer());
            o.add("stats", stats(src.getServer(), p));
            o.addProperty("op", src.hasPermission(2));
            PacketDistributor.sendToPlayer(p, new MenuPayload(o.toString()));
            return 1;
        }
        return MaglevMenu.show(src);
    }

    /** The Maglev Phone: journey planner for the player (works for everyone, not just operators). */
    public static int phone(net.minecraft.commands.CommandSourceStack src) {
        if (!(src.getEntity() instanceof ServerPlayer p)) return 0;
        JsonObject o;
        try { o = Announcer.journey(src.getServer(), p); } catch (Throwable t) { o = new JsonObject(); o.addProperty("where", "Journey planner unavailable"); }
        o.addProperty("mode", "phone");
        o.addProperty("lite", MaglevConfig.LITE.get());
        try { o.add("stats", stats(src.getServer(), p)); } catch (Throwable ignored) {}
        try { o.add("service", BuilderJob.of(src.getServer()).serviceJson(src.getServer())); } catch (Throwable ignored) {}
        if (p.connection.hasChannel(MenuPayload.TYPE)) {
            PacketDistributor.sendToPlayer(p, new MenuPayload(o.toString()));
            return 1;
        }
        // no mod on this client: a short text version
        src.sendSystemMessage(net.minecraft.network.chat.Component.literal("☎ " + o.get("where").getAsString()).withStyle(net.minecraft.ChatFormatting.AQUA));
        if (o.has("departures"))
            for (var e : o.getAsJsonArray("departures")) {
                JsonObject d = e.getAsJsonObject();
                long in = d.get("in").getAsLong();
                src.sendSystemMessage(net.minecraft.network.chat.Component.literal("  P" + d.get("platform").getAsInt() + " " + d.get("kind").getAsString()
                        + " to " + d.get("dest").getAsString() + " - " + (in < 20 ? "now" : in / 60 + ":" + String.format("%02d", in % 60))));
            }
        return 1;
    }

    static JsonObject stats(MinecraftServer s, ServerPlayer p) {
        RideStats.Player st = RideStats.get(s).of(p.getUUID());
        JsonObject o = new JsonObject();
        o.addProperty("distance", st.distance);
        o.addProperty("top", st.topSpeed);
        o.addProperty("rides", st.rides);
        o.addProperty("visited", st.visited.size());
        o.addProperty("stations", BuilderJob.of(s).mains(0).size());
        JsonArray ach = new JsonArray();
        for (String[] a : RideStats.ACHIEVEMENTS) {
            JsonObject e = new JsonObject();
            e.addProperty("title", a[1]); e.addProperty("desc", a[2]); e.addProperty("got", st.achievements.contains(a[0]));
            ach.add(e);
        }
        o.add("achievements", ach);
        return o;
    }

    /** next train at a stop: "eta" as text (older clients) and "etaSec" (-1 none, 0 at the platform) for a live countdown */
    private static void addEta(MinecraftServer s, JsonObject e, int track, String name) {
        String eta = "-";
        long sec = -1;
        try {
            Announcer.Next nx = Announcer.nextTrain(s, track, name);
            if (nx != null) {
                sec = nx.present() ? 0 : Math.max(1, Math.round(nx.eta()));
                eta = nx.present() ? "train here" : "next " + sec / 60 + ":" + String.format("%02d", sec % 60);
            }
        } catch (Throwable ignored) { }
        e.addProperty("eta", eta);
        e.addProperty("etaSec", sec);
    }

    /** the planned line at a glance: total length, average spacing, one-way trip times for a local and an express */
    static JsonObject overview(BuilderJob j) {
        JsonObject o = new JsonObject();
        int[] xs = Planner.stationOffsets(j);
        if (xs.length < 2) return o;
        double v = Math.max(5, MaglevConfig.TOP_SPEED.get()), acc = Math.max(1, MaglevConfig.ACCELERATION.get());
        int wait = MaglevConfig.STATION_WAIT.get();
        double local = 0, express = 0;
        int lastEx = 0, exStops = 0;
        for (int i = 1; i < xs.length; i++) {
            local += Announcer.runTime(xs[i] - xs[i - 1], 0, v, acc) + (i < xs.length - 1 ? wait : 0);
            boolean exStop = i == xs.length - 1 || i % 2 == 0;
            if (exStop) { express += Announcer.runTime(xs[i] - xs[lastEx], 0, v, acc) + (i < xs.length - 1 ? wait : 0); lastEx = i; exStops++; }
        }
        double len = xs[xs.length - 1] / 1000.0, gap = len / (xs.length - 1);
        o.addProperty("km", len);
        o.addProperty("spacing", gap);
        o.addProperty("localSec", Math.round(local));
        o.addProperty("expressSec", Math.round(express));
        o.addProperty("expressStops", exStops + 1);
        o.addProperty("speedKmh", Math.round(v * 3.6));
        return o;
    }

    static JsonObject json(MinecraftServer s) {
        BuilderJob j = BuilderJob.of(s);
        JsonObject o = new JsonObject();
        JsonObject line = new JsonObject();
        line.addProperty("has", j.hasLine());
        line.addProperty("built", j.built() + (j.hasLine() ? BuilderJob.SECTION : 0));
        line.addProperty("left", j.left());
        line.addProperty("preparing", j.isPreparing());
        line.add("progress", j.progress());
        o.add("line", line);
        JsonObject set = new JsonObject();
        set.addProperty("top", MaglevConfig.TOP_SPEED.get());
        set.addProperty("manual", MaglevConfig.MANUAL_SPEED.get());
        set.addProperty("accel", MaglevConfig.ACCELERATION.get());
        set.addProperty("wait", MaglevConfig.STATION_WAIT.get());
        set.addProperty("boost", MaglevConfig.BOOST.get());
        set.addProperty("colour", MaglevConfig.COLOUR.get());
        set.addProperty("sounds", MaglevConfig.SOUNDS.get());
        set.addProperty("autoseat", MaglevConfig.AUTOSEAT.get());
        set.addProperty("screens", MaglevConfig.SCREENS.get());
        set.addProperty("protect", MaglevConfig.PROTECT.get());
        set.addProperty("lite", MaglevConfig.LITE.get());
        set.addProperty("trainchunks", MaglevConfig.TRAIN_CHUNKS.get());
        set.addProperty("keeploaded", MaglevConfig.KEEP_LOADED.get());
        set.addProperty("night", MaglevConfig.NIGHT.get());
        // 3.9: service hours, rush hour, main-line trains on/off, station themes
        set.addProperty("closeHour", j.closeHour);
        set.addProperty("openHour", j.openHour);
        set.addProperty("rushOn", j.rushOn);
        set.addProperty("rushMask", j.rushMask);
        set.addProperty("rushAm", j.rushAm);
        set.addProperty("rushPm", j.rushPm);
        set.addProperty("rushLen", j.rushLen);
        set.addProperty("rushNow", j.rushNow);
        set.addProperty("mainOff", j.mainOff);
        set.addProperty("lineExpress", j.express);
        JsonArray themes = new JsonArray();
        for (String t : BuilderJob.THEMES.keySet()) themes.add(t);
        set.add("themes", themes);
        o.add("settings", set);
        try { o.add("service", j.serviceJson(s)); } catch (Throwable ignored) { }
        try { o.add("network", OpsStats.get(s).json(s)); } catch (Throwable ignored) { }
        JsonArray st = new JsonArray();
        int i = 1;
        for (BuilderJob.Station s0 : j.stations) {
            if (s0.twin || s0.track != 0) continue;
            JsonObject e = new JsonObject();
            e.addProperty("i", i++);
            e.addProperty("name", s0.name);
            e.addProperty("x", s0.x); e.addProperty("y", s0.y); e.addProperty("z", s0.z);
            e.addProperty("u", j.su(s0));
            e.addProperty("named", s0.named);
            addEta(s, e, 0, s0.name);
            st.add(e);
        }
        o.add("stations", st);
        // every stop on every line (Stations tab): main line, then the branches
        JsonArray all = new JsonArray();
        int stopNo = 1, lastTrack = -1, lastU = 0;
        for (BuilderJob.Station s0 : j.allStops()) {
            JsonObject e = new JsonObject();
            e.addProperty("i", stopNo++);
            e.addProperty("name", s0.name);
            e.addProperty("line", j.lineName(s0.track));
            e.addProperty("platform", s0.track + 1);
            // distances along its own line: from the start, and from the stop before
            int u = j.su(s0);
            boolean newLine = s0.track != lastTrack;
            if (newLine) {   // a branch's list starts after the interchange: measure from its start
                lastU = 0;
                java.util.List<BuilderJob.Station> own = j.mains(s0.track);
                if (!own.isEmpty() && own.get(0) != s0) lastU = j.su(own.get(0));
            }
            e.addProperty("km", u / 1000.0);
            e.addProperty("gap", Math.max(0, u - lastU) / 1000.0);
            e.addProperty("first", newLine && s0.track == 0);
            lastTrack = s0.track; lastU = u;
            e.addProperty("theme", j.themeOf(s0.name));
            e.addProperty("x", s0.x); e.addProperty("y", s0.y); e.addProperty("z", s0.z);
            e.addProperty("named", s0.named);
            addEta(s, e, s0.track, s0.name);
            all.add(e);
        }
        o.add("allStops", all);
        // the branches for the map: their stops (blocks along the branch) and trains
        JsonArray brs = new JsonArray();
        for (BuilderJob.Branch b : j.branches) {
            if (b.route == null) continue;
            JsonObject bo = new JsonObject();
            bo.addProperty("name", j.lineName(b.track()) + "  ·  platform " + b.num);
            bo.addProperty("platform", b.num);
            bo.addProperty("len", Math.max(b.x, BuilderJob.SECTION + b.total));
            bo.addProperty("built", b.phase >= 2 ? b.x : 0);
            bo.addProperty("side", b.isLeft() ? "left" : "right");
            bo.addProperty("stops", b.stops);
            bo.addProperty("splitAt", b.turnAt);
            bo.addProperty("from", b.fromName == null ? "" : b.fromName);
            bo.addProperty("fromKm", b.fromU / 1000.0);
            JsonArray bst = new JsonArray();
            for (BuilderJob.Station s0 : j.mains(b.track())) {
                JsonObject e = new JsonObject();
                e.addProperty("name", s0.name); e.addProperty("u", j.su(s0));
                bst.add(e);
            }
            bo.add("stations", bst);
            JsonArray bt = new JsonArray();
            try {
                for (double[] t : Announcer.trainPositions(s)) if ((int) t[3] == b.track()) {
                    JsonObject e = new JsonObject();
                    e.addProperty("x", t[0]); e.addProperty("dir", t[1]); e.addProperty("v", t[2]);
                    bt.add(e);
                }
            } catch (Throwable ignored) { }
            bo.add("trains", bt);
            brs.add(bo);
        }
        o.add("branches", brs);
        JsonArray trains = new JsonArray();
        for (String l : MaglevStart.statusLines(s)) trains.add(l);
        o.add("trains", trains);
        try { o.add("trainList", Announcer.trainList(s)); } catch (Throwable ignored) { o.add("trainList", new JsonArray()); }
        // the plan (Plan tab)
        JsonObject plan = new JsonObject();
        j.fixPlan();
        plan.addProperty("km", j.planKm);
        plan.addProperty("stations", j.planStations);
        plan.addProperty("cars", j.planCars);
        plan.addProperty("curves", j.planCurves);
        plan.addProperty("branches", j.planBranches);
        plan.addProperty("trains", j.planTrains);
        // the service plan (3.8): express platforms (bit mask), branches per side, where they split off, branch stations
        j.fixServices();
        plan.addProperty("express", j.planExpress);
        plan.addProperty("left", j.planLeft);
        plan.addProperty("right", j.planRight);
        plan.addProperty("split", j.planSplit);
        plan.addProperty("branchStops", j.planBranchStops);
        plan.addProperty("branchKm", j.planBranchKm);
        plan.addProperty("maxBranches", BuilderJob.MAX_TRAINS - BuilderJob.TRACKS);
        plan.addProperty("services", Planner.services(j));
        plan.addProperty("lineExpress", j.express);   // the line that's built now
        // 3.9: where each side's branches leave the main line, and the names of every branch's own stations
        plan.addProperty("leftFrom", j.planLeftFrom);
        plan.addProperty("rightFrom", j.planRightFrom);
        j.fixBranchNames();
        JsonArray bn = new JsonArray();
        for (BuilderJob.Branch b : j.plannedBranches()) {
            JsonObject e = new JsonObject();
            e.addProperty("platform", b.num);
            e.addProperty("side", b.onLeft ? "left" : "right");
            e.addProperty("lane", b.lane);
            e.addProperty("from", b.from);
            e.addProperty("fromName", b.fromName == null ? "" : b.fromName);
            e.addProperty("splitKm", b.turnAt / 1000.0);
            JsonArray nn = new JsonArray();
            for (String n : j.planBranchNames.getOrDefault(b.num, java.util.List.of())) nn.add(n);
            e.add("names", nn);
            bn.add(e);
        }
        plan.add("branchNames", bn);
        plan.add("overview", overview(j));
        plan.addProperty("lineCars", j.cars);
        plan.addProperty("maxCars", j.maxCarsAllowed());
        plan.addProperty("finished", j.isFinished());
        plan.addProperty("halted", j.halted);
        plan.addProperty("dir", j.planDir < 0 ? "facing" : Frame.NAMES[j.planDir]);
        JsonArray names = new JsonArray();
        for (String n : j.planNames) names.add(n);
        plan.add("names", names);
        int[] xs = Planner.stationOffsets(j);
        JsonArray at = new JsonArray();
        for (int x : xs) at.add(x / 1000.0);
        plan.add("at", at);
        String err = BuilderJob.planError(s);
        plan.addProperty("error", err == null ? "" : err);
        o.add("plan", plan);
        // stop pattern per platform (schedule editor): [platform][station] = stops there?
        JsonArray pat = new JsonArray();
        for (int k = 0; k < j.trackCount(); k++) {
            JsonArray row = new JsonArray();
            for (int si = 0; si < j.mains(k).size(); si++) row.add(j.stopsAt(k, si));
            pat.add(row);
        }
        o.add("pattern", pat);
        o.addProperty("removing", j.isRemoving());
        // route map: line extent, stations, trains
        JsonObject map = new JsonObject();
        if (j.hasLine()) {
            int west = 0;   // map positions are along the line (u)
            map.addProperty("west", west);
            map.addProperty("east", west + j.built() + BuilderJob.SECTION);
            JsonArray ts = new JsonArray();
            try {
                for (double[] t : Announcer.trainPositions(s)) {
                    if (t[3] >= BuilderJob.TRACKS) continue;   // the route map is the main line
                    JsonObject e = new JsonObject();
                    e.addProperty("x", t[0]); e.addProperty("dir", t[1]); e.addProperty("v", t[2]); e.addProperty("track", t.length > 3 ? (int) t[3] : 0);
                    ts.add(e);
                }
            } catch (Throwable ignored) { }
            map.add("trains", ts);
        }
        o.add("map", map);
        return o;
    }
}
