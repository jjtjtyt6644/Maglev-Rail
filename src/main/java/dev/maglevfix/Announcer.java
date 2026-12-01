package dev.maglevfix;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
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

/**
 * Passenger information, like a real line:
 *  - riders: big title with the station name on arrival, "Next stop / speed" on the action bar;
 *  - safety: on autopilot above 30 b/s, anyone STANDING in a car is sat down (Create can't keep a standing player
 *    inside a car that fast - they'd slip through the walls);
 *  - platforms: everyone standing on a station platform sees when the next train comes and where it goes.
 */
public final class Announcer {
    private static final String P = "com.simibubi.create.";
    private static final double SAFE_SPEED = 30;   // blocks/s
    private static final Map<UUID, String> lastStop = new HashMap<>();
    private static final Map<UUID, String> chimed = new HashMap<>();
    private static boolean broken;

    private static Class<?> cce, trainCls, gs, nav, runtimeCls, scheduleCls, contraptionCls, ace;
    private static MethodHandle getCarriage, carriageTrain, currentStation, navigation, destination, distance, name, speed,
            runtime, getSchedule, paused, currentEntry, state, getContraption, getSeats, getSeatMapping, addSitting, toGlobal,
            railwaysGetter, trainsGetter, graphGetter, getPoints, bePos;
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
        getContraption = pub.findVirtual(ace, "getContraption", MethodType.methodType(contraptionCls));
        getSeats = pub.findVirtual(contraptionCls, "getSeats", MethodType.methodType(List.class));
        getSeatMapping = pub.findVirtual(contraptionCls, "getSeatMapping", MethodType.methodType(Map.class));
        addSitting = pub.findVirtual(ace, "addSittingPassenger", MethodType.methodType(void.class, Entity.class, int.class));
        toGlobal = pub.findVirtual(ace, "toGlobalVector", MethodType.methodType(Vec3.class, Vec3.class, float.class));
        railwaysGetter = pub.findStaticGetter(Class.forName(P + "Create"), "RAILWAYS", mgr);
        trainsGetter = pub.findGetter(mgr, "trains", Map.class);
        Class<?> graphCls = Class.forName(P + "content.trains.graph.TrackGraph");
        Class<?> ept = Class.forName(P + "content.trains.graph.EdgePointType");
        graphGetter = pub.findGetter(trainCls, "graph", graphCls);
        getPoints = pub.findVirtual(graphCls, "getPoints", MethodType.methodType(java.util.Collection.class, ept));
        bePos = pub.findGetter(Class.forName(P + "content.trains.signal.SingleBlockEntityEdgePoint"), "blockEntityPos", BlockPos.class);
        stationType = pub.findStaticGetter(ept, "STATION", ept).invoke();
    }

    public static void tick(ServerTickEvent.Post e) {
        MinecraftServer s = e.getServer();
        if (broken || !net.neoforged.fml.ModList.get().isLoaded("create")) return;
        try {
            init();
            boolean slow = s.getTickCount() % 10 == 0;
            for (ServerPlayer p : s.getPlayerList().getPlayers()) {
                Entity root = p.getRootVehicle();
                if (cce.isInstance(root)) {                       // sitting in a train
                    if (slow) rider(p, trainOf(root));
                    continue;
                }
                Entity car = carAround(p);                         // standing in a train?
                if (car != null) {
                    Object train = trainOf(car);
                    if (train != null && onAutopilot(train) && Math.abs((double) speed.invoke(train)) * 20 > SAFE_SPEED) seat(p, car);
                    else if (slow && train != null) rider(p, train);
                    continue;
                }
                lastStop.remove(p.getUUID());
                if (s.getTickCount() % 20 == 0) platform(s, p);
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
        if (p.connection.hasChannel(RidePayload.TYPE)) {   // modded client: the in-train screen does the talking
            String st = here != null ? (String) name.invoke(here) : dest != null ? (String) name.invoke(dest) : "Maglev";
            int eta = -1;
            if (here == null && dest != null) {
                double top = Math.max(5, MaglevConfig.TOP_SPEED.get());
                eta = (int) Math.round((double) distance.invoke(navigation.invoke(train)) / Math.max(v, top * 0.5));
            }
            net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(p, new RidePayload(st, here != null, eta, (int) Math.round(v * 3.6)));
            if (here != null && !st.equals(lastStop.put(p.getUUID(), st)))
                p.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 0.8f, 1.2f);
            if (here == null && v > 1) lastStop.remove(p.getUUID());
            return;
        }
        if (here != null) {
            String st = (String) name.invoke(here);
            if (!st.equals(lastStop.put(p.getUUID(), st))) {
                p.connection.send(new ClientboundSetTitlesAnimationPacket(5, 50, 15));
                p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(st).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)));
                p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal("Doors opening").withStyle(ChatFormatting.GRAY)));
                p.playNotifySound(SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.MASTER, 0.8f, 1.2f);
            }
            bar(p, Component.literal("■ " + st).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                    .append(Component.literal("  ·  doors open").withStyle(ChatFormatting.GRAY)));
        } else {
            if (v > 1) lastStop.remove(p.getUUID());
            Component line = dest != null
                    ? Component.literal("▶ Next stop: ").withStyle(ChatFormatting.GRAY)
                            .append(Component.literal((String) name.invoke(dest)).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
                    : Component.literal("▶ Maglev").withStyle(ChatFormatting.GRAY);
            bar(p, line.copy().append(Component.literal("  ·  " + Math.round(v * 3.6) + " km/h").withStyle(ChatFormatting.WHITE)));
        }
    }

    /** Sit a standing passenger in the nearest free seat of the car they're in. */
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
        bar(p, Component.literal("Seated for the ride - sneak to stand up once the train has stopped").withStyle(ChatFormatting.YELLOW));
    }

    // ------------------------------------------------------------------ platforms
    /** Seconds until the next autopilot train reaches 'station', and where it goes next; null if none. */
    static Object[] nextTrain(MinecraftServer s, String station) throws Throwable {
        init();
        BuilderJob j = BuilderJob.of(s);
        List<BuilderJob.Station> mains = j.stations.stream().filter(st -> !st.twin).toList();
        Map<String, Integer> xs = new HashMap<>();
        for (BuilderJob.Station st : mains) xs.put(st.name, st.x);
        List<String> order = MaglevMenu.scheduleOrder(j);
        int n = order.size();
        if (n < 2 || !order.contains(station)) return null;
        double v = Math.max(5, MaglevConfig.TOP_SPEED.get()), acc = Math.max(1, MaglevConfig.ACCELERATION.get());
        int wait = MaglevConfig.STATION_WAIT.get();
        double bestEta = Double.MAX_VALUE;
        String towards = null;
        Map<?, ?> trains = (Map<?, ?>) trainsGetter.invoke(railwaysGetter.invoke());
        BlockPos westPos = mains.isEmpty() ? null : mains.get(0).pos();
        for (Object t : trains.values()) {
            if (!onAutopilot(t) || !onLine(t, westPos)) continue;
            Object rt = runtime.invoke(t);
            int entry = Math.floorMod((int) currentEntry.invoke(rt), n);
            Object here = currentStation.invoke(t);
            if (here != null && station.equals(name.invoke(here))) return new Object[]{0.0, order.get((entry + 1) % n), true};
            String st = String.valueOf(state.invoke(rt));
            double time;
            if (st.equals("IN_TRANSIT")) {
                time = (double) distance.invoke(navigation.invoke(t)) / v + v / acc / 2;
                if (order.get(entry).equals(station)) {
                    if (time < bestEta) { bestEta = time; towards = order.get((entry + 1) % n); }
                    continue;
                }
            } else {
                time = wait / 2.0;   // waiting at order[entry]
            }
            for (int k = entry + 1; k <= entry + n; k++) {
                String from = order.get((k - 1) % n), to = order.get(k % n);
                time += wait + Math.abs(xs.getOrDefault(to, 0) - xs.getOrDefault(from, 0)) / v + v / acc;
                if (to.equals(station)) {
                    if (time < bestEta) { bestEta = time; towards = order.get((k + 1) % n); }
                    break;
                }
            }
        }
        return bestEta == Double.MAX_VALUE ? null : new Object[]{bestEta, towards, false};
    }

    private static void platform(MinecraftServer s, ServerPlayer p) throws Throwable {
        BuilderJob j = BuilderJob.of(s);
        if (!j.hasLine() || p.level() != s.overworld()) return;
        BuilderJob.Station at = null;
        for (BuilderJob.Station st : j.stations)   // on a station platform? (station block sits in the platform floor)
            if (!st.twin && Math.abs(p.getX() - st.x) <= 130 && Math.abs(p.getZ() - st.z) <= 3.5 && Math.abs(p.getY() - st.y) <= 5) { at = st; break; }
        if (at == null) { chimed.remove(p.getUUID()); return; }
        Object[] next = nextTrain(s, at.name);
        Component head = Component.literal("▣ " + at.name + "  ·  ").withStyle(ChatFormatting.AQUA);
        if (next == null) {
            bar(p, head.copy().append(Component.literal("No train running - press Start in the Maglev menu").withStyle(ChatFormatting.GRAY)));
            return;
        }
        double eta = (double) next[0];
        String towards = (String) next[1];
        if ((boolean) next[2]) {
            bar(p, head.copy().append(Component.literal("Train at platform").withStyle(ChatFormatting.GREEN))
                    .append(Component.literal("  → " + towards).withStyle(ChatFormatting.WHITE)));
        } else if (eta < 20) {
            bar(p, head.copy().append(Component.literal("Train arriving - please stand behind the yellow line").withStyle(ChatFormatting.YELLOW)));
            if (!at.name.equals(chimed.put(p.getUUID(), at.name))) p.playNotifySound(SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.MASTER, 0.9f, 1.0f);
        } else {
            chimed.remove(p.getUUID());
            int sec = (int) Math.round(eta);
            bar(p, head.copy().append(Component.literal("Next train in " + (sec / 60) + ":" + String.format("%02d", sec % 60)).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal("  → " + towards).withStyle(ChatFormatting.GRAY)));
        }
    }

    // ------------------------------------------------------------------ helpers
    private static boolean onAutopilot(Object train) throws Throwable {
        Object rt = runtime.invoke(train);
        return getSchedule.invoke(rt) != null && !(boolean) paused.invoke(rt);
    }

    /** Is this train on the line whose Maglev West station block is at westPos? (other lines reuse station names) */
    private static boolean onLine(Object train, BlockPos westPos) throws Throwable {
        if (westPos == null) return false;
        Object graph = graphGetter.invoke(train);
        if (graph == null) return false;
        for (Object st : (java.util.Collection<?>) getPoints.invoke(graph, stationType))
            if (westPos.equals(bePos.invoke(st))) return true;
        return false;
    }

    private static Object trainOf(Entity car) throws Throwable {
        Object carriage = getCarriage.invoke(car);
        return carriage == null ? null : carriageTrain.invoke(carriage);
    }

    /** A carriage the player is standing inside (not riding). */
    private static Entity carAround(ServerPlayer p) {
        for (Entity en : p.level().getEntities(p, p.getBoundingBox().inflate(3, 2, 3), cce::isInstance))
            if (en.getBoundingBox().inflate(0.3, 0.5, 0.3).contains(p.position())) return en;
        return null;
    }

    private static void bar(ServerPlayer p, Component c) { p.connection.send(new ClientboundSetActionBarTextPacket(c)); }
}
