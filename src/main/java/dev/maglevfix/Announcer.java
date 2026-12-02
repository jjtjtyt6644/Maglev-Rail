package dev.maglevfix;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Passenger information, like a real line:
 *  - riders: NEXT STOP / arriving in / speed, and at stations "doors close in N s";
 *  - platforms (everyone): where the train is now, when it reaches this platform, where it goes, door countdown;
 *  - safety: on autopilot above 30 b/s, anyone STANDING ON THE TRAIN FLOOR is sat down (Create can't keep a
 *    standing player inside a car that fast - they'd slip through the walls).
 * Players with the mod get the screen at the top (ScreenPayload); everyone else gets the action bar.
 */
public final class Announcer {
    private static final String P = "com.simibubi.create.";
    private static final double SAFE_SPEED = 30;   // blocks/s
    private static final int SEND_EVERY = 5;       // ticks between screen updates
    private static final Map<UUID, String> lastStop = new HashMap<>();
    private static final Map<UUID, String> chimed = new HashMap<>();
    private static final Map<UUID, Long> lastHum = new HashMap<>();
    private static final java.util.Set<UUID> riding = new java.util.HashSet<>();
    private static final Map<UUID, Integer> doorPing = new HashMap<>();
    /** Maglev Phone alerts: wake me up at this station (display name); 'warned' = the 'next stop' heads-up was sent */
    static final Map<UUID, String> alerts = new HashMap<>();
    private static final java.util.Set<UUID> warned = new java.util.HashSet<>();

    static int setAlert(net.minecraft.commands.CommandSourceStack src, String station) {
        if (!(src.getEntity() instanceof ServerPlayer p)) return 0;
        if (station == null || station.equalsIgnoreCase("off")) {
            alerts.remove(p.getUUID()); warned.remove(p.getUUID());
            src.sendSuccess(() -> Component.literal("☎ Stop alert off.").withStyle(ChatFormatting.GRAY), false);
            return 1;
        }
        BuilderJob j = BuilderJob.of(src.getServer());
        String match = null;
        for (BuilderJob.Station st : j.mains(0)) if (st.name.equalsIgnoreCase(station.trim())) match = st.name;
        if (match == null) { src.sendFailure(Component.literal("No station called " + station)); return 0; }
        alerts.put(p.getUUID(), match); warned.remove(p.getUUID());
        String m = match;
        src.sendSuccess(() -> Component.literal("☎ I'll tell you when your train reaches " + m + ".").withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    /** heads-up when the alert station is the next stop, and a loud alert when the train is there */
    private static void checkAlert(ServerPlayer p, Object train, Object here, Object dest) throws Throwable {
        String want = alerts.get(p.getUUID());
        if (want == null) return;
        if (here != null && disp(name.invoke(here)).equals(want)) {
            alerts.remove(p.getUUID()); warned.remove(p.getUUID());
            p.connection.send(new ClientboundSetTitlesAnimationPacket(5, 60, 15));
            p.connection.send(new ClientboundSetTitleTextPacket(Component.literal("☎ " + want).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)));
            p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("This is your stop - get off here").withStyle(ChatFormatting.WHITE)));
            for (int i = 0; i < 3; i++) p.playNotifySound(SoundEvents.NOTE_BLOCK_PLING.value(), SoundSource.MASTER, 1f, 1.2f + i * 0.2f);
        } else if (dest != null && disp(name.invoke(dest)).equals(want) && warned.add(p.getUUID())) {
            p.sendSystemMessage(Component.literal("☎ Next stop: " + want + " - your stop. Get ready!").withStyle(ChatFormatting.AQUA));
            p.playNotifySound(SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.MASTER, 0.8f, 1.4f);
        }
    }
    private static boolean broken;

    private static Class<?> cce, trainCls, gs, nav, runtimeCls, scheduleCls, contraptionCls, ace;
    private static MethodHandle getCarriage, carriageTrain, currentStation, navigation, destination, distance, name, speed,
            runtime, getSchedule, paused, currentEntry, state, condContext, getContraption, getBlocks, getSeats, getSeatMapping,
            addSitting, toGlobal, toLocal, railwaysGetter, trainsGetter, graphGetter, getPoints, bePos;
    private static Object stationType;

    private Announcer() {}

    private static void init() throws Throwable {
        if (cce != null) return;
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        cce = Class.forName(P + "content.trains.entity.CarriageContraptionEntity");
        ace = Class.forName(P + "content.contraptions.AbstractContraptionEntity");
        Class<?> carriageCls = Class.forName(P + "content.trains.entity.Carriage");
        trainCls = Class.forName(P + "content.trains.entity.Train");
        gs = Class.forName(P + "content.trains.station.GlobalStation");
        nav = Class.forName(P + "content.trains.entity.Navigation");
        runtimeCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime");
        scheduleCls = Class.forName(P + "content.trains.schedule.Schedule");
        contraptionCls = Class.forName(P + "content.contraptions.Contraption");
        Class<?> stateCls = Class.forName(P + "content.trains.schedule.ScheduleRuntime$State");
        Class<?> mgr = Class.forName(P + "content.trains.GlobalRailwayManager");
        Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
        Class<?> ept = Class.forName(P + "content.trains.graph.EdgePointType");
        getCarriage = pub.findVirtual(cce, "getCarriage", MethodType.methodType(carriageCls));
        carriageTrain = pub.findGetter(carriageCls, "train", trainCls);
        currentStation = pub.findVirtual(trainCls, "getCurrentStation", MethodType.methodType(gs));
        navigation = pub.findGetter(trainCls, "navigation", nav);
        destination = pub.findGetter(nav, "destination", gs);
        distance = pub.findGetter(nav, "distanceToDestination", double.class);
        name = pub.findGetter(gs, "name", String.class);
        speed = pub.findGetter(trainCls, "speed", double.class);
        runtime = pub.findGetter(trainCls, "runtime", runtimeCls);
        getSchedule = pub.findVirtual(runtimeCls, "getSchedule", MethodType.methodType(scheduleCls));
        paused = MethodHandles.privateLookupIn(runtimeCls, MethodHandles.lookup()).findGetter(runtimeCls, "paused", boolean.class);
        currentEntry = pub.findGetter(runtimeCls, "currentEntry", int.class);
        state = pub.findGetter(runtimeCls, "state", stateCls);
        condContext = pub.findGetter(runtimeCls, "conditionContext", List.class);
        getContraption = pub.findVirtual(ace, "getContraption", MethodType.methodType(contraptionCls));
        getBlocks = pub.findVirtual(contraptionCls, "getBlocks", MethodType.methodType(Map.class));
        getSeats = pub.findVirtual(contraptionCls, "getSeats", MethodType.methodType(List.class));
        getSeatMapping = pub.findVirtual(contraptionCls, "getSeatMapping", MethodType.methodType(Map.class));
        addSitting = pub.findVirtual(ace, "addSittingPassenger", MethodType.methodType(void.class, Entity.class, int.class));
        toGlobal = pub.findVirtual(ace, "toGlobalVector", MethodType.methodType(Vec3.class, Vec3.class, float.class));
        toLocal = pub.findVirtual(ace, "toLocalVector", MethodType.methodType(Vec3.class, Vec3.class, float.class));
        railwaysGetter = pub.findStaticGetter(Class.forName(P + "Create"), "RAILWAYS", mgr);
        trainsGetter = pub.findGetter(mgr, "trains", Map.class);
        graphGetter = pub.findGetter(trainCls, "graph", graphCls);
        getPoints = pub.findVirtual(graphCls, "getPoints", MethodType.methodType(Collection.class, ept));
        bePos = pub.findGetter(Class.forName(P + "content.trains.signal.SingleBlockEntityEdgePoint"), "blockEntityPos", BlockPos.class);
        stationType = pub.findStaticGetter(ept, "STATION", ept).invoke();
    }

    public static void tick(ServerTickEvent.Post e) {
        MinecraftServer s = e.getServer();
        if (broken || !net.neoforged.fml.ModList.get().isLoaded("create")) return;
        try {
            init();
            boolean send = s.getTickCount() % SEND_EVERY == 0;
            for (ServerPlayer p : s.getPlayerList().getPlayers()) {
                Entity root = p.getRootVehicle();
                if (cce.isInstance(root)) {                       // sitting in a train
                    if (send) rider(p, trainOf(root));
                    continue;
                }
                Entity car = carUnderFoot(p);                      // standing on a train's floor?
                if (car != null) {
                    Object train = trainOf(car);
                    if (train != null && MaglevConfig.AUTOSEAT.get() && onAutopilot(train) && Math.abs((double) speed.invoke(train)) * 20 > SAFE_SPEED) seat(p, car);
                    else if (send && train != null) rider(p, train);
                    continue;
                }
                lastStop.remove(p.getUUID());
                riding.remove(p.getUUID());
                if (send) platform(s, p);
            }
        } catch (Throwable t) {
            broken = true;   // Create changed something: stay quiet rather than spam errors
            com.mojang.logging.LogUtils.getLogger().warn("[Maglev] Announcements disabled: {}", t.toString());
        }
    }

    // ------------------------------------------------------------------ riders
    private static void rider(ServerPlayer p, Object train) throws Throwable {
        if (train == null) return;
        Object here = currentStation.invoke(train);
        Object dest = destination.invoke(navigation.invoke(train));
        double v = Math.abs((double) speed.invoke(train)) * 20;
        String kmh = Math.round(v * 3.6) + " km/h";
        MinecraftServer server = p.getServer();
        boolean boarded = riding.add(p.getUUID());
        String label = server != null ? trainLabel(server, train) : null;
        checkAlert(p, train, here, dest);
        String tag = label != null ? "  ·  " + label : "";
        if (server != null) RideStats.get(server).ride(server, p, v, SEND_EVERY / 20.0, here != null ? disp(name.invoke(here)) : null, boarded);
        if (MaglevConfig.SOUNDS.get()) sounds(p, v, here != null ? departsIn(train) : -1);
        if (here != null) {
            String st = disp(name.invoke(here));
            int left = departsIn(train);
            String sub = left >= 0 ? "Doors close in " + left + " s" : "Doors open";
            if (!st.equals(lastStop.put(p.getUUID(), st))) arrivalTitle(p, st);
            show(p, new ScreenPayload("NOW AT" + tag, st, sub, "✔ Please let passengers off first", 1),
                    Component.literal("■ " + st).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                            .append(Component.literal("  ·  " + sub.toLowerCase()).withStyle(ChatFormatting.GRAY)));
        } else {
            if (v > 1 && lastStop.remove(p.getUUID()) != null && MaglevConfig.SOUNDS.get())   // just left a station
                p.playNotifySound(SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.MASTER, 0.6f, 0.8f);
            String next = dest != null ? disp(name.invoke(dest)) : "Maglev";
            String sub = kmh;
            if (dest != null) {
                double top = Math.max(5, MaglevConfig.TOP_SPEED.get());
                int eta = (int) Math.round((double) distance.invoke(navigation.invoke(train)) / Math.max(v, top * 0.5));
                sub = "Arriving in " + clock(eta) + "   ·   " + kmh;
            }
            show(p, new ScreenPayload("NEXT STOP" + tag, next, sub, "⚠ Please remain seated while moving", 0),
                    Component.literal("▶ Next stop: ").withStyle(ChatFormatting.GRAY)
                            .append(Component.literal(next).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
                            .append(Component.literal("  ·  " + kmh).withStyle(ChatFormatting.WHITE)));
        }
    }

    /** Maglev hum that rises with speed, and a "doors closing" ping 3 s before departure. */
    private static void sounds(ServerPlayer p, double v, int departIn) {
        long now = p.level().getGameTime();
        if (v > 5 && now - lastHum.getOrDefault(p.getUUID(), 0L) >= 30) {
            lastHum.put(p.getUUID(), now);
            float pitch = (float) Math.min(1.6, 0.5 + v / 120);
            p.playNotifySound(SoundEvents.BEACON_AMBIENT, SoundSource.AMBIENT, (float) Math.min(0.5, 0.15 + v / 400), pitch);
        }
        if (departIn >= 0 && departIn <= 3) {
            if (doorPing.getOrDefault(p.getUUID(), -1) != departIn && departIn == 3) {
                p.playNotifySound(SoundEvents.NOTE_BLOCK_PLING.value(), SoundSource.MASTER, 0.7f, 1.4f);
                p.playNotifySound(SoundEvents.NOTE_BLOCK_PLING.value(), SoundSource.MASTER, 0.7f, 1.06f);
            }
            doorPing.put(p.getUUID(), departIn);
        }
    }

    private static void arrivalTitle(ServerPlayer p, String station) {
        if (MaglevConfig.SOUNDS.get()) {   // little arrival jingle: chord
            p.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 0.8f, 1.0f);
            p.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 0.6f, 1.26f);
            p.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 0.5f, 1.5f);
        }
        if (p.connection.hasChannel(ScreenPayload.TYPE)) return;   // the top screen already says it
        p.connection.send(new ClientboundSetTitlesAnimationPacket(5, 50, 15));
        p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(station).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)));
        p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("Doors opening").withStyle(ChatFormatting.GRAY)));
    }

    /** Sit a standing passenger in the nearest free seat of the car they're standing in. */
    @SuppressWarnings("unchecked")
    private static void seat(ServerPlayer p, Entity car) throws Throwable {
        Object contraption = getContraption.invoke(car);
        if (contraption == null) return;
        List<BlockPos> seats = (List<BlockPos>) getSeats.invoke(contraption);
        Map<UUID, Integer> taken = (Map<UUID, Integer>) getSeatMapping.invoke(contraption);
        int best = -1;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < seats.size(); i++) {
            if (taken.containsValue(i)) continue;
            Vec3 w = (Vec3) toGlobal.invoke(car, Vec3.atCenterOf(seats.get(i)), 1f);
            double d = w.distanceToSqr(p.position());
            if (d < bestD) { bestD = d; best = i; }
        }
        if (best < 0) return;
        addSitting.invoke(car, (Entity) p, best);
    }

    // ------------------------------------------------------------------ platforms
    /** What a platform shows for 'station': eta s, towards, train present, door countdown s, where the train is now. */
    record Next(double eta, String towards, boolean present, int departIn, String where) {}

    static Next nextTrain(MinecraftServer s, int track, String baseName) throws Throwable {
        init();
        BuilderJob j = BuilderJob.of(s);
        List<BuilderJob.Station> mains = j.mains(track);
        String station = baseName + " P" + (track + 1);
        Map<String, Integer> xs = new HashMap<>();
        for (BuilderJob.Station st : mains) xs.put(st.createName(), j.su(st));
        List<String> order = MaglevMenu.scheduleOrder(j, track);
        int n = order.size();
        if (n < 2 || !order.contains(station)) return null;
        double v = Math.max(5, MaglevConfig.TOP_SPEED.get()), acc = Math.max(1, MaglevConfig.ACCELERATION.get());
        int wait = MaglevConfig.STATION_WAIT.get();
        BlockPos westPos = mains.isEmpty() ? null : mains.get(0).pos();
        Next best = null;
        for (Object t : ((Map<?, ?>) trainsGetter.invoke(railwaysGetter.invoke())).values()) {
            if (!onAutopilot(t) || !onLine(t, westPos)) continue;
            Object rt = runtime.invoke(t);
            int entry = Math.floorMod((int) currentEntry.invoke(rt), n);
            Object here = currentStation.invoke(t);
            int left = departsIn(t);
            if (here != null && station.equals(name.invoke(here)))
                return new Next(0, disp(order.get((entry + 1) % n)), true, left, "at the platform");
            String where;
            double time;
            if (String.valueOf(state.invoke(rt)).equals("IN_TRANSIT")) {
                double dist = (double) distance.invoke(navigation.invoke(t));
                Object dest = destination.invoke(navigation.invoke(t));
                where = "heading to " + disp(dest != null ? name.invoke(dest) : order.get(entry)) + ", " + km(dist) + " to go";
                time = dist / v + v / acc / 2;
                if (order.get(entry).equals(station)) {
                    if (best == null || time < best.eta) best = new Next(time, disp(order.get((entry + 1) % n)), false, -1, where);
                    continue;
                }
            } else {
                where = "at " + disp(here != null ? name.invoke(here) : order.get(entry));
                time = left >= 0 ? left : wait / 2.0;   // real remaining stop time when we can read it
            }
            for (int k = entry + 1; k <= entry + n; k++) {
                String from = order.get((k - 1) % n), to = order.get(k % n);
                time += wait + Math.abs(xs.getOrDefault(to, 0) - xs.getOrDefault(from, 0)) / v + v / acc;
                if (to.equals(station)) {
                    if (best == null || time < best.eta) best = new Next(time, disp(order.get((k + 1) % n)), false, -1, where);
                    break;
                }
            }
        }
        return best;
    }

    private static void platform(MinecraftServer s, ServerPlayer p) throws Throwable {
        BuilderJob j = BuilderJob.of(s);
        if (!j.hasLine() || p.level() != s.overworld()) return;
        BuilderJob.Station at = null;
        for (BuilderJob.Station st : j.stations)   // on a station platform? (station block sits in the platform floor)
            if (!st.twin && Math.abs(j.frame().u(p.getX(), p.getZ()) - j.su(st) - 0.5) <= j.trainLen() + 10
                    && Math.abs(j.frame().v(p.getX(), p.getZ()) - j.sv(st) - 0.5) <= 3.5 && Math.abs(p.getY() - st.y) <= 5) { at = st; break; }
        if (at == null) { chimed.remove(p.getUUID()); return; }
        Next next = nextTrain(s, at.track, at.name);
        String kind = BuilderJob.KIND[Math.min(at.track, BuilderJob.KIND.length - 1)].toUpperCase();
        String head = "PLATFORM " + (at.track + 1) + " · " + kind + " · " + at.name.toUpperCase();
        boolean stopsHere = MaglevMenu.scheduleOrder(j, at.track).contains(at.createName());
        if (next == null) {
            show(p, new ScreenPayload(head, stopsHere ? "No train running" : "Express doesn't stop here",
                            stopsHere ? "Open the Maglev menu (N) and press Start" : "Take a local train (platform 1 or 3)", "", 2),
                    Component.literal("▣ " + at.name + "  ·  no train running").withStyle(ChatFormatting.GRAY));
            return;
        }
        if (next.present()) {
            String sub = (next.departIn() >= 0 ? "Doors close in " + next.departIn() + " s" : "Boarding now") + "   ·   to " + next.towards();
            show(p, new ScreenPayload(head, "Train at platform", sub, "✔ Mind the gap - please board quickly", 4),
                    Component.literal("▣ " + at.name + "  ·  ").withStyle(ChatFormatting.AQUA)
                            .append(Component.literal("train at platform").withStyle(ChatFormatting.GREEN))
                            .append(Component.literal("  → " + next.towards() + (next.departIn() >= 0 ? "  ·  departs in " + next.departIn() + " s" : "")).withStyle(ChatFormatting.WHITE)));
            return;
        }
        int sec = (int) Math.round(next.eta());
        boolean soon = sec < 20;
        if (soon && !at.name.equals(chimed.put(p.getUUID(), at.name)) && MaglevConfig.SOUNDS.get()) p.playNotifySound(SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.MASTER, 0.9f, 1.0f);
        if (!soon) chimed.remove(p.getUUID());
        show(p, new ScreenPayload(head, soon ? "Train arriving" : "Next train in " + clock(sec),
                        "Train is " + next.where() + "   ·   to " + next.towards(),
                        soon ? "⚠ Please stand behind the yellow line" : "Arrives in " + clock(sec), soon ? 3 : 2),
                Component.literal("▣ " + at.name + "  ·  ").withStyle(ChatFormatting.AQUA)
                        .append(Component.literal(soon ? "train arriving - stand behind the yellow line" : "next train in " + clock(sec)).withStyle(soon ? ChatFormatting.YELLOW : ChatFormatting.WHITE))
                        .append(Component.literal("  → " + next.towards()).withStyle(ChatFormatting.GRAY)));
    }

    /** For the route map: [x, heading (+1 east / -1 west / 0 stopped)] of every autopilot/manual train on this line. */
    static List<double[]> trainPositions(MinecraftServer s) throws Throwable {
        init();
        List<double[]> out = new java.util.ArrayList<>();
        BuilderJob j = BuilderJob.of(s);
        List<BlockPos> wests = new java.util.ArrayList<>();
        for (int k = 0; k < BuilderJob.TRACKS; k++) if (!j.mains(k).isEmpty()) wests.add(j.mains(k).get(0).pos());
        Class<?> carriageCls = Class.forName(P + "content.trains.entity.Carriage");
        Class<?> tp = Class.forName(P + "content.trains.entity.TravellingPoint");
        Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
        MethodHandle carriages = MethodHandles.publicLookup().findGetter(trainCls, "carriages", List.class);
        MethodHandle lead = MethodHandles.publicLookup().findVirtual(carriageCls, "getLeadingPoint", MethodType.methodType(tp));
        MethodHandle pos = MethodHandles.publicLookup().findVirtual(tp, "getPosition", MethodType.methodType(Vec3.class, graphCls));
        for (Object t : ((Map<?, ?>) trainsGetter.invoke(railwaysGetter.invoke())).values()) {
            int track = -1;
            for (int k = 0; k < wests.size(); k++) if (onLine(t, wests.get(k))) { track = k; break; }
            if (track < 0) continue;
            List<?> cars = (List<?>) carriages.invoke(t);
            if (cars.isEmpty()) continue;
            Object graph = graphGetter.invoke(t);
            Vec3 a = (Vec3) pos.invoke(lead.invoke(cars.get(0)), graph);
            Vec3 b = (Vec3) pos.invoke(lead.invoke(cars.get(cars.size() - 1)), graph);
            double v = (double) speed.invoke(t);
            Frame fr = j.frame();   // map positions are along the line (u), whichever way it was built
            double ua = fr.u(a.x, a.z), ub = fr.u(b.x, b.z);
            double heading = Math.abs(v) < 0.01 ? 0 : Math.signum(ua - ub) * Math.signum(v);
            out.add(new double[]{(ua + ub) / 2, heading, Math.abs(v) * 20, track});
        }
        return out;
    }

    /** Trains list for the window: one JSON object per train on this line (platform, type, state, schedule). */
    static com.google.gson.JsonArray trainList(MinecraftServer s) throws Throwable {
        init();
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        BuilderJob j = BuilderJob.of(s);
        List<BlockPos> wests = new java.util.ArrayList<>();
        for (int k = 0; k < BuilderJob.TRACKS; k++) wests.add(j.mains(k).isEmpty() ? null : j.mains(k).get(0).pos());
        Class<?> carriageCls = Class.forName(P + "content.trains.entity.Carriage");
        Class<?> tp = Class.forName(P + "content.trains.entity.TravellingPoint");
        Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
        MethodHandle carriages = MethodHandles.publicLookup().findGetter(trainCls, "carriages", List.class);
        MethodHandle lead = MethodHandles.publicLookup().findVirtual(carriageCls, "getLeadingPoint", MethodType.methodType(tp));
        MethodHandle pos = MethodHandles.publicLookup().findVirtual(tp, "getPosition", MethodType.methodType(Vec3.class, graphCls));
        Frame fr = j.frame();
        for (Object t : ((Map<?, ?>) trainsGetter.invoke(railwaysGetter.invoke())).values()) {
            int track = -1;
            for (int k = 0; k < wests.size(); k++) if (onLine(t, wests.get(k))) { track = k; break; }
            if (track < 0) continue;
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("platform", track + 1);
            o.addProperty("kind", BuilderJob.KIND[Math.min(track, BuilderJob.KIND.length - 1)]);
            double v = Math.abs((double) speed.invoke(t)) * 20;
            o.addProperty("kmh", Math.round(v * 3.6));
            Object rt = runtime.invoke(t);
            boolean auto = getSchedule.invoke(rt) != null;
            boolean isPaused = auto && (boolean) paused.invoke(rt);
            Object here = currentStation.invoke(t);
            Object dest = destination.invoke(navigation.invoke(t));
            String st;
            if (!auto) st = "Manual (no autopilot)";
            else if (isPaused) st = "Paused - someone is driving";
            else if (here != null) { int left = departsIn(t); st = "At " + disp(name.invoke(here)) + (left >= 0 ? " - leaves in " + left + " s" : ""); }
            else if (dest != null) st = "To " + disp(name.invoke(dest)) + " - " + km((double) distance.invoke(navigation.invoke(t))) + " to go";
            else st = "Waiting";
            o.addProperty("state", st);
            String lbl = trainLabel(s, t);
            if (lbl != null) o.addProperty("label", lbl);
            o.addProperty("ok", auto && !isPaused);
            List<?> cars = (List<?>) carriages.invoke(t);
            if (!cars.isEmpty()) {
                Vec3 a = (Vec3) pos.invoke(lead.invoke(cars.get(0)), graphGetter.invoke(t));
                o.addProperty("km", fr.u(a.x, a.z) / 1000.0);
            }
            com.google.gson.JsonArray sched = new com.google.gson.JsonArray();
            List<String> order = MaglevMenu.scheduleOrder(j, track);
            int entry = auto && !order.isEmpty() ? Math.floorMod((int) currentEntry.invoke(rt), order.size()) : -1;
            for (String n : order) sched.add(disp(n));
            o.add("schedule", sched);
            o.addProperty("entry", entry);
            out.add(o);
        }
        return out;
    }

    /** One upcoming stop of a train: Create station name and seconds from now. */
    record Stop(String createName, double at) {}

    /** The next stops of every autopilot train on the line, per platform: [track] -> list of (train, stops). */
    static Map<Integer, List<List<Stop>>> futureStops(MinecraftServer s) throws Throwable {
        init();
        BuilderJob j = BuilderJob.of(s);
        Map<Integer, List<List<Stop>>> out = new HashMap<>();
        double v = Math.max(5, MaglevConfig.TOP_SPEED.get()), acc = Math.max(1, MaglevConfig.ACCELERATION.get());
        int wait = MaglevConfig.STATION_WAIT.get();
        for (int track = 0; track < BuilderJob.TRACKS; track++) {
            List<BuilderJob.Station> mains = j.mains(track);
            if (mains.isEmpty()) continue;
            Map<String, Integer> xs = new HashMap<>();
            for (BuilderJob.Station st : mains) xs.put(st.createName(), j.su(st));
            List<String> order = MaglevMenu.scheduleOrder(j, track);
            int n = order.size();
            if (n < 2) continue;
            BlockPos westPos = mains.get(0).pos();
            for (Object t : ((Map<?, ?>) trainsGetter.invoke(railwaysGetter.invoke())).values()) {
                if (!onAutopilot(t) || !onLine(t, westPos)) continue;
                Object rt = runtime.invoke(t);
                int entry = Math.floorMod((int) currentEntry.invoke(rt), n);
                Object here = currentStation.invoke(t);
                List<Stop> stops = new java.util.ArrayList<>();
                double time;
                int first;
                if (here != null) {   // standing at a station: it is order[entry] (or about to leave it)
                    int left = departsIn(t);
                    String cur = (String) name.invoke(here);
                    int ci = order.indexOf(cur);
                    first = ci >= 0 ? ci : entry;
                    stops.add(new Stop(order.get(first), 0));
                    time = Math.max(0, left);
                } else if (String.valueOf(state.invoke(rt)).equals("IN_TRANSIT")) {
                    first = entry;
                    time = (double) distance.invoke(navigation.invoke(t)) / v + v / acc / 2;
                    stops.add(new Stop(order.get(first), time));
                    time += wait;
                } else { first = entry; time = wait / 2.0; stops.add(new Stop(order.get(first), time)); time += wait; }
                for (int k = first + 1; k <= first + 2 * n; k++) {   // two full round trips ahead
                    String from = order.get((k - 1) % n), to = order.get(k % n);
                    time += Math.abs(xs.getOrDefault(to, 0) - xs.getOrDefault(from, 0)) / v + v / acc;
                    stops.add(new Stop(to, time));
                    time += wait;
                }
                out.computeIfAbsent(track, x -> new java.util.ArrayList<>()).add(stops);
            }
        }
        return out;
    }

    /**
     * The journey planner (phone): where the player is, departures from their station, and the best train to every
     * other station (platform, leaves in, arrives in).
     */
    static com.google.gson.JsonObject journey(MinecraftServer s, ServerPlayer p) throws Throwable {
        init();
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        BuilderJob j = BuilderJob.of(s);
        List<BuilderJob.Station> m0 = j.mains(0);
        if (m0.isEmpty() || p.level() != s.overworld()) { o.addProperty("where", "No maglev line in this world yet"); return o; }
        // where am I?
        Entity root = p.getRootVehicle();
        Entity car = cce.isInstance(root) ? root : carUnderFoot(p);
        Object myTrain = car != null ? trainOf(car) : null;
        int nearest = 0;
        double pu = j.frame().u(p.getX(), p.getZ()), pv = j.frame().v(p.getX(), p.getZ());
        for (int i = 1; i < m0.size(); i++) if (Math.abs(j.su(m0.get(i)) - pu) < Math.abs(j.su(m0.get(nearest)) - pu)) nearest = i;
        BuilderJob.Station from = m0.get(nearest);
        int myPlatform = -1;
        for (int k = 0; k < BuilderJob.TRACKS; k++) {
            List<BuilderJob.Station> mk = j.mains(k);
            if (mk.size() > nearest && Math.abs(pu - j.su(mk.get(nearest))) <= j.trainLen() + 10 && Math.abs(pv - j.sv(mk.get(nearest)) - 0.5) <= 3.5) myPlatform = k;
        }
        String where;
        if (myTrain != null) {
            Object here = currentStation.invoke(myTrain), dest = destination.invoke(navigation.invoke(myTrain));
            String label = trainLabel(s, myTrain);
            where = label != null ? label : "On a train";
            o.addProperty("onTrain", true);
            o.addProperty("now", here != null ? "At " + disp(name.invoke(here)) : dest != null ? "Next: " + disp(name.invoke(dest)) : "");
        } else if (myPlatform >= 0) where = "Platform " + (myPlatform + 1) + " at " + from.name;
        else {
            double d = Math.hypot(p.getX() - from.x, p.getZ() - from.z);
            where = d < 300 ? "At " + from.name : "Nearest station: " + from.name + " (" + km(d) + ")";
        }
        o.addProperty("where", where);
        o.addProperty("station", from.name);
        o.addProperty("platform", myPlatform + 1);
        // departures from this station (every platform)
        Map<Integer, List<List<Stop>>> fut = futureStops(s);
        com.google.gson.JsonArray deps = new com.google.gson.JsonArray();
        List<double[]> depSort = new java.util.ArrayList<>();
        List<com.google.gson.JsonObject> depRows = new java.util.ArrayList<>();
        for (int k = 0; k < BuilderJob.TRACKS; k++) {
            List<BuilderJob.Station> mk = j.mains(k);
            if (mk.size() <= nearest) continue;
            String here = mk.get(nearest).createName();
            for (List<Stop> train : fut.getOrDefault(k, List.of())) {
                for (int i = 0; i < train.size() - 1; i++) {
                    if (!train.get(i).createName().equals(here)) continue;
                    // which end is it heading to after this stop?
                    String next = train.get(i + 1).createName();
                    int nx = mk.stream().filter(st -> st.createName().equals(next)).findFirst().map(j::su).orElse(j.su(mk.get(nearest)));
                    String dest = nx >= j.su(mk.get(nearest)) ? mk.get(mk.size() - 1).name : mk.get(0).name;
                    com.google.gson.JsonObject d = new com.google.gson.JsonObject();
                    d.addProperty("platform", k + 1);
                    d.addProperty("kind", BuilderJob.KIND[Math.min(k, BuilderJob.KIND.length - 1)]);
                    d.addProperty("dest", dest);
                    d.addProperty("in", Math.round(train.get(i).at()));
                    depSort.add(new double[]{train.get(i).at(), depRows.size()});
                    depRows.add(d);
                    break;   // only this train's next call here
                }
            }
        }
        depSort.sort((a, b) -> Double.compare(a[0], b[0]));
        for (double[] d : depSort) deps.add(depRows.get((int) d[1]));
        o.add("departures", deps);
        // best way to every other station
        com.google.gson.JsonArray routes = new com.google.gson.JsonArray();
        for (int di = 0; di < m0.size(); di++) {
            if (di == nearest) continue;
            double bestArr = Double.MAX_VALUE, bestDep = 0;
            int bestK = -1;
            for (int k = 0; k < BuilderJob.TRACKS; k++) {
                List<BuilderJob.Station> mk = j.mains(k);
                if (mk.size() <= Math.max(di, nearest)) continue;
                String a = mk.get(nearest).createName(), b = mk.get(di).createName();
                for (List<Stop> train : fut.getOrDefault(k, List.of())) {
                    for (int i = 0; i < train.size(); i++) {
                        if (!train.get(i).createName().equals(a)) continue;
                        for (int q = i + 1; q < train.size(); q++) {
                            if (train.get(q).createName().equals(a)) break;   // came back first: wrong direction
                            if (train.get(q).createName().equals(b)) {
                                if (train.get(q).at() < bestArr) { bestArr = train.get(q).at(); bestDep = train.get(i).at(); bestK = k; }
                                break;
                            }
                        }
                        break;
                    }
                }
            }
            com.google.gson.JsonObject r = new com.google.gson.JsonObject();
            r.addProperty("to", m0.get(di).name);
            if (bestK >= 0) {
                r.addProperty("platform", bestK + 1);
                r.addProperty("kind", BuilderJob.KIND[Math.min(bestK, BuilderJob.KIND.length - 1)]);
                r.addProperty("leaves", Math.round(bestDep));
                r.addProperty("arrives", Math.round(bestArr));
            }
            routes.add(r);
        }
        o.add("routes", routes);
        // --- extras for the phone apps: the line, the trains on it, where I am, compass targets, my alert
        com.google.gson.JsonArray line = new com.google.gson.JsonArray();
        for (BuilderJob.Station st : m0) {
            com.google.gson.JsonObject e = new com.google.gson.JsonObject();
            e.addProperty("name", st.name); e.addProperty("u", j.su(st)); e.addProperty("x", st.x); e.addProperty("z", st.z);
            line.add(e);
        }
        o.add("line", line);
        com.google.gson.JsonArray pos = new com.google.gson.JsonArray();
        for (double[] t : trainPositions(s)) {
            com.google.gson.JsonObject e = new com.google.gson.JsonObject();
            e.addProperty("u", t[0]); e.addProperty("dir", t[1]); e.addProperty("v", t[2]); e.addProperty("platform", (int) t[3] + 1);
            pos.add(e);
        }
        o.add("pos", pos);
        try { o.add("trains", trainList(s)); } catch (Throwable ignored) {}
        o.addProperty("me", pu);
        o.addProperty("onLine", Math.abs(pv - 12) < 40 && pu > -200 && pu < j.su(m0.get(m0.size() - 1)) + 200);
        o.addProperty("alert", alerts.getOrDefault(p.getUUID(), ""));
        return o;
    }

    // ------------------------------------------------------------------ helpers
    /** "P3 Local to Maglev West" - which train this is and the end it is heading for (null if not one of ours). */
    static String trainLabel(MinecraftServer s, Object t) throws Throwable {
        BuilderJob j = BuilderJob.of(s);
        int k = -1;
        for (int q = 0; q < BuilderJob.TRACKS && k < 0; q++)
            if (!j.mains(q).isEmpty() && onLine(t, j.mains(q).get(0).pos())) k = q;
        if (k < 0) return null;
        String kind = BuilderJob.KIND[Math.min(k, BuilderJob.KIND.length - 1)];
        String head = "P" + (k + 1) + " " + kind;
        Object rt = runtime.invoke(t);
        List<String> order = MaglevMenu.scheduleOrder(j, k);
        if (getSchedule.invoke(rt) == null || order.size() < 2) return head;
        Map<String, Integer> u = new HashMap<>();
        for (BuilderJob.Station st : j.mains(k)) u.put(st.createName(), j.su(st));
        int n = order.size();
        int i = Math.floorMod((int) currentEntry.invoke(rt) + (currentStation.invoke(t) != null ? 1 : 0), n);
        int d = Integer.signum(u.getOrDefault(order.get(i), 0) - u.getOrDefault(order.get(Math.floorMod(i - 1, n)), 0));
        for (int step = 0; step < n; step++) {
            int nx = Math.floorMod(i + 1, n);
            if (Integer.signum(u.getOrDefault(order.get(nx), 0) - u.getOrDefault(order.get(i), 0)) != d) break;
            i = nx;
        }
        return head + " to " + disp(order.get(i));
    }


    /** Seconds until a train standing at a station leaves (stop time minus time waited), or -1 if unknown. */
    @SuppressWarnings("unchecked")
    private static int departsIn(Object train) throws Throwable {
        Object rt = runtime.invoke(train);
        if (!String.valueOf(state.invoke(rt)).equals("POST_TRANSIT")) return -1;
        List<CompoundTag> ctx = (List<CompoundTag>) condContext.invoke(rt);
        if (ctx == null || ctx.isEmpty()) return -1;
        int waited = ctx.get(0).getInt("Time") / 20;
        return Math.max(0, MaglevConfig.STATION_WAIT.get() - waited);
    }

    /** "Azure Junction P2" -> "Azure Junction" */
    static String disp(Object createName) { return String.valueOf(createName).replaceFirst(" P[0-9]+$", ""); }

    private static String clock(int sec) { return Math.max(0, sec) / 60 + ":" + String.format("%02d", Math.max(0, sec) % 60); }

    private static String km(double blocks) { return blocks >= 1000 ? String.format("%.1f km", blocks / 1000) : Math.round(blocks) + " m"; }

    private static void show(ServerPlayer p, ScreenPayload screen, Component fallback) {
        if (!MaglevConfig.SCREENS.get()) return;
        if (p.connection.hasChannel(ScreenPayload.TYPE)) PacketDistributor.sendToPlayer(p, screen);
        else p.connection.send(new ClientboundSetActionBarTextPacket(fallback));
    }

    private static boolean onAutopilot(Object train) throws Throwable {
        Object rt = runtime.invoke(train);
        return getSchedule.invoke(rt) != null && !(boolean) paused.invoke(rt);
    }

    /** Is this train on the line whose Maglev West station block is at westPos? (other lines reuse station names) */
    private static boolean onLine(Object train, BlockPos westPos) throws Throwable {
        if (westPos == null) return false;
        Object graph = graphGetter.invoke(train);
        if (graph == null) return false;
        for (Object st : (Collection<?>) getPoints.invoke(graph, stationType))
            if (westPos.equals(bePos.invoke(st))) return true;
        return false;
    }

    private static Object trainOf(Entity car) throws Throwable {
        Object carriage = getCarriage.invoke(car);
        return carriage == null ? null : carriageTrain.invoke(carriage);
    }

    /**
     * The car whose FLOOR the player is standing on. Create's carriage hit-box is a big square (so it can turn),
     * which covers the platform too - so instead check the actual train block under the player's feet.
     */
    private static Entity carUnderFoot(ServerPlayer p) throws Throwable {
        for (Entity en : p.level().getEntities(p, p.getBoundingBox().inflate(4, 3, 4), cce::isInstance)) {
            Object contraption = getContraption.invoke(en);
            if (contraption == null) continue;
            Vec3 local = (Vec3) toLocal.invoke(en, p.position(), 1f);
            Map<?, ?> blocks = (Map<?, ?>) getBlocks.invoke(contraption);
            BlockPos feet = BlockPos.containing(local.x, local.y - 0.2, local.z);
            if (blocks.containsKey(feet) || blocks.containsKey(feet.below())) return en;
        }
        return null;
    }
}
