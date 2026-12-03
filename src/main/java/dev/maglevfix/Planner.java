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
    private record Preview(ServerPlayer player, Route route, int until) {}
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
                .then(Commands.literal("name").then(Commands.argument("index", IntegerArgumentType.integer(1, 12))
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
                    j.planTrains = IntegerArgumentType.getInteger(c, "count");
                    j.planBranches = j.planTrains > 3;
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("branches").then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    j.planBranches = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                    j.planTrains = j.planBranches ? Math.max(5, j.planTrains) : 3;
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("curves").then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    j.planCurves = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                    j.setDirty();
                    return report(c.getSource());
                })))
                .then(Commands.literal("preview").executes(c -> preview(c.getSource())))
                .executes(c -> report(c.getSource()));
    }

    private static int report(CommandSourceStack src) {
        BuilderJob j = BuilderJob.of(src.getServer());
        j.fixPlan();
        String err = BuilderJob.planError(src.getServer());
        if (err != null) { src.sendFailure(Component.literal(err)); return 0; }
        String way = j.planDir < 0 ? "the way you face" : Frame.NAMES[j.planDir];
        src.sendSuccess(() -> Component.literal("Plan: " + j.planKm + " km " + way + (j.planCurves ? " curving left/right" : " dead straight") + ", " + j.planCars + "-car trains, "
                + j.planTrains + " trains (3 main" + (j.planTrains > 3 ? " + " + (j.planTrains - 3) + " branch" + (j.planTrains > 4 ? "es" : "") : "") + "), " + j.planStations + " stations: " + String.join(" → ", j.planNames))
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
        previews.removeIf(pv -> pv.player() == p);
        previews.add(new Preview(p, fr, src.getServer().getTickCount() + 400));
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
                + (fr.legs.size() > 1 ? " with " + (fr.legs.size() - 1) + " curves" : "") + " from here (glowing line + light columns = stations, 20 s)")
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
            for (int i = 0; i < xs.length; i++) {
                for (int y = 0; y < 24; y += 2) {
                    var w = fr.point(xs[i] + 0.5, 1 + y, 2.5);
                    lvl.sendParticles(p, i == 0 || i == xs.length - 1 ? ParticleTypes.SOUL_FIRE_FLAME : ParticleTypes.GLOW, true, w.x, w.y, w.z, 2, 0.2, 0.3, 0.2, 0);
                }
            }
        }
    }
}
