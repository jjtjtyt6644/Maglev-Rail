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
    static final int REAR_LEN = 34, MID_LEN = 27, FRONT_LEN = 33, FRONT_BOGEY = 18, REAR_BOGEY = 14;
    static final int MIN_CARS = 2, MAX_CARS = 8;
    /** cars of the trains running now (cars), the longest train the platforms fit (platCars) and the next line's (planCars) */
    int cars = 4, platCars = 4, planCars = 4;
    static int trainLen(int cars) { return REAR_LEN + MID_LEN * (cars - 2) + FRONT_LEN; }
    /** start station block (1 block ahead of the front bogey), relative to the build spot */
    static int stationX(int cars) { return REAR_LEN + MID_LEN * (cars - 2) + FRONT_BOGEY + 1; }
    /** half the platform at a stop: trains stop CENTRED on the stop (both directions), so half a train + a margin */
    static int stopHalf(int cars) { return Math.max(64, (trainLen(cars) / 2 + 20 + SEG - 1) / SEG * SEG); }
    /** the longest train (cars) that fits platforms built for 'platCars' */
    static int maxCarsFor(int platCars) { int n = MIN_CARS; while (n < MAX_CARS && trainLen(n + 1) / 2 + 6 <= stopHalf(platCars)) n++; return n; }
    int trainLen() { return trainLen(cars); }
    int stationX() { return stationX(cars); }
    private int terminal() { return terminal(cars); }
    private static final String[] NAMES = {"Azure Junction", "Scarlet Pass", "Lodestone", "Flux Valley", "Neodymium Heights",
            "Galena Park", "Tesla Point", "Ferrous Falls", "Polarity Bay", "Magnetar", "Coil Harbour", "Levitas",
            "Gauss Gardens", "Ampere Cross", "Volta Quay", "Faraday Fields"};
    public static final int MAX_STATIONS = 200, MAX_KM = 256;   // no real limit: the line just gets longer
    public static final int TOTAL = 8192;
    public static final int MORE = 4096;
    private static final int SEG = 32, TERMINAL = 160, AHEAD = 48, Z_SPAN = 30, INTERVAL = 10;
    static final int Z_SPAN_PUBLIC = Z_SPAN;
    int mainEnd() { return x; }
    /** how far a platform's track goes (chainage of its route) */
    int trackEnd(int track) { for (Branch b : branches) if (b.track() == track) return b.x; return x; }
    ServerLevel levelOf(MinecraftServer s) { return level(s); }
    /** when the line is removed: every station spot it ever used, cleaned once its chunk is in (station, signs, boards) */
    private final java.util.List<Long> wipe = new java.util.ArrayList<>();
    private boolean wipeStarted;
    /** chunks whose original ground is saved (Snapshots) - put back when the line is removed */
    final java.util.Set<Long> snapped = new java.util.HashSet<>();
    private boolean snapOn, restoreAnnounced;
    boolean snapshotsOn() { return snapOn && !clearing; }
    int lineY() { return oy; }
    /** inside the line's own footprint (main line or a branch, curves included)? */
    boolean inFootprint(int wx, int wz) {
        if (fits(route, wx, wz, x, Z_SPAN)) return true;
        for (Branch b : branches) if (b.route != null && fits(b.route, wx, wz, b.x, b.route.span())) return true;
        return false;
    }
    private static boolean fits(Route r, int wx, int wz, int end, int span) {
        double[] uv = r.uvAny(wx + 0.5, wz + 0.5);
        double u = uv[0], v = uv[1];
        int c = r.cornerAt((int) Math.floor(u));
        if (c >= 0) { int[] box = r.cornerBox(c); return v >= box[2] - 4 && v <= box[3] + 4; }
        return u >= -12 && u <= end + 24 && v >= -6 && v <= span + 4;
    }
    /** save the ground of a chunk the builder is about to change (once) */
    private static void snap(ServerLevel lvl, int cx, int cz) { Snapshots.capture(lvl, get(lvl.getServer()), cx, cz); }
    /** Remove line: put the saved ground back, a few chunks per tick */
    private void restoreStep(MinecraftServer s, ServerLevel lvl) {
        if (!restoreAnnounced) { restoreAnnounced = true; broadcast(s, "Putting the ground back the way it was...", ChatFormatting.GRAY); }
        long t0 = System.nanoTime();
        for (java.util.Iterator<Long> it = snapped.iterator(); it.hasNext() && System.nanoTime() - t0 < 12_000_000L; ) {
            if (Snapshots.restore(lvl, this, it.next())) it.remove();
        }
        if (snapped.isEmpty()) { Snapshots.deleteAll(lvl); snapOn = false; }
        setDirty();
    }
    /** routes laid at the same time (main line + branches): more is faster but needs more memory for the terrain ahead */
    private static final int PARALLEL = 4;
    /** terrain this far past the build head is asked for early (generated in the background, not ticking) */
    private static final int PRELOAD = 192, PRELOAD_LITE = 64;
    /** platforms/tracks per line (gen_maglev.py TRACKS / DZ): 1 = local, 2 = express, 3 = local (staggered) */
    public static final int TRACKS = 3, DZ = 9;
    public static final String[] KIND = {"Local", "Express", "Local", "Branch", "Branch"};

    // ---------------------------------------------------------------- branch lines (platforms 4 and 5)
    /**
     * A single-track branch beside the main line: platform 4 runs off to the LEFT, platform 5 to the RIGHT. It shares
     * the start station, runs alongside for a bit, curves away (90 degrees) and ends at its own terminus.
     */
    static final class Branch {
        int num;                  // platform number 4..16 (the order they were planned in)
        Route route;
        int phase;                // 0 not started, 1 start section, 2 laying track, 3 done
        int x, left, total, stopEvery, corner = -1, cornerCol, clearX = Integer.MIN_VALUE;
        int turnAt = BRANCH_TURN; // where it bends away (outer branches first, so they never cross)
        String endName;
        /** which side of the main line it runs on and how far out (0 = right next to the main line). Lines from
         *  before 3.8 alternate by platform number: 4 left, 5 right, 6 left... */
        boolean onLeft;
        int lane;
        /** planned stations on this branch (start + stops on the way + terminus) and its length (0 = automatic) */
        int stops = 4, km = 0;
        /** 3.9: the main-line station it leaves from (0 = the interchange): it runs beside the main line to there, stops
         *  at that station (a transfer) and bends away after it. fromU = that station's chainage, fromName its name */
        int fromU, from;
        String fromName;
        /** 3.9: the names planned for its own stations (stops on the way..., terminus last) and how many are used */
        final java.util.List<String> names = new java.util.ArrayList<>();
        int named;
        int track() { return num - 1; }
        boolean isLeft() { return onLeft; }
        /** 0 = right next to the main line, 1 = next one out, ... */
        int depth() { return lane; }
        int turn() { return isLeft() ? -1 : 1; }
        String side() { return (isLeft() ? "left" : "right") + " branch" + (depth() > 0 ? " " + (depth() + 1) : ""); }
    }
    final java.util.List<Branch> branches = new java.util.ArrayList<>();
    /** trains on the next line: 3 main-line trains + one per branch (up to MAX_TRAINS) */
    int planTrains = 5;
    static final int MAX_TRAINS = 16;
    boolean planBranches = true;   // (older saves) - planTrains > 3 now
    static final int BRANCH_TURN = 320;   // where the inner-most branch bends away (after its start platform + train)
    // ---- the service plan (3.8): which main platforms are express, branches per side, where they split off, branch stops ----
    /** bit k set = main-line platform k+1 runs an express (skips every other middle station). Default: platform 2. */
    int planExpress = 0b010, express = 0b010;
    /** branches on each side of the main line for the next line (planTrains = 3 + left + right) */
    int planLeft = 1, planRight = 1;
    /** where the branches split off the main line (blocks from the start, multiple of 32), stations and length per branch */
    int planSplit = BRANCH_TURN, planBranchStops = 4, planBranchKm = 0;
    static final int MAX_BRANCH_STOPS = 24, MAX_SPLIT = 4096;
    // ---- 3.9 ----
    /** service hours: the night break runs from closeHour to openHour (game clock, whole hours) */
    int closeHour = 23, openHour = 6;
    /** rush hour: extra express service (rushMask = platforms that run express then) in the morning and evening */
    boolean rushOn;
    int rushMask = 0b100, rushAm = 7, rushPm = 17, rushLen = 2;
    /** it's rush hour right now (worked out every second, not saved) */
    boolean rushNow;
    /** main-line platforms (bits 0-2) whose train is switched off: it stays parked at the interchange */
    int mainOff;
    /** where the left / right branches leave the main line: 0 = the interchange, i = main-line station number i (0-based) */
    int planLeftFrom, planRightFrom;
    /** planned names for each branch's own stations, by platform number (stops on the way..., terminus last) */
    final java.util.Map<Integer, java.util.List<String>> planBranchNames = new java.util.HashMap<>();
    /** station themes by station name: classic / glass / brick / japanese / dark */
    final java.util.Map<String, String> themes = new java.util.HashMap<>();

    /** game-clock hour -> ticks into the Minecraft day (06:00 = 0) */
    static long hourTicks(int h) { return (long) Math.floorMod(h - 6, 24) * 1000L; }
    /** t in [a, b) on a 24 000-tick clock (wraps round midnight); a == b = never */
    static boolean inWindow(long t, long a, long b) { return a != b && (a < b ? t >= a && t < b : t >= a || t < b); }
    static String hh(int h) { return String.format("%02d:00", Math.floorMod(h, 24)); }
    boolean isNightTime(long t) { return inWindow(t, hourTicks(closeHour), hourTicks(openHour)); }
    boolean rushTime(long t) {
        return rushOn && (inWindow(t, hourTicks(rushAm), hourTicks(rushAm + rushLen)) || inWindow(t, hourTicks(rushPm), hourTicks(rushPm + rushLen)));
    }
    /** express platforms right now: the built ones, plus the rush-hour ones while it's rush hour */
    int expressNow() { return (express | (rushNow ? rushMask : 0)) & 0b111; }
    /** a main-line platform whose train is switched off */
    boolean isOff(int track) { return track < TRACKS && (mainOff >> track & 1) != 0; }
    void fixHours() {
        closeHour = Math.floorMod(closeHour, 24); openHour = Math.floorMod(openHour, 24);
        rushAm = Math.floorMod(rushAm, 24); rushPm = Math.floorMod(rushPm, 24);
        rushLen = Math.max(1, Math.min(6, rushLen));
        rushMask &= 0b111;
        if (((express | rushMask) & 0b111) == 0b111) rushMask &= ~express & ~0b001;   // keep a local running at rush hour too
        mainOff &= 0b111;
        if (mainOff == 0b111) mainOff = 0b110;   // at least one main-line train
    }
    /** sideways offset of a branch's own v=0 from the main line's: branches sit flush, side by side, outwards */
    private static int branchOffset(Branch b) { return b.isLeft() ? -DZ * (b.lane + 1) : 27 + DZ * b.lane; }
    /** the outermost sideways positions (main-line v) any branch of this line reaches: {min, max} */
    int[] branchSpan() {
        int lo = -3, hi = Z_SPAN;
        for (Branch b : branches) { int o = branchOffset(b); lo = Math.min(lo, o - 3); hi = Math.max(hi, o + 14); }
        return new int[]{lo, hi};
    }
    /** "Local" / "Express" / "Branch" for a platform (track index) on this line */
    String kind(int track) { return track >= TRACKS ? "Branch" : (expressNow() >> track & 1) != 0 ? "Express" : "Local"; }
    boolean isExpress(int track) { return track < TRACKS && (expressNow() >> track & 1) != 0; }
    /** what the platform signs say: the built service (rush hour doesn't repaint them) */
    String signKind(int track) { return track >= TRACKS ? "Branch" : (express >> track & 1) != 0 ? "Express" : "Local"; }
    /** keep the service plan sane: counts in range, split point on the 32-block grid */
    void fixServices() {
        planExpress &= 0b111;
        planLeft = Math.max(0, Math.min(MAX_TRAINS - TRACKS, planLeft));
        planRight = Math.max(0, Math.min(MAX_TRAINS - TRACKS - planLeft, planRight));
        planTrains = TRACKS + planLeft + planRight;
        planBranches = planTrains > TRACKS;
        planSplit = Math.max(BRANCH_TURN, Math.min(MAX_SPLIT, (planSplit - BRANCH_TURN) / 128 * 128 + BRANCH_TURN));
        planBranchStops = Math.max(2, Math.min(MAX_BRANCH_STOPS, planBranchStops));
        planBranchKm = Math.max(0, Math.min(MAX_KM, planBranchKm));
    }
    /** split trains between the sides the way older versions did: left first, alternating (planTrains = 3 + branches) */
    void setTrains(int n) {
        int br = Math.max(0, Math.min(MAX_TRAINS, n) - TRACKS);
        planLeft = (br + 1) / 2; planRight = br / 2;
        fixServices();
    }
    private static final String[] COLOURS = {"sunset", "midnight", "emerald", "scarlet", "classic"};
    /** main-line livery: express trains get their own colour so you can tell them apart */
    String liveryFor(int track, String base) { return track < TRACKS && (express >> track & 1) != 0 ? (base.equals("scarlet") ? "emerald" : "scarlet") : base; }

    /** platforms on this line: 3 main + any branches */
    int trackCount() { return TRACKS + branches.size(); }
    /** the route a platform's track follows */
    Route routeFor(int track) {
        for (Branch b : branches) if (b.track() == track && b.route != null) return b.route;
        return route;
    }
    /** sideways position (route v) of a platform's station markers row */
    static int stationV(int track) { return track < TRACKS ? 2 + DZ * track : 2; }
    /** the (main) station of a platform with this name, or null */
    Station stationOn(int track, String name) {
        for (Station st : stations) if (!st.twin && st.track == track && st.name.equals(name)) return st;
        return null;
    }
    // ---------------------------------------------------------------- build progress (the menu's checklist)
    private static com.google.gson.JsonObject step(String name, String state, String detail, double frac) {
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("name", name); o.addProperty("state", state); o.addProperty("detail", detail); o.addProperty("frac", Math.max(0, Math.min(1, frac)));
        return o;
    }

    /** rough seconds for the builder to lay 'blocks' of line (+ bends), at the measured build speed */
    private double layTime(int blocks, int corners) { return Math.max(0, blocks) / Math.max(20.0, buildRate) + corners * 4; }
    /** blocks of line laid per second lately (smoothed) - for the time-left estimate */
    private double buildRate = 120;

    /**
     * What the builder is doing, step by step: the interchange + trains, the main line, each branch, then ready.
     * state: done / active / todo. Also 'now' (one line) and 'eta' (seconds left, rough).
     */
    com.google.gson.JsonObject progress() {
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        if (!hasLine) { o.add("steps", steps); return o; }
        boolean prep = phase == 1, mainDone = !prep && left <= 0 && corner < 0;
        int trains = trackCount();
        steps.add(step("Interchange + " + trains + " trains", prep ? "active" : "done",
                prep ? "Loading the terrain, then the station and trains" : trains + " trains waiting at " + (mains(0).isEmpty() ? "the first station" : mains(0).get(0).name),
                prep ? Math.min(0.95, prepTicks / 600.0) : 1));
        int mainLen = SECTION + built + Math.max(0, left), mainStations = Math.max(planStations, mains(0).size());
        int curvesLeft = curves ? (int) Math.max(0, Math.round(left / (double) Math.max(640, stopEvery))) : 0;
        steps.add(step("Main line (platforms 1-3)", prep ? "todo" : mainDone ? "done" : "active",
                String.format("%.1f / %.1f km  ·  %d of %d stations", (SECTION + built) / 1000.0, mainLen / 1000.0, mains(0).size(), mainStations),
                (SECTION + built) / (double) Math.max(1, mainLen)));
        double eta = prep ? 15 + layTime(total, curvesLeft) : mainDone ? 0 : layTime(left, curvesLeft);
        double branchEta = 0;
        for (Branch b : branches) {
            int bLen = SECTION + Math.max(b.total, 0), bDone = b.phase >= 2 ? b.x : SECTION, st = mains(b.track()).size();
            String side = Character.toUpperCase(b.side().charAt(0)) + b.side().substring(1);
            String state = b.phase == 3 ? "done" : b.phase == 2 ? "active" : "todo";
            steps.add(step(side + " (platform " + b.num + ") to " + b.endName, state,
                    b.phase == 3 ? String.format("%.1f km  ·  %d stations", b.x / 1000.0, st)
                            : String.format("%.1f / %.1f km  ·  %d of %d stations", bDone / 1000.0, bLen / 1000.0, st, Math.max(2, b.stops) + (b.fromU > 0 ? 1 : 0)),
                    b.phase == 3 ? 1 : bDone / (double) Math.max(1, bLen)));
            if (b.phase != 3) branchEta = Math.max(branchEta, layTime(bLen - bDone, b.route != null && b.route.legs.size() > 1 ? 0 : 1));
        }
        eta = Math.max(eta, branchEta);   // the branches are laid at the same time as the main line
        boolean fin = isFinished();
        steps.add(step("Ready - press Start", fin ? "done" : "todo", fin ? "All " + trains + " trains can run" : "Trains can start when everything above is built", fin ? 1 : 0));
        o.add("steps", steps);
        String now;
        if (clearing) now = rebuildAfter ? "Clearing the old line - then it's built again" : "Removing the line";
        else if (prep) now = "Loading the terrain around the interchange";
        else if (fin) now = "Line finished";
        else {
            java.util.List<String> parts = new java.util.ArrayList<>();
            if (!mainDone) parts.add(corner >= 0 ? "curving the main line" : noMidStops ? "adding a station at the end" : "laying the main line");
            for (Branch b : branches) if (b.phase == 2) parts.add(b.corner >= 0 ? "curving the " + b.side() + " away" : "laying the " + b.side());
            int brs = parts.size() - (mainDone ? 0 : 1);
            String first = parts.isEmpty() ? "finishing off" : parts.get(0);
            if (!mainDone && brs > 0) first += " + " + brs + " branch" + (brs == 1 ? "" : "es");   // short: the checklist shows the rest
            else if (mainDone && parts.size() > 1) first = "laying " + parts.size() + " branches at once";
            now = Character.toUpperCase(first.charAt(0)) + first.substring(1);
        }
        o.addProperty("now", now);
        o.addProperty("eta", (int) Math.round(eta));
        return o;
    }

    /** a branch station marker the branch builder hasn't laid the track for yet */
    private boolean branchHeadNear(Station st) {
        for (Branch b : branches) if (b.track() == st.track) return b.phase < 3 && su(st) >= b.x - SEG;
        return false;
    }

    boolean branchesDone() { return branches.stream().allMatch(b -> b.phase == 3); }

    private String dim = Level.OVERWORLD.location().toString();
    /** x = how far the builder head is ALONG the line (u, from the origin); y = origin height */
    private int x, y, z, left, built;
    /** build direction: 0 east, 1 south, 2 west, 3 north */
    int dir;

    /** the line's shape: straight legs + curved corners (chainage u along it, v sideways) */
    Route route = new Route(0, 0, 0, 0);
    /** this line bends left and right between stations / the next one will */
    boolean curves, planCurves = true;
    /** building a corner: index of the leg before it (-1 = none) and how many columns are done */
    private int corner = -1, cornerCol;
    Frame frame() { return route.frame(0); }
    /** {chainage, v} of a world position (on a leg or a corner) */
    double[] uv(double x, double z) { return route.uvAny(x, z); }
    /** a station's position along the line (u) and sideways (v), in line coordinates */
    int su(Station st) { cacheUV(st); return st.cu; }
    int sv(Station st) { cacheUV(st); return st.cv; }
    /** a station's (u, v) only changes when it moves or its route bends again: work it out once, not every frame */
    private void cacheUV(Station st) {
        Route r = routeFor(st.track);
        if (st.cR == r && st.cX == st.x && st.cZ == st.z && st.cLegs == r.legs.size()) return;
        double[] uv = r.uvAny(st.x + 0.5, st.z + 0.5);
        st.cu = (int) Math.floor(uv[0]); st.cv = (int) Math.floor(uv[1]);
        st.cR = r; st.cX = st.x; st.cZ = st.z; st.cLegs = r.legs.size();
    }
    /** run a datapack piece / some lines at chainage u (in whichever leg that is) */
    void place(MinecraftServer s, ServerLevel lvl, String name, int u, int y, int v) {
        Route.Leg l = route.legFor(u);
        Placer.runLines(s, lvl, route.frame(l), pieceLines(s, name), u - l.shift, y, v);
        if (y == 0 && v == 0) {
            if (name.equals("segment") || name.equals("segment_terminal")) piers(lvl, route, u, u + SEG - 1, TRACKS, false);
            else if (name.equals("place")) piers(lvl, route, -2, SECTION - 1, TRACKS, false);
            else if (name.equals("clear")) piers(lvl, route, u, u + SEG - 1, TRACKS, true);
        }
    }

    /** The pieces build piers 30 blocks deep; carry every pier on down to solid ground (build) or take the deep
     *  part away again (remove). Piers stand every 16 blocks (2 wide) under each track. */
    private void piers(ServerLevel lvl, Route r, int u0, int u1, int tracks, boolean remove) {
        for (int u = Math.max(u0, -2); u <= u1; u++) {
            if (Math.floorMod(u, 16) > 1 || r.cornerAt(u) >= 0) continue;
            for (int k = 0; k < tracks; k++) {
                BlockPos below = r.at(u, -31, 6 + DZ * k);
                if (!ready(lvl, below.getX() >> 4, below.getZ() >> 4)) continue;
                if (remove) Corner.pierUp(lvl, below);
                else if (lvl.getBlockState(below.above()).is(net.minecraft.world.level.block.Blocks.LIGHT_GRAY_CONCRETE)) Corner.pierDown(lvl, below);
            }
        }
    }
    /** main-line pieces with platform signs say LOCAL / EXPRESS: rewrite them for this line's service plan */
    private static final java.util.Map<String, java.util.List<String>> KIND_LINES = new java.util.HashMap<>();
    java.util.List<String> pieceLines(MinecraftServer s, String name) {
        java.util.List<String> base = Placer.lines(s, name);
        if (express == 0b010 || !(name.equals("place") || name.equals("segment_terminal") || name.equals("platform_piece"))) return base;
        return KIND_LINES.computeIfAbsent(name + "|" + express, key -> {
            java.util.List<String> out = new java.util.ArrayList<>(base.size());
            for (String line : base) {
                String t = line;
                for (int k = 0; k < TRACKS; k++)
                    t = t.replace("'\"PLATFORM\"','\"" + (k + 1) + "\"','\"" + (k == 1 ? "EXPRESS" : "LOCAL") + "\"'",
                            "'\"PLATFORM\"','\"" + (k + 1) + "\"','\"" + signKind(k).toUpperCase() + "\"'");
                out.add(t);
            }
            return out;
        });
    }

    /**
     * /maglev check found a hole in the main line between u0 and u1: lay the pieces again on the builder's 32-block
     * grid, WITH platform where the line has one (a plain piece there used to wipe the platform), then put the
     * footbridge and name sign of any station it touched back. Station blocks come back by themselves (nameStations).
     */
    void repair(MinecraftServer s, ServerLevel lvl, int u0, int u1) {
        java.util.List<Station> m0 = mains(0);
        java.util.Set<Station> touched = new java.util.LinkedHashSet<>();
        int half = stopHalf(platCars);
        for (int u = Math.floorDiv(u0, SEG) * SEG; u <= u1; u += SEG) {
            if (u < -SEG || route.cornerAt(u) >= 0 || route.cornerAt(u + SEG - 1) >= 0) continue;   // curves are Create's own bezier track
            Station at = null;
            for (Station st : m0) if (st.c != Integer.MIN_VALUE && u + SEG > st.c - half && u <= st.c + half) at = st;
            boolean plat = u < trainLen(platCars) + 8 || u >= x - terminal(platCars) || at != null;
            route.chunks(u - 2, u + SEG + 2, -2, Z_SPAN + 1, (cx, cz) -> lvl.getChunk(cx, cz));
            keepLoaded(lvl, route, u - 2, u + SEG + 2, Z_SPAN + 1, 200, s);   // so Create links the new track up
            place(s, lvl, plat ? "segment_terminal" : "segment", u, 0, 0);
            if (at != null) touched.add(at);
        }
        for (Station st : touched) {
            if (!m0.isEmpty() && st == m0.get(0)) continue;   // the interchange's footbridge is part of its start section
            place(s, lvl, "bridge", st.c - 4, 0, 0);
            placeLines(s, lvl, java.util.List.of("setblock ~-4 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\"" + st.name.toUpperCase() + "\"','\"\"','\"\"']}}"), st.c, 0, 0);
        }
    }
    private void placeLines(MinecraftServer s, ServerLevel lvl, Route r, java.util.List<String> lines, int u, int y, int v) {
        Route.Leg l = r.legFor(u);
        Placer.runLines(s, lvl, r.frame(l), lines, u - l.shift, y, v);
    }
    private void placeIn(MinecraftServer s, ServerLevel lvl, Route r, String name, int u) {
        Route.Leg l = r.legFor(u);
        Placer.run(s, lvl, r.frame(l), name, u - l.shift, 0, 0);
        if (name.equals("br_segment") || name.endsWith("_segment_terminal")) piers(lvl, r, u, u + SEG - 1, 1, false);
        else if (name.endsWith("_place")) piers(lvl, r, -2, SECTION - 1, 1, false);
        else if (name.equals("br_clear")) piers(lvl, r, u, u + SEG - 1, 1, true);
    }
    private void placeLines(MinecraftServer s, ServerLevel lvl, java.util.List<String> lines, int u, int y, int v) {
        Route.Leg l = route.legFor(u);
        Placer.runLines(s, lvl, route.frame(l), lines, u - l.shift, y, v);
    }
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
    /** Stop all is on: every train is held still (re-checked every 5 s) until Resume */
    boolean halted;
    boolean nightParked;   // night break: parked at the interchange 23:00-06:00
    private int lastWarn;
    private boolean readyAnnounced = true;   // (true after loading a finished line: don't announce it again)  // last "closing / opening in N minutes" warning sent
    static void setHalted(MinecraftServer s, boolean on) { BuilderJob j = get(s); j.halted = on; j.setDirty(); }
    public static void setAutopilot(MinecraftServer s, boolean on) { BuilderJob j = get(s); j.autopilot = on; j.setDirty(); }
    boolean autopilotOn() { return autopilot && hasLine && !clearing; }   // (x can be negative, so it can't double as the on/off flag)

    /** Does platform 'track' stop at station number idx (0 = west end)? Ends always stop. */
    boolean stopsAt(int track, int idx) {
        java.util.List<Station> m = mains(track);
        if (idx <= 0 || idx >= m.size() - 1) return true;
        java.util.Set<String> sk = skips.get(track);
        if (sk != null) return !sk.contains(m.get(idx).name);
        return !isExpress(track) || idx % 2 == 0;   // default: an express skips every other middle station
    }

    public static String setStop(MinecraftServer s, int track, int idx, boolean stop) {
        BuilderJob j = get(s);
        if (track < 0 || track >= j.trackCount()) return "Platform 1-" + j.trackCount() + ".";
        java.util.List<Station> m = j.mains(track);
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
    /** after removing, build the same line again at the same spot (Rebuild button) */
    private boolean rebuildAfter;
    private int rebuildDir;

    public static String startRebuild(MinecraftServer s) {
        BuilderJob j = get(s);
        if (!j.hasLine) return "There's no line to rebuild.";
        String err = startRemoval(s);
        if (err != null) return err;
        j.rebuildAfter = true; j.rebuildDir = j.dir;
        j.setDirty();
        broadcast(s, "Rebuilding: clearing everything first, then the line is built again right here.", ChatFormatting.YELLOW);
        return null;
    }

    public static String startRemoval(MinecraftServer s) {
        BuilderJob j = get(s);
        if (!j.hasLine) return "There's no line to remove.";
        if (j.clearing) return "Already removing the line.";
        j.left = 0; j.phase = 0; j.staggerTrack = -1;
        j.release(s);
        j.clearing = true;
        j.clearX = -8; j.cornerCol = 0; j.corner = -1;
        j.clearEnd = j.x + 16;
        j.setDirty();
        broadcast(s, "Removing the line... (" + String.format("%.1f", (j.clearEnd - j.clearX) / 1000.0) + " km)", ChatFormatting.YELLOW);
        return null;
    }

    /** removal runs several pieces per builder tick, so it's quick */
    private void clearStep(MinecraftServer s) {
        long t0 = System.nanoTime();   // quick, but never more than ~15 ms of a tick (no server hangs)
        for (int i = 0; i < 8 && clearing && System.nanoTime() - t0 < 15_000_000L; i++) if (!clearPiece(s)) break;
    }

    /** ask for the chunks of a stretch; true once they're all loaded (no blocking load on the server thread) */
    private static boolean chunksReady(ServerLevel lvl, Route r, int u0, int u1, int span) {
        boolean[] ok = {true};
        // a margin all round: fill/setblock also update the neighbours one block outside the piece, and reading an
        // unloaded chunk there would load it synchronously (that can stall the server for a minute)
        r.chunks(u0 - 1, u1 + 1, -3, span + 1, (cx, cz) -> { force(lvl, cx, cz, true); if (!ready(lvl, cx, cz)) ok[0] = false; else snap(lvl, cx, cz); });
        return ok[0];
    }
    /** really loaded (hasChunk only says the chunk was asked for - touching it before it's in blocks the server) */
    static boolean ready(ServerLevel lvl, int cx, int cz) { return lvl.getChunkSource().getChunkNow(cx, cz) != null; }

    private static boolean areaReady(ServerLevel lvl, int cx, int cz, int r) {
        boolean ok = true;
        for (int i = -r; i <= r; i++) for (int k = -r; k <= r; k++) { force(lvl, cx + i, cz + k, true); if (!ready(lvl, cx + i, cz + k)) ok = false; }
        return ok;
    }
    private void releaseArea(MinecraftServer s, int cx, int cz, int r) {
        int until = s.getTickCount() + 100;
        for (int i = -r; i <= r; i++) for (int k = -r; k <= r; k++) tempForced.merge(net.minecraft.world.level.ChunkPos.asLong(cx + i, cz + k), until, Math::max);
    }
    /** let go of a stretch's chunks - a few seconds later, in batches (releasing at once makes the next piece load them all again) */
    private void unforce(ServerLevel lvl, Route r, int u0, int u1, int span) {
        int until = lvl.getServer().getTickCount() + 40;
        r.chunks(u0, u1, -2, span, (cx, cz) -> tempForced.merge(net.minecraft.world.level.ChunkPos.asLong(cx, cz), until, Math::max));
    }

    /** clear one piece; false = waiting for chunks to load (try again next tick) */
    private boolean clearPiece(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) { clearing = false; return false; }
        if (clearX <= clearEnd) {
            int c = route.cornerAt(clearX);
            if (c >= 0) {   // a corner: clear it a few columns at a time, then carry on after it
                if (Corner.build(lvl, route, c, cornerCol, true)) { cornerCol = 0; clearX = route.legs.get(c + 1).shift; }
                else cornerCol += Corner.COLS;
                setDirty();
                return true;
            }
            if (!chunksReady(lvl, route, clearX - 1, clearX + SEG, Z_SPAN)) return false;
            place(s, lvl, "clear", clearX, 0, 0);
            sweepU(s, lvl, clearX, clearX + SEG);
            unforce(lvl, route, clearX - 1, clearX + SEG, Z_SPAN);
            clearX += SEG;
            setDirty();
            return true;
        }
        {
            int bs = clearBranchStep(s, lvl);
            if (bs > 0) { setDirty(); return bs == 1; }   // then the branch lines
            // last: every station spot of the line (main AND branches), even where the chunk wasn't loaded during the
            // clear - leftover station blocks, name signs and boards go too, before a Rebuild puts new ones there
            if (!wipeStarted) { wipeStarted = true; wipe.clear(); for (Station st : stations) wipe.add(st.pos().asLong()); setDirty(); }
            if (!wipe.isEmpty()) { wipeStep(s, lvl); return false; }
            if (!rebuildAfter && !snapped.isEmpty()) { restoreStep(s, lvl); return false; }
            wipeStarted = false;
            clearing = false;
            branches.clear();
            for (Station st : stations) force(lvl, st.x >> 4, st.z >> 4, false);
            stations.clear(); skips.clear(); stationsChanged();
            hasLine = false; built = 0; left = 0;
            if (rebuildAfter) {   // Rebuild: same spot, same direction, current plan
                rebuildAfter = false;
                ServerLevel l0 = level(s);
                if (l0 != null) {
                    start(s.createCommandSourceStack().withLevel(l0).withPosition(net.minecraft.world.phys.Vec3.atLowerCornerOf(new BlockPos(ox, oy, oz))).withPermission(2),
                            new BlockPos(ox, oy, oz), rebuildDir);
                    return false;
                }
            }
            broadcast(s, "Line removed. You can build a new one.", ChatFormatting.GREEN);
        }
        setDirty();
        return false;
    }

    private void wipeStep(MinecraftServer s, ServerLevel lvl) {
        net.minecraft.commands.CommandSourceStack src = s.createCommandSourceStack().withLevel(lvl).withSuppressedOutput().withPermission(2);
        int n = 0;
        for (java.util.Iterator<Long> it = wipe.iterator(); it.hasNext() && n < 6; ) {
            BlockPos p = BlockPos.of(it.next());
            boolean ok = true;
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {   // the box below spans neighbouring chunks
                int cx = (p.getX() >> 4) + dx, cz = (p.getZ() >> 4) + dz;
                force(lvl, cx, cz, true);
                if (!ready(lvl, cx, cz)) ok = false;
            }
            if (!ok) continue;   // not loaded yet - next tick
            String box = (p.getX() - 8) + " " + (p.getY() - 2) + " " + (p.getZ() - 8) + " " + (p.getX() + 8) + " " + (p.getY() + 9) + " " + (p.getZ() + 8);
            for (String b : new String[]{"create:track_station", "minecraft:oak_sign", "minecraft:oak_wall_sign", "maglevfix:departure_board"})
                s.getCommands().performPrefixedCommand(src, "fill " + box + " minecraft:air replace " + b);
            it.remove();
            n++;
        }
        setDirty();
    }

    /** remove the branch lines piece by piece: 0 = nothing left, 1 = cleared something, 2 = waiting for chunks */
    private int clearBranchStep(MinecraftServer s, ServerLevel lvl) {
        for (Branch b : branches) {
            if (b.route == null || b.phase == 0) continue;
            if (b.clearX == Integer.MIN_VALUE) b.clearX = -8;
            int end = (b.phase >= 2 ? b.x : SECTION) + 16;
            if (b.clearX > end) continue;
            int c = b.route.cornerAt(b.clearX);
            if (c >= 0) {
                if (Corner.build(lvl, b.route, c, cornerCol, true)) { cornerCol = 0; b.clearX = b.route.legs.get(c + 1).shift; }
                else cornerCol += Corner.COLS;
                return 1;
            }
            if (!chunksReady(lvl, b.route, b.clearX - 1, b.clearX + SEG, b.route.span())) return 2;
            placeIn(s, lvl, b.route, "br_clear", b.clearX);
            unforce(lvl, b.route, b.clearX - 1, b.clearX + SEG, b.route.span());
            b.clearX += SEG;
            return 1;
        }
        return 0;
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
            "Maglev Interchange", "Azure Junction", "Scarlet Pass", "Lodestone", "Maglev East"));
    /** for the line being built: total length after the start section, spacing of stops, end station name */
    private int total = TOTAL, stopEvery = 2048;
    private String endName = "Maglev East";

    /** default names for stations 1..n (first/last = the line ends) */
    private static String defaultName(int i, int n) {
        if (i == 0) return "Maglev Interchange";
        if (i == n - 1) return "Maglev East";
        return i - 1 < NAMES.length ? NAMES[i - 1] : "Maglev Stop " + i;
    }

    /** keep planNames the same length as planStations */
    void fixPlan() {
        planStations = Math.max(2, Math.min(MAX_STATIONS, planStations));
        planKm = Math.max(1, Math.min(MAX_KM, planKm));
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

    /** make the planned line long enough for its stations (up to the server's limit) */
    void fitKm() {
        while (planGeometry() == null && planKm < Math.min(MAX_KM, MaglevConfig.MAX_KM.get())) planKm++;
    }

    public static String planError(MinecraftServer s) {
        BuilderJob j = get(s);
        j.fixPlan();
        return j.planGeometry() == null ? "Too many stations for " + j.planKm + " km - add length or remove stations (min ~0.6 km between stations)." : null;
    }
    /** stations or stop time changed: trains on autopilot need the new schedule */
    private boolean scheduleDirty;
    /** seconds the schedule update has waited for stations still being named */
    private int dirtyWait;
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
        int[] span = j.branchSpan();   // the branches actually built beside it (not the plan for the next line)
        j.route.chunks(u - before, u + after, Math.min(-1, span[0]), Math.max(Z_SPAN, span[1]), (cx, cz) -> {
            force(lvl, cx, cz, true);
            lvl.getChunk(cx, cz);   // load it NOW - assembling reads the train's blocks this very tick
            j.tempForced.merge(net.minecraft.world.level.ChunkPos.asLong(cx, cz), s.getTickCount() + ticks, Math::max);
        });
    }
    /** Is this block part of the line (guideway, piers, stations)? Explosions leave those alone. */
    public static boolean protects(ServerLevel lvl, BlockPos p) {
        BuilderJob j = get(lvl.getServer());
        if (!j.hasLine || j.clearing || !lvl.dimension().location().toString().equals(j.dim)) return false;
        if (p.getY() < j.oy - 64 || p.getY() > j.oy + 20) return false;
        double[] uv = j.route.uv(p.getX() + 0.5, p.getZ() + 0.5);
        if (uv != null && uv[0] >= -8 && uv[0] <= j.x + SEG + 8 && uv[1] >= -2 && uv[1] <= Z_SPAN + 2) return true;
        for (Branch b : j.branches) {
            if (b.route == null || b.phase == 0) continue;
            double[] bu = b.route.uv(p.getX() + 0.5, p.getZ() + 0.5);
            if (bu != null && bu[0] >= -8 && bu[0] <= b.x + SEG + 8 && bu[1] >= -2 && bu[1] <= b.route.span() + 2) return true;
        }
        return false;
    }
    /**
     * Force a chunk loaded WITHOUT waiting for it (vanilla setChunkForced loads it on the spot, which froze the server
     * when the builder looked far ahead). The chunk loads in the background; callers check hasChunk/isLoaded.
     * Releasing also clears any old-style saved force from earlier versions.
     */
    /** A short-lived ticket: the chunk stays loaded (full, not ticking) for 3 s unless asked for again. Lighter than a
     *  forced chunk because it expires: only the chunks in use right now stay loaded. */
    static final net.minecraft.server.level.TicketType<net.minecraft.world.level.ChunkPos> BUILD_TICKET =
            net.minecraft.server.level.TicketType.create("maglev_build", java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong), 60);
    /** a light ticket for terrain further ahead: generated in the background (full, not ticking), gone 5 s after the last ask */
    static final net.minecraft.server.level.TicketType<net.minecraft.world.level.ChunkPos> PRELOAD_TICKET =
            net.minecraft.server.level.TicketType.create("maglev_preload", java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong), 100);
    /** ask for the terrain from u0 on (twice a second is plenty), so the builder rarely has to wait for world generation */
    private static void preload(MinecraftServer s, ServerLevel lvl, Route r, int u0, int v0, int v1) {
        if (s.getTickCount() % 10 != 0) return;
        r.chunks(u0, u0 + (MaglevConfig.LITE.get() ? PRELOAD_LITE : PRELOAD), v0, v1, (cx, cz) -> {
            if (ready(lvl, cx, cz)) return;
            net.minecraft.world.level.ChunkPos p = new net.minecraft.world.level.ChunkPos(cx, cz);
            lvl.getChunkSource().addRegionTicket(PRELOAD_TICKET, p, 0, p);
        });
    }
    static void force(ServerLevel lvl, int cx, int cz, boolean on) {
        if (lvl == null) return;
        net.minecraft.world.level.ChunkPos p = new net.minecraft.world.level.ChunkPos(cx, cz);
        if (on) lvl.getChunkSource().addRegionTicket(BUILD_TICKET, p, 2, p);   // 2 = ticking, like a forced chunk (stations bind, track links)
        else if (lvl.getForcedChunks().contains(p.toLong())) lvl.setChunkForced(cx, cz, false);   // leftovers from older versions
    }

    /** keep a stretch of a route loaded for a while (Create links new track up a tick after it's placed) */
    void keepLoaded(ServerLevel lvl, Route r, int u0, int u1, int span, int ticks, MinecraftServer s) {
        r.chunks(u0, u1, -1, span, (cx, cz) -> {
            force(lvl, cx, cz, true);
            tempForced.merge(net.minecraft.world.level.ChunkPos.asLong(cx, cz), s.getTickCount() + ticks, Math::max);
        });
    }
    public static void markScheduleDirty(MinecraftServer s) { get(s).scheduleDirty = true; }

    /**
     * A station block. Create stations only accept trains coming from ONE direction, so every stop has a pair:
     * the main block (platform row z+2) and a 'twin' facing the other way (row z+1, 2 blocks west) with the same name.
     */
    static final class Station {
        String name; int x, y, z, track; boolean named, twin, placed = true;
        /** chainage of the middle of the stop (trains stop centred on it); MIN_VALUE = built before 3.4 */
        int c = Integer.MIN_VALUE;
        /** cached position along its route (see cacheUV) */
        int cu, cv, cX = Integer.MIN_VALUE, cZ = Integer.MIN_VALUE, cLegs = -1;
        Route cR;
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

    /** chainage of a stop's main (eastbound) marker and its twin, so a train of 'n' cars stops centred on 'centre' */
    static int mainAt(int centre, int n) { return centre - trainLen(n) / 2 + stationX(n); }
    static int twinAt(int centre, int n) { return centre - trainLen(n) / 2 + REAR_BOGEY - 1; }

    /**
     * a stop = one station (+ opposite-direction twin) on every platform/track. Trains going either way stop on the
     * same stretch, centred on 'centre' (the main marker is ahead of the front bogey, the twin behind the rear one).
     */
    private void addStop(String name, int centre, int dy, int dv) { addStop(name, centre, dy, dv, true); }

    /** mainsPlaced=false: the main markers are put down later (nameStations), once the builder has laid the track there */
    private void addStop(String name, int centre, int dy, int dv, boolean mainsPlaced) {
        for (int k = 0; k < TRACKS; k++) {
            BlockPos m = route.at(mainAt(centre, cars), dy, dv + DZ * k), tw = route.at(twinAt(centre, cars), dy, dv + DZ * k - 1);
            Station main = new Station(name, m.getX(), m.getY(), m.getZ());
            main.track = k; main.c = centre; main.placed = mainsPlaced;
            Station twin = new Station(name, tw.getX(), tw.getY(), tw.getZ());
            twin.track = k; twin.twin = true; twin.placed = false; twin.c = centre;
            stations.add(main);
            stations.add(twin);
        }
        stationsChanged();
    }

    static BuilderJob of(MinecraftServer s) { return get(s); }

    /** stations of one platform/track, west to east (no twins) */
    java.util.List<Station> mains(int track) {
        if (mainsVer != stationsVer || mainsSize != stations.size()) { mainsCache.clear(); mainsVer = stationsVer; mainsSize = stations.size(); }
        return mainsCache.computeIfAbsent(track, k -> stations.stream().filter(st -> !st.twin && st.track == k).toList());
    }
    /** mains() is asked for constantly (boards, screens, the phone): cached until the station list changes */
    private final java.util.Map<Integer, java.util.List<Station>> mainsCache = new java.util.HashMap<>();
    private int stationsVer, mainsVer = -1, mainsSize = -1;
    void stationsChanged() { stationsVer++; }
    int left() { return left; }
    int built() { return built; }
    boolean hasLine() { return hasLine; }
    boolean isPreparing() { return phase == 1; }
    boolean isRemoving() { return clearing; }
    /** fully built (trains can only start then - a half-built line has no end station to turn round at) */
    boolean isFinished() { return hasLine && left <= 0 && corner < 0 && phase == 0 && !clearing && branchesDone(); }
    int toBuild() { return Math.max(0, left); }

    /**
     * New train length for a finished line (MaglevStart deletes the old trains first): move every stop's markers so
     * the new trains stop centred on the platforms, and put new trains at the first station. Start sends them off.
     */
    static String resize(MinecraftServer s, int n) {
        BuilderJob j = get(s);
        if (!j.isFinished()) return "Wait until the line is finished.";
        if (j.stations.stream().anyMatch(st -> st.c == Integer.MIN_VALUE)) return "This line was built before Maglev Rail 3.4 - rebuild it to change the train length.";
        int max = j.maxCarsAllowed();
        if (n < MIN_CARS || n > max) return "Stations on this line are too close together for more than " + max + " cars. Use Rebuild with a longer line for longer trains.";
        ServerLevel lvl = j.level(s);
        if (lvl == null) return "The line's world isn't loaded.";
        // the first and last stop of every route move with the train length (trains park at the very start / stop short of the end)
        for (int k = 0; k < j.trackCount(); k++) {
            java.util.List<Station> mk = j.mains(k);
            if (mk.isEmpty()) continue;
            int first = mk.get(0).c, last = mk.get(mk.size() - 1).c, endX = k < TRACKS ? j.x : j.branchFor(k).x;
            for (Station st : j.stations) {
                if (st.track != k) continue;
                if (st.c == first) st.c = trainLen(n) / 2;
                else if (st.c == last) st.c = endX - 20 - stationX(n) + trainLen(n) / 2;
            }
        }
        // stations that stay exactly where they are must not be touched at all: Create keeps the old one registered
        // there, so a re-placed block at the same spot never binds to the track (seen at the termini)
        java.util.Map<Station, BlockPos> moveTo = new java.util.HashMap<>();
        java.util.Set<Long> keep = new java.util.HashSet<>();   // (track, chainage) of markers that stay
        for (Station st : j.stations) {
            int cu = st.twin ? twinAt(st.c, n) : mainAt(st.c, n);
            BlockPos np = j.routeFor(st.track).at(cu, st.y - j.oy, stationV(st.track) - (st.twin ? 1 : 0));
            if (np.equals(st.pos())) keep.add(((long) st.track << 32) | (cu & 0xffffffffL));
            else moveTo.put(st, np);
        }
        if (n > j.platCars) j.growPlatforms(s, lvl, n, keep);   // longer trains: longer platforms first
        net.minecraft.world.level.block.state.BlockState floor = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .get(ResourceLocation.parse("minecraft:smooth_quartz")).defaultBlockState();
        for (Station st : moveTo.keySet()) {   // old markers (of stations that move) become platform floor again
            BlockPos p = st.pos();
            lvl.getChunk(p);
            if (net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(lvl.getBlockState(p).getBlock()).getPath().equals("track_station")) lvl.setBlock(p, floor, 3);
        }
        j.cars = n;
        for (var e : moveTo.entrySet()) {   // moved stations: put down a little later (nameStations), never in the same tick
            Station st = e.getKey();
            BlockPos np = e.getValue();
            st.x = np.getX(); st.y = np.getY(); st.z = np.getZ();
            st.named = false;
            st.placed = !st.twin && st.c == trainLen(n) / 2;   // the start station comes with the new train (placeTrains)
        }
        Frame f = j.frame();
        f.chunks(-4, trainLen(MAX_CARS) + 8, -1, Z_SPAN, (cx, cz) -> lvl.getChunk(cx, cz));
        for (int k = 0; k < TRACKS; k++)   // leftover glue of the old trains
            j.placeLines(s, lvl, java.util.List.of("execute positioned ~-2 ~1 ~4 run kill @e[type=create:super_glue,dx=" + (trainLen(MAX_CARS) + 4) + ",dy=5,dz=5]"), 0, 0, DZ * k);
        j.placeTrains(s, lvl, f);
        for (Branch b : j.branches) {   // and the branch trains
            if (b.route == null) continue;
            Frame bf = b.route.frame(0);
            bf.chunks(-4, trainLen(MAX_CARS) + 8, -1, b.route.span(), (cx, cz) -> lvl.getChunk(cx, cz));
            Placer.runLines(s, lvl, bf, java.util.List.of("execute positioned ~-2 ~1 ~4 run kill @e[type=create:super_glue,dx=" + (trainLen(MAX_CARS) + 4) + ",dy=5,dz=5]"), 0, 0, 0);
            j.placeOneTrain(s, lvl, bf);
            paint(s, lvl, bf, COLOURS[(b.num - 4) % COLOURS.length], 0, j.trainLen());
        }
        String base = MaglevConfig.COLOUR.get();
        for (int k = 0; k < TRACKS; k++) paint(s, lvl, f, j.liveryFor(k, base), DZ * k, j.trainLen());
        j.autopilot = false; j.scheduleDirty = true;
        j.setDirty();
        return null;
    }

    Branch branchFor(int track) { for (Branch b : branches) if (b.track() == track) return b; return null; }

    /** the longest train (cars) whose platforms still fit between this line's stations and bends */
    int maxCarsAllowed() {
        int max = MIN_CARS;
        for (int n = MIN_CARS + 1; n <= MAX_CARS; n++) {
            int half = stopHalf(n);
            boolean ok = stopEvery >= 2 * half + 64 && (!curves || half <= stopEvery / 2 - Route.ARC - SEG);
            for (Branch b : branches) ok &= b.stopEvery >= 2 * half + 64;
            if (ok) max = n;
        }
        return max;
    }

    /** make every platform long enough for n-car trains (centred stops), then put bridges, boards and signs back */
    /** true if a 32-block piece at chainage u (on platform 'track''s route) contains a station marker that must stay */
    private static boolean hitsKept(java.util.Set<Long> keep, int track, int u) {
        for (long k : keep) if ((int) (k >> 32) == track) { int c = (int) k; if (c >= u - 1 && c <= u + SEG) return true; }
        return false;
    }

    private void growPlatforms(MinecraftServer s, ServerLevel lvl, int n, java.util.Set<Long> keep) {
        int half = stopHalf(n);
        java.util.Set<Integer> done = new java.util.HashSet<>();
        for (Station st : mains(0)) {
            if (!done.add(st.c)) continue;
            int from = Math.max(96, Math.floorDiv(st.c - half, SEG) * SEG), to = Math.min(x - 1, st.c + half);
            boolean start = st == mains(0).get(0), end = st == mains(0).get(mains(0).size() - 1);
            if (start) { from = 96; to = trainLen(n) + 8; }
            if (end) { from = Math.floorDiv(x - 20 - stationX(n) - 8, SEG) * SEG; to = x - 1; }
            for (int u = from; u <= to; u += SEG) {   // platform blocks only: re-laying track here would cut Create's track network
                if (route.cornerAt(u) >= 0 || route.cornerAt(u + SEG - 1) >= 0) continue;
                if (hitsKept(keep, 0, u) || hitsKept(keep, 1, u) || hitsKept(keep, 2, u)) continue;   // already has platform there
                route.chunks(u - 1, u + SEG, -1, Z_SPAN, (cx, cz) -> lvl.getChunk(cx, cz));
                place(s, lvl, "platform_piece", u, 0, 0);
            }
            if (!start) {
                place(s, lvl, "bridge", st.c - 4, 0, 0);
                placeLines(s, lvl, java.util.List.of("setblock ~-4 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\"" + st.name.toUpperCase() + "\"','\"\"','\"\"']}}"), st.c, 0, 0);
            }
        }
        if (x < SECTION + 1) return;
        for (Branch b : branches) {
            java.util.List<Station> mb = mains(b.track());
            for (Station st : mb) {
                boolean start = st == mb.get(0), end = st == mb.get(mb.size() - 1);
                int from = start ? 96 : end ? Math.floorDiv(b.x - 20 - stationX(n) - 8, SEG) * SEG : Math.floorDiv(st.c - half, SEG) * SEG;
                int to = start ? trainLen(n) + 8 : end ? b.x - 1 : st.c + half;
                for (int u = from; u <= to; u += SEG) {
                    if (b.route.cornerAt(u) >= 0 || b.route.cornerAt(u + SEG - 1) >= 0) continue;
                    if (hitsKept(keep, b.track(), u)) continue;
                    b.route.chunks(u - 1, u + SEG, -1, b.route.span(), (cx, cz) -> lvl.getChunk(cx, cz));
                    placeIn(s, lvl, b.route, "br" + b.num + "_platform", u);
                }
            }
        }
        platCars = n;
    }

    /** Rename stop number 'index' (1 = Maglev West end). Updates Create's stations (both directions) and the sign. */
    /** every stop on every line, numbered for /maglev rename: the main line first, then each branch (without the shared interchange) */
    java.util.List<Station> allStops() {
        java.util.List<Station> out = new java.util.ArrayList<>(mains(0));
        for (Branch b : branches) {
            java.util.List<Station> mb = mains(b.track());
            for (int i = 1; i < mb.size(); i++) out.add(mb.get(i));
        }
        return out;
    }
    /** service status for the phone: state, a sentence, minutes (game) to the next change, and every line */
    com.google.gson.JsonObject serviceJson(MinecraftServer s) {
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        long t = s.overworld().getDayTime() % 24000L;   // 0 = 06:00, 17000 = 23:00
        boolean nightOn = MaglevConfig.NIGHT.get();
        String state, text;
        if (!hasLine) { state = "none"; text = "No maglev line in this world yet"; }
        else if (clearing) { state = "building"; text = "The line is being removed"; }
        else if (!isFinished()) { state = "building"; text = "Line under construction - trains start when it's finished"; }
        else if (nightParked) { state = "night"; text = "Night break - every train is parked at " + (mains(0).isEmpty() ? "the interchange" : mains(0).get(0).name) + " until " + hh(openHour); }
        else if (halted) { state = "stopped"; text = "All trains stopped by an operator"; }
        else if (!autopilotOn()) { state = "parked"; text = "Trains are parked - an operator has to press Start"; }
        else { state = "running"; text = rushNow ? "Rush hour - extra express service" : "Good service on all lines"; }
        o.addProperty("state", state);
        o.addProperty("text", text);
        o.addProperty("night", nightOn);
        // game minutes until closing (while running) or until opening (during the night break)
        long ticks = Math.floorMod((state.equals("night") ? hourTicks(openHour) : hourTicks(closeHour)) - t, 24000L);
        o.addProperty("changeMin", ticks * 60 / 1000);
        o.addProperty("dayTicks", t);
        o.addProperty("open", hh(openHour)); o.addProperty("close", hh(closeHour));
        o.addProperty("openTicks", hourTicks(openHour)); o.addProperty("closeTicks", hourTicks(closeHour));
        o.addProperty("rush", rushOn); o.addProperty("rushNow", rushNow);
        o.addProperty("rushText", rushOn ? hh(rushAm) + "-" + hh(rushAm + rushLen) + " and " + hh(rushPm) + "-" + hh(rushPm + rushLen) : "");
        com.google.gson.JsonArray lines = new com.google.gson.JsonArray();
        if (hasLine) {
            com.google.gson.JsonObject m = new com.google.gson.JsonObject();
            m.addProperty("name", "Main line"); m.addProperty("platforms", "1-3"); m.addProperty("trains", TRACKS - Integer.bitCount(mainOff & 0b111));
            m.addProperty("stations", mains(0).size()); m.addProperty("km", Math.round(x / 100.0) / 10.0);
            m.addProperty("to", mains(0).isEmpty() ? "" : mains(0).get(mains(0).size() - 1).name);
            m.addProperty("branch", false);
            lines.add(m);
            for (Branch b : branches) {
                com.google.gson.JsonObject l = new com.google.gson.JsonObject();
                l.addProperty("name", lineName(b.track())); l.addProperty("platforms", String.valueOf(b.num)); l.addProperty("trains", 1);
                l.addProperty("stations", mains(b.track()).size()); l.addProperty("km", Math.round(Math.max(0, b.x) / 100.0) / 10.0);
                l.addProperty("to", b.endName == null ? "" : b.endName);
                l.addProperty("branch", true);
                l.addProperty("building", b.phase < 3);
                lines.add(l);
            }
        }
        o.add("lines", lines);
        return o;
    }

    // ---------------------------------------------------------------- station themes (3.9)
    /** theme -> blocks for: platform floor + footbridge, canopy pillars, canopy, canopy glass, footbridge stairs (facing west).
     *  Every block is used by ONE theme only, so any station can be switched from whatever it is now. */
    static final java.util.LinkedHashMap<String, String[]> THEMES = new java.util.LinkedHashMap<>();
    static {
        THEMES.put("classic", new String[]{"smooth_quartz", "quartz_pillar", "smooth_quartz_slab", "light_blue_stained_glass", "smooth_quartz_stairs"});
        THEMES.put("glass", new String[]{"white_concrete", "light_gray_stained_glass", "cyan_stained_glass", "glass", "polished_diorite_stairs"});
        THEMES.put("brick", new String[]{"bricks", "stone_bricks", "brick_slab", "orange_stained_glass", "brick_stairs"});
        THEMES.put("japanese", new String[]{"spruce_planks", "red_concrete", "dark_oak_slab", "white_stained_glass", "spruce_stairs"});
        THEMES.put("dark", new String[]{"polished_deepslate", "deepslate_tiles", "polished_deepslate_slab", "gray_stained_glass", "polished_deepslate_stairs"});
    }
    /** stand-ins while switching (no theme or piece uses wool) */
    private static final String[] TEMP = {"lime_wool", "magenta_wool", "pink_wool", "purple_wool", "brown_wool"};

    String themeOf(String station) { return themes.getOrDefault(station, "classic"); }

    /**
     * Give a station a theme: every platform of it (main line and branches stopping there) and its footbridge. Only the
     * platform side of each track is touched (never the track or a train), and only theme blocks are swapped.
     */
    static String setTheme(MinecraftServer s, String station, String theme) {
        BuilderJob j = get(s);
        if (!THEMES.containsKey(theme)) return "Themes: " + String.join(", ", THEMES.keySet());
        if (j.clearing || !j.hasLine) return "There's no line to decorate.";
        ServerLevel lvl = j.level(s);
        if (lvl == null) return "The line's world isn't loaded.";
        java.util.List<Station> at = new java.util.ArrayList<>();
        for (Station st : j.stations) if (!st.twin && st.name.equalsIgnoreCase(station)) at.add(st);
        if (at.isEmpty()) return "No station called " + station + ".";
        String name = at.get(0).name;
        int half = stopHalf(j.platCars);
        for (Station st : at) {
            boolean main = st.track < TRACKS;
            if (main && st.track != 0) continue;   // the main line is done once, all three platforms together
            Route r = j.routeFor(st.track);
            java.util.List<Station> line = j.mains(st.track);
            boolean first = !line.isEmpty() && line.get(0) == st, last = !line.isEmpty() && line.get(line.size() - 1) == st;
            int end = main ? j.x : j.branchFor(st.track) != null ? j.branchFor(st.track).x : st.c + half;
            int u0 = first ? -4 : last ? end - terminal(j.platCars) - 8 : st.c - half - 4;
            int u1 = first ? SECTION : last ? end + 2 : st.c + half + 4;
            int tracks = main ? TRACKS : 1;
            // offsets from the station itself, so a station after a curve uses its own stretch of the route
            int base = first ? 0 : st.c;
            java.util.List<String> lines = new java.util.ArrayList<>();
            for (int k = 0; k < tracks; k++) {   // per track: its platform, canopy and pillars (v 1..3, never the train at v 4+)
                int v0 = 1 + DZ * k, v1 = 3 + DZ * k;
                for (int a = u0; a <= u1; a += 160) themeBox(lines, a - base, Math.min(u1, a + 159) - base, -1, 7, v0, v1, theme);
            }
            int bv1 = main ? 27 : 9;   // the footbridge deck across the tracks (y6, above any train)
            int bu = first ? 11 : st.c - 4;
            themeBox(lines, bu - 2 - base, bu + 9 - base, 6, 6, 1, bv1, theme);
            r.chunks(u0 - 2, u1 + 2, -1, main ? Z_SPAN : r.span(), (cx, cz) -> lvl.getChunk(cx, cz));
            j.placeLines(s, lvl, r, lines, base, 0, 0);
        }
        j.themes.put(name, theme);
        j.setDirty();
        return null;
    }

    /** fill commands that turn any theme's blocks in a box into the given theme's (via stand-ins, so the order can't mix slots up) */
    private static void themeBox(java.util.List<String> out, int u0, int u1, int y0, int y1, int v0, int v1, String theme) {
        String box = "fill ~" + u0 + " ~" + y0 + " ~" + v0 + " ~" + u1 + " ~" + y1 + " ~" + v1 + " ";
        for (int slot = 0; slot < TEMP.length; slot++)
            for (String[] t : THEMES.values()) out.add(box + "minecraft:" + TEMP[slot] + " replace " + slotBlock(t[slot], slot));
        String[] want = THEMES.get(theme);
        for (int slot = 0; slot < TEMP.length; slot++) out.add(box + slotBlock(want[slot], slot) + " replace minecraft:" + TEMP[slot]);
    }

    /** stairs only where they face west (the footbridge stairs); everything else as it is */
    private static String slotBlock(String b, int slot) { return "minecraft:" + b + (slot == 4 ? "[facing=west]" : ""); }

    /** "Main line" / "Left branch" / "Right branch" */
    String lineName(int track) {
        if (track < TRACKS) return "Main line";
        Branch b = branchFor(track);   // its real side (3.8+ lets you put every branch on one side): not guessed from the number
        if (b != null) { String sd = b.side(); return Character.toUpperCase(sd.charAt(0)) + sd.substring(1); }
        int num = track + 1, d = (num - 4) / 2;
        return ((num - 4) % 2 == 0 ? "Left" : "Right") + " branch" + (d > 0 ? " " + (d + 1) : "");
    }

    public static String rename(MinecraftServer s, int index, String newName) {
        BuilderJob j = get(s);
        newName = newName.replaceAll("[\"'\\\\]", "").trim();
        if (newName.isEmpty() || newName.length() > 32) return "Name must be 1-32 characters.";
        java.util.List<Station> mains = j.allStops();
        if (index < 1 || index > mains.size()) return "No station number " + index + ".";
        for (Station st : mains) if (st.name.equalsIgnoreCase(newName)) return "There's already a station called " + newName + ".";
        Station main = mains.get(index - 1);
        String old = main.name;
        int mu = j.su(main), mv = j.sv(main);
        // every marker of this stop: all its platforms, their twins (westbound, ~40 blocks away) and any branch stopping here
        for (Station st : j.stations)
            if (st.name.equals(old) && (main.c != Integer.MIN_VALUE ? st.c == main.c : Math.abs(j.su(st) - mu) <= 4)) { st.name = newName; st.named = false; }
        String th = j.themes.remove(old);
        if (th != null) j.themes.put(newName, th);
        j.stationsChanged();
        ServerLevel lvl = j.level(s);
        if (lvl != null) {   // rewrite the platform sign(s) near the station
            for (int du = -40; du <= 40; du++) {
                BlockPos sp = j.routeFor(main.track).at(mu + du, main.y - j.oy + 1, mv);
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
        // middle stations come from the plan (index 1..n-2); after that (extending the line) a fresh name nobody uses yet
        int i = nextName + 1;
        nextName++;
        return i < planNames.size() - 1 ? planNames.get(i) : freshName();
    }

    private static final String[] NAME_A = {"Magnet", "Flux", "Coil", "Ion", "Pulse", "Volt", "Arc", "Quartz", "Neon", "Cobalt", "Iron", "Copper", "Crystal", "Lumen"};
    private static final String[] NAME_B = {"Park", "Cross", "Heights", "Quay", "Fields", "Gate", "Bridge", "Hill", "Square", "Bay"};

    /** a nice station name that isn't on the line (or in the plan) yet */
    String freshName() {
        java.util.Set<String> used = new java.util.HashSet<>(planNames);
        for (Station st : stations) used.add(st.name);
        for (Branch b : branches) if (b.endName != null) used.add(b.endName);
        for (String n : NAMES) if (!used.contains(n)) return n;
        for (String b : NAME_B) for (String a : NAME_A) if (!used.contains(a + " " + b)) return a + " " + b;
        int k = 1;
        while (used.contains("Maglev Stop " + k)) k++;
        return "Maglev Stop " + k;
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
        j.route = new Route(j.ox, j.oy, j.oz, direction);
        j.curves = j.planCurves; j.corner = -1; j.cornerCol = 0;
        j.x = SECTION; j.y = j.oy; j.z = j.oz;
        j.left = 0; j.built = 0; j.hasLine = true; j.nextName = 0;
        j.skips.clear(); j.clearing = false; j.autopilot = false;   // a new line starts with the default stop patterns
        j.branches.clear();
        j.express = j.planExpress;
        j.fixHours();   // the rush-hour express platforms still leave a local running on the new line
        j.fixBranchNames();
        for (Branch b : j.plannedBranches()) {
            b.route = branchRoute(b, j.route, direction);
            b.names.addAll(j.planBranchNames.getOrDefault(b.num, java.util.List.of()));
            String term = b.names.isEmpty() ? null : b.names.get(b.names.size() - 1);
            b.endName = term != null && j.planNames.stream().noneMatch(term::equalsIgnoreCase)
                    && j.branches.stream().noneMatch(o -> term.equalsIgnoreCase(o.endName)) ? term : j.freshName();
            j.branches.add(b);
        }
        j.cars = j.planCars; j.platCars = j.planCars;
        j.stationsChanged();
        int[] geo = j.planGeometry();
        if (geo == null) geo = new int[]{TOTAL, 2048};
        j.total = geo[0]; j.stopEvery = geo[1];
        j.endName = j.planNames.get(j.planNames.size() - 1);
        j.phase = 1; j.prepTicks = 0;
        j.snapOn = true; j.restoreAnnounced = false;
        j.stations.clear();
        j.stationsChanged();
        j.addStop(j.planNames.get(0), j.trainLen() / 2, STATION_DY, STATION_DZ);   // the parked train: rear at the build spot
        j.setDirty();
        broadcast(src.getServer(), "Loading the terrain for the station... (a few seconds)", ChatFormatting.GRAY);
    }

    /**
     * The branches the plan asks for (no routes yet): platform number, side, lane, where each bends away, its stations.
     * Platform numbers: left and right take turns (4 left, 5 right, 6 left...), then whichever side has more.
     */
    java.util.List<Branch> plannedBranches() {
        fixPlan();
        fixServices();
        int leftCount = planLeft, rightCount = planRight;
        // where the branches split off: never past the middle of the main line (they'd run beside it to its end)
        int[] g0 = planGeometry();
        int mainLen = (g0 == null ? TOTAL : g0[0]) + SECTION, every = g0 == null ? 2048 : g0[1];
        int split = Math.max(BRANCH_TURN, Math.min(planSplit, (mainLen / 2 - 128 * Math.max(leftCount, rightCount)) / SEG * SEG));
        java.util.List<Branch> out = new java.util.ArrayList<>();
        int num = 4, ln = 0, rn = 0;
        int[] fromIdx = {branchFrom(planLeftFrom, leftCount, mainLen, every), branchFrom(planRightFrom, rightCount, mainLen, every)};
        while (ln < leftCount || rn < rightCount) {
            boolean left = ln < leftCount && (ln <= rn || rn >= rightCount);
            Branch b = new Branch();
            b.num = num++;
            b.onLeft = left;
            b.lane = left ? ln++ : rn++;
            b.stops = planBranchStops;
            b.km = planBranchKm;
            int outer = (left ? leftCount : rightCount) - 1 - b.lane;   // how many branches lie outside this one: they bend first
            int from = fromIdx[left ? 0 : 1];
            if (from > 0) {   // from a main-line station: beside the main line to there, a stop there, then bend away
                b.from = from;
                b.fromU = from * every;
                b.fromName = planNames.get(from);
                b.turnAt = afterStation(b.fromU, planCars) + (split - BRANCH_TURN) + 128 * outer;
            } else b.turnAt = split + 128 * outer;
            out.add(b);
        }
        return out;
    }

    /** first chainage after a station's platform where a branch may start bending away */
    static int afterStation(int centre, int cars) { return (centre + stopHalf(cars) + 64 + SEG - 1) / SEG * SEG; }

    /** a side's branches leave from main-line station 'want' (0 = interchange) - moved back if they'd bend past the line's end */
    private int branchFrom(int want, int count, int mainLen, int every) {
        int i = Math.max(0, Math.min(planStations - 2, want));
        while (i > 0 && afterStation(i * every, planCars) + (Math.max(BRANCH_TURN, planSplit) - BRANCH_TURN) + 128 * count + 256 > mainLen) i--;
        return i;
    }

    /** every planned branch gets a full list of names for its own stations (stops on the way..., terminus last) */
    void fixBranchNames() {
        java.util.List<Branch> pb = plannedBranches();
        java.util.Set<String> used = new java.util.HashSet<>();
        for (String n : planNames) used.add(n.toLowerCase());
        for (Branch b : pb) for (String n : planBranchNames.getOrDefault(b.num, java.util.List.of())) used.add(n.toLowerCase());
        for (Branch b : pb) {
            java.util.List<String> l = planBranchNames.computeIfAbsent(b.num, k -> new java.util.ArrayList<>());
            int want = Math.max(1, b.stops - 1);
            if (l.isEmpty()) {   // the terminus: Northgate / Southgate for the inner branches, like before
                String gate = b.onLeft ? "Northgate" : "Southgate";
                String t = b.lane == 0 && !used.contains(gate.toLowerCase()) ? gate : pickName(used);
                used.add(t.toLowerCase());
                l.add(t);
            }
            while (l.size() > want) l.remove(l.size() - 2);   // fewer stations: drop from the middle, keep the terminus
            while (l.size() < want) { String n = pickName(used); used.add(n.toLowerCase()); l.add(l.size() - 1, n); }
        }
    }

    /** a station name nobody uses yet (used = lower-case names) */
    private static String pickName(java.util.Set<String> used) {
        for (String n : NAMES) if (!used.contains(n.toLowerCase())) return n;
        for (String b : NAME_B) for (String a : NAME_A) if (!used.contains((a + " " + b).toLowerCase())) return a + " " + b;
        int k = 1;
        while (used.contains(("maglev stop " + k))) k++;
        return "Maglev Stop " + k;
    }

    /** the next planned name for one of this branch's own stations (not the terminus); a fresh one if it's taken or used up */
    private String ownName(Branch b) {
        while (b.named < b.names.size() - 1) {
            String n = b.names.get(b.named++);
            if (!nameTaken(n)) return n;
        }
        return freshName();
    }

    private boolean nameTaken(String n) {
        for (Station st : stations) if (st.name.equalsIgnoreCase(n)) return true;
        for (Branch b : branches) if (b.endName != null && b.endName.equalsIgnoreCase(n)) return true;
        return false;
    }

    /** a branch's own single-track route: beside the main line (flush, side by side outwards), same direction */
    static Route branchRoute(Branch b, Route main, int direction) {
        net.minecraft.world.phys.Vec3 o = main.frame(0).point(0, 0, branchOffset(b));
        Route r = new Route((int) Math.round(o.x), main.oy, (int) Math.round(o.z), direction);
        r.tracks = 1;
        return r;
    }

    public static boolean more(MinecraftServer s) { return more(s, MORE, false); }

    /**
     * Extend the line by 'blocks'. The old end becomes a normal stop with a fresh name (sign and trains updated) and
     * the new end keeps the end name. oneStation: no extra stops on the way - exactly one new station at the end.
     */
    public static boolean more(MinecraftServer s, int blocks, boolean oneStation) {
        BuilderJob j = get(s);
        if (!j.hasLine || j.clearing) return false;
        j.left += blocks;
        j.noMidStops = oneStation;
        java.util.List<Station> m0 = j.mains(0);
        int endIdx = -1;
        for (int i = 0; i < m0.size(); i++) if (m0.get(i).name.equals(j.endName)) endIdx = i + 1;
        if (endIdx > 0) rename(s, endIdx, j.freshName());
        j.setDirty();
        broadcast(s, oneStation ? "Adding a station " + String.format("%.1f", blocks / 1000.0) + " km further on..." : "Extending the line another " + String.format("%.1f", blocks / 1000.0) + " km...", ChatFormatting.WHITE);
        return true;
    }

    /** /maglev addstation: one more station at the end, the normal station spacing further on */
    public static boolean addStation(MinecraftServer s) {
        BuilderJob j = get(s);
        return more(s, Math.max(640, j.stopEvery / SEG * SEG), true);
    }
    /** extending with exactly one new (end) station - no stops in between */
    private boolean noMidStops;

    public static void stop(MinecraftServer s) {
        BuilderJob j = get(s);
        j.left = 0; j.release(s); j.setDirty();
        broadcast(s, "Builder stopped. /maglev more continues from here.", ChatFormatting.YELLOW);
    }

    /** a build step found its chunks still loading (it'll try again next tick) */
    private boolean stalled;
    private int laidRecently;

    /** Fast building: every tick, the main line AND the branches, as many pieces as fit in ~18 ms. */
    private void buildFast(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) return;
        long t0 = System.nanoTime();
        // Create re-links its track graph for every placed track block on the NEXT tick, and that costs more the more
        // track exists (it checks every edge in the world). So pace by the whole server tick, not just our own time.
        double work = lastTickWorkMs;
        if (work > 40) pace = Math.max(0.2, pace * 0.6);
        else if (work < 25) pace = Math.min(64, pace + 1.0);   // ramps up twice as fast as before when the server is quiet
        credit = Math.min(credit + pace, Math.max(1, pace));
        // use what this tick has left (the server's own work so far + ours stays under ~44 ms), never more than 30 ms
        long budget = (long) (Math.max(6.0, Math.min(MaglevConfig.LITE.get() ? 12.0 : 30.0, 44.0 - work)) * 1_000_000L);
        for (int i = 0; i < 24 && credit >= 1 && System.nanoTime() - t0 < budget; i++) {
            boolean did = false;
            if (left > 0 || corner >= 0) {
                credit -= 1;
                stalled = false;
                int bx = x;
                step(s);
                if (!stalled) did = true;
                laidRecently += Math.max(0, x - bx);
            }
            int active = (left > 0 || corner >= 0) ? 1 : 0;
            for (Branch b : branches) {
                if (b.phase == 3) continue;
                if (b.phase == 2 && ++active > PARALLEL) break;   // the rest wait their turn
                if (b.phase == 2 && credit < 1) break;
                if (b.phase == 2) credit -= 1;
                stalled = false;
                int bx = b.x;
                branchStep(s, lvl, b);
                if (!stalled) did = true;
                laidRecently += Math.max(0, b.x - bx);
            }
            if (!did) break;
        }
        // leaves next to the cut decay into saplings/apples for a while: sweep loose items near each build head
        if (s.getTickCount() % 40 == 0) {
            if (left > 0) sweepU(s, lvl, Math.max(-4, x - 384), x + SEG);
            for (Branch b : branches) if (b.phase == 2 && b.route != null) sweepRoute(s, lvl, b.route, Math.max(-4, b.x - 384), b.x + SEG);
        }
    }

    /** kill loose items / falling blocks along a branch route between chainage u0 and u1 */
    private void sweepRoute(MinecraftServer s, ServerLevel lvl, Route r, int u0, int u1) {
        CommandSourceStack at = s.createCommandSourceStack().withLevel(lvl).withSuppressedOutput().withPermission(2);
        for (int i = 0; i < r.legs.size(); i++) {
            Route.Leg l = r.legs.get(i);
            int lo = Math.max(u0, i == 0 ? Integer.MIN_VALUE : l.shift), hi = l.end == Integer.MAX_VALUE ? u1 : Math.min(u1, l.end - 1);
            if (lo > hi) continue;
            BlockPos a = r.frame(l).at(lo - l.shift, -4, -2), b = r.frame(l).at(hi - l.shift, 16, r.span() + 2);
            String box = "x=" + Math.min(a.getX(), b.getX()) + ",y=" + (oy - 4) + ",z=" + Math.min(a.getZ(), b.getZ())
                    + ",dx=" + Math.abs(a.getX() - b.getX()) + ",dy=20,dz=" + Math.abs(a.getZ() - b.getZ());
            s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:item," + box + "]");
            s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:falling_block," + box + "]");
        }
    }

    /** how long the server spent on the tick so far (block ticks included) - measured from tick start */
    private static long tickStart;
    private double pace = 2, credit = 0;
    private static double lastTickWorkMs;
    public static void tickStart(ServerTickEvent.Pre e) { tickStart = System.nanoTime(); }

    public static void tick(ServerTickEvent.Post e) {
        MinecraftServer s = e.getServer();
        if (tickStart != 0) lastTickWorkMs = (System.nanoTime() - tickStart) / 1e6;
        BuilderJob j = get(s);
        if (!j.clearing && j.hasLine && j.phase == 0) j.buildFast(s);
        if (s.getTickCount() % 20 == 0) { j.buildRate = j.buildRate * 0.6 + j.laidRecently * 0.4; j.laidRecently = 0; }
        if (Boolean.getBoolean("maglev.debug") && s.getTickCount() % 100 == 0 && j.hasLine && j.phase == 0) {
            ServerLevel dl = j.level(s);
            com.mojang.logging.LogUtils.getLogger().info("[Maglev debug] mspt {} lastWork {} pace {} forced {} tempForced {} loaded {}", String.format("%.1f", s.getAverageTickTimeNanos() / 1e6),
                    String.format("%.1f", lastTickWorkMs), String.format("%.2f", j.pace), dl == null ? -1 : dl.getForcedChunks().size(), j.tempForced.size(),
                    dl == null ? -1 : dl.getChunkSource().getLoadedChunksCount());
        }
        NetworkGuardian.tick(s, j);
        if (s.getTickCount() % INTERVAL != 0) return;
        if (j.sweepStartIn > 0 && --j.sweepStartIn % 2 == 0) {
            ServerLevel l = j.level(s);
            if (l != null) j.sweepU(s, l, -4, SECTION);
        }
        if (!j.tempForced.isEmpty() && s.getTickCount() % 20 == 0) {
            ServerLevel l = j.level(s);
            j.tempForced.entrySet().removeIf(en -> {   // "keep loaded until": renew the short tickets until then
                if (en.getValue() <= s.getTickCount()) return true;
                if (l != null) force(l, net.minecraft.world.level.ChunkPos.getX(en.getKey()), net.minecraft.world.level.ChunkPos.getZ(en.getKey()), true);
                return false;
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
        if (s.getTickCount() % 100 == 0 && j.halted) MaglevStart.holdAll(s);   // Stop all stays stopped
        else if (s.getTickCount() % 100 == 0 && j.autopilotOn()) MaglevStart.watchdog(s, j);
        if (j.phase == 1) j.prepare(s);
        if (s.getTickCount() % 600 == 0 && j.isFinished()) j.recheckStations(s);
        if (s.getTickCount() % 20 == 0) { j.rushTick(s); j.nightService(s); }
        if (s.getTickCount() % 20 == 0) {   // "ready" only once EVERYTHING is built (main line and every branch)
            boolean fin = j.isFinished();
            if (fin && !j.readyAnnounced) broadcast(s, "All " + j.trackCount() + " platforms are ready - press Start for " + j.trackCount() + " trains.", ChatFormatting.GREEN);
            j.readyAnnounced = fin;
        }
        if (s.getTickCount() % 20 == 0) {
            j.nameStations(s);
            boolean settling = j.stations.stream().anyMatch(st -> !st.named || !st.placed);
            j.dirtyWait = j.scheduleDirty && settling ? j.dirtyWait + 1 : 0;
            if (j.scheduleDirty && !j.halted && !j.nightParked && j.autopilotOn() && (!settling || j.dirtyWait > 30)) {   // (trains skip stops that aren't there yet)
                j.dirtyWait = 0;
                int n = MaglevStart.refreshLine(s, j);
                j.scheduleDirty = MaglevStart.lastDeferred > 0;   // a moving train takes the new stops at its next station
                if (n > 0) broadcast(s, "Autopilot updated on " + n + " train" + (n == 1 ? "" : "s") + ".", ChatFormatting.GRAY);
            }
        }
    }

    /** Create only creates the station a few ticks after the block is placed, so keep trying until it takes the name. */
    /** like a real metro: at 23:00 every train goes back to the interchange and parks; at 06:00 they run again */
    private void nightService(MinecraftServer s) {
        if (!MaglevConfig.NIGHT.get() || !isFinished() || halted) {
            if (nightParked && !MaglevConfig.NIGHT.get() && isFinished() && !halted) {   // night break switched off at night: run again
                nightParked = false; setDirty();
                MaglevStart.run(s.createCommandSourceStack().withSuppressedOutput().withPermission(4));
            }
            return;
        }
        long t = s.overworld().getDayTime() % 24000L;   // 0 = 06:00
        boolean night = isNightTime(t);
        String close = hh(closeHour), open = hh(openHour);
        // warnings 20, 15, 10 and 5 game minutes before closing and before the morning service
        boolean closingSoon = !night && !nightParked && autopilotOn(), openingSoon = nightParked;
        if (closingSoon || openingSoon) {
            long toChange = Math.floorMod((closingSoon ? hourTicks(closeHour) : hourTicks(openHour)) - t, 24000L);
            int min = (int) Math.ceil(toChange * 60 / 1000.0);
            int bucket = min > 20 ? 0 : ((min + 4) / 5) * 5;   // 20, 15, 10, 5
            if (bucket == 0 || min <= 0) lastWarn = 0;
            else if (bucket != lastWarn) {
                lastWarn = bucket;
                broadcast(s, closingSoon ? "Last trains in " + bucket + " minutes - the maglev closes at " + close + " for the night."
                        : "The maglev opens in " + bucket + " minutes (" + open + ").", closingSoon ? ChatFormatting.YELLOW : ChatFormatting.AQUA);
            }
        }
        net.minecraft.commands.CommandSourceStack src = s.createCommandSourceStack().withSuppressedOutput().withPermission(4);
        if (night && !nightParked && autopilotOn()) {
            nightParked = true; setDirty();
            MaglevStart.lastTrains(s);    // finish this trip, end at the interchange, stay there
            autopilot = false;            // (so the watchdog doesn't send them out again)
            broadcast(s, close + " - last trains. Every train finishes its trip and then stays at " + (mains(0).isEmpty() ? "the interchange" : mains(0).get(0).name) + "; service starts again at " + open + ".", ChatFormatting.GOLD);
        } else if (!night && nightParked) {
            nightParked = false; setDirty();
            MaglevStart.run(src);
            broadcast(s, open + " - good morning! The maglev is running again.", ChatFormatting.GREEN);
        }
    }

    /** rush hour starts / ends: the trains take the new stop pattern at their next station */
    private void rushTick(MinecraftServer s) {
        boolean now = hasLine && rushTime(s.overworld().getDayTime() % 24000L);
        if (now == rushNow) return;
        rushNow = now;
        if (!isFinished()) return;
        scheduleDirty = true;
        StringBuilder ex = new StringBuilder();
        for (int k = 0; k < TRACKS; k++) if ((rushMask >> k & 1) != 0 && (express >> k & 1) == 0) ex.append(ex.length() == 0 ? "" : ", ").append(k + 1);
        if (ex.length() > 0 && !nightParked)
            broadcast(s, now ? "Rush hour: platform " + ex + " now runs express (skips every other station) until " + hh((s.overworld().getDayTime() % 24000L) < hourTicks(12) ? rushAm + rushLen : rushPm + rushLen) + "."
                    : "Rush hour is over: platform " + ex + " stops at every station again.", ChatFormatting.AQUA);
    }

    /** a station Create doesn't know (never bound, or lost) gets loaded, bound and named again */
    private void recheckStations(MinecraftServer s) {
        java.util.Set<String> known = MaglevStart.knownStations();
        if (known == null) return;
        for (Station st : stations) if (st.named && st.placed && !known.contains(st.createName())) { st.named = false; setDirty(); }
    }

    private void nameStations(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) return;
        for (Station st : stations) {
            if (st.named && st.placed) continue;
            BlockPos p = st.pos();
            // keep it (and the track around it - naming walks the track) loaded until placed + named;
            // never read an unloaded chunk here: that loads it synchronously and can stall the server
            if (!areaReady(lvl, p.getX() >> 4, p.getZ() >> 4, 2)) continue;
            if (!st.placed) {   // twin (faces the other way, one row over) or a main marker the builder has now passed
                if (st.track < TRACKS ? left > 0 && su(st) >= x - SEG : branchHeadNear(st)) continue;   // the next track piece would wipe it
                placeLines(s, lvl, routeFor(st.track), java.util.List.of(st.twin ? "setblock ~0 ~0 ~0 create:track_station{TargetTrack:[I;0,-1,5],TargetDirection:1b}"
                                : "setblock ~0 ~0 ~0 create:track_station{TargetTrack:[I;0,-1,4],TargetDirection:0b}"),
                        su(st), st.y - oy, sv(st));
                st.placed = true; st.named = false;
                setDirty();
                continue;
            }
            var be = lvl.getBlockEntity(p);
            if (be == null) {   // the setblock went nowhere (chunk wasn't there yet) or got overwritten: place it again
                // anything but a station there (air, or a later platform piece built over it): place it again
                if (!net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(lvl.getBlockState(p).getBlock()).getPath().equals("track_station")) { st.placed = false; setDirty(); }
                continue;
            }
            try {
                // only count it once Create has it on the track network (the block entity must tick to bind)
                if (be.getClass().getMethod("getStation").invoke(be) == null) continue;
                Object ok = be.getClass().getMethod("updateName", String.class).invoke(be, st.createName());
                if (Boolean.TRUE.equals(ok)) {
                    st.named = true;
                    scheduleDirty = true;
                    if (!isNearHead(p)) releaseArea(s, p.getX() >> 4, p.getZ() >> 4, 2);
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
            force(lvl, cx, cz, true);
            if (!ready(lvl, cx, cz)) all[0] = false;
        });
        prepTicks += INTERVAL;
        if (!all[0] && prepTicks < 600) return;                 // give background loading up to 30 s
        f.chunks(-4, SECTION + 2, -1, Z_SPAN, (cx, cz) -> { lvl.getChunk(cx, cz); snap(lvl, cx, cz); });   // anything still missing: load it now
        Placer.runLines(s, lvl, f, pieceLines(s, "place"), 0, 0, 0);
        piers(lvl, route, -2, SECTION - 1, TRACKS, false);
        for (int u = 96; u < trainLen() + 8; u += SEG) place(s, lvl, "segment_terminal", u, 0, 0);   // platform as long as the train
        placeTrains(s, lvl, f);
        Placer.runLines(s, lvl, f, java.util.List.of("setblock ~8 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\""
                + planNames.get(0).toUpperCase().replace("\"", "").replace("'", "").replace("\\", "") + "\"','\"\"','\"\"']}}"), 0, 0, 0);   // the first station's name
        String base = MaglevConfig.COLOUR.get();
        for (int k = 0; k < TRACKS; k++)   // the express gets its own colour so you can tell it apart
            paint(s, lvl, f, liveryFor(k, base), DZ * k, trainLen());
        f.chunks(-4, SECTION - SEG - 1, -1, Z_SPAN, (cx, cz) -> force(lvl, cx, cz, false));   // keep only the far end forced
        sweepU(s, lvl, -4, SECTION);
        sweepStartIn = 3;
        for (Branch b : branches) branchStep(s, lvl, b);   // branch start platforms + their trains too: all 5 trains from the start
        phase = 0; left = total;
        setDirty();
        broadcast(s, "Station + trains built! Laying " + String.format("%.1f", (total + SECTION) / 1000.0) + " km of line " + Frame.NAMES[dir] + " with "
                + planStations + " stations... (you can ride while it builds)", ChatFormatting.WHITE);
        s.getPlayerList().broadcastSystemMessage(Component.literal("  Next: right-click the station block in the platform floor -> Assemble Train. ")
                .withStyle(ChatFormatting.GRAY).append(MaglevMenu.button("[Menu]", "/maglev", "Open the Maglev menu")), false);
    }

    /** One train per track: rear car + (cars-2) middle cars + front car, glued per car, and the start station ahead of it. */
    /** one train (rear + middle cars + front) with its start marker, at u=0 of a single-track frame */
    private void placeOneTrain(MinecraftServer s, ServerLevel lvl, Frame f) {
        int len = trainLen();
        Placer.runLines(s, lvl, f, java.util.List.of("execute positioned ~0 ~1 ~4 run kill @e[type=create:super_glue,dx=" + len + ",dy=5,dz=5]"), 0, 0, 0);
        Placer.run(s, lvl, f, "car_rear", 0, 0, 0);
        for (int i = 0; i < cars - 2; i++) Placer.run(s, lvl, f, "car_mid", REAR_LEN + MID_LEN * i, 0, 0);
        Placer.run(s, lvl, f, "car_front", REAR_LEN + MID_LEN * (cars - 2), 0, 0);
        Placer.runLines(s, lvl, f, java.util.List.of("setblock ~" + stationX() + " ~1 ~2 create:track_station{TargetTrack:[I;0,-1,4],TargetDirection:0b}"), 0, 0, 0);
    }

    /** a stop on a branch: its own route, its single track (main marker row v=2, twin row v=1) */
    private void addBranchStop(Branch b, String name, int centre) {
        BlockPos m = b.route.at(mainAt(centre, cars), 1, 2), tw = b.route.at(twinAt(centre, cars), 1, 1);
        Station main = new Station(name, m.getX(), m.getY(), m.getZ());
        main.track = b.track(); main.c = centre;
        Station twin = new Station(name, tw.getX(), tw.getY(), tw.getZ());
        twin.track = b.track(); twin.twin = true; twin.placed = false; twin.c = centre;
        stations.add(main);
        stations.add(twin);
        stationsChanged();
    }

    /** one step of building a branch line: start section + train, then 32-block pieces, one bend, the terminus */
    private void branchStep(MinecraftServer s, ServerLevel lvl, Branch b) {
        Route r = b.route;
        if (b.phase == 0) {   // set off: the planned length (default about 3/4 of the main line) and number of stations
            // stops well clear of the bend: the first one comes after it
            int minEvery = (b.turnAt + Route.ARC + SEG + stopHalf(cars) + 64 + SEG - 1) / SEG * SEG;
            int gaps = Math.max(1, Math.max(2, b.stops) - 1);   // start + stops on the way + terminus
            int want = b.km > 0 ? (b.km * 1000) / SEG * SEG - SECTION : ((total + SECTION) * 3 / 4) / SEG * SEG - SECTION;
            // long enough for the bend and for every planned station (the line grows to fit them)
            b.total = Math.max(Math.max(1792, Math.max(2, gaps) * minEvery - SECTION), want);
            b.total = Math.max(b.total, gaps * Math.max(640, minEvery) - SECTION);
            if (gaps <= 1) b.stopEvery = b.total + SECTION + SEG;   // just the two ends: no stops on the way
            else {   // even spacing, and exactly the planned number of stations (the length is rounded to fit)
                b.stopEvery = Math.max(Math.max(640, minEvery), Math.floorDiv(b.total + SECTION + gaps * SEG - 1, gaps * SEG) * SEG);
                b.total = gaps * b.stopEvery - SECTION;
            }
            b.phase = 1;
            broadcast(s, "The " + b.side() + " train is waiting at platform " + b.num + ".", ChatFormatting.GRAY);
        }
        if (b.phase == 1) {   // start section: guideway, platform, the train and its start station
            r.chunks(-4, Math.max(SECTION, trainLen() + 8) + 2, -1, r.span(), (cx, cz) -> { force(lvl, cx, cz, true); lvl.getChunk(cx, cz); snap(lvl, cx, cz); });
            Frame f0 = r.frame(0);
            Placer.run(s, lvl, f0, "br" + b.num + "_place", 0, 0, 0);
            piers(lvl, r, -2, SECTION - 1, 1, false);
            for (int u = 96; u < trainLen() + 8; u += SEG) placeIn(s, lvl, r, "br" + b.num + "_segment_terminal", u);
            placeOneTrain(s, lvl, f0);
            placeIn(s, lvl, r, "br_bridge", 11);   // the interchange footbridge continues over this branch, with stairs down
            paint(s, lvl, f0, COLOURS[(b.num - 4) % COLOURS.length], 0, trainLen());
            addBranchStop(b, planNames.get(0), trainLen() / 2);
            r.chunks(-4, SECTION - SEG - 1, -1, r.span(), (cx, cz) -> force(lvl, cx, cz, false));
            b.x = SECTION; b.left = b.total; b.phase = 2;
            setDirty();
            return;
        }
        if (b.corner >= 0) {   // the bend: curved guideway a few columns at a time, then the first piece after it + curved track
            int[] box = r.cornerBox(b.corner);
            Frame fa = r.frame(b.corner);
            boolean[] ok = {true};
            fa.chunks(box[0] + b.cornerCol - 1, Math.min(box[1], box[0] + b.cornerCol + Corner.COLS) + 1, box[2] - 1, box[3] + 1, (cx, cz) -> { force(lvl, cx, cz, true); if (!ready(lvl, cx, cz)) ok[0] = false; else snap(lvl, cx, cz); });
            if (!ok[0]) { stalled = true; return; }
            if (!Corner.build(lvl, r, b.corner, b.cornerCol, false)) { b.cornerCol += Corner.COLS; setDirty(); return; }
            Route.Leg nb = r.legs.get(b.corner + 1);
            if (!chunksReady(lvl, r, nb.shift - 1, nb.shift + SEG, r.span())) { stalled = true; return; }
            placeIn(s, lvl, r, "br_segment", nb.shift);
            Corner.connect(lvl, r, b.corner);
            fa.chunks(box[0], box[1], box[2], box[3], (cx, cz) -> force(lvl, cx, cz, false));
            int adv = nb.shift + SEG - b.x;
            b.x += adv; b.left -= adv;
            b.corner = -1; b.cornerCol = 0;
            if (b.left <= 0) b.left = SEG;
            setDirty();
            return;
        }
        if (b.x == b.turnAt && r.legs.size() == 1) {   // bend away from the main line
            r.turn(b.x, b.turn());
            b.corner = 0; b.cornerCol = 0;
            setDirty();
            return;
        }
        r.chunks(b.x, b.x + AHEAD, -1, r.span(), (cx, cz) -> force(lvl, cx, cz, true));
        preload(s, lvl, r, b.x + AHEAD, -1, r.span());
        if (!chunksReady(lvl, r, b.x - 1, b.x + SEG, r.span())) { stalled = true; return; }
        boolean stopZone = inStopZone(b.x - SECTION, b.left, b.stopEvery, cars);
        int half = stopHalf(cars);
        boolean fromZone = b.fromU > 0 && b.x >= b.fromU - half && b.x < b.fromU + half;   // the platform at its origin station
        placeIn(s, lvl, r, b.left <= terminal() || stopZone || fromZone ? "br" + b.num + "_segment_terminal" : "br_segment", b.x);
        if (b.fromU > 0 && b.x == b.fromU) {   // a stop at the main-line station it leaves from: change trains here
            addBranchStop(b, b.fromName, b.x);
            for (Station st : stations) if (st.track == b.track() && st.c == b.x) st.placed = st.placed && st.twin;   // main marker: after the track is there
            placeLines(s, lvl, r, java.util.List.of("setblock ~-4 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\"" + b.fromName.toUpperCase() + "\"','\"\"','\"\"']}}"), b.x, 0, 0);
            placeIn(s, lvl, r, "br_bridge", b.x - 4);   // the station's footbridge continues over this branch, stairs down
            broadcast(s, "The " + b.side() + " stops at " + b.fromName + " - change for the main line there.", ChatFormatting.AQUA);
        }
        if (stopZone && b.x > SECTION && b.x % b.stopEvery == 0) {   // a station on the branch
            String name = ownName(b);
            addBranchStop(b, name, b.x);
            for (Station st : stations) if (st.track == b.track() && st.c == b.x) st.placed = st.placed && st.twin;   // main marker: after the track is there
            placeLines(s, lvl, r, java.util.List.of("setblock ~-4 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\"" + name.toUpperCase() + "\"','\"\"','\"\"']}}"), b.x, 0, 0);
            broadcast(s, "New station on the " + b.side() + ": " + name, ChatFormatting.AQUA);
        }
        unforce(lvl, r, b.x - SEG, b.x - 2, r.span());
        b.x += SEG; b.left -= SEG;
        if (b.left <= 0) {   // terminus
            placeIn(s, lvl, r, "br_finish", b.x);
            int endCentre = b.x - 20 - stationX() + trainLen() / 2;
            addBranchStop(b, b.endName, endCentre);
            placeLines(s, lvl, r, java.util.List.of("setblock ~0 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\"" + b.endName.toUpperCase() + "\"','\"\"','\"\"']}}"), endCentre, 0, 0);
            r.chunks(b.x - SEG * 2, b.x + AHEAD + SEG, -1, r.span(), (cx, cz) -> force(lvl, cx, cz, false));
            b.phase = 3;
            broadcast(s, "The " + b.side() + " is finished: platform " + b.num + " to " + b.endName + ".", ChatFormatting.GREEN);
        }
        setDirty();
    }

    private void placeTrains(MinecraftServer s, ServerLevel lvl, Frame f) {
        int len = trainLen(), sx = stationX();
        for (int k = 0; k < TRACKS; k++) {
            int dv = DZ * k;
            Placer.runLines(s, lvl, f, java.util.List.of("execute positioned ~0 ~1 ~4 run kill @e[type=create:super_glue,dx=" + len + ",dy=5,dz=5]"), 0, 0, dv);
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
            Placer.runLines(s, lvl, f, java.util.List.of("fill ~0 ~1 ~" + (4 + dz) + " ~" + (len - 1) + " ~5 ~" + (8 + dz) + " " + to + " replace " + from), 0, 0, 0);
        }
    }

    private boolean isNearHead(BlockPos p) { return left > 0 && uv(p.getX() + 0.5, p.getZ() + 0.5)[0] >= x - SEG * 2; }

    /** Is this piece (starting 'b' blocks after the start section) part of a mid-line stop's platform? */
    private boolean inStopZone(int b) { return inStopZone(b, left, stopEvery, cars); }

    static boolean inStopZone(int b, int left, int stopEvery, int cars) {
        // stops are counted from the start station: k * stopEvery from x0 = the line's origin
        int off = SECTION;   // built=0 is at origin + SECTION
        int m = Math.round((b + off) / (float) stopEvery) * stopEvery - off;
        int half = stopHalf(cars);
        return m > 0 && b >= m - half && b < m + half && left - (m - b) > stopEvery / 2;
    }

    static int terminal(int cars) { return Math.max(TERMINAL, (trainLen(cars) + 40 + SEG - 1) / SEG * SEG); }

    /** The route the current plan will build from here (same bend rule as the builder) - for the preview. */
    Route plannedRoute(int ox, int oy, int oz, int dir) {
        Route r = new Route(ox, oy, oz, dir);
        int[] geo = planGeometry();
        if (geo == null || !planCurves) return r;
        int branchesClear = 0;   // like the builder: no bend until every branch has left the main line
        for (Branch b : plannedBranches()) branchesClear = Math.max(branchesClear, b.turnAt + 256);
        int u = SECTION, rest = geo[0];
        while (rest > 0) {
            if (Route.turnDue(u, rest, geo[1], Math.max(stationX(planCars) + trainLen(planCars) + 64, branchesClear), terminal(planCars)) && !inStopZone(u - SECTION, rest, geo[1], planCars)) {
                r.turn(u, r.nextTurnSign());
                u += Route.ARC + SEG; rest -= Route.ARC + SEG;
            } else { u += SEG; rest -= SEG; }
        }
        return r;
    }

    private ServerLevel level(MinecraftServer s) {
        return s.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(dim)));
    }

    private void step(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) { left = 0; return; }
        if (corner >= 0) { cornerStep(s, lvl); return; }
        int branchesClear = 0;   // the main line only bends once every branch has peeled away (so they never cross)
        for (Branch b : branches) branchesClear = Math.max(branchesClear, b.turnAt + 256);
        if (curves && Route.turnDue(x, left, stopEvery, Math.max(stationX() + trainLen() + 64, branchesClear), terminal()) && !inStopZone(built)) {
            int t = route.nextTurnSign();
            route.turn(x, t);
            corner = route.legs.size() - 2; cornerCol = 0;
            broadcast(s, "Curving " + (t > 0 ? "right" : "left") + "...", ChatFormatting.GRAY);
            setDirty();
            return;
        }
        // terrain ahead loads in the background; this piece waits until its chunks are there (never a blocking load)
        route.chunks(x, x + AHEAD, -1, Z_SPAN, (cx, cz) -> force(lvl, cx, cz, true));
        preload(s, lvl, route, x + AHEAD, -1, Z_SPAN);
        if (!chunksReady(lvl, route, x - 1, x + SEG, Z_SPAN)) { stalled = true; return; }
        place(s, lvl, left <= terminal() || (!noMidStops && inStopZone(built)) ? "segment_terminal" : "segment", x, 0, 0);
        if (!noMidStops && built > 0 && (built + SECTION) % stopEvery == 0 && inStopZone(built)) {      // a stop: station right at this piece's start
            String name = nextName();
            java.util.List<String> st = new java.util.ArrayList<>();
            st.add("setblock ~-4 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['\"\"','\"" + name.toUpperCase() + "\"','\"\"','\"\"']}}");
            placeLines(s, lvl, st, x, 0, 0);
            place(s, lvl, "bridge", x - 4, 0, 0);   // footbridge + giant departure board, in the middle of the platform
            addStop(name, x, 1, 2, false);   // its markers lie ahead of the builder: placed once the track is there
            broadcast(s, "New station: " + name, ChatFormatting.AQUA);
        }
        // release chunks we've passed
        unforce(lvl, route, x - SEG, x - 2, Z_SPAN);
        sweepU(s, lvl, x - SEG * 2, x + SEG);
        x += SEG; left -= SEG; built += SEG;
        if (built % 1024 == 0) broadcast(s, built + " blocks of guideway laid", ChatFormatting.GRAY);
        if (left <= 0) {
            left = 0;
            noMidStops = false;
            place(s, lvl, "finish", x, 0, 0);   // includes the end markers, 20 blocks back
            int endCentre = x - 20 - stationX() + trainLen() / 2;
            addStop(endName, endCentre, 1, 2);
            place(s, lvl, "bridge", endCentre - 4, 0, 0);
            release(s);
            broadcast(s, "Line finished: " + (built + SECTION) + " blocks, " + mains(0).size() + " stations, " + TRACKS + " platforms each.", ChatFormatting.GREEN);
            s.getPlayerList().broadcastSystemMessage(Component.literal("  ").append(MaglevMenu.button("[Get Autopilot]", "/maglev autopilot", "Schedule that stops at every station")), false);
        }
        setDirty();
    }

    /** A corner: build its curved guideway a few columns per step, then leg B's first piece + the curved track. */
    private void cornerStep(MinecraftServer s, ServerLevel lvl) {
        int[] box = route.cornerBox(corner);
        Frame fa = route.frame(corner);
        boolean[] ok = {true};
        fa.chunks(box[0] + cornerCol - 1, Math.min(box[1], box[0] + cornerCol + Corner.COLS) + 1, box[2] - 1, box[3] + 1, (cx, cz) -> { force(lvl, cx, cz, true); if (!ready(lvl, cx, cz)) ok[0] = false; else snap(lvl, cx, cz); });
        if (!ok[0]) { stalled = true; return; }
        if (!Corner.build(lvl, route, corner, cornerCol, false)) { cornerCol += Corner.COLS; setDirty(); return; }
        // corner done: first straight piece after it, then bend the tracks into it
        Route.Leg b = route.legs.get(corner + 1);
        if (!chunksReady(lvl, route, b.shift - 1, b.shift + SEG, Z_SPAN)) { stalled = true; return; }
        place(s, lvl, "segment", b.shift, 0, 0);
        Corner.connect(lvl, route, corner);
        fa.chunks(box[0], box[1], box[2], box[3], (cx, cz) -> force(lvl, cx, cz, false));
        int adv = b.shift + SEG - x;
        x += adv; built += adv; left -= adv;
        corner = -1; cornerCol = 0;
        if (left <= 0) left = SEG;   // always finish with a straight piece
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
        CommandSourceStack at = s.createCommandSourceStack().withLevel(lvl).withSuppressedOutput().withPermission(2);
        for (int i = 0; i < route.legs.size(); i++) {   // one box per leg (and corner) the stretch touches
            Route.Leg l = route.legs.get(i);
            int lo = Math.max(u0, i == 0 ? Integer.MIN_VALUE : l.shift), hi = l.end == Integer.MAX_VALUE ? u1 : Math.min(u1, l.end - 1);
            java.util.List<int[]> boxes = new java.util.ArrayList<>();
            if (lo <= hi) boxes.add(new int[]{lo - l.shift, hi - l.shift, -1, Z_SPAN + 1});
            if (i + 1 < route.legs.size() && u1 >= l.end && u0 < route.legs.get(i + 1).shift) boxes.add(route.cornerBox(i));
            for (int[] bx : boxes) {
                BlockPos a = route.frame(l).at(bx[0], -4, bx[2]), b = route.frame(l).at(bx[1], 16, bx[3]);
                int x0 = Math.min(a.getX(), b.getX()), z0 = Math.min(a.getZ(), b.getZ());
                String box = "x=" + x0 + ",y=" + (oy - 4) + ",z=" + z0 + ",dx=" + Math.abs(a.getX() - b.getX()) + ",dy=20,dz=" + Math.abs(a.getZ() - b.getZ());
                s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:item," + box + "]");
                s.getCommands().performPrefixedCommand(at, "kill @e[type=minecraft:falling_block," + box + "]");
            }
        }
    }

    /** Un-force every chunk the builder may have forced around the head. */
    private void release(MinecraftServer s) {
        if (!hasLine) return;
        ServerLevel lvl = level(s);
        if (lvl == null) return;
        route.chunks(x - SEG * 2, x + AHEAD + SEG, -1, Z_SPAN, (cx, cz) -> force(lvl, cx, cz, false));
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
            t.putInt("C", st.c);
            t.putString("Name", st.name); t.putInt("X", st.x); t.putInt("Y", st.y); t.putInt("Z", st.z); t.putBoolean("Named", st.named); t.putBoolean("Twin", st.twin); t.putBoolean("Placed", st.placed); t.putInt("Track", st.track);
            list.add(t);
        }
        tag.put("Stations", list);
        tag.putBoolean("V3", true);
        tag.putBoolean("Autopilot", autopilot);
        tag.putBoolean("Halted", halted);
        tag.putBoolean("WipeStarted", wipeStarted);
        tag.putBoolean("SnapOn", snapOn);
        tag.putLongArray("Snapped", snapped.stream().mapToLong(Long::longValue).toArray());
        tag.putLongArray("Wipe", wipe.stream().mapToLong(Long::longValue).toArray());
        tag.putBoolean("NightParked", nightParked);
        tag.putLongArray("TempForced", tempForced.keySet().stream().mapToLong(Long::longValue).toArray());   // released again after a restart
        tag.putBoolean("RebuildAfter", rebuildAfter); tag.putInt("RebuildDir", rebuildDir);
        CompoundTag sk = new CompoundTag();
        skips.forEach((k, set) -> {
            net.minecraft.nbt.ListTag l = new net.minecraft.nbt.ListTag();
            for (String n : set) l.add(net.minecraft.nbt.StringTag.valueOf(n));
            sk.put(String.valueOf(k), l);
        });
        tag.put("Skips", sk);
        tag.putInt("ClearX", clearX); tag.putInt("ClearEnd", clearEnd); tag.putBoolean("Clearing", clearing);
        tag.putInt("PlanKm", planKm); tag.putInt("PlanStations", planStations); tag.putInt("PlanDir", planDir);
        tag.putInt("Cars", cars); tag.putInt("PlanCars", planCars); tag.putInt("PlatCars", platCars);
        tag.put("Legs", route.save());
        tag.putBoolean("PlanBranches", planBranches); tag.putInt("PlanTrains", planTrains);
        tag.putInt("Express", express); tag.putInt("PlanExpress", planExpress); tag.putInt("PlanLeft", planLeft); tag.putInt("PlanRight", planRight);
        tag.putInt("PlanSplit", planSplit); tag.putInt("PlanBranchStops", planBranchStops); tag.putInt("PlanBranchKm", planBranchKm);
        // 3.9
        tag.putInt("CloseHour", closeHour); tag.putInt("OpenHour", openHour);
        tag.putBoolean("RushOn", rushOn); tag.putInt("RushMask", rushMask); tag.putInt("RushAm", rushAm); tag.putInt("RushPm", rushPm); tag.putInt("RushLen", rushLen);
        tag.putInt("MainOff", mainOff); tag.putInt("PlanLeftFrom", planLeftFrom); tag.putInt("PlanRightFrom", planRightFrom);
        CompoundTag bn = new CompoundTag();
        planBranchNames.forEach((k, l) -> bn.put(String.valueOf(k), strings(l)));
        tag.put("PlanBranchNames", bn);
        CompoundTag th = new CompoundTag();
        themes.forEach(th::putString);
        tag.put("Themes", th);
        net.minecraft.nbt.ListTag bl = new net.minecraft.nbt.ListTag();
        for (Branch b : branches) {
            CompoundTag t = new CompoundTag();
            t.putInt("Num", b.num); t.putInt("Phase", b.phase); t.putInt("X", b.x); t.putInt("ToBuild", b.left); t.putInt("Total", b.total); t.putInt("StopEvery", b.stopEvery); t.putInt("TurnAt", b.turnAt);
            t.putInt("Corner", b.corner); t.putInt("CornerCol", b.cornerCol); t.putInt("ClearX", b.clearX); t.putString("End", b.endName);
            t.putInt("OY", b.route.oy); t.put("Legs", b.route.save());
            t.putBoolean("Left", b.onLeft); t.putInt("Lane", b.lane); t.putInt("Stops", b.stops); t.putInt("Km", b.km);
            t.putInt("FromU", b.fromU); t.putInt("From", b.from); t.putString("FromName", b.fromName == null ? "" : b.fromName);
            t.put("Names", strings(b.names)); t.putInt("Named", b.named);
            bl.add(t);
        }
        tag.put("Branches", bl);
        tag.putBoolean("Curves", curves); tag.putBoolean("PlanCurves", planCurves);
        tag.putInt("Corner", corner); tag.putInt("CornerCol", cornerCol);
        net.minecraft.nbt.ListTag pn = new net.minecraft.nbt.ListTag();
        for (String n : planNames) pn.add(net.minecraft.nbt.StringTag.valueOf(n));
        tag.put("PlanNames", pn);
        tag.putInt("Total", total); tag.putInt("StopEvery", stopEvery); tag.putString("EndName", endName);
        return tag;
    }

    private static net.minecraft.nbt.ListTag strings(java.util.List<String> l) {
        net.minecraft.nbt.ListTag out = new net.minecraft.nbt.ListTag();
        for (String n : l) out.add(net.minecraft.nbt.StringTag.valueOf(n));
        return out;
    }

    private static void readStrings(net.minecraft.nbt.ListTag l, java.util.List<String> into) {
        for (net.minecraft.nbt.Tag t0 : l) into.add(t0.getAsString());
    }

    private static BuilderJob load(CompoundTag tag, HolderLookup.Provider registries) {
        BuilderJob j = new BuilderJob();
        j.dim = tag.getString("Dim");
        j.x = tag.getInt("X"); j.y = tag.getInt("Y"); j.z = tag.getInt("Z");
        j.left = tag.getInt("Left"); j.built = tag.getInt("Built"); j.hasLine = tag.getBoolean("HasLine"); j.nextName = tag.getInt("NextName");
        j.phase = tag.getInt("Phase"); j.ox = tag.getInt("OX"); j.oy = tag.getInt("OY"); j.oz = tag.getInt("OZ");
        j.dir = tag.getInt("Dir");
        if (!tag.contains("Dir")) { j.x -= j.ox; }   // before 3.2 the head was stored as a world x (lines always went east)
        j.route = new Route(j.ox, j.oy, j.oz, j.dir);   // lines before 3.4 are one straight leg
        j.route.load(tag.getList("Legs", net.minecraft.nbt.Tag.TAG_COMPOUND));
        j.planBranches = !tag.contains("PlanBranches") || tag.getBoolean("PlanBranches");
        j.planTrains = tag.contains("PlanTrains") ? tag.getInt("PlanTrains") : j.planBranches ? 5 : 3;
        if (tag.contains("PlanLeft")) {
            j.planLeft = tag.getInt("PlanLeft"); j.planRight = tag.getInt("PlanRight");
            j.planExpress = tag.getInt("PlanExpress"); j.express = tag.getInt("Express");
            j.planSplit = tag.getInt("PlanSplit"); j.planBranchStops = tag.getInt("PlanBranchStops"); j.planBranchKm = tag.getInt("PlanBranchKm");
        } else j.setTrains(j.planTrains);   // a save from before 3.8: same trains as before, platform 2 express
        j.fixServices();
        if (tag.contains("CloseHour")) {   // 3.9 (older worlds: 23:00-06:00, no rush hour, every main-line train on)
            j.closeHour = tag.getInt("CloseHour"); j.openHour = tag.getInt("OpenHour");
            j.rushOn = tag.getBoolean("RushOn"); j.rushMask = tag.getInt("RushMask"); j.rushAm = tag.getInt("RushAm"); j.rushPm = tag.getInt("RushPm"); j.rushLen = tag.getInt("RushLen");
            j.mainOff = tag.getInt("MainOff"); j.planLeftFrom = tag.getInt("PlanLeftFrom"); j.planRightFrom = tag.getInt("PlanRightFrom");
            CompoundTag bn = tag.getCompound("PlanBranchNames");
            for (String k : bn.getAllKeys()) {
                try {
                    java.util.List<String> l = new java.util.ArrayList<>();
                    readStrings(bn.getList(k, net.minecraft.nbt.Tag.TAG_STRING), l);
                    j.planBranchNames.put(Integer.parseInt(k), l);
                } catch (NumberFormatException ignored) { }
            }
            CompoundTag th = tag.getCompound("Themes");
            for (String k : th.getAllKeys()) j.themes.put(k, th.getString(k));
        }
        j.fixHours();
        for (net.minecraft.nbt.Tag t0 : tag.getList("Branches", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            CompoundTag t = (CompoundTag) t0;
            Branch b = new Branch();
            b.num = t.getInt("Num"); b.phase = t.getInt("Phase"); b.x = t.getInt("X"); b.total = t.getInt("Total");
            // blocks still to lay ("ToBuild"; saves before 3.9.1 lost it - the side flag overwrote it - so work it out:
            // x + left stays SECTION + total all the way, bends included)
            b.left = t.contains("ToBuild") ? t.getInt("ToBuild") : b.phase >= 3 ? 0 : b.phase == 2 ? Math.max(SEG, SECTION + b.total - b.x) : b.total; b.stopEvery = t.contains("StopEvery") ? t.getInt("StopEvery") : 1 << 20; b.turnAt = t.contains("TurnAt") ? t.getInt("TurnAt") : BRANCH_TURN;
            b.corner = t.getInt("Corner"); b.cornerCol = t.getInt("CornerCol"); b.clearX = t.getInt("ClearX"); b.endName = t.getString("End");
            b.route = new Route(0, t.getInt("OY"), 0, 0);
            b.route.tracks = 1;
            b.route.load(t.getList("Legs", net.minecraft.nbt.Tag.TAG_COMPOUND));
            if (t.contains("Lane")) { b.onLeft = t.getBoolean("Left"); b.lane = t.getInt("Lane"); }
            else { b.onLeft = (b.num - 4) % 2 == 0; b.lane = (b.num - 4) / 2; }   // before 3.8: 4 left, 5 right, 6 left...
            b.stops = t.contains("Stops") ? t.getInt("Stops") : 4;
            b.km = t.getInt("Km");
            b.fromU = t.getInt("FromU"); b.from = t.getInt("From");
            b.fromName = t.getString("FromName").isEmpty() ? null : t.getString("FromName");
            readStrings(t.getList("Names", net.minecraft.nbt.Tag.TAG_STRING), b.names);
            b.named = t.getInt("Named");
            j.branches.add(b);
        }
        j.curves = tag.getBoolean("Curves");
        j.planCurves = !tag.contains("PlanCurves") || tag.getBoolean("PlanCurves");
        j.corner = tag.contains("Corner") ? tag.getInt("Corner") : -1; j.cornerCol = tag.getInt("CornerCol");
        for (net.minecraft.nbt.Tag t0 : tag.getList("Stations", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            CompoundTag t = (CompoundTag) t0;
            Station st = new Station(t.getString("Name"), t.getInt("X"), t.getInt("Y"), t.getInt("Z"));
            st.track = t.getInt("Track");
            if (t.contains("C")) st.c = t.getInt("C");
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
        j.halted = tag.getBoolean("Halted");
        j.wipeStarted = tag.getBoolean("WipeStarted");
        j.snapOn = tag.getBoolean("SnapOn");
        for (long l : tag.getLongArray("Snapped")) j.snapped.add(l);
        for (long l : tag.getLongArray("Wipe")) j.wipe.add(l);
        j.nightParked = tag.getBoolean("NightParked");
        for (long c : tag.getLongArray("TempForced")) j.tempForced.put(c, 0);
        j.rebuildAfter = tag.getBoolean("RebuildAfter"); j.rebuildDir = tag.getInt("RebuildDir");
        j.clearX = tag.getInt("ClearX"); j.clearEnd = tag.getInt("ClearEnd"); j.clearing = tag.getBoolean("Clearing");
        if (!tag.contains("Dir") && j.clearing) { j.clearX -= j.ox; j.clearEnd -= j.ox; }
        if (tag.contains("PlanKm")) {
            j.planKm = tag.getInt("PlanKm"); j.planStations = tag.getInt("PlanStations"); j.planDir = tag.contains("PlanDir") ? tag.getInt("PlanDir") : -1;
            j.planNames.clear();
            for (net.minecraft.nbt.Tag t0 : tag.getList("PlanNames", net.minecraft.nbt.Tag.TAG_STRING)) j.planNames.add(t0.getAsString());
            if (!j.planNames.isEmpty() && j.planNames.get(0).equals("Maglev West")) j.planNames.set(0, "Maglev Interchange");   // the start is now an interchange (5 lines)
            if (tag.contains("Cars")) { j.cars = tag.getInt("Cars"); j.planCars = tag.getInt("PlanCars"); }
            j.platCars = tag.contains("PlatCars") ? tag.getInt("PlatCars") : j.cars;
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
