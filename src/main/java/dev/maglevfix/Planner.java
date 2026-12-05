package dev.maglevfix;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * The line planner: length, number of stations and their names are set BEFORE building (Plan tab),
 * and "preview" draws the route with glowing placeholder particles + a light column at every station spot.
 */
public final class Planner {
    private record Preview(ServerPlayer player, Route route, List<Route> branches, int until) {}
    private static final List<Preview> previews = new ArrayList<>();

    private Planner() {}

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("plan")
                .then(Commands.literal("km").then(Commands.argument("km", IntegerArgumentType.integer(1, BuilderJob.MAX_KM)).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    int old = j.planKm;
                    int want = IntegerArgumentType.getInteger(c, "km");
                    if (want > MaglevConfig.MAX_KM.get()) { c.getSource().sendFailure(Component.literal("This server allows lines up to " + MaglevConfig.MAX_KM.get() + " km.")); return 0; }
                    j.planKm = want; j.fixPlan();
                    if (j.planGeometry() == null) { j.planKm = old; j.fixPlan(); c.getSource().sendFailure(Component.literal("Too short for " + j.planStations + " stations - remove stations first.")); return 0; }
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("stations").then(Commands.argument("count", IntegerArgumentType.integer(2, BuilderJob.MAX_STATIONS)).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    int old = j.planStations;
                    java.util.List<String> oldNames = new ArrayList<>(j.planNames);
                    j.planStations = IntegerArgumentType.getInteger(c, "count"); j.fixPlan();
                    int oldKm = j.planKm;
                    j.fitKm();   // more stations: the line grows to fit them
                    if (j.planGeometry() == null) {
                        j.planKm = oldKm;
                        j.planStations = old; j.planNames.clear(); j.planNames.addAll(oldNames);
                        c.getSource().sendFailure(Component.literal("Too many stations for " + j.planKm + " km (min ~0.6 km apart) - make the line longer first."));
                        return 0;
                    }
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("name").then(Commands.argument("index", IntegerArgumentType.integer(1, BuilderJob.MAX_STATIONS))
                        .then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> {
                            BuilderJob j = BuilderJob.of(c.getSource().getServer());
                            j.fixPlan();
                            int i = IntegerArgumentType.getInteger(c, "index") - 1;
                            String n = StringArgumentType.getString(c, "name").replaceAll("[\"'\\\\:]", "").trim();
                            if (i >= j.planNames.size() || n.isEmpty() || n.length() > 32) { c.getSource().sendFailure(Component.literal("Name 1-32 characters, station 1-" + j.planNames.size())); return 0; }
                            for (int k = 0; k < j.planNames.size(); k++)
                                if (k != i && j.planNames.get(k).equalsIgnoreCase(n)) { c.getSource().sendFailure(Component.literal("Another station is already called " + n)); return 0; }
                            j.planNames.set(i, n); j.setDirty();
                            return 1;
                        }))))
                .then(Commands.literal("dir").then(Commands.argument("direction", StringArgumentType.word())
                        .suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(List.of("facing", "east", "south", "west", "north"), b))
                        .executes(c -> {
                            String w = StringArgumentType.getString(c, "direction").toLowerCase();
                            BuilderJob j = BuilderJob.of(c.getSource().getServer());
                            j.planDir = w.equals("facing") ? -1 : java.util.Arrays.asList(Frame.NAMES).indexOf(w);
                            if (!w.equals("facing") && j.planDir < 0) { j.planDir = -1; c.getSource().sendFailure(Component.literal("Directions: facing, east, south, west, north")); return 0; }
                            j.setDirty();
                            return report(c.getSource());
                        })))
                .then(Commands.literal("cars").then(Commands.argument("cars", IntegerArgumentType.integer(BuilderJob.MIN_CARS, BuilderJob.MAX_CARS)).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    int old = j.planCars;
                    j.planCars = IntegerArgumentType.getInteger(c, "cars"); j.fixPlan();
                    if (j.planGeometry() == null) { j.planCars = old; c.getSource().sendFailure(Component.literal("Stations are too close for a train that long - make the line longer or use fewer stations.")); return 0; }
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("trains").then(Commands.argument("count", IntegerArgumentType.integer(3, BuilderJob.MAX_TRAINS)).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    j.setTrains(IntegerArgumentType.getInteger(c, "count"));   // branches shared out left / right
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("branches").then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    boolean on = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                    if (!on) { j.planLeft = 0; j.planRight = 0; }
                    else if (j.planLeft + j.planRight == 0) { j.planLeft = 1; j.planRight = 1; }
                    j.fixServices();
                    j.setDirty();
                    return report(c.getSource());
                })))
                // ---- the service plan: local / express per main platform, branches per side, where they split, their stops
                .then(Commands.literal("express").then(Commands.argument("platform", IntegerArgumentType.integer(1, BuilderJob.TRACKS))
                        .then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                            BuilderJob j = BuilderJob.of(c.getSource().getServer());
                            int bit = 1 << (IntegerArgumentType.getInteger(c, "platform") - 1);
                            if (com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on")) j.planExpress |= bit; else j.planExpress &= ~bit;
                            j.fixServices(); j.setDirty();
                            return report(c.getSource());
                        }))))
                .then(Commands.literal("left").then(Commands.argument("count", IntegerArgumentType.integer(0, BuilderJob.MAX_TRAINS - BuilderJob.TRACKS)).executes(c -> sides(c.getSource(), IntegerArgumentType.getInteger(c, "count"), -1))))
                .then(Commands.literal("right").then(Commands.argument("count", IntegerArgumentType.integer(0, BuilderJob.MAX_TRAINS - BuilderJob.TRACKS)).executes(c -> sides(c.getSource(), -1, IntegerArgumentType.getInteger(c, "count")))))
                .then(Commands.literal("split").then(Commands.argument("metres", IntegerArgumentType.integer(BuilderJob.BRANCH_TURN, BuilderJob.MAX_SPLIT)).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    j.planSplit = IntegerArgumentType.getInteger(c, "metres");
                    j.fixServices(); j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("branchstops").then(Commands.argument("count", IntegerArgumentType.integer(2, BuilderJob.MAX_BRANCH_STOPS)).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    j.planBranchStops = IntegerArgumentType.getInteger(c, "count");
                    j.fixServices(); j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("branchkm").then(Commands.argument("km", IntegerArgumentType.integer(0, BuilderJob.MAX_KM)).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    int km = IntegerArgumentType.getInteger(c, "km");
                    if (km > MaglevConfig.MAX_KM.get()) { c.getSource().sendFailure(Component.literal("This server allows lines up to " + MaglevConfig.MAX_KM.get() + " km.")); return 0; }
                    j.planBranchKm = km;   // 0 = automatic (about 3/4 of the main line)
                    j.fixServices(); j.setDirty();
                    return report(c.getSource());
                })))
                // ---- 3.9: which main-line station each side's branches leave from, and their station names
                .then(Commands.literal("from").then(Commands.argument("side", StringArgumentType.word())
                        .suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(List.of("left", "right"), b))
                        .then(Commands.argument("station", IntegerArgumentType.integer(1, BuilderJob.MAX_STATIONS)).executes(c -> {
                            BuilderJob j = BuilderJob.of(c.getSource().getServer());
                            j.fixPlan();
                            String side = StringArgumentType.getString(c, "side").toLowerCase();
                            int st = IntegerArgumentType.getInteger(c, "station") - 1;   // 1 = the interchange
                            if (!side.equals("left") && !side.equals("right")) { c.getSource().sendFailure(Component.literal("Side: left or right")); return 0; }
                            if (st > j.planStations - 2) { c.getSource().sendFailure(Component.literal("Branches can leave from station 1-" + (j.planStations - 1) + " (not the end of the line).")); return 0; }
                            if (side.equals("left")) j.planLeftFrom = st; else j.planRightFrom = st;
                            j.setDirty();
                            return report(c.getSource());
                        }))))
                .then(Commands.literal("branchname").then(Commands.argument("platform", IntegerArgumentType.integer(4, BuilderJob.MAX_TRAINS))
                        .then(Commands.argument("index", IntegerArgumentType.integer(1, BuilderJob.MAX_BRANCH_STOPS))
                                .then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> {
                                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                                    j.fixBranchNames();
                                    int pl = IntegerArgumentType.getInteger(c, "platform"), i = IntegerArgumentType.getInteger(c, "index") - 1;
                                    java.util.List<String> l = j.planBranchNames.get(pl);
                                    String n = StringArgumentType.getString(c, "name").replaceAll("[\"'\\\\:]", "").trim();
                                    if (l == null || i >= l.size()) { c.getSource().sendFailure(Component.literal("No planned branch station " + (i + 1) + " on platform " + pl + ".")); return 0; }
                                    if (n.isEmpty() || n.length() > 32) { c.getSource().sendFailure(Component.literal("Name 1-32 characters.")); return 0; }
                                    boolean dup = j.planNames.stream().anyMatch(n::equalsIgnoreCase);
                                    for (var e : j.planBranchNames.entrySet())
                                        for (int q = 0; q < e.getValue().size(); q++)
                                            if (!(e.getKey() == pl && q == i) && e.getValue().get(q).equalsIgnoreCase(n)) dup = true;
                                    if (dup) { c.getSource().sendFailure(Component.literal("Another station is already called " + n + ".")); return 0; }
                                    l.set(i, n); j.setDirty();
                                    return 1;
                                })))))
                .then(Commands.literal("curves").then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    j.planCurves = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("preview").executes(c -> preview(c.getSource())))
                .executes(c -> report(c.getSource()));
    }

    /** set the branches on the left and/or right (-1 = leave that side alone); 3 main + branches stay within 16 trains */
    private static int sides(CommandSourceStack src, int left, int right) {
        BuilderJob j = BuilderJob.of(src.getServer());
        int l = left >= 0 ? left : j.planLeft, r = right >= 0 ? right : j.planRight;
        if (BuilderJob.TRACKS + l + r > BuilderJob.MAX_TRAINS) {
            src.sendFailure(Component.literal("Up to " + (BuilderJob.MAX_TRAINS - BuilderJob.TRACKS) + " branches in all (16 trains) - take one off the other side first."));
            return 0;
        }
        j.planLeft = l; j.planRight = r;
        j.fixServices(); j.setDirty();
        return report(src);
    }

    /** "2 local + 1 express + 3 branches (2 left, 1 right)" */
    static String services(BuilderJob j) {
        int ex = Integer.bitCount(j.planExpress & 0b111), loc = BuilderJob.TRACKS - ex, br = j.planLeft + j.planRight;
        return (loc > 0 ? loc + " local" : "") + (loc > 0 && ex > 0 ? " + " : "") + (ex > 0 ? ex + " express" : "")
                + (br > 0 ? " + " + br + " branch" + (br == 1 ? "" : "es") + " (" + j.planLeft + " left" + from(j, j.planLeft, j.planLeftFrom) + ", "
                + j.planRight + " right" + from(j, j.planRight, j.planRightFrom) + ", " + j.planBranchStops + " stations each)" : "");
    }

    /** " from Lodestone" when a side's branches leave from a main-line station */
    private static String from(BuilderJob j, int count, int idx) {
        return count > 0 && idx > 0 && idx < j.planNames.size() - 1 ? " from " + j.planNames.get(idx) : "";
    }

    private static int report(CommandSourceStack src) {
        BuilderJob j = BuilderJob.of(src.getServer());
        j.fixPlan();
        String err = BuilderJob.planError(src.getServer());
        if (err != null) { src.sendFailure(Component.literal(err)); return 0; }
        String way = j.planDir < 0 ? "the way you face" : Frame.NAMES[j.planDir];
        src.sendSuccess(() -> Component.literal("Plan: " + j.planKm + " km " + way + (j.planCurves ? " curving left/right" : " dead straight") + ", " + j.planCars + "-car trains, "
                + j.planTrains + " trains: " + services(j) + ", " + j.planStations + " stations: " + String.join(" → ", j.planNames))
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    /** x offsets (from the build spot) of every planned station, west to east */
    static int[] stationOffsets(BuilderJob j) {
        int[] geo = j.planGeometry();
        if (geo == null) return new int[0];
        int n = j.planStations, len = geo[0], every = geo[1];
        int[] xs = new int[n];
        for (int i = 0; i < n; i++)
            xs[i] = i == 0 ? BuilderJob.stationX(j.planCars) : i == n - 1 ? BuilderJob.SECTION + len - 20 : i * every;
        return xs;
    }

    private static int preview(CommandSourceStack src) {
        if (!(src.getEntity() instanceof ServerPlayer p)) { src.sendFailure(Component.literal("Players only.")); return 0; }
        String err = BuilderJob.planError(src.getServer());
        if (err != null) { src.sendFailure(Component.literal(err)); return 0; }
        BuilderJob j = BuilderJob.of(src.getServer());
        BlockPos origin = BlockPos.containing(src.getPosition());
        int dir = j.planDir >= 0 ? j.planDir : Frame.fromDirection(p.getDirection());
        Route fr = j.plannedRoute(origin.getX(), origin.getY(), origin.getZ(), dir);
        List<Route> brs = new ArrayList<>();   // the branches too: where they split off and which way they curve
        for (BuilderJob.Branch b : j.plannedBranches()) {
            Route br = BuilderJob.branchRoute(b, fr, dir);
            br.turn(b.turnAt, b.turn());
            brs.add(br);
        }
        previews.removeIf(pv -> pv.player() == p);
        previews.add(new Preview(p, fr, brs, src.getServer().getTickCount() + 400));
        // terrain check along the route (only where the world is already loaded - no generating)
        ServerLevel lvl = p.serverLevel();
        int[] geo = j.planGeometry();
        int len = geo[0] + BuilderJob.SECTION, samples = 0, water = 0, maxCut = 0, maxGap = 0;
        for (int du = 0; du <= len; du += 32) {
            var cp = fr.point(du, 0, 15);
            BlockPos c0 = BlockPos.containing(cp.x, cp.y, cp.z);
            int x = c0.getX(), z = c0.getZ();
            if (!lvl.hasChunk(x >> 4, z >> 4)) continue;
            samples++;
            int top = lvl.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            if (lvl.getFluidState(new BlockPos(x, top - 1, z)).is(Fluids.WATER)) water++;
            maxCut = Math.max(maxCut, top - origin.getY());
            maxGap = Math.max(maxGap, origin.getY() - top);
        }
        int[] xs = stationOffsets(j);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < xs.length; i++) sb.append(i == 0 ? "" : "  →  ").append(j.planNames.get(i)).append(" (").append(String.format("%.1f", xs[i] / 1000.0)).append(" km)");
        p.sendSystemMessage(Component.literal("Route preview: " + String.format("%.1f", len / 1000.0) + " km " + Frame.NAMES[dir].toUpperCase()
                + (fr.legs.size() > 1 ? " with " + (fr.legs.size() - 1) + " curves" : "") + (brs.isEmpty() ? "" : ", " + brs.size() + " branch" + (brs.size() == 1 ? "" : "es") + " splitting off (sparks)")
                + " from here (glowing line + light columns = stations, 20 s)")
                .withStyle(ChatFormatting.AQUA));
        p.sendSystemMessage(Component.literal(sb.toString()).withStyle(ChatFormatting.WHITE));
        if (samples > 0) {
            String terrain = String.format("Explored part of the route: %d%% water, deepest cut %d blocks, highest bridge %d blocks",
                    water * 100 / samples, Math.max(0, maxCut), Math.max(0, maxGap));
            boolean warn = water * 100 / samples > 40 || maxCut > 40 || maxGap > 40;
            p.sendSystemMessage(Component.literal((warn ? "⚠ " : "") + terrain + (warn ? " - consider starting higher/lower or elsewhere." : "."))
                    .withStyle(warn ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        }
        return 1;
    }

    /** Draw active previews (every 10 ticks): placeholder track line + station light columns. */
    public static void tick(ServerTickEvent.Post e) {
        MinecraftServer s = e.getServer();
        if (previews.isEmpty() || s.getTickCount() % 10 != 0) return;
        previews.removeIf(pv -> pv.player().isRemoved() || s.getTickCount() > pv.until());
        BuilderJob j = BuilderJob.of(s);
        int[] xs = stationOffsets(j);
        int[] geo = j.planGeometry();
        if (geo == null) return;
        int len = geo[0] + BuilderJob.SECTION;
        for (Preview pv : previews) {
            ServerPlayer p = pv.player();
            ServerLevel lvl = p.serverLevel();
            Route fr = pv.route();
            int pu = (int) fr.uvAny(p.getX(), p.getZ())[0];
            for (int k = 0; k < 3; k++) {   // the 3 tracks, near the player (particles only show ~500 blocks away)
                for (int du = Math.max(0, pu - 160); du <= Math.min(len, pu + 320); du += 4) {
                    var w = fr.point(du + 0.5, 0.6, 6 + 9 * k + 0.5);
                    lvl.sendParticles(p, ParticleTypes.END_ROD, true, w.x, w.y, w.z, 1, 0, 0, 0, 0);
                }
            }
            for (Route br : pv.branches()) {   // the branches: sparks, from the interchange round their bend
                int bu = (int) br.uvAny(p.getX(), p.getZ())[0], bend = br.legs.get(0).end, until = bend == Integer.MAX_VALUE ? len : bend + Route.ARC + 480;
                for (int du = Math.max(0, bu - 160); du <= Math.min(until, bu + 320); du += 4) {
                    var w = br.point(du + 0.5, 0.6, 6.5);
                    lvl.sendParticles(p, ParticleTypes.ELECTRIC_SPARK, true, w.x, w.y, w.z, 1, 0, 0, 0, 0);
                }
            }
            for (int i = 0; i < xs.length; i++) {
                for (int y = 0; y < 24; y += 2) {
                    var w = fr.point(xs[i] + 0.5, 1 + y, 2.5);
                    lvl.sendParticles(p, i == 0 || i == xs.length - 1 ? ParticleTypes.SOUL_FIRE_FLAME : ParticleTypes.GLOW, true, w.x, w.y, w.z, 2, 0.2, 0.3, 0.2, 0);
                }
            }
        }
    }
}
