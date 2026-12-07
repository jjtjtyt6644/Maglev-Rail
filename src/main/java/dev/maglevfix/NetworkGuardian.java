package dev.maglevfix;

import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Keeps the line's Create track network whole, so trains never get stuck and always find their stations.
 *
 * Create only links a track block into its network when that block's chunk is ticking, and a station only registers
 * once its block entity has ticked. Build chunks are let go after a few seconds, so a piece placed during lag can stay
 * unlinked (the network is split: trains stop at the gap) and a station can stay unregistered ("can't find station").
 *
 *  1. Load sweep - after a build and on every server start: walks each route in small windows, keeping each window
 *     ticking for a moment so pending track links and station bindings run. Loads only; never touches track.
 *  2. Health check every 30 s - per train: is every station of its schedule in ITS network? If not, the stations are
 *     bound again; if that doesn't do it and the train is standing still, that train's track is relinked (Create's own
 *     "rail added" logic, every 8 blocks, never near a train).
 *  3. Chunks around every train stay loaded (arrivals, doors, riders), and optionally the whole line (Settings).
 */
final class NetworkGuardian {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String P = "com.simibubi.create.";
    private static final int WIN = 128;          // blocks of route per sweep window
    private static final int SETTLE = 30;        // ticks a window stays ticking (block ticks, station block entities)

    static final TicketType<ChunkPos> TRAIN_TICKET = TicketType.create("maglev_train", java.util.Comparator.comparingLong(ChunkPos::toLong), 60);
    static final TicketType<ChunkPos> LINE_TICKET = TicketType.create("maglev_line", java.util.Comparator.comparingLong(ChunkPos::toLong), 100);

    private static final class Sweep {
        Route r; int u, end, span; int[] trackVs; boolean relink; String why; int track = -1; int settleUntil = -1;
    }
    private static final java.util.ArrayDeque<Sweep> queue = new java.util.ArrayDeque<>();
    private static Sweep cur;
    private static boolean wasFinished, startSweepDone;
    private static final java.util.Map<Integer, Integer> misses = new java.util.HashMap<>();
    private static MinecraftServer server;

    private NetworkGuardian() {}

    // ------------------------------------------------------------------ requests
    /** load-sweep every route (relink = also re-run Create's rail linking, away from trains) */
    static void requestAll(BuilderJob j, boolean relink, String why) {
        for (int k = 0; k < j.trackCount(); k++) {
            if (k > 0 && k < BuilderJob.TRACKS && !relink) continue;   // the main tracks share one route: sweep it once
            request(j, k, relink, why);
        }
    }

    /** sweep one platform's route (for the main line, relink only touches that platform's own track) */
    static void request(BuilderJob j, int track, boolean relink, String why) {
        for (Sweep q : queue) if (q.track == track && q.relink == relink) return;
        if (cur != null && cur.track == track && cur.relink == relink) return;
        Sweep sw = new Sweep();
        sw.track = track; sw.relink = relink; sw.why = why;
        if (track < BuilderJob.TRACKS) {
            sw.r = j.route; sw.end = j.mainEnd(); sw.span = BuilderJob.Z_SPAN_PUBLIC;
            sw.trackVs = relink ? new int[]{6 + BuilderJob.DZ * track} : new int[0];
        } else {
            BuilderJob.Branch b = null;
            for (BuilderJob.Branch x : j.branches) if (x.track() == track) b = x;
            if (b == null || b.route == null || b.phase < 2) return;
            sw.r = b.route; sw.end = b.x; sw.span = b.route.span();
            sw.trackVs = relink ? new int[]{6} : new int[0];
        }
        sw.u = -8;
        queue.add(sw);
    }

    // ------------------------------------------------------------------ tick
    static void tick(MinecraftServer s, BuilderJob j) {
        if (server != s) { queue.clear(); cur = null; misses.clear(); wasFinished = false; startSweepDone = false; carriagesOf = null; trainsMap = null; knownTrack.clear(); }   // another world
        server = s;
        if (!j.hasLine()) { queue.clear(); cur = null; misses.clear(); wasFinished = false; return; }
        ServerLevel lvl = j.levelOf(s);
        if (lvl == null) return;
        boolean fin = j.isFinished();
        if (fin && (!wasFinished || !startSweepDone)) {   // just finished building, or the server just started
            startSweepDone = true;
            requestAll(j, false, wasFinished ? "server start" : "line finished");
        }
        wasFinished = fin;
        int t = s.getTickCount();
        if (t % 5 == 0 && !busy(s)) sweepStep(s, lvl, j);                 // background work waits while the server is busy
        if (fin && t % 100 == 50 && (cur == null || !cur.relink)) healthCheck(s, j);   // every 5 s - cheap (reads Create's data only)
        if (t % 20 == 0 && MaglevConfig.TRAIN_CHUNKS.get()) { java.util.List<TrainInfo> ti = trainInfos(); trainChunks(lvl, ti); if (!busy(s)) aheadChunks(lvl, j, ti); }
        if (fin && t % 40 == 0 && MaglevConfig.KEEP_LOADED.get()) keepLine(lvl, j);
    }

    /** the server is struggling (average tick over 35 ms): background loading waits */
    static boolean busy(MinecraftServer s) { return s.getAverageTickTimeNanos() / 1_000_000.0 > 35; }

    private static void sweepStep(MinecraftServer s, ServerLevel lvl, BuilderJob j) {
        if (cur == null) {
            cur = queue.poll();
            if (cur == null) return;
            LOG.info("[Maglev] network check ({}): {} {}", cur.why, cur.relink ? "relinking" : "loading", cur.track < BuilderJob.TRACKS ? (cur.relink ? "platform " + (cur.track + 1) : "the main line") : j.lineName(cur.track));
        }
        Sweep sw = cur;
        int u1 = Math.min(sw.u + WIN, sw.end + 16);
        if (sw.settleUntil < 0) {
            boolean[] ok = {true};
            sw.r.chunks(sw.u, u1, -3, sw.span + 1, (cx, cz) -> { BuilderJob.force(lvl, cx, cz, true); if (!BuilderJob.ready(lvl, cx, cz)) ok[0] = false; });
            if (!ok[0]) return;   // still loading - never touch a chunk that isn't in yet
            if (sw.relink && sw.trackVs.length > 0) relink(lvl, sw, u1);
            sw.settleUntil = s.getTickCount() + SETTLE;
            return;
        }
        if (s.getTickCount() < sw.settleUntil) return;
        sw.settleUntil = -1;
        sw.u += WIN;
        if (sw.u > sw.end + 16) {
            LOG.info("[Maglev] network check done ({})", sw.why);
            if (sw.relink) misses.remove(sw.track);
            cur = null;
        }
    }

    // ------------------------------------------------------------------ relink (Create's own rail-added logic)
    private static MethodHandle onRailAdded;
    private static net.minecraft.world.level.block.Block trackBlock;

    private static void relink(ServerLevel lvl, Sweep sw, int u1) {
        try {
            if (onRailAdded == null) {
                Class<?> prop = Class.forName(P + "content.trains.track.TrackPropagator");
                onRailAdded = MethodHandles.publicLookup().findStatic(prop, "onRailAdded", MethodType.methodType(Class.forName(P + "content.trains.graph.TrackGraph"),
                        net.minecraft.world.level.LevelAccessor.class, BlockPos.class, BlockState.class));
                trackBlock = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("create", "track"));
            }
            // the only train on this track is this platform's own: a stuck (standing) train is repaired right up to
            // where it stands; a moving one is kept clear of (96 blocks), so nothing is relinked under a running train
            java.util.List<Vec3> keepClear = new java.util.ArrayList<>();
            for (TrainInfo ti : trainInfos()) if (ti.track == sw.track && Math.abs(ti.speed) > 0.01) keepClear.addAll(ti.pts);
            int n = 0, filled = 0;
            for (int u = Math.max(0, sw.u); u < u1; u++) {
                if (sw.r.cornerAt(u) >= 0) continue;   // curves hang off the track blocks at their ends
                for (int v : sw.trackVs) {
                    BlockPos p = sw.r.at(u, 0, v);
                    boolean near = false;
                    for (Vec3 tp : keepClear) if (tp.distanceToSqr(p.getX(), p.getY(), p.getZ()) < 96 * 96) { near = true; break; }
                    if (near) continue;
                    BlockState st = lvl.getBlockState(p);
                    if (!st.is(trackBlock)) {   // a hole in the track (track on both sides): put the block back
                        BlockState a = null, b = null;
                        for (int d = 1; d <= 3 && (a == null || b == null); d++) {
                            if (a == null && sw.r.cornerAt(u - d) < 0) { BlockState x = lvl.getBlockState(sw.r.at(u - d, 0, v)); if (x.is(trackBlock)) a = x; }
                            if (b == null && sw.r.cornerAt(u + d) < 0) { BlockState x = lvl.getBlockState(sw.r.at(u + d, 0, v)); if (x.is(trackBlock)) b = x; }
                        }
                        if (a == null || b == null) continue;   // the end of the line, not a hole
                        lvl.setBlock(p, a, 3);
                        onRailAdded.invoke((net.minecraft.world.level.LevelAccessor) lvl, p, a);
                        filled++;
                        continue;
                    }
                    if (u % 8 != 0) continue;   // relinking every 8th block covers the whole stretch
                    onRailAdded.invoke((net.minecraft.world.level.LevelAccessor) lvl, p, st);
                    n++;
                }
            }
            if (filled > 0) LOG.info("[Maglev] put back {} missing track block(s) at u {}..{}", filled, sw.u, u1);
            if (n > 0) LOG.debug("[Maglev] relinked {} track spots at u {}..{}", n, sw.u, u1);
        } catch (Throwable e) {
            LOG.warn("[Maglev] couldn't relink the track: {}", e.toString());
            sw.relink = false;
        }
    }

    // ------------------------------------------------------------------ which train is which
    /** train id -> platform, remembered: a train cut off by a gap can't be recognised from its network any more,
     *  and that is exactly the train that needs help */
    private static final java.util.Map<java.util.UUID, Integer> knownTrack = new java.util.HashMap<>();
    private static MethodHandle trainsMap, trainId;

    /** every train of this line as {train, platform}: recognised now, or remembered from before */
    static java.util.List<Object[]> ourTrains(MinecraftServer s) throws Throwable {
        java.util.List<Object[]> out = MaglevStart.lineTrains(s);
        if (trainsMap == null) {
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Class<?> create = Class.forName(P + "Create"), mgr = Class.forName(P + "content.trains.GlobalRailwayManager"), train = Class.forName(P + "content.trains.entity.Train");
            Object railways = pub.findStaticGetter(create, "RAILWAYS", mgr).invoke();
            trainsMap = pub.findGetter(mgr, "trains", java.util.Map.class).bindTo(railways);
            trainId = pub.findGetter(train, "id", java.util.UUID.class);
        }
        java.util.Set<Object> seen = new java.util.HashSet<>();
        for (Object[] tk : out) { knownTrack.put((java.util.UUID) trainId.invoke(tk[0]), (Integer) tk[1]); seen.add(tk[0]); }
        java.util.Map<?, ?> all = (java.util.Map<?, ?>) trainsMap.invoke();
        knownTrack.keySet().retainAll(all.keySet());   // trains that are gone
        for (Object t : all.values()) {
            if (seen.contains(t)) continue;
            Integer k = knownTrack.get((java.util.UUID) trainId.invoke(t));
            if (k != null) out.add(new Object[]{t, k});
        }
        return out;
    }

    // ------------------------------------------------------------------ health check
    private static void healthCheck(MinecraftServer s, BuilderJob j) {
        try {
            Class<?> train = Class.forName(P + "content.trains.entity.Train");
            Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph"), ept = Class.forName(P + "content.trains.graph.EdgePointType");
            Class<?> gs = Class.forName(P + "content.trains.station.GlobalStation");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle graphOf = pub.findGetter(train, "graph", graphCls), name = pub.findGetter(gs, "name", String.class);
            MethodHandle points = pub.findVirtual(graphCls, "getPoints", MethodType.methodType(java.util.Collection.class, ept));
            MethodHandle speed = pub.findGetter(train, "speed", double.class);
            Object stationType = pub.findStaticGetter(ept, "STATION", ept).invoke();
            for (Object[] tk : ourTrains(s)) {
                Object t = tk[0];
                int track = (int) tk[1];
                Object graph = graphOf.invoke(t);
                java.util.Set<String> have = new java.util.HashSet<>();
                if (graph != null) for (Object st : (java.util.Collection<?>) points.invoke(graph, stationType)) have.add((String) name.invoke(st));
                java.util.List<String> want = MaglevMenu.scheduleOrder(j, track);
                java.util.List<String> missing = new java.util.ArrayList<>();
                for (String w : want) if (!have.contains(w)) missing.add(w);
                if (missing.isEmpty()) { misses.remove(track); continue; }
                int m = misses.merge(track, 1, Integer::sum);
                // 1st and 2nd time: bind those stations again (loads their area until Create has them)
                for (BuilderJob.Station st : j.stations) if (missing.contains(st.createName())) st.named = false;
                j.setDirty();
                if (m == 1 || m % 6 == 0) LOG.info("[Maglev] network check: platform {} can't reach {} - binding the station{} again", track + 1, missing, missing.size() == 1 ? "" : "s");
                // 3rd time and the train is standing: its track is split somewhere - relink it
                if (m >= 4 && Math.abs((double) speed.invoke(t)) < 0.01) {
                    request(j, track, true, "platform " + (track + 1) + " can't reach " + missing.get(0));
                    if (!queue.isEmpty() && queue.peekLast().track == track) queue.addFirst(queue.pollLast());   // repairs go first
                    if (cur != null && !cur.relink) { queue.addLast(cur); cur = null; }   // a plain load sweep waits
                    misses.put(track, 0);
                    s.getPlayerList().broadcastSystemMessage(Component.literal("[Maglev] Repairing platform " + (track + 1) + ": relinking its track to " + missing.get(0) + "...")
                            .withStyle(ChatFormatting.GRAY), false);
                }
            }
        } catch (Throwable e) {
            LOG.warn("[Maglev] network check failed: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ loaders
    private static MethodHandle carriagesOf, leading, trailing, posOf, graphOfTrain;

    static final TicketType<ChunkPos> AHEAD_TICKET = TicketType.create("maglev_ahead", java.util.Comparator.comparingLong(ChunkPos::toLong), 60);
    private static final int AHEAD_BUDGET = 24;   // new chunks loaded ahead of trains per second, all trains together

    private static final class TrainInfo { int track; double speed; Vec3 head, tail; final java.util.List<Vec3> pts = new java.util.ArrayList<>(); }
    private static MethodHandle speedOf;

    /** every line train: its platform, speed, the end it's heading for (head), the other end, and all carriage ends */
    private static java.util.List<TrainInfo> trainInfos() {
        java.util.List<TrainInfo> out = new java.util.ArrayList<>();
        if (server == null) return out;
        try {
            trainPoints();   // makes sure the handles exist
            if (speedOf == null) speedOf = MethodHandles.publicLookup().findGetter(Class.forName(P + "content.trains.entity.Train"), "speed", double.class);
            for (Object[] tk : ourTrains(server)) {
                Object g = graphOfTrain.invoke(tk[0]);
                if (g == null) continue;
                TrainInfo ti = new TrainInfo();
                ti.track = (int) tk[1];
                ti.speed = (double) speedOf.invoke(tk[0]);
                java.util.List<?> cars = (java.util.List<?>) carriagesOf.invoke(tk[0]);
                if (cars.isEmpty()) continue;
                for (Object c : cars) {
                    try { ti.pts.add((Vec3) posOf.invoke(leading.invoke(c), g)); ti.pts.add((Vec3) posOf.invoke(trailing.invoke(c), g)); } catch (Throwable ignored) {}
                }
                try {
                    Vec3 front = (Vec3) posOf.invoke(leading.invoke(cars.get(0)), g), back = (Vec3) posOf.invoke(trailing.invoke(cars.get(cars.size() - 1)), g);
                    ti.head = ti.speed >= 0 ? front : back; ti.tail = ti.speed >= 0 ? back : front;   // positive speed = carriage 0 leads
                } catch (Throwable ignored) {}
                out.add(ti);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** load the chunks a moving train is about to enter (up to ~3 s ahead), within a small budget per second */
    private static void aheadChunks(ServerLevel lvl, BuilderJob j, java.util.List<TrainInfo> infos) {
        int budget = AHEAD_BUDGET;
        java.util.Set<Long> seen = new java.util.HashSet<>();
        infos.sort(java.util.Comparator.comparingDouble(ti -> -Math.abs(ti.speed)));   // fastest first
        for (TrainInfo ti : infos) {
            if (ti.head == null || Math.abs(ti.speed) < 0.05) continue;
            Route r = j.routeFor(ti.track);
            int end = j.trackEnd(ti.track), v = ti.track < BuilderJob.TRACKS ? 6 + BuilderJob.DZ * ti.track : 6;
            double uh = r.uvAny(ti.head.x, ti.head.z)[0], ut = r.uvAny(ti.tail.x, ti.tail.z)[0];
            if (Math.abs(uh - ut) < 1) continue;
            int dir = uh > ut ? 1 : -1;
            double ahead = Math.min(240, Math.abs(ti.speed) * 20 * 3 + 48);
            for (int d = 16; d <= ahead; d += 16) {
                double u = uh + dir * d;
                if (u < -8 || u > end + 16) break;
                Vec3 p = r.point(u, 0, v);
                ChunkPos cp = new ChunkPos(BlockPos.containing(p));
                if (!seen.add(cp.toLong())) continue;
                if (BuilderJob.ready(lvl, cp.x, cp.z)) lvl.getChunkSource().addRegionTicket(AHEAD_TICKET, cp, 0, cp);   // already in: just keep it
                else if (budget-- > 0) lvl.getChunkSource().addRegionTicket(AHEAD_TICKET, cp, 0, cp);
            }
        }
    }

    /** world positions of both ends of every carriage of every train */
    private static java.util.List<Vec3> trainPoints() {
        java.util.List<Vec3> out = new java.util.ArrayList<>();
        if (server == null) return out;
        try {
            if (carriagesOf == null) {
                Class<?> train = Class.forName(P + "content.trains.entity.Train"), car = Class.forName(P + "content.trains.entity.Carriage");
                Class<?> tp = Class.forName(P + "content.trains.entity.TravellingPoint"), graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
                MethodHandles.Lookup pub = MethodHandles.publicLookup();
                carriagesOf = pub.findGetter(train, "carriages", java.util.List.class);
                graphOfTrain = pub.findGetter(train, "graph", graphCls);
                leading = pub.findVirtual(car, "getLeadingPoint", MethodType.methodType(tp));
                trailing = pub.findVirtual(car, "getTrailingPoint", MethodType.methodType(tp));
                posOf = pub.findVirtual(tp, "getPosition", MethodType.methodType(Vec3.class, graphCls));
            }
            for (Object[] tk : ourTrains(server)) {
                Object g = graphOfTrain.invoke(tk[0]);
                if (g == null) continue;
                for (Object c : (java.util.List<?>) carriagesOf.invoke(tk[0])) {
                    try {
                        out.add((Vec3) posOf.invoke(leading.invoke(c), g));
                        out.add((Vec3) posOf.invoke(trailing.invoke(c), g));
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** keep the chunks around every train ticking (centre entity-ticking, neighbours block-ticking) */
    private static void trainChunks(ServerLevel lvl, java.util.List<TrainInfo> infos) {
        java.util.Set<Long> done = new java.util.HashSet<>();
        java.util.List<Vec3> pts = new java.util.ArrayList<>();
        for (TrainInfo ti : infos) pts.addAll(ti.pts);
        for (Vec3 p : pts) {
            ChunkPos cp = new ChunkPos(BlockPos.containing(p));
            if (!done.add(cp.toLong())) continue;
            lvl.getChunkSource().addRegionTicket(TRAIN_TICKET, cp, 2, cp);
        }
    }

    /** optional: keep the whole line loaded (stations and track always ticking) - heavy on big networks */
    private static void keepLine(ServerLevel lvl, BuilderJob j) {
        java.util.Set<Long> done = new java.util.HashSet<>();
        java.util.function.BiConsumer<Integer, Integer> add = (cx, cz) -> {
            ChunkPos cp = new ChunkPos(cx, cz);
            if (done.add(cp.toLong())) lvl.getChunkSource().addRegionTicket(LINE_TICKET, cp, 1, cp);
        };
        j.route.chunks(-8, j.mainEnd() + 16, -1, BuilderJob.Z_SPAN_PUBLIC, add);
        for (BuilderJob.Branch b : j.branches) if (b.route != null && b.phase >= 2) b.route.chunks(-8, b.x + 16, -1, b.route.span(), add);
    }

    /** /maglev relink: check and relink everything now (away from moving trains) */
    static int relinkCommand(net.minecraft.commands.CommandSourceStack src) {
        BuilderJob j = BuilderJob.of(src.getServer());
        if (!j.hasLine()) {
            java.util.Set<String> left = MaglevStart.knownStations();
            src.sendFailure(Component.literal("No maglev line yet." + (left == null || left.isEmpty() ? "" : " (Create still knows " + left.size() + " station(s): " + String.join(", ", left) + ")")));
            return 0;
        }
        requestAll(j, true, "relink command");
        src.sendSuccess(() -> Component.literal("Checking the whole network: every station is bound again and the track relinked, a bit at a time (see the server log).")
                .withStyle(ChatFormatting.AQUA), true);
        return 1;
    }
}
