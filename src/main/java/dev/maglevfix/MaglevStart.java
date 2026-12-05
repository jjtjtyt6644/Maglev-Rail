package dev.maglevfix;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * /maglev start: assembles the train sitting at Maglev West and puts the autopilot schedule straight into it.
 * Uses MethodHandles (not plain reflection) so only the exact Create members we touch get loaded - plain
 * reflection on StationBlockEntity drags in Create's optional ComputerCraft classes and crashes without CC.
 */
public final class MaglevStart {
    private MaglevStart() {}

    private static final String P = "com.simibubi.create.";

    /** Assemble + start the train on every platform. Platform 3's local leaves half a trip later. */
    /** a Start that hit a station still loading in: try again a few seconds later (a few times) */
    private static CommandSourceStack retrySrc;
    private static int retryAt = -1, retries;
    private static final int MAX_RETRIES = 10;   // x 3 s
    static boolean notReady;

    /** every station name on every Create track network, or null if Create can't be read */
    static java.util.Set<String> knownStations() {
        try {
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Class<?> create = Class.forName(P + "Create"), mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
            Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph"), ept = Class.forName(P + "content.trains.graph.EdgePointType");
            Class<?> gs = Class.forName(P + "content.trains.station.GlobalStation");
            Object rail = pub.findStaticGetter(create, "RAILWAYS", mgr).invoke();
            java.util.Map<?, ?> nets = (java.util.Map<?, ?>) pub.findGetter(mgr, "trackNetworks", java.util.Map.class).invoke(rail);
            Object type = pub.findStaticGetter(ept, "STATION", ept).invoke();
            MethodHandle points = virt(graphCls, "getPoints", java.util.Collection.class, ept), name = pub.findGetter(gs, "name", String.class);
            java.util.Set<String> out = new java.util.HashSet<>();
            for (Object g : nets.values()) for (Object st : (java.util.Collection<?>) points.invoke(g, type)) out.add((String) name.invoke(st));
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    /** the station names on a train's own track network (null if Create can't be read) */
    static java.util.Set<String> graphNames(Object train) {
        try {
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Class<?> trainCls = Class.forName(P + "content.trains.entity.Train"), graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
            Class<?> ept = Class.forName(P + "content.trains.graph.EdgePointType"), gs = Class.forName(P + "content.trains.station.GlobalStation");
            Object graph = pub.findGetter(trainCls, "graph", graphCls).invoke(train);
            if (graph == null) return null;
            Object type = pub.findStaticGetter(ept, "STATION", ept).invoke();
            MethodHandle name = pub.findGetter(gs, "name", String.class);
            java.util.Set<String> out = new java.util.HashSet<>();
            for (Object st : (java.util.Collection<?>) virt(graphCls, "getPoints", java.util.Collection.class, ept).invoke(graph, type)) out.add((String) name.invoke(st));
            return out;
        } catch (Throwable e) {
            return null;
        }
    }

    /** a platform's planned stops that its train can't reach yet: logged once per change, so a broken stop is easy to find */
    private static final java.util.Map<Integer, String> missingLogged = new java.util.HashMap<>();
    static void noteMissing(BuilderJob j, int track, java.util.Set<String> known) {
        if (known == null) return;
        java.util.List<String> miss = new java.util.ArrayList<>();
        for (BuilderJob.Station st : j.mains(track)) if (!known.contains(st.createName())) miss.add(st.createName());
        String key = String.join(", ", miss);
        if (key.equals(missingLogged.put(track, key)) || miss.isEmpty()) return;
        LOG.warn("[Maglev] platform {} train can't reach {} yet (not on its track network) - it skips them until they're there", track + 1, key);
    }

    static void tickRetry(net.minecraft.server.MinecraftServer s) {
        if (retrySrc == null || s.getTickCount() < retryAt) return;
        CommandSourceStack src = retrySrc;
        retrySrc = null;
        run(src);
    }

    public static int run(CommandSourceStack src) {
        BuilderJob j = BuilderJob.of(src.getServer());
        notReady = false;
        if (j.halted) { BuilderJob.setHalted(src.getServer(), false); }   // Start = go again
        if (j.mains(0).isEmpty()) { src.sendFailure(Component.literal("No maglev line yet - use /maglev build first.")); return 0; }
        if (!j.isFinished()) {   // no end station yet = nowhere to turn round; trains wait for the whole line
            src.sendFailure(Component.literal(j.isRemoving() ? "The line is being removed." : String.format("The line is still being built (%.1f km to go). Trains can start when it says \"Line finished\".", j.toBuild() / 1000.0)));
            return 0;
        }
        int ok = 0;
        boolean first = retries == 0;
        // a station that isn't named on the track yet can't be driven to: give them a few seconds first
        boolean naming = j.stations.stream().anyMatch(st -> !st.named || !st.placed);
        if (!naming) for (int k = 0; k < j.trackCount(); k++) if (!j.isOff(k)) ok += startTrack(src, j, k, true);
        if ((naming || notReady) && retries < MAX_RETRIES) {   // stations bind to the track a moment after their chunk loads
            retries++;
            retrySrc = src;
            retryAt = src.getServer().getTickCount() + 60;
            if (first) src.sendSuccess(() -> Component.literal("Loading the stations - starting the trains in a few seconds...").withStyle(ChatFormatting.GRAY), false);
            return 1;
        }
        if (naming) for (int k = 0; k < j.trackCount(); k++) if (!j.isOff(k)) ok += startTrack(src, j, k, true);   // waited long enough: go with what's there
        retries = 0;
        if (ok == 0) return 0;
        java.util.List<BuilderJob.Station> m = j.mains(0);
        double v = Math.max(5, MaglevConfig.TOP_SPEED.get());
        int half = (int) (Math.abs(j.su(m.get(m.size() - 1)) - j.su(m.get(0))) / v + (m.size() - 1) * MaglevConfig.STATION_WAIT.get());
        BuilderJob.setAutopilot(src.getServer(), true);
        int n = ok;
        StringBuilder what = new StringBuilder();   // "platform 1 local, platform 2 express, platform 3 local (the other way round)"
        for (int k = 0; k < BuilderJob.TRACKS && k < j.trackCount(); k++) {
            if (j.isOff(k)) continue;
            what.append(what.length() == 0 ? "" : ", ").append("platform ").append(k + 1).append(' ').append(j.kind(k).toLowerCase()).append(k == 2 ? " (runs the other way round)" : "");
        }
        int brs = j.trackCount() - BuilderJob.TRACKS;
        if (brs > 0) what.append(brs == 1 ? ", platform 4 runs the branch" : ", platforms 4-" + j.trackCount() + " run the " + brs + " branches");
        src.sendSuccess(() -> Component.literal(n + " train" + (n == 1 ? "" : "s") + " running! " + Character.toUpperCase(what.charAt(0)) + what.substring(1) + ".")
                .withStyle(ChatFormatting.GREEN), true);
        return 1;
    }

    /** Start (or update) the train on one platform. applySchedule=false: assemble only (it gets its schedule later). */
    static int startTrack(CommandSourceStack src, BuilderJob j, int track, boolean applySchedule) {
        java.util.List<BuilderJob.Station> ms = j.mains(track);
        BuilderJob.Station west = ms.isEmpty() ? null : ms.get(0);
        if (west == null) return 0;
        ServerLevel lvl = src.getServer().overworld();
        BlockPos p = west.pos();
        // the train's carriages must load in once so Create registers the conductors - keep the station loaded a bit
        BuilderJob.keepLoadedAround(src.getServer(), lvl, west, j.trainLen() + 10, j.trainLen() + 30, 200);
        lvl.getChunk(p);
        BlockEntity be = lvl.getBlockEntity(p);
        try {
            Class<?> sbe = Class.forName(P + "content.trains.station.StationBlockEntity");
            Class<?> gs = Class.forName(P + "content.trains.station.GlobalStation");
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
            Class<?> assemblyEx = Class.forName(P + "content.contraptions.AssemblyException");
            if (!sbe.isInstance(be)) {
                com.mojang.logging.LogUtils.getLogger().info("[Maglev] start: platform {} no station block at {} ({})", track + 1, p, lvl.getBlockState(p));
                src.sendFailure(Component.literal("Couldn't find the start station block at " + p.toShortString() + "."));
                return 0;
            }
            Object station = virt(sbe, "getStation", gs).invoke(be);
            if (station == null) { notReady = true; com.mojang.logging.LogUtils.getLogger().info("[Maglev] start: platform {} station not bound yet ({})", track + 1, p); if (retries >= MAX_RETRIES) src.sendFailure(Component.literal("Platform " + (track + 1) + ": the station isn't ready yet - wait a few seconds and try again.")); return 0; }
            MethodHandle presentTrain = virt(gs, "getPresentTrain", train);
            Object t = presentTrain.invoke(station);
            if (t == null) t = refreshRunningTrains(src, station, train, gs, lvl, j, track);
            if (t == REFRESHED) return applySchedule ? 1 : 0;
            if (t == null) {
                // the cars are held together by super glue ENTITIES, which load a moment after the blocks:
                // assembling before they're in gives "no controls" - wait (Start retries by itself)
                int su = j.su(west);
                boolean[] ready = {true};
                int v0 = track < BuilderJob.TRACKS ? BuilderJob.DZ * track : 0;   // a branch: its own route, its single track
                j.routeFor(track).chunks(su - j.trainLen() - 4, su + 4, v0, v0 + 9,
                        (cx, cz) -> { if (!lvl.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(cx, cz))) ready[0] = false; });
                if (!ready[0]) { notReady = true; com.mojang.logging.LogUtils.getLogger().info("[Maglev] start: platform {} carriages not loaded yet", track + 1); if (retries >= MAX_RETRIES) src.sendFailure(Component.literal("Platform " + (track + 1) + ": the train didn't load in time - try Start again.")); return 0; }
                virt(sbe, "enterAssemblyMode", boolean.class, ServerPlayer.class).invoke(be, (ServerPlayer) null);
                Entity e = src.getEntity();
                virt(sbe, "assemble", void.class, UUID.class).invoke(be, e != null ? e.getUUID() : new UUID(0, 0));
                Object err = MethodHandles.privateLookupIn(sbe, MethodHandles.lookup()).findGetter(sbe, "lastException", assemblyEx).invoke(be);
                if (err != null) {
                    Component msg = (Component) MethodHandles.publicLookup().findGetter(assemblyEx, "component", Component.class).invoke(err);
                    src.sendFailure(Component.literal("Platform " + (track + 1) + " assembly failed: ").append(msg));
                    com.mojang.logging.LogUtils.getLogger().info("[Maglev] start: platform {} assembly failed: {}", track + 1, msg.getString());
                    return 0;
                }
                t = presentTrain.invoke(station);
                if (t == null) {   // fall back to: the train whose current station is this one
                    Class<?> create = Class.forName(P + "Create");
                    Class<?> mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
                    Object railways = MethodHandles.publicLookup().findStaticGetter(create, "RAILWAYS", mgr).invoke();
                    Map<?, ?> trains = (Map<?, ?>) MethodHandles.publicLookup().findGetter(mgr, "trains", Map.class).invoke(railways);
                    MethodHandle cur = virt(train, "getCurrentStation", gs);
                    for (Object o : trains.values()) if (cur.invoke(o) == station) { t = o; break; }
                }
                if (t == null) { src.sendFailure(Component.literal("Assembled, but couldn't find the new train.")); return 0; }
            }
            // leave assembly mode: a station in assembly mode blocks every route through it
            if ((boolean) virt(sbe, "isAssembling", boolean.class).invoke(be))
                virt(sbe, "exitAssemblyMode", boolean.class).invoke(be);
            if (!applySchedule) return 1;
            java.util.Set<String> known = graphNames(t);
            noteMissing(j, track, known);
            CompoundTag tag = TagParser.parseTag(MaglevMenu.scheduleSnbt(j, track, known));
            Object schedule = MethodHandles.publicLookup().findStatic(scheduleCls, "fromTag",
                    MethodType.methodType(scheduleCls, HolderLookup.Provider.class, CompoundTag.class)).invoke(lvl.registryAccess(), tag);
            Object runtime = MethodHandles.publicLookup().findGetter(train, "runtime", runtimeCls).invoke(t);
            virt(runtimeCls, "setSchedule", void.class, scheduleCls, boolean.class).invoke(runtime, schedule, false);
            return 1;
        } catch (Throwable ex) {
            src.sendFailure(Component.literal("Couldn't start the train: " + ex));
            return 0;
        }
    }

    /** /maglev status: one line per train - conductors, autopilot state, current stop, speed. */
    public static int status(CommandSourceStack src) {
        try {
            Class<?> create = Class.forName(P + "Create");
            Class<?> mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> gs = Class.forName(P + "content.trains.station.GlobalStation");
            Class<?> nav = Class.forName(P + "content.trains.entity.Navigation");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Object railways = pub.findStaticGetter(create, "RAILWAYS", mgr).invoke();
            Map<?, ?> trains = (Map<?, ?>) pub.findGetter(mgr, "trains", Map.class).invoke(railways);
            if (trains.isEmpty()) { src.sendSystemMessage(Component.literal("No trains.")); return 0; }
            src.sendSystemMessage(Component.literal(etaLine(src.getServer())).withStyle(ChatFormatting.YELLOW));
            StringBuilder mp = new StringBuilder("Map:");
            for (double[] tp : Announcer.trainPositions(src.getServer()))
                mp.append(String.format(" [x=%.0f %s %.0f b/s]", tp[0], tp[1] > 0 ? "east" : tp[1] < 0 ? "west" : "stopped", tp[2]));
            src.sendSystemMessage(Component.literal(mp.toString()).withStyle(ChatFormatting.GRAY));
            for (var en : Announcer.futureStops(src.getServer()).entrySet())
                for (var stops : en.getValue()) {
                    StringBuilder fs = new StringBuilder("P" + (en.getKey() + 1) + " next:");
                    for (int i = 0; i < Math.min(5, stops.size()); i++)
                        fs.append(' ').append(Announcer.disp(stops.get(i).createName())).append(String.format(" %.0fs", stops.get(i).at())).append(i < 4 ? "," : "");
                    src.sendSystemMessage(Component.literal(fs.toString()).withStyle(ChatFormatting.GRAY));
                }
            {   // stations that haven't got their name yet, and why
                BuilderJob jb = BuilderJob.of(src.getServer());
                ServerLevel sl = src.getServer().overworld();
                for (BuilderJob.Station st : jb.stations) {
                    if (st.named && st.placed) continue;
                    BlockPos p = st.pos();
                    String why;
                    if (!sl.isLoaded(p)) why = "chunk not loaded";
                    else {
                        var be = sl.getBlockEntity(p);
                        String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(sl.getBlockState(p).getBlock()).toString();
                        Object gst = null;
                        try { if (be != null) gst = be.getClass().getMethod("getStation").invoke(be); } catch (ReflectiveOperationException ignored) {}
                        why = id + (be == null ? " (no block entity)" : gst == null ? " (not bound to a track)" : " (bound)");
                    }
                    src.sendSystemMessage(Component.literal("Unnamed: " + st.createName() + (st.twin ? " twin" : "") + " at " + p.toShortString() + " placed=" + st.placed + " - " + why).withStyle(ChatFormatting.RED));
                }
            }
            MethodHandles.Lookup rt = MethodHandles.privateLookupIn(runtimeCls, MethodHandles.lookup());
            for (Object t : trains.values()) {
                boolean fwd = (boolean) virt(train, "hasForwardConductor", boolean.class).invoke(t);
                boolean bwd = (boolean) virt(train, "hasBackwardConductor", boolean.class).invoke(t);
                double speed = (double) pub.findGetter(train, "speed", double.class).invoke(t);
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(t);
                Object state = rt.findGetter(runtimeCls, "state", Class.forName(P + "content.trains.schedule.ScheduleRuntime$State")).invoke(runtime);
                int entry = (int) rt.findGetter(runtimeCls, "currentEntry", int.class).invoke(runtime);
                boolean paused = (boolean) rt.findGetter(runtimeCls, "paused", boolean.class).invoke(runtime);
                Object cur = virt(train, "getCurrentStation", gs).invoke(t);
                Object navigation = pub.findGetter(train, "navigation", nav).invoke(t);
                Object dest = pub.findGetter(nav, "destination", gs).invoke(navigation);
                MethodHandle name = pub.findGetter(gs, "name", String.class);
                String line = String.format("conductors front=%s back=%s | autopilot %s entry %d%s | at %s | going to %s | speed %.1f b/s",
                        fwd, bwd, state, entry, paused ? " (PAUSED)" : "", cur == null ? "-" : name.invoke(cur),
                        dest == null ? "-" : name.invoke(dest), speed * 20);
                Class<?> tsCls = Class.forName(P + "content.trains.entity.TrainStatus");
                Object ts = pub.findGetter(train, "status", tsCls).invoke(t);
                try {   // does the stop it's aiming for exist on this train's track network?
                    Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph"), ept = Class.forName(P + "content.trains.graph.EdgePointType");
                    Object graph = pub.findGetter(train, "graph", graphCls).invoke(t);
                    java.util.Set<String> names = new java.util.HashSet<>();
                    if (graph != null) for (Object st : (java.util.Collection<?>) virt(graphCls, "getPoints", java.util.Collection.class, ept).invoke(graph, pub.findStaticGetter(ept, "STATION", ept).invoke()))
                        names.add((String) pub.findGetter(gs, "name", String.class).invoke(st));
                    int tk = -1;
                    for (Object[] e : lineTrains(src.getServer())) if (e[0] == t) tk = (int) e[1];
                    if (tk >= 0) {
                        java.util.List<String> ord = MaglevMenu.scheduleOrder(BuilderJob.of(src.getServer()), tk);
                        String want = ord.isEmpty() ? "-" : ord.get(Math.floorMod(entry, ord.size()));
                        line += " | P" + (tk + 1) + " wants '" + want + "' " + (names.contains(want) ? "(exists)" : "(MISSING of " + names.size() + ")");
                        try {   // which car has which conductor (Create decides this when the train is assembled)
                            Class<?> carC = Class.forName(P + "content.trains.entity.Carriage"), cplC = Class.forName("net.createmod.catnip.data.Couple");
                            Class<?> cceC = Class.forName(P + "content.trains.entity.CarriageContraptionEntity"), ccC = Class.forName(P + "content.trains.entity.CarriageContraption");
                            java.util.List<?> cars = (java.util.List<?>) pub.findGetter(train, "carriages", java.util.List.class).invoke(t);
                            StringBuilder sb = new StringBuilder(" | cars:");
                            for (int ci = 0; ci < cars.size(); ci++) {
                                Object car = cars.get(ci);
                                Object pc = pub.findGetter(carC, "presentConductors", cplC).invoke(car);
                                Object ent = virt(carC, "anyAvailableEntity", cceC).invoke(car);
                                String bc = "?";
                                if (ent != null) {
                                    Object con = ((net.minecraft.world.entity.Entity) ent).getClass().getMethod("getContraption").invoke(ent);
                                    if (ccC.isInstance(con)) bc = String.valueOf(pub.findGetter(ccC, "blockConductors", cplC).invoke(con));
                                }
                                sb.append(" #").append(ci).append(" present=").append(pc).append(" block=").append(bc);
                            }
                            line += sb;
                        } catch (Throwable ex) { line += " | cars: " + ex; }
                    }
                } catch (Throwable ignored) {}
                line += String.format(" | doubleEnded=%s derailed=%s navFail=%s noDriver=%s track=%s",
                        pub.findGetter(train, "doubleEnded", boolean.class).invoke(t), pub.findGetter(train, "derailed", boolean.class).invoke(t),
                        pub.findGetter(tsCls, "navigation", boolean.class).invoke(ts), pub.findGetter(tsCls, "conductor", boolean.class).invoke(ts),
                        pub.findGetter(tsCls, "track", boolean.class).invoke(ts));
                src.sendSystemMessage(Component.literal(line).withStyle(ChatFormatting.AQUA));
            }
            return 1;
        } catch (Throwable ex) {
            src.sendFailure(Component.literal("Couldn't read train status: " + ex));
            return 0;
        }
    }

    private static final Object REFRESHED = new Object();

    /** Trains already running on this line get the new schedule (after renaming stations / changing stop time). */
    private static Object refreshRunningTrains(CommandSourceStack src, Object station, Class<?> train, Class<?> gs, ServerLevel lvl,
                                               BuilderJob j, int track) throws Throwable {
        Class<?> create = Class.forName(P + "Create");
        Class<?> mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
        Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
        Class<?> ept = Class.forName(P + "content.trains.graph.EdgePointType");
        Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
        Class<?> scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        Object railways = pub.findStaticGetter(create, "RAILWAYS", mgr).invoke();
        Map<?, ?> trains = (Map<?, ?>) pub.findGetter(mgr, "trains", Map.class).invoke(railways);
        Object stationType = pub.findStaticGetter(ept, "STATION", ept).invoke();
        int n = 0;
        for (Object t : trains.values()) {
            Object graph = pub.findGetter(train, "graph", graphCls).invoke(t);
            if (graph == null) continue;
            java.util.Collection<?> pts = (java.util.Collection<?>) virt(graphCls, "getPoints", java.util.Collection.class, ept).invoke(graph, stationType);
            if (!pts.contains(station)) continue;
            java.util.Set<String> known = graphNames(t);
            noteMissing(j, track, known);
            Object schedule = pub.findStatic(scheduleCls, "fromTag", MethodType.methodType(scheduleCls, HolderLookup.Provider.class, CompoundTag.class))
                    .invoke(lvl.registryAccess(), TagParser.parseTag(MaglevMenu.scheduleSnbt(j, track, known)));
            Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(t);
            virt(runtimeCls, "setSchedule", void.class, scheduleCls, boolean.class).invoke(runtime, schedule, false);
            n++;
        }
        if (n == 0) return null;
        int count = n;
        src.sendSuccess(() -> Component.literal("Autopilot updated on " + count + " train" + (count == 1 ? "" : "s") + " (stations, names and stop time).")
                .withStyle(ChatFormatting.GREEN), true);
        return REFRESHED;
    }

    /** "Next trains: Maglev West 1:20 | Azure Junction 0:15 | ..." */
    static String etaLine(net.minecraft.server.MinecraftServer s) {
        StringBuilder sb = new StringBuilder("Next trains:");
        for (BuilderJob.Station st : BuilderJob.of(s).mains(0)) {
            String t;
            try {
                Announcer.Next n = Announcer.nextTrain(s, 0, st.name);
                if (n == null) t = "-";
                else if (n.present()) t = "now" + (n.departIn() >= 0 ? " (leaves in " + n.departIn() + "s)" : "");
                else { int sec = (int) Math.round(n.eta()); t = (sec / 60) + ":" + String.format("%02d", sec % 60); }
            } catch (Throwable ex) { t = "?"; }
            sb.append(' ').append(st.name).append(' ').append(t).append(" |");
        }
        return sb.toString();
    }

    /** One readable line per train, for the window and /maglev status. */
    public static java.util.List<String> statusLines(net.minecraft.server.MinecraftServer s) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            Class<?> create = Class.forName(P + "Create");
            Class<?> mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> gs = Class.forName(P + "content.trains.station.GlobalStation");
            Class<?> nav = Class.forName(P + "content.trains.entity.Navigation");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Object railways = pub.findStaticGetter(create, "RAILWAYS", mgr).invoke();
            Map<?, ?> trains = (Map<?, ?>) pub.findGetter(mgr, "trains", Map.class).invoke(railways);
            MethodHandles.Lookup rt = MethodHandles.privateLookupIn(runtimeCls, MethodHandles.lookup());
            MethodHandle name = pub.findGetter(gs, "name", String.class);
            int i = 1;
            for (Object t : trains.values()) {
                double speed = (double) pub.findGetter(train, "speed", double.class).invoke(t);
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(t);
                Object schedule = virt(runtimeCls, "getSchedule", Class.forName(P + "content.trains.schedule.Schedule")).invoke(runtime);
                boolean paused = (boolean) rt.findGetter(runtimeCls, "paused", boolean.class).invoke(runtime);
                Object cur = virt(train, "getCurrentStation", gs).invoke(t);
                Object navigation = pub.findGetter(train, "navigation", nav).invoke(t);
                Object dest = pub.findGetter(nav, "destination", gs).invoke(navigation);
                boolean cond = (boolean) virt(train, "hasForwardConductor", boolean.class).invoke(t)
                        || (boolean) virt(train, "hasBackwardConductor", boolean.class).invoke(t);
                String what;
                if (schedule == null) what = "manual (no autopilot)";
                else if (paused) what = "autopilot paused (someone took the controls)";
                else if (dest != null) what = "-> " + name.invoke(dest);
                else if (cur != null) what = "stopped at " + name.invoke(cur);
                else what = "waiting";
                out.add("Train " + (i++) + ": " + what + " | " + Math.round(Math.abs(speed) * 20) + " b/s" + (cond ? "" : " | NO CONDUCTOR"));
            }
            out.add(etaLine(s));
            // a stop a train can't reach (not built/named yet, or its track is cut off): say which, so it can be fixed
            BuilderJob j = BuilderJob.of(s);
            for (Object[] tk : lineTrains(s)) {
                java.util.Set<String> known = graphNames(tk[0]);
                if (known == null) continue;
                java.util.List<String> miss = new java.util.ArrayList<>();
                for (BuilderJob.Station st : j.mains((int) tk[1])) if (!known.contains(st.createName())) miss.add(st.name);
                if (!miss.isEmpty()) out.add("Platform " + ((int) tk[1] + 1) + " can't reach " + String.join(", ", miss) + " - its train skips " + (miss.size() == 1 ? "it" : "them") + " for now");
            }
        } catch (Throwable ex) {
            out.add("Couldn't read trains: " + ex.getClass().getSimpleName());
        }
        return out;
    }

    /**
     * Give every train that's running on autopilot on this line the up-to-date schedule (new stations, new names,
     * new stop time), keeping it heading to the same stop. Finds the line by the Maglev West station block position.
     */
    public static int refreshLine(net.minecraft.server.MinecraftServer s, BuilderJob j) {
        int n = 0, deferredAll = 0;
        for (int k = 0; k < j.trackCount(); k++) { if (j.isOff(k)) continue; n += refreshTrack(s, j, k); deferredAll += lastDeferred; }
        lastDeferred = deferredAll;
        return n;
    }

    static int refreshTrack(net.minecraft.server.MinecraftServer s, BuilderJob j, int track) {
        lastDeferred = 0;
        java.util.List<BuilderJob.Station> ms = j.mains(track);
        BuilderJob.Station west = ms.isEmpty() ? null : ms.get(0);
        if (west == null) return 0;
        java.util.List<String> order = MaglevMenu.scheduleOrder(j, track);
        if (order.size() < 2) return 0;
        try {
            Class<?> create = Class.forName(P + "Create");
            Class<?> mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
            Class<?> ept = Class.forName(P + "content.trains.graph.EdgePointType");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
            Class<?> gs = Class.forName(P + "content.trains.station.GlobalStation");
            Class<?> sbe = Class.forName(P + "content.trains.signal.SingleBlockEntityEdgePoint");
            Class<?> nav = Class.forName(P + "content.trains.entity.Navigation");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Object railways = pub.findStaticGetter(create, "RAILWAYS", mgr).invoke();
            Map<?, ?> trains = (Map<?, ?>) pub.findGetter(mgr, "trains", Map.class).invoke(railways);
            Object stationType = pub.findStaticGetter(ept, "STATION", ept).invoke();
            MethodHandle bePos = pub.findGetter(sbe, "blockEntityPos", BlockPos.class);
            MethodHandle name = pub.findGetter(gs, "name", String.class);
            MethodHandle getSchedule = virt(runtimeCls, "getSchedule", scheduleCls);
            MethodHandle entryGet = pub.findGetter(runtimeCls, "currentEntry", int.class);
            MethodHandle entrySet = pub.findSetter(runtimeCls, "currentEntry", int.class);
            BlockPos westPos = west.pos();
            int n = 0, deferred = 0;
            int wait = MaglevConfig.STATION_WAIT.get();
            Class<?> entryCls = Class.forName(P + "content.trains.schedule.ScheduleEntry");
            Class<?> instrBase = Class.forName(P + "content.trains.schedule.destination.ScheduleInstruction");
            MethodHandle getData = pub.findVirtual(Class.forName(P + "content.trains.schedule.ScheduleDataEntry"), "getData", MethodType.methodType(CompoundTag.class));
            for (Object t : trains.values()) {
                Object graph = pub.findGetter(train, "graph", graphCls).invoke(t);
                if (graph == null) continue;
                boolean ours = false;
                for (Object st : (java.util.Collection<?>) virt(graphCls, "getPoints", java.util.Collection.class, ept).invoke(graph, stationType))
                    if (westPos.equals(bePos.invoke(st))) { ours = true; break; }
                if (!ours) continue;
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(t);
                Object old = getSchedule.invoke(runtime);
                if (old == null) continue;   // driven by hand: leave it alone
                java.util.Set<String> known = graphNames(t);   // only stops that exist on this train's track
                noteMissing(j, track, known);
                java.util.List<String> want = MaglevMenu.scheduleOrder(j, track, known);
                java.util.List<?> oldEntries = (java.util.List<?>) pub.findGetter(scheduleCls, "entries", java.util.List.class).invoke(old);
                // same stops in the same order? then only touch the stop time, IN PLACE - replacing the schedule makes
                // Create brake the train and plan again, which looked like the autopilot glitching mid-trip
                java.util.List<String> oldNames = new java.util.ArrayList<>();
                for (Object en : oldEntries) {
                    Object instr = pub.findGetter(entryCls, "instruction", instrBase).invoke(en);
                    oldNames.add(((CompoundTag) getData.invoke(instr)).getString("Text"));
                }
                if (oldNames.equals(want)) {
                    boolean changed = false;
                    for (Object en : oldEntries)
                        for (Object col : (java.util.List<?>) pub.findGetter(entryCls, "conditions", java.util.List.class).invoke(en))
                            for (Object cond : (java.util.List<?>) col) {
                                CompoundTag d = (CompoundTag) getData.invoke(cond);
                                if (d.contains("Value") && d.getInt("Value") != wait) { d.putInt("Value", wait); changed = true; }
                            }
                    if (changed) n++;
                    continue;
                }
                // stops changed (new station / rename): swap the schedule, but only while the train stands at a station
                String st = String.valueOf(pub.findGetter(runtimeCls, "state", Class.forName(P + "content.trains.schedule.ScheduleRuntime$State")).invoke(runtime));
                if (st.equals("IN_TRANSIT")) { deferred++; continue; }
                Object navigation = pub.findGetter(train, "navigation", nav).invoke(t);
                Object dest = pub.findGetter(nav, "destination", gs).invoke(navigation);
                if (dest == null) dest = virt(train, "getCurrentStation", gs).invoke(t);
                double frac = oldEntries.isEmpty() ? 0 : (int) entryGet.invoke(runtime) / (double) oldEntries.size();
                Object schedule = pub.findStatic(scheduleCls, "fromTag", MethodType.methodType(scheduleCls, HolderLookup.Provider.class, CompoundTag.class))
                        .invoke(s.overworld().registryAccess(), TagParser.parseTag(MaglevMenu.scheduleSnbt(j, track, known)));
                virt(runtimeCls, "setSchedule", void.class, scheduleCls, boolean.class).invoke(runtime, schedule, false);
                if (dest != null) {   // same stop as before; if a name appears twice (there and back), pick the matching leg
                    String target = (String) name.invoke(dest);
                    int best = -1;
                    for (int k = 0; k < want.size(); k++)
                        if (want.get(k).equals(target) && (best < 0 || Math.abs(k / (double) want.size() - frac) < Math.abs(best / (double) want.size() - frac)))
                            best = k;
                    if (best >= 0) entrySet.invoke(runtime, best);
                }
                n++;
            }
            lastDeferred = deferred;
            return n;
        } catch (Throwable ex) {
            return 0;
        }
    }

    /** trains that couldn't take the new schedule yet (moving) - BuilderJob retries until 0 */
    static int lastDeferred;

    /** Every train on this line, with its platform index: [train, track] */
    static java.util.List<Object[]> lineTrains(net.minecraft.server.MinecraftServer s) throws Throwable {
        BuilderJob j = BuilderJob.of(s);
        Class<?> create = Class.forName(P + "Create");
        Class<?> mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
        Class<?> train = Class.forName(P + "content.trains.entity.Train");
        Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
        Class<?> ept = Class.forName(P + "content.trains.graph.EdgePointType");
        Class<?> sbe = Class.forName(P + "content.trains.signal.SingleBlockEntityEdgePoint");
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        Object railways = pub.findStaticGetter(create, "RAILWAYS", mgr).invoke();
        Map<?, ?> trains = (Map<?, ?>) pub.findGetter(mgr, "trains", Map.class).invoke(railways);
        Object stationType = pub.findStaticGetter(ept, "STATION", ept).invoke();
        MethodHandle bePos = pub.findGetter(sbe, "blockEntityPos", BlockPos.class);
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        for (Object t : new java.util.ArrayList<>(trains.values())) {
            Object graph = pub.findGetter(train, "graph", graphCls).invoke(t);
            if (graph == null) continue;
            java.util.Collection<?> pts = (java.util.Collection<?>) virt(graphCls, "getPoints", java.util.Collection.class, ept).invoke(graph, stationType);
            for (int k = 0; k < j.trackCount(); k++) {
                java.util.List<BuilderJob.Station> mk = j.mains(k);
                if (mk.isEmpty()) continue;
                BlockPos w = mk.get(0).pos();
                boolean on = false;
                for (Object st : pts) if (w.equals(bePos.invoke(st))) { on = true; break; }
                if (on) { out.add(new Object[]{t, k}); break; }
            }
        }
        return out;
    }

    /** Safety: send every train back to the first station and park it there (Start resumes). */
    /**
     * Night break: every train finishes its trip to the first station (the interchange) and stays there. Its schedule is
     * cut right after the next visit to that station - the list doesn't always end there (platform 3 runs the other
     * way round: its list ends part-way down the line, which left it parked at a middle station all night).
     */
    static int lastTrains(net.minecraft.server.MinecraftServer s) {
        int n = 0;
        try {
            BuilderJob j = BuilderJob.of(s);
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
            Class<?> entryCls = Class.forName(P + "content.trains.schedule.ScheduleEntry");
            Class<?> instrBase = Class.forName(P + "content.trains.schedule.destination.ScheduleInstruction");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle getData = pub.findVirtual(Class.forName(P + "content.trains.schedule.ScheduleDataEntry"), "getData", MethodType.methodType(CompoundTag.class));
            MethodHandle instr = pub.findGetter(entryCls, "instruction", instrBase);
            MethodHandle entryGet = pub.findGetter(runtimeCls, "currentEntry", int.class), entrySet = pub.findSetter(runtimeCls, "currentEntry", int.class);
            for (Object[] tk : lineTrains(s)) {
                int k = (int) tk[1];
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(tk[0]);
                Object sch = virt(runtimeCls, "getSchedule", scheduleCls).invoke(runtime);
                if (sch == null) continue;
                pub.findSetter(scheduleCls, "cyclic", boolean.class).invoke(sch, false);   // run to the end of the list once more
                n++;
                if (j.mains(k).isEmpty()) continue;
                String home = j.mains(k).get(0).createName();
                @SuppressWarnings("unchecked")
                java.util.List<Object> entries = (java.util.List<Object>) pub.findGetter(scheduleCls, "entries", java.util.List.class).invoke(sch);
                int size = entries.size(), cur = (int) entryGet.invoke(runtime);
                if (size == 0 || cur < 0 || cur >= size) continue;
                int at = -1;   // the next visit to the interchange, from the stop it's on / heading to now (wrapping round)
                for (int i = 0; i < size && at < 0; i++) {
                    int idx = (cur + i) % size;
                    if (home.equals(((CompoundTag) getData.invoke(instr.invoke(entries.get(idx)))).getString("Text"))) at = idx;
                }
                if (at < 0) continue;
                // same entry objects in trip order, ending at the interchange: what it's doing right now doesn't change
                java.util.List<Object> trip = new java.util.ArrayList<>();
                for (int idx = cur; ; idx = (idx + 1) % size) { trip.add(entries.get(idx)); if (idx == at) break; }
                entries.clear();
                entries.addAll(trip);
                entrySet.invoke(runtime, 0);
            }
        } catch (Throwable e) {
            LOG.warn("[Maglev] couldn't set the last trains: {}", e.toString());
        }
        return n;
    }

    /**
     * Switch one main-line platform's train on or off. Off: it finishes the trip to the interchange and stays there
     * (boards stop showing it). On: it gets its autopilot back straight away if the line is running.
     */
    public static int setService(CommandSourceStack src, int track, boolean on) {
        BuilderJob j = BuilderJob.of(src.getServer());
        int bit = 1 << track;
        if (!on && ((j.mainOff | bit) & 0b111) == 0b111) { src.sendFailure(Component.literal("At least one main-line train has to run.")); return 0; }
        j.mainOff = on ? j.mainOff & ~bit : j.mainOff | bit;
        j.setDirty();
        boolean running = j.autopilotOn() && !j.halted && !j.nightParked && j.isFinished();
        if (running && on) startTrack(src.withSuppressedOutput(), j, track, true);
        else if (running) parkTrack(src.getServer(), j, track);
        src.sendSuccess(() -> Component.literal("Platform " + (track + 1) + " train " + (on ? "runs" + (running ? " again" : " when the line starts")
                : "is switched off" + (running ? " - it heads back to " + j.mains(0).get(0).name + " and parks there" : "")) + ".").withStyle(ChatFormatting.AQUA), true);
        return 1;
    }

    /** send one platform's train(s) home and leave them parked there */
    static void parkTrack(net.minecraft.server.MinecraftServer s, BuilderJob j, int track) {
        try {
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            for (Object[] tk : lineTrains(s)) {
                if ((int) tk[1] != track || j.mains(track).isEmpty()) continue;
                String home = j.mains(track).get(0).createName();
                String snbt = "{Entries:[{Instruction:{Id:\"create:destination\",Data:{Text:\"" + home + "\"}},Conditions:[[{Id:\"create:delay\",Data:{Value:5,TimeUnit:1}}]]}],Cyclic:0b}";
                Object schedule = pub.findStatic(scheduleCls, "fromTag", MethodType.methodType(scheduleCls, HolderLookup.Provider.class, CompoundTag.class))
                        .invoke(s.overworld().registryAccess(), TagParser.parseTag(snbt));
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(tk[0]);
                virt(runtimeCls, "setSchedule", void.class, scheduleCls, boolean.class).invoke(runtime, schedule, false);
            }
        } catch (Throwable e) {
            LOG.warn("[Maglev] couldn't park platform {}: {}", track + 1, e.toString());
        }
    }

    public static int returnAll(CommandSourceStack src) {
        BuilderJob.setHalted(src.getServer(), false);   // they have to move to get back
        try {
            BuilderJob j = BuilderJob.of(src.getServer());
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            int n = 0;
            for (Object[] tk : lineTrains(src.getServer())) {
                int k = (int) tk[1];
                String home = j.mains(k).get(0).createName();
                String snbt = "{Entries:[{Instruction:{Id:\"create:destination\",Data:{Text:\"" + home + "\"}},Conditions:[[{Id:\"create:delay\",Data:{Value:5,TimeUnit:1}}]]}],Cyclic:0b}";
                Object schedule = pub.findStatic(scheduleCls, "fromTag", MethodType.methodType(scheduleCls, HolderLookup.Provider.class, CompoundTag.class))
                        .invoke(src.getServer().overworld().registryAccess(), TagParser.parseTag(snbt));
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(tk[0]);
                virt(runtimeCls, "setSchedule", void.class, scheduleCls, boolean.class).invoke(runtime, schedule, false);
                n++;
            }
            BuilderJob.setAutopilot(src.getServer(), false);
            int count = n;
            src.sendSuccess(() -> Component.literal(count + " train" + (count == 1 ? "" : "s") + " returning to the first station. Press Start when you want them running again.")
                    .withStyle(ChatFormatting.AQUA), true);
            return 1;
        } catch (Throwable ex) {
            src.sendFailure(Component.literal("Couldn't return the trains: " + ex));
            return 0;
        }
    }

    /**
     * Autopilot watchdog (every 5 s while the autopilot is on): a train that lost its schedule gets it back, and a
     * train Create thinks has no driver gets its conductors back (our trains always have one at each end).
     */
    static void watchdog(net.minecraft.server.MinecraftServer s, BuilderJob j) {
        try {
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
            Class<?> carriageCls = Class.forName(P + "content.trains.entity.Carriage");
            Class<?> couple = Class.forName("net.createmod.catnip.data.Couple");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            CommandSourceStack quiet = s.createCommandSourceStack().withSuppressedOutput().withPermission(2);
            for (Object[] tk : lineTrains(s)) {
                Object t = tk[0];
                int k = (int) tk[1];
                if (j.isOff(k)) continue;   // switched off: it stays parked at the interchange
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(t);
                if (pub.findGetter(runtimeCls, "paused", boolean.class).invoke(runtime) instanceof Boolean pz && pz) continue;   // someone is driving / stopped on purpose
                if (virt(runtimeCls, "getSchedule", scheduleCls).invoke(runtime) == null) {
                    LOG.info("[Maglev] watchdog: platform {} train lost its autopilot - restoring it", k + 1);
                    startTrack(quiet, j, k, true);
                    continue;
                }
                boolean fwd = (boolean) virt(train, "hasForwardConductor", boolean.class).invoke(t);
                boolean bwd = (boolean) virt(train, "hasBackwardConductor", boolean.class).invoke(t);
                if (!fwd || !bwd) {   // our trains have a conductor in each end cab - both must count, or they can't turn back
                    java.util.List<?> cars = (java.util.List<?>) pub.findGetter(train, "carriages", java.util.List.class).invoke(t);
                    if (cars.isEmpty()) continue;
                    Object both = pub.findStatic(couple, "create", MethodType.methodType(couple, Object.class, Object.class)).invoke((Object) true, (Object) true);
                    // both end cars: a car whose entity is loaded gets re-checked by Create, the other keeps this
                    MethodHandle set = pub.findSetter(carriageCls, "presentConductors", couple);
                    set.invoke(cars.get(0), both);
                    set.invoke(cars.get(cars.size() - 1), both);
                    LOG.info("[Maglev] watchdog: platform {} train was missing its {} driver - restored", k + 1, !fwd && !bwd ? "front and rear" : !fwd ? "front" : "rear");
                }
            }
        } catch (Throwable ex) {
            LOG.warn("[Maglev] watchdog skipped: {}", ex.toString());
        }
    }

    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();

    /** Safety: stop (pause) or resume every autopilot on this line. */
    /** Stop all is on: pause every train on the line and cancel where it was going (anything that re-applied a schedule un-pauses it) */
    static void holdAll(net.minecraft.server.MinecraftServer s) {
        try {
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> nav = Class.forName(P + "content.trains.entity.Navigation");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle paused = pub.findGetter(runtimeCls, "paused", boolean.class), setPaused = pub.findSetter(runtimeCls, "paused", boolean.class);
            for (Object[] tk : lineTrains(s)) {
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(tk[0]);
                if ((boolean) paused.invoke(runtime)) continue;
                setPaused.invoke(runtime, true);
                virt(nav, "cancelNavigation", void.class).invoke(pub.findGetter(train, "navigation", nav).invoke(tk[0]));
                LOG.info("[Maglev] Stop all: platform {} train had started again - stopped it", (int) tk[1] + 1);
            }
        } catch (Throwable ex) {
            LOG.warn("[Maglev] couldn't hold the trains: {}", ex.toString());
        }
    }

    public static int halt(CommandSourceStack src, boolean stop) {
        BuilderJob.setHalted(src.getServer(), stop);
        try {
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
            Class<?> nav = Class.forName(P + "content.trains.entity.Navigation");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            int n = 0;
            for (Object[] tk : lineTrains(src.getServer())) {
                Object runtime = pub.findGetter(train, "runtime", runtimeCls).invoke(tk[0]);
                pub.findSetter(runtimeCls, "paused", boolean.class).invoke(runtime, stop);
                if (stop) virt(nav, "cancelNavigation", void.class).invoke(pub.findGetter(train, "navigation", nav).invoke(tk[0]));
                n++;
            }
            BuilderJob.setAutopilot(src.getServer(), !stop);
            int count = n;
            src.sendSuccess(() -> Component.literal(stop ? "Stopped " + count + " train(s). Resume to continue." : "Resumed " + count + " train(s).")
                    .withStyle(stop ? ChatFormatting.YELLOW : ChatFormatting.GREEN), true);
            return 1;
        } catch (Throwable ex) {
            src.sendFailure(Component.literal("Couldn't change the trains: " + ex));
            return 0;
        }
    }

    /** New train length on a finished line: delete the trains, move the stops, put new trains at the first station. */
    public static int resize(CommandSourceStack src, int cars) {
        BuilderJob j = BuilderJob.of(src.getServer());
        if (!j.isFinished()) { src.sendFailure(Component.literal("Wait until the line is finished.")); return 0; }
        int max = j.maxCarsAllowed();
        if (cars > max) { src.sendFailure(Component.literal("Stations on this line are too close together for more than " + max + " cars. Use Rebuild with a longer line for longer trains.")); return 0; }
        boolean wasRunning = j.autopilotOn() && !j.halted;
        try { deleteTrains(src.getServer()); } catch (Throwable ex) { src.sendFailure(Component.literal("Couldn't remove the old trains: " + ex)); return 0; }
        String err = BuilderJob.resize(src.getServer(), cars);
        if (err != null) { src.sendFailure(Component.literal(err)); return 0; }
        j.planCars = cars;   // the plan follows too
        if (wasRunning) {   // they were running: send the new trains off by themselves once the stations have moved
            retrySrc = src; retries = 0; retryAt = src.getServer().getTickCount() + 100;
            src.sendSuccess(() -> Component.literal("Trains are now " + cars + " cars long - they'll set off again in a few seconds.").withStyle(ChatFormatting.GREEN), true);
        } else src.sendSuccess(() -> Component.literal("New " + cars + "-car trains are waiting at " + j.mains(0).get(0).name + ". Press Start to send them off.").withStyle(ChatFormatting.GREEN), true);
        return 1;
    }

    /** delete every train on this line (loaded carriages too); returns how many */
    static int deleteTrains(net.minecraft.server.MinecraftServer s) throws Throwable {
        Class<?> train = Class.forName(P + "content.trains.entity.Train");
        Class<?> cce = Class.forName(P + "content.trains.entity.CarriageContraptionEntity");
        Class<?> carriageCls = Class.forName(P + "content.trains.entity.Carriage");
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        MethodHandle getCarriage = pub.findVirtual(cce, "getCarriage", MethodType.methodType(carriageCls));
        MethodHandle carTrain = pub.findGetter(carriageCls, "train", train);
        java.util.Set<Object> mine = new java.util.HashSet<>();
        for (Object[] tk : lineTrains(s)) mine.add(tk[0]);
        for (Entity e : s.overworld().getAllEntities()) {   // carriages that are loaded right now
            if (!cce.isInstance(e)) continue;
            Object c = getCarriage.invoke(e);
            if (c != null && mine.contains(carTrain.invoke(c))) e.discard();
        }
        for (Object t : mine) pub.findSetter(train, "invalid", boolean.class).invoke(t, true);   // Create drops invalid trains
        BuilderJob.setAutopilot(s, false);
        return mine.size();
    }

    /** Rebuild: delete the trains, clear the whole line quickly, then build it again in the same place (current plan). */
    public static int rebuild(CommandSourceStack src) {
        try {
            int n = deleteTrains(src.getServer());
            String err = BuilderJob.startRebuild(src.getServer());
            if (err != null) { src.sendFailure(Component.literal(err)); return 0; }
            src.sendSuccess(() -> Component.literal("Removed " + n + " train(s) - clearing and rebuilding the line.").withStyle(ChatFormatting.YELLOW), true);
            return 1;
        } catch (Throwable ex) {
            src.sendFailure(Component.literal("Couldn't rebuild: " + ex));
            return 0;
        }
    }

    /** Remove the line: delete its trains, then BuilderJob clears the blocks piece by piece. */
    public static int remove(CommandSourceStack src) {
        try {
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> cce = Class.forName(P + "content.trains.entity.CarriageContraptionEntity");
            Class<?> carriageCls = Class.forName(P + "content.trains.entity.Carriage");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle getCarriage = pub.findVirtual(cce, "getCarriage", MethodType.methodType(carriageCls));
            MethodHandle carTrain = pub.findGetter(carriageCls, "train", train);
            java.util.List<Object[]> ts = lineTrains(src.getServer());
            java.util.Set<Object> mine = new java.util.HashSet<>();
            for (Object[] tk : ts) mine.add(tk[0]);
            ServerLevel lvl = src.getServer().overworld();
            for (Entity e : lvl.getAllEntities()) {   // carriages that are loaded right now
                if (!cce.isInstance(e)) continue;
                Object c = getCarriage.invoke(e);
                if (c != null && mine.contains(carTrain.invoke(c))) e.discard();
            }
            for (Object t : mine) pub.findSetter(train, "invalid", boolean.class).invoke(t, true);   // Create drops invalid trains
            String err = BuilderJob.startRemoval(src.getServer());
            if (err != null) { src.sendFailure(Component.literal(err)); return 0; }
            src.sendSuccess(() -> Component.literal("Removed " + mine.size() + " train(s); clearing the track now.").withStyle(ChatFormatting.YELLOW), true);
            return 1;
        } catch (Throwable ex) {
            src.sendFailure(Component.literal("Couldn't remove the line: " + ex));
            return 0;
        }
    }

    private static MethodHandle virt(Class<?> c, String name, Class<?> ret, Class<?>... args) throws ReflectiveOperationException {
        return MethodHandles.publicLookup().findVirtual(c, name, MethodType.methodType(ret, args));
    }
}
