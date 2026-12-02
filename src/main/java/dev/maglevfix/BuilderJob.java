package dev.maglevfix;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Lays the guideway east, one 32-block piece every half second. Before each piece it makes sure every chunk
 * the piece touches is loaded (generating it if needed), so pieces can never be skipped. Survives restarts.
 */
public final class BuilderJob extends SavedData {
    public static final int SECTION = 256;   // the start station section built by place.mcfunction (gen_maglev.py SECTION)
    private static final int STATION_DY = 1, STATION_DZ = 2;
    /** car pieces (gen_maglev.py car_rear / car_mid / car_front): lengths, and the front bogey inside the front car */
    static final int REAR_LEN = 34, MID_LEN = 27, FRONT_LEN = 33, FRONT_BOGEY = 18;
    static final int MIN_CARS = 2, MAX_CARS = 8;
    /** cars of the line that is built (cars) and of the next one (planCars) */
    int cars = 4, planCars = 4;
    static int trainLen(int cars) { return REAR_LEN + MID_LEN * (cars - 2) + FRONT_LEN; }
    /** start station block (1 block ahead of the front bogey), relative to the build spot */
    static int stationX(int cars) { return REAR_LEN + MID_LEN * (cars - 2) + FRONT_BOGEY + 1; }
    /** half the platform at a mid-line stop: a whole train fits either side of the marker */
    static int stopHalf(int cars) { return Math.max(128, (trainLen(cars) + 12 + SEG - 1) / SEG * SEG); }
    int trainLen() { return trainLen(cars); }
    int stationX() { return stationX(cars); }
    private int terminal() { return Math.max(TERMINAL, (trainLen() + 40 + SEG - 1) / SEG * SEG); }
    private static final String[] NAMES = {"Azure Junction", "Scarlet Pass", "Lodestone", "Flux Valley", "Neodymium Heights",
            "Galena Park", "Tesla Point", "Ferrous Falls", "Polarity Bay", "Magnetar", "Coil Harbour", "Levitas"};
    public static final int TOTAL = 8192;
    public static final int MORE = 4096;
    private static final int SEG = 32, TERMINAL = 160, AHEAD = 96, Z_SPAN = 30, INTERVAL = 10;
    /** platforms/tracks per line (gen_maglev.py TRACKS / DZ): 1 = local, 2 = express, 3 = local (staggered) */
    public static final int TRACKS = 3, DZ = 9;
    public static final String[] KIND = {"Local", "Express", "Local"};

    private String dim = Level.OVERWORLD.location().toString();
    /** x = how far the builder head is ALONG the line (u, from the origin); y = origin height */
    private int x, y, z, left, built;
    /** build direction: 0 east, 1 south, 2 west, 3 north */
    int dir;

    Frame frame() { return new Frame(ox, oy, oz, dir); }
    /** a station's position along the line (u) and sideways (v), in line coordinates */
    int su(Station st) { return (int) Math.floor(frame().u(st.x + 0.5, st.z + 0.5)); }
    int sv(Station st) { return (int) Math.floor(frame().v(st.x + 0.5, st.z + 0.5)); }
    /** 1 = waiting for the start section's terrain to load before placing station + train */
    private int phase, prepTicks, ox, oy, oz;
    private int sweepStartIn;
    private int staggerTrack = -1, staggerAt;
    /** custom stop patterns: platform -> station names this platform's train SKIPS (absent = default pattern) */
    final java.util.Map<Integer, java.util.Set<String>> skips = new java.util.HashMap<>();
    /** removing the line: x of the next piece to clear, and where the line ends (-1 = not removing) */
    private int clearX, clearEnd;
    private boolean clearing;
    /** the autopilot is switched on for this line (Start) - the watchdog keeps it that way */
    private boolean autopilot;
    public static void setAutopilot(MinecraftServer s, boolean on) { BuilderJob j = get(s); j.autopilot = on; j.setDirty(); }
    boolean autopilotOn() { return autopilot && hasLine && !clearing; }   // (x can be negative, so it can't double as the on/off flag)

    /** Does platform 'track' stop at station number idx (0 = west end)? Ends always stop. */
    boolean stopsAt(int track, int idx) {
        java.util.List<Station> m = mains(track);
        if (idx <= 0 || idx >= m.size() - 1) return true;
        java.util.Set<String> sk = skips.get(track);
        if (sk != null) return !sk.contains(m.get(idx).name);
        return track != 1 || idx % 2 == 0;   // default: the express (platform 2) skips every other middle station
    }

    public static String setStop(MinecraftServer s, int track, int idx, boolean stop) {
        BuilderJob j = get(s);
        java.util.List<Station> m = j.mains(track);
        if (track < 0 || track >= TRACKS) return "Platform 1-" + TRACKS + ".";
        if (idx < 0 || idx >= m.size()) return "Station 1-" + m.size() + ".";
        if (idx == 0 || idx == m.size() - 1) return "Trains always stop at both ends of the line.";
        java.util.Set<String> sk = j.skips.computeIfAbsent(track, k -> {   // start from the current pattern
            java.util.Set<String> init = new java.util.HashSet<>();
            for (int i = 1; i < m.size() - 1; i++) if (!j.stopsAt(k, i)) init.add(m.get(i).name);
            return init;
        });
        if (stop) sk.remove(m.get(idx).name); else sk.add(m.get(idx).name);
        j.scheduleDirty = true;
        j.setDirty();
        return null;
    }

    public static void resetStops(MinecraftServer s, int track) {
        BuilderJob j = get(s);
        j.skips.remove(track);
        j.scheduleDirty = true;
        j.setDirty();
    }

    /** Remove the whole line: trains first (MaglevStart), then the blocks, piece by piece like building. */
    public static String startRemoval(MinecraftServer s) {
        BuilderJob j = get(s);
        if (!j.hasLine) return "There's no line to remove.";
        j.left = 0; j.phase = 0; j.staggerTrack = -1;
        j.release(s);
        j.clearing = true;
        j.clearX = -8;
        j.clearEnd = SECTION + j.built + 16;
        j.setDirty();
        broadcast(s, "Removing the line... (" + String.format("%.1f", (j.clearEnd - j.clearX) / 1000.0) + " km)", ChatFormatting.YELLOW);
        return null;
    }

    private void clearStep(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) { clearing = false; return; }
        frame().chunks(clearX - 1, clearX + SEG, -2, Z_SPAN, (cx, cz) -> lvl.getChunk(cx, cz));
        Placer.run(s, lvl, frame(), "clear", clearX, 0, 0);
        sweepU(s, lvl, clearX, clearX + SEG);
        clearX += SEG;
        if (clearX > clearEnd) {
            clearing = false;
            for (Station st : stations) lvl.setChunkForced(st.x >> 4, st.z >> 4, false);
            stations.clear(); skips.clear();
            hasLine = false; built = 0; left = 0;
            broadcast(s, "Line removed. You can build a new one.", ChatFormatting.GREEN);
        }
        setDirty();
    }
   // platform whose train gets its schedule later (spacing trains out)   // a couple more sweeps of the station section, for items that pop off late
    private boolean hasLine;
    /** stations along the line, west to east */
    final java.util.List<Station> stations = new java.util.ArrayList<>();
    private int nextName;
    // ---- the plan (set in the Plan tab before building) ----
    int planKm = 8, planStations = 5;
    /** build direction for the next line: 0-3 (east, south, west, north), -1 = the way the player faces */
    int planDir = -1;
    final java.util.List<String> planNames = new java.util.ArrayList<>(java.util.List.of(
            "Maglev West", "Azure Junction", "Scarlet Pass", "Lodestone", "Maglev East"));
    /** for the line being built: total length after the start section, spacing of stops, end station name */
    private int total = TOTAL, stopEvery = 2048;
    private String endName = "Maglev East";

    /** default names for stations 1..n (first/last = the line ends) */
    private static String defaultName(int i, int n) {
        if (i == 0) return "Maglev West";
        if (i == n - 1) return "Maglev East";
        return i - 1 < NAMES.length ? NAMES[i - 1] : "Maglev Stop " + i;
    }

    /** keep planNames the same length as planStations */
    void fixPlan() {
        planStations = Math.max(2, Math.min(12, planStations));
        planKm = Math.max(1, Math.min(64, planKm));
        planCars = Math.max(MIN_CARS, Math.min(MAX_CARS, planCars));
        while (planNames.size() < planStations) planNames.add(planNames.size() - 1, defaultName(planNames.size() - 1, planStations));
        while (planNames.size() > planStations) planNames.remove(planNames.size() - 2);
    }

    /** Built length after the start section, and the stop spacing, for the current plan. null = impossible plan. */
    int[] planGeometry() {
        int len = Math.max(SEG * 16, (planKm * 1000 - SECTION) / SEG * SEG);
        int gaps = planStations - 1;
        int every = gaps <= 1 ? len + SEG : Math.max(SEG, Math.round((len + SECTION) / (float) gaps / SEG) * SEG);
        if (gaps > 1 && every < stopHalf(planCars) * 2 + 256) return null;   // stations would overlap
        return new int[]{len, every};
    }

    public static String planError(MinecraftServer s) {
        BuilderJob j = get(s);
        j.fixPlan();
        return j.planGeometry() == null ? "Too many stations for " + j.planKm + " km - add length or remove stations (min ~0.6 km between stations)." : null;
    }
    /** stations or stop time changed: trains on autopilot need the new schedule */
    private boolean scheduleDirty;
    /** chunks kept loaded for a while (e.g. around a freshly assembled train, so its conductors register) */
    private final java.util.Map<Long, Integer> tempForced = new java.util.HashMap<>();

    /** Keep the chunks of x0..x1 (around the line at z) loaded for 'ticks' ticks. */
    public static void staggerStart(MinecraftServer s, int track, int seconds) {
        BuilderJob j = get(s);
        j.staggerTrack = track;
        j.staggerAt = s.getTickCount() + seconds * 20;
    }

    /** Keep the line loaded from 'before' blocks behind to 'after' blocks past this station, for 'ticks' ticks. */
    public static void keepLoadedAround(MinecraftServer s, ServerLevel lvl, Station st, int before, int after, int ticks) {
        BuilderJob j = get(s);
        int u = j.su(st);
        j.frame().chunks(u - before, u + after, -1, Z_SPAN, (cx, cz) -> {
            lvl.setChunkForced(cx, cz, true);
            lvl.getChunk(cx, cz);   // load it NOW - assembling reads the train's blocks this very tick
            j.tempForced.merge(net.minecraft.world.level.ChunkPos.asLong(cx, cz), s.getTickCount() + ticks, Math::max);
        });
    }
    /** Is this block part of the line (guideway, piers, stations)? Explosions leave those alone. */
    public static boolean protects(ServerLevel lvl, BlockPos p) {
        BuilderJob j = get(lvl.getServer());
        if (!j.hasLine || j.clearing || !lvl.dimension().location().toString().equals(j.dim)) return false;
        if (p.getY() < j.oy - 64 || p.getY() > j.oy + 20) return false;
        Frame f = j.frame();
        double u = f.u(p.getX() + 0.5, p.getZ() + 0.5), v = f.v(p.getX() + 0.5, p.getZ() + 0.5);
        return u >= -8 && u <= j.x + SEG + 8 && v >= -2 && v <= Z_SPAN + 2;
    }
    public static void markScheduleDirty(MinecraftServer s) { get(s).scheduleDirty = true; }

    /**
     * A station block. Create stations only accept trains coming from ONE direction, so every stop has a pair:
     * the main block (platform row z+2) and a 'twin' facing the other way (row z+1, 2 blocks west) with the same name.
     */
    static final class Station {
        String name; int x, y, z, track; boolean named, twin, placed = true;
        Station(String name, int x, int y, int z) { this.name = name; this.x = x; this.y = y; this.z = z; }
        /** the name Create knows this platform by, e.g. "Azure Junction P2" */
        String createName() { return name + " P" + (track + 1); }
        BlockPos pos() { return new BlockPos(x, y, z); }
        static Station twinOf(Station main) {
            Station t = new Station(main.name, main.x - 2, main.y, main.z - 1);
            t.track = main.track;
            t.twin = true; t.placed = false;
            return t;
        }
    }

    /** a stop = one station (+ opposite-direction twin) on every platform/track; u/dy/dv in line coordinates */
    private void addStop(String name, int u, int dy, int dv) {
        Frame f = frame();
        for (int k = 0; k < TRACKS; k++) {
            BlockPos m = f.at(u, dy, dv + DZ * k), tw = f.at(u - 2, dy, dv + DZ * k - 1);
            Station main = new Station(name, m.getX(), m.getY(), m.getZ());
            main.track = k;
            Station twin = new Station(name, tw.getX(), tw.getY(), tw.getZ());
            twin.track = k; twin.twin = true; twin.placed = false;
            stations.add(main);
            stations.add(twin);
        }
    }

    static BuilderJob of(MinecraftServer s) { return get(s); }

    /** stations of one platform/track, west to east (no twins) */
    java.util.List<Station> mains(int track) {
        return stations.stream().filter(st -> !st.twin && st.track == track).toList();
    }
    int left() { return left; }
    int built() { return built; }
    boolean hasLine() { return hasLine; }
    boolean isPreparing() { return phase == 1; }
    boolean isRemoving() { return clearing; }

    /** Rename stop number 'index' (1 = Maglev West end). Updates Create's stations (both directions) and the sign. */
    public static String rename(MinecraftServer s, int index, String newName) {
        BuilderJob j = get(s);
        newName = newName.replaceAll("[\"'\\\\]", "").trim();
        if (newName.isEmpty() || newName.length() > 32) return "Name must be 1-32 characters.";
        java.util.List<Station> mains = j.mains(0);
        if (index < 1 || index > mains.size()) return "No station number " + index + ".";
        for (Station st : mains) if (st.name.equalsIgnoreCase(newName)) return "There's already a station called " + newName + ".";
        Station main = mains.get(index - 1);
        String old = main.name;
        int mu = j.su(main), mv = j.sv(main);
        for (Station st : j.stations) if (st.name.equals(old) && Math.abs(j.su(st) - mu) <= 4) { st.name = newName; st.named = false; }
        ServerLevel lvl = j.level(s);
        if (lvl != null) {   // rewrite the platform sign(s) near the station
            for (int du = -40; du <= 40; du++) {
                BlockPos sp = j.frame().at(mu + du, main.y - j.oy + 1, mv);
                lvl.getChunk(sp);
                if (lvl.getBlockState(sp).getBlock() instanceof net.minecraft.world.level.block.SignBlock) {
                    CommandSourceStack at = s.createCommandSourceStack().withLevel(lvl).withSuppressedOutput().withPermission(2);
                    s.getCommands().performPrefixedCommand(at, "data merge block " + sp.getX() + " " + sp.getY() + " " + sp.getZ()
                            + " {front_text:{messages:['\"\"','\"" + newName.toUpperCase() + "\"','\"\"','\"\"']}}");
                }
            }
        }
        j.setDirty();
        return null;
    }

    private String nextName() {
        // middle stations come from the plan (index 1..n-2); after that (extending the line) the default list
        int i = nextName + 1;
        String n = i < planNames.size() - 1 ? planNames.get(i) : (nextName < NAMES.length ? NAMES[nextName] : "Maglev Stop " + (nextName + 1));
        nextName++;
        return n;
    }

    private static BuilderJob get(MinecraftServer s) {
        return s.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(BuilderJob::new, BuilderJob::load, null), "maglev_builder");
    }

    /** Start a fresh line whose station section begins at the given aligned position. */
    public static void start(CommandSourceStack src, BlockPos origin, int direction) {
        BuilderJob j = get(src.getServer());
        if (j.clearing) {   // building now would stop the removal half-way and leave the old track behind
            src.sendFailure(Component.literal("Still removing the old line - wait until it says it's gone, then build again."));
            return;
        }
        j.release(src.getServer());
        j.dim = src.getLevel().dimension().location().toString();
        j.ox = origin.getX(); j.oy = origin.getY(); j.oz = origin.getZ();
        j.dir = direction;
        j.x = SECTION; j.y = j.oy; j.z = j.oz;
        j.left = 0; j.built = 0; j.hasLine = true; j.nextName = 0;
        j.skips.clear(); j.clearing = false; j.autopilot = false;   // a new line starts with the default stop patterns
        j.fixPlan();
        j.cars = j.planCars;
        int[] geo = j.planGeometry();
        if (geo == null) geo = new int[]{TOTAL, 2048};
        j.total = geo[0]; j.stopEvery = geo[1];
        j.endName = j.planNames.get(j.planNames.size() - 1);
        j.phase = 1; j.prepTicks = 0;
        j.stations.clear();
        j.addStop(j.planNames.get(0), j.stationX(), STATION_DY, STATION_DZ);
        j.setDirty();
        broadcast(src.getServer(), "Loading the terrain for the station... (a few seconds)", ChatFormatting.GRAY);
    }

    public static boolean more(MinecraftServer s) {
        BuilderJob j = get(s);
        if (!j.hasLine) return false;
        j.left += MORE;
        // the old end station becomes a normal stop; the new end will be the new 'Maglev East'
        String renamed = null;
        for (Station st : j.stations) if (st.name.equals(j.endName)) {
            if (renamed == null) renamed = j.nextName();
            st.name = renamed; st.named = false;
        }
        j.setDirty();
        broadcast(s, "Extending the line another " + MORE + " blocks...", ChatFormatting.WHITE);
        return true;
    }

    public static void stop(MinecraftServer s) {
        BuilderJob j = get(s);
        j.left = 0; j.release(s); j.setDirty();
        broadcast(s, "Builder stopped. /maglev more continues from here.", ChatFormatting.YELLOW);
    }

    public static void tick(ServerTickEvent.Post e) {
        MinecraftServer s = e.getServer();
        if (s.getTickCount() % INTERVAL != 0) return;
        BuilderJob j = get(s);
        if (j.sweepStartIn > 0 && --j.sweepStartIn % 2 == 0) {
            ServerLevel l = j.level(s);
            if (l != null) j.sweepU(s, l, -4, SECTION);
        }
        if (!j.tempForced.isEmpty() && s.getTickCount() % 20 == 0) {
            ServerLevel l = j.level(s);
            j.tempForced.entrySet().removeIf(en -> {
                if (en.getValue() > s.getTickCount()) return false;
                if (l != null) l.setChunkForced(net.minecraft.world.level.ChunkPos.getX(en.getKey()), net.minecraft.world.level.ChunkPos.getZ(en.getKey()), false);
                return true;
            });
        }
        if (j.staggerTrack >= 0 && s.getTickCount() >= j.staggerAt) {
            int k = j.staggerTrack;
            j.staggerTrack = -1;
            int ok = MaglevStart.startTrack(s.createCommandSourceStack().withSuppressedOutput().withPermission(2), j, k, true);
            if (ok > 0) broadcast(s, "The platform " + (k + 1) + " train is now leaving " + (j.mains(k).isEmpty() ? "the first station" : j.mains(k).get(0).name) + ".", ChatFormatting.GRAY);
        }
        if (j.clearing) { j.clearStep(s); return; }
        MaglevStart.tickRetry(s);
        if (s.getTickCount() % 100 == 0 && j.autopilotOn()) MaglevStart.watchdog(s, j);
        if (j.phase == 1) j.prepare(s);
        else if (j.left > 0) j.step(s);
        if (s.getTickCount() % 20 == 0) {
            j.nameStations(s);
            if (j.scheduleDirty && j.stations.stream().allMatch(st -> st.named && st.placed)) {
                int n = MaglevStart.refreshLine(s, j);
                j.scheduleDirty = MaglevStart.lastDeferred > 0;   // a moving train takes the new stops at its next station
                if (n > 0) broadcast(s, "Autopilot updated on " + n + " train" + (n == 1 ? "" : "s") + ".", ChatFormatting.GRAY);
            }
        }
    }

    /** Create only creates the station a few ticks after the block is placed, so keep trying until it takes the name. */
    private void nameStations(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) return;
        for (Station st : stations) {
            if (st.named && st.placed) continue;
            BlockPos p = st.pos();
            lvl.setChunkForced(p.getX() >> 4, p.getZ() >> 4, true);   // keep it loaded until placed + named
            if (!lvl.isLoaded(p)) continue;
            if (!st.placed) {   // twin: bound to the track 2 blocks west of the main marker, facing the other way
                Placer.runLines(s, lvl, frame(), java.util.List.of("setblock ~0 ~0 ~0 create:track_station{TargetTrack:[I;0,-1,5],TargetDirection:1b}"),
                        su(st), st.y - oy, sv(st));
                st.placed = true; st.named = false;
                setDirty();
                continue;
            }
            var be = lvl.getBlockEntity(p);
            if (be == null) continue;
            try {
                Object ok = be.getClass().getMethod("updateName", String.class).invoke(be, st.createName());
                if (Boolean.TRUE.equals(ok)) {
                    st.named = true;
                    scheduleDirty = true;
                    if (!isNearHead(p)) lvl.setChunkForced(p.getX() >> 4, p.getZ() >> 4, false);
                    setDirty();
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
    }

    /**
     * Station section: /fill fails completely if ANY part of it is in an unloaded chunk, so first force-load every
     * chunk the 256-block start section touches, wait until they're all loaded, then place station + train.
     */
    private void prepare(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) { phase = 0; return; }
        boolean[] all = {true};
        Frame f = frame();
        f.chunks(-4, SECTION + 2, -1, Z_SPAN, (cx, cz) -> {
            lvl.setChunkForced(cx, cz, true);
            if (!lvl.hasChunk(cx, cz)) all[0] = false;
        });
        prepTicks += INTERVAL;
        if (!all[0] && prepTicks < 600) return;                 // give background loading up to 30 s
        f.chunks(-4, SECTION + 2, -1, Z_SPAN, (cx, cz) -> lvl.getChunk(cx, cz));   // anything still missing: load it now
        Placer.run(s, lvl, f, "place", 0, 0, 0);
        placeTrains(s, lvl, f);
        String base = MaglevConfig.COLOUR.get();
        for (int k = 0; k < TRACKS; k++)   // the express gets its own colour so you can tell it apart
            paint(s, lvl, f, k == 1 ? (base.equals("scarlet") ? "emerald" : "scarlet") : base, DZ * k, trainLen());
        f.chunks(-4, SECTION - SEG - 1, -1, Z_SPAN, (cx, cz) -> lvl.setChunkForced(cx, cz, false));   // keep only the far end forced
        sweepU(s, lvl, -4, SECTION);
        sweepStartIn = 3;
        phase = 0; left = total;
        setDirty();
        broadcast(s, "Station + trains built! Laying " + String.format("%.1f", (total + SECTION) / 1000.0) + " km of line " + Frame.NAMES[dir] + " with "
                + planStations + " stations... (you can ride while it builds)", ChatFormatting.WHITE);
        s.getPlayerList().broadcastSystemMessage(Component.literal("  Next: right-click the station block in the platform floor -> Assemble Train. ")
                .withStyle(ChatFormatting.GRAY).append(MaglevMenu.button("[Menu]", "/maglev", "Open the Maglev menu")), false);
    }

    /** One train per track: rear car + (cars-2) middle cars + front car, glued per car, and the start station ahead of it. */
    private void placeTrains(MinecraftServer s, ServerLevel lvl, Frame f) {
        int len = trainLen(), sx = stationX();
        for (int k = 0; k < TRACKS; k++) {
            int dv = DZ * k;
            Placer.runLines(s, lvl, f, java.util.List.of("execute positioned ~0 ~1 ~4 run kill @e[type=create:super_glue,dx=" + len + ",dy=4,dz=5]"), 0, 0, dv);
            Placer.run(s, lvl, f, "car_rear", 0, 0, dv);
            for (int i = 0; i < cars - 2; i++) Placer.run(s, lvl, f, "car_mid", REAR_LEN + MID_LEN * i, 0, dv);
            Placer.run(s, lvl, f, "car_front", REAR_LEN + MID_LEN * (cars - 2), 0, dv);
            Placer.runLines(s, lvl, f, java.util.List.of("setblock ~" + sx + " ~1 ~2 create:track_station{TargetTrack:[I;0,-1,4],TargetDirection:0b}"), 0, 0, dv);
        }
    }

    /** Colour schemes: swap the livery blocks of the freshly built train (glue box: x0..len, y1..4, z4..8). */
    private static void paint(MinecraftServer s, ServerLevel lvl, Frame f, String scheme, int dz, int len) {
        String[][] swap = switch (scheme) {
            case "scarlet" -> new String[][]{{"blue_concrete", "red_concrete"}, {"light_blue_stained_glass", "pink_stained_glass"}, {"create:light_blue_seat", "create:red_seat"}};
            case "emerald" -> new String[][]{{"blue_concrete", "green_concrete"}, {"light_blue_stained_glass", "lime_stained_glass"}, {"create:light_blue_seat", "create:green_seat"}};
            case "sunset" -> new String[][]{{"blue_concrete", "orange_concrete"}, {"light_blue_stained_glass", "orange_stained_glass"}, {"create:light_blue_seat", "create:orange_seat"}};
            case "midnight" -> new String[][]{{"white_concrete", "gray_concrete"}, {"blue_concrete", "cyan_concrete"}, {"light_blue_stained_glass", "cyan_stained_glass"}, {"create:light_blue_seat", "create:cyan_seat"}};
            default -> new String[0][];
        };
        for (String[] sw : swap) {
            String from = sw[0].contains(":") ? sw[0] : "minecraft:" + sw[0], to = sw[1].contains(":") ? sw[1] : "minecraft:" + sw[1];
            Placer.runLines(s, lvl, f, java.util.List.of("fill ~0 ~1 ~" + (4 + dz) + " ~" + (len - 1) + " ~4 ~" + (8 + dz) + " " + to + " replace " + from), 0, 0, 0);
        }
    }

    private boolean isNearHead(BlockPos p) { return left > 0 && frame().u(p.getX() + 0.5, p.getZ() + 0.5) >= x - SEG * 2; }

    /** Is this piece (starting 'b' blocks after the start section) part of a mid-line stop's platform? */
    private boolean inStopZone(int b) {
        // stops are counted from the start station: k * stopEvery from x0 = the line's origin
        int off = SECTION;   // built=0 is at origin + SECTION
        int m = Math.round((b + off) / (float) stopEvery) * stopEvery - off;
        int half = stopHalf(cars);
        return m > 0 && b >= m - half && b < m + half && left - (m - b) > stopEvery / 2;
    }

    private ServerLevel level(MinecraftServer s) {
        return s.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(dim)));
    }

    private void step(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) { left = 0; return; }
        Frame f = frame();
        // keep the next few chunks loading in the background so the sync load below is usually instant
        f.chunks(x, x + AHEAD, -1, Z_SPAN, (cx, cz) -> lvl.setChunkForced(cx, cz, true));
        // every chunk this piece touches must be fully loaded
        f.chunks(x - 1, x + SEG, -1, Z_SPAN, (cx, cz) -> lvl.getChunk(cx, cz));
        Placer.run(s, lvl, f, left <= terminal() || inStopZone(built) || x < stationX() + trainLen() + 8 ? "segment_terminal" : "segment", x, 0, 0);
        if (built > 0 && (built + SECTION) % stopEvery == 0 && inStopZone(built)) {      // a stop: station right at this piece's start
            String name = nextName();
            java.util.List<String> st = new java.util.ArrayList<>();
            for (int k = 0; k < TRACKS; k++)
                st.add("setblock ~0 ~1 ~" + (2 + DZ * k) + " create:track_station{TargetTrack:[I;0,-1,4],TargetDirection:0b}");
            st.add("setblock ~-4 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\"" + name.toUpperCase() + "\"','\"\"','\"\"']}}");
            Placer.runLines(s, lvl, f, st, x, 0, 0);
            Placer.run(s, lvl, f, "bridge", x - 120, 0, 0);   // footbridge + giant departure board
            addStop(name, x, 1, 2);
            broadcast(s, "New station: " + name, ChatFormatting.AQUA);
        }
        // release chunks we've passed
        f.chunks(x - SEG, x - 2, -1, Z_SPAN, (cx, cz) -> lvl.setChunkForced(cx, cz, false));
        sweepU(s, lvl, x - SEG * 2, x + SEG);
        x += SEG; left -= SEG; built += SEG;
        if (built % 1024 == 0) broadcast(s, built + " blocks of guideway laid", ChatFormatting.GRAY);
        if (left <= 0) {
            left = 0;
            Placer.run(s, lvl, f, "finish", x, 0, 0);
            addStop(endName, x - 20, 1, 2);
            Placer.run(s, lvl, f, "bridge", x - 150, 0, 0);
            release(s);
            broadcast(s, "Line finished: " + (built + SECTION) + " blocks, " + mains(0).size() + " stations, " + TRACKS + " platforms each.", ChatFormatting.GREEN);
            s.getPlayerList().broadcastSystemMessage(Component.literal("  ").append(MaglevMenu.button("[Get Autopilot]", "/maglev autopilot", "Schedule that stops at every station")), false);
        }
        setDirty();
    }

    /** Remove loose items (seeds, saplings, loot popped off by the clearing) and falling blocks from a stretch of line. */
    static void sweep(MinecraftServer s, ServerLevel lvl, int fromX, int toX, int y, int z) {
        CommandSourceStack at = s.createCommandSourceStack().withLevel(lvl).withSuppressedOutput().withPermission(2);
        String box = "x=" + fromX + ",y=" + (y - 4) + ",z=" + (z - 1) + ",dx=" + (toX - fromX) + ",dy=20,dz=" + (Z_SPAN + 2);
        s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:item," + box + "]");
        s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:falling_block," + box + "]");
    }

    /** sweep loose items / falling blocks off the line between u0 and u1 (all tracks) */
    void sweepU(MinecraftServer s, ServerLevel lvl, int u0, int u1) {
        BlockPos a = frame().at(u0, -4, -1), b = frame().at(u1, 16, Z_SPAN + 1);
        int x0 = Math.min(a.getX(), b.getX()), z0 = Math.min(a.getZ(), b.getZ());
        CommandSourceStack at = s.createCommandSourceStack().withLevel(lvl).withSuppressedOutput().withPermission(2);
        String box = "x=" + x0 + ",y=" + (oy - 4) + ",z=" + z0 + ",dx=" + Math.abs(a.getX() - b.getX()) + ",dy=20,dz=" + Math.abs(a.getZ() - b.getZ());
        s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:item," + box + "]");
        s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:falling_block," + box + "]");
    }

    /** Un-force every chunk the builder may have forced around the head. */
    private void release(MinecraftServer s) {
        if (!hasLine) return;
        ServerLevel lvl = level(s);
        if (lvl == null) return;
        frame().chunks(x - SEG * 2, x + AHEAD + SEG, -1, Z_SPAN, (cx, cz) -> lvl.setChunkForced(cx, cz, false));
    }

    private static void broadcast(MinecraftServer s, String text, ChatFormatting color) {
        s.getPlayerList().broadcastSystemMessage(Component.literal("[Maglev] ").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                .append(Component.literal(text).withStyle(color)), false);
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putString("Dim", dim);
        tag.putInt("Dir", dir);
        tag.putInt("X", x); tag.putInt("Y", y); tag.putInt("Z", z);
        tag.putInt("Left", left); tag.putInt("Built", built); tag.putBoolean("HasLine", hasLine); tag.putInt("NextName", nextName);
        tag.putInt("Phase", phase); tag.putInt("OX", ox); tag.putInt("OY", oy); tag.putInt("OZ", oz);
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        for (Station st : stations) {
            CompoundTag t = new CompoundTag();
            t.putString("Name", st.name); t.putInt("X", st.x); t.putInt("Y", st.y); t.putInt("Z", st.z); t.putBoolean("Named", st.named); t.putBoolean("Twin", st.twin); t.putBoolean("Placed", st.placed); t.putInt("Track", st.track);
            list.add(t);
        }
        tag.put("Stations", list);
        tag.putBoolean("V3", true);
        tag.putBoolean("Autopilot", autopilot);
        CompoundTag sk = new CompoundTag();
        skips.forEach((k, set) -> {
            net.minecraft.nbt.ListTag l = new net.minecraft.nbt.ListTag();
            for (String n : set) l.add(net.minecraft.nbt.StringTag.valueOf(n));
            sk.put(String.valueOf(k), l);
        });
        tag.put("Skips", sk);
        tag.putInt("ClearX", clearX); tag.putInt("ClearEnd", clearEnd); tag.putBoolean("Clearing", clearing);
        tag.putInt("PlanKm", planKm); tag.putInt("PlanStations", planStations); tag.putInt("PlanDir", planDir);
        tag.putInt("Cars", cars); tag.putInt("PlanCars", planCars);
        net.minecraft.nbt.ListTag pn = new net.minecraft.nbt.ListTag();
        for (String n : planNames) pn.add(net.minecraft.nbt.StringTag.valueOf(n));
        tag.put("PlanNames", pn);
        tag.putInt("Total", total); tag.putInt("StopEvery", stopEvery); tag.putString("EndName", endName);
        return tag;
    }

    private static BuilderJob load(CompoundTag tag, HolderLookup.Provider registries) {
        BuilderJob j = new BuilderJob();
        j.dim = tag.getString("Dim");
        j.x = tag.getInt("X"); j.y = tag.getInt("Y"); j.z = tag.getInt("Z");
        j.left = tag.getInt("Left"); j.built = tag.getInt("Built"); j.hasLine = tag.getBoolean("HasLine"); j.nextName = tag.getInt("NextName");
        j.phase = tag.getInt("Phase"); j.ox = tag.getInt("OX"); j.oy = tag.getInt("OY"); j.oz = tag.getInt("OZ");
        j.dir = tag.getInt("Dir");
        if (!tag.contains("Dir")) { j.x -= j.ox; }   // before 3.2 the head was stored as a world x (lines always went east)
        for (net.minecraft.nbt.Tag t0 : tag.getList("Stations", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            CompoundTag t = (CompoundTag) t0;
            Station st = new Station(t.getString("Name"), t.getInt("X"), t.getInt("Y"), t.getInt("Z"));
            st.track = t.getInt("Track");
            st.named = t.getBoolean("Named");
            st.twin = t.getBoolean("Twin");
            st.placed = !t.contains("Placed") || t.getBoolean("Placed");
            j.stations.add(st);
        }
        // lines built before 2.9: Create still has the old names (no " P1" suffix) - rename them once
        CompoundTag sk = tag.getCompound("Skips");
        for (String k : sk.getAllKeys()) {
            java.util.Set<String> set = new java.util.HashSet<>();
            for (net.minecraft.nbt.Tag t0 : sk.getList(k, net.minecraft.nbt.Tag.TAG_STRING)) set.add(t0.getAsString());
            j.skips.put(Integer.parseInt(k), set);
        }
        j.autopilot = tag.getBoolean("Autopilot");
        j.clearX = tag.getInt("ClearX"); j.clearEnd = tag.getInt("ClearEnd"); j.clearing = tag.getBoolean("Clearing");
        if (!tag.contains("Dir") && j.clearing) { j.clearX -= j.ox; j.clearEnd -= j.ox; }
        if (tag.contains("PlanKm")) {
            j.planKm = tag.getInt("PlanKm"); j.planStations = tag.getInt("PlanStations"); j.planDir = tag.contains("PlanDir") ? tag.getInt("PlanDir") : -1;
            j.planNames.clear();
            for (net.minecraft.nbt.Tag t0 : tag.getList("PlanNames", net.minecraft.nbt.Tag.TAG_STRING)) j.planNames.add(t0.getAsString());
            if (tag.contains("Cars")) { j.cars = tag.getInt("Cars"); j.planCars = tag.getInt("PlanCars"); }
            j.total = tag.getInt("Total"); j.stopEvery = tag.getInt("StopEvery"); j.endName = tag.getString("EndName");
            j.fixPlan();
        }
        if (!tag.getBoolean("V3")) { for (Station st : j.stations) st.named = false; j.setDirty(); }
        // lines built before 2.2.2 have one-way stations only: give every stop its opposite-direction twin
        if (j.stations.stream().noneMatch(st -> st.twin)) {
            for (Station main : new java.util.ArrayList<>(j.stations)) j.stations.add(Station.twinOf(main));
            j.setDirty();
        }
        return j;
    }
}
