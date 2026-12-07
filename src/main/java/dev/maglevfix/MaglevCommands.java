package dev.maglevfix;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

public final class MaglevCommands {
    private MaglevCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> d) {
        // everyone: menu (read-only for non-ops), phone, status. Everything that changes the line: operators only.
        java.util.function.Predicate<CommandSourceStack> OP = s -> s.hasPermission(2);
        d.register(Commands.literal("maglev")
                .executes(c -> MaglevData.open(c.getSource()))
                .then(Commands.literal("menu").executes(c -> MaglevData.open(c.getSource())))
                .then(Commands.literal("chat").executes(c -> MaglevMenu.show(c.getSource())))
                .then(Commands.literal("rename").requires(OP)
                        .then(Commands.argument("station", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                                .then(Commands.argument("name", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                        .executes(c -> {
                                            String err = BuilderJob.rename(c.getSource().getServer(),
                                                    com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "station"),
                                                    com.mojang.brigadier.arguments.StringArgumentType.getString(c, "name"));
                                            if (err != null) { c.getSource().sendFailure(Component.literal(err)); return 0; }
                                            c.getSource().sendSuccess(() -> Component.literal("Station renamed. Trains on autopilot update automatically.")
                                                    .withStyle(ChatFormatting.AQUA), true);
                                            return 1;
                                        }))))
                .then(Commands.literal("colour").requires(OP)
                        .then(Commands.argument("scheme", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(MaglevConfig.SCHEMES, b))
                                .executes(c -> {
                                    String v = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "scheme").toLowerCase();
                                    if (!MaglevConfig.SCHEMES.contains(v)) { c.getSource().sendFailure(Component.literal("Colours: " + String.join(", ", MaglevConfig.SCHEMES))); return 0; }
                                    MaglevConfig.COLOUR.set(v); MaglevConfig.SPEC.save();
                                    c.getSource().sendSuccess(() -> Component.literal("New trains will be " + v + ".").withStyle(ChatFormatting.AQUA), true);
                                    return 1;
                                })))
                .then(Commands.literal("toggle").requires(OP)
                        .then(Commands.argument("option", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(java.util.List.of("sounds", "autoseat", "screens", "protect", "lite", "night", "trainchunks", "keeploaded"), b))
                                .executes(c -> {
                                    String o = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "option").toLowerCase();
                                    var val = switch (o) { case "sounds" -> MaglevConfig.SOUNDS; case "autoseat" -> MaglevConfig.AUTOSEAT; case "screens" -> MaglevConfig.SCREENS; case "protect" -> MaglevConfig.PROTECT; case "lite" -> MaglevConfig.LITE; case "night" -> MaglevConfig.NIGHT; case "trainchunks" -> MaglevConfig.TRAIN_CHUNKS; case "keeploaded" -> MaglevConfig.KEEP_LOADED; default -> null; };
                                    if (val == null) { c.getSource().sendFailure(Component.literal("Options: sounds, autoseat, screens, protect, lite, night")); return 0; }
                                    val.set(!val.get()); MaglevConfig.SPEC.save();
                                    boolean now = val.get();
                                    c.getSource().sendSuccess(() -> Component.literal(o + " " + (now ? "ON" : "OFF")).withStyle(ChatFormatting.AQUA), true);
                                    return 1;
                                })))
                .then(Commands.literal("xaero").executes(c -> {
                    // Xaero's Minimap turns these chat lines into clickable "add waypoint" links
                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                    int n = 0;
                    for (BuilderJob.Station st : j.stations) {
                        if (st.twin) continue;
                        String nm = st.name.replace(":", "");
                        String ini = nm.isEmpty() ? "M" : nm.substring(0, Math.min(2, nm.length())).toUpperCase();
                        c.getSource().sendSystemMessage(Component.literal("xaero-waypoint:" + nm + ":" + ini + ":" + st.x + ":" + (st.y + 1) + ":" + st.z
                                + ":" + (n % 16) + ":false:0:Internal-overworld-waypoints"));
                        n++;
                    }
                    int count = n;
                    c.getSource().sendSuccess(() -> Component.literal(count == 0 ? "No stations yet." : "Click each station above (Xaero's Minimap) to add it as a waypoint.")
                            .withStyle(ChatFormatting.AQUA), false);
                    return 1;
                }))
                .then(Commands.literal("manualspeed").requires(OP)
                        .then(Commands.argument("blocksPerSecond", DoubleArgumentType.doubleArg(5, 1000)).executes(c -> {
                            MaglevConfig.MANUAL_SPEED.set(DoubleArgumentType.getDouble(c, "blocksPerSecond")); MaglevConfig.SPEC.save();
                            CreateSpeed.apply(MaglevConfig.TOP_SPEED.get(), MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
                            c.getSource().sendSuccess(() -> Component.literal("Manual driving speed set.").withStyle(ChatFormatting.AQUA), true);
                            return 1;
                        })))
                .then(Commands.literal("accel").requires(OP)
                        .then(Commands.argument("blocksPerSecond2", DoubleArgumentType.doubleArg(1, 200)).executes(c -> {
                            MaglevConfig.ACCELERATION.set(DoubleArgumentType.getDouble(c, "blocksPerSecond2")); MaglevConfig.SPEC.save();
                            CreateSpeed.apply(MaglevConfig.TOP_SPEED.get(), MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
                            c.getSource().sendSuccess(() -> Component.literal("Acceleration set.").withStyle(ChatFormatting.AQUA), true);
                            return 1;
                        })))
                .then(Commands.literal("boost").requires(OP)
                        .then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                            boolean on = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                            MaglevConfig.BOOST.set(on); MaglevConfig.SPEC.save();
                            if (on) CreateSpeed.apply(MaglevConfig.TOP_SPEED.get(), MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
                            c.getSource().sendSuccess(() -> Component.literal(on ? "Speed boost ON." : "Speed boost OFF (takes effect after a restart).").withStyle(ChatFormatting.AQUA), true);
                            return 1;
                        })))
                // ---- 3.9: service hours, rush hour, main-line trains on/off, station themes, timetables, the dashboard
                .then(Commands.literal("hours").requires(OP)
                        .then(Commands.argument("close", IntegerArgumentType.integer(0, 23))
                                .then(Commands.argument("open", IntegerArgumentType.integer(0, 23)).executes(c -> {
                                    int close = IntegerArgumentType.getInteger(c, "close"), open = IntegerArgumentType.getInteger(c, "open");
                                    if (close == open) { c.getSource().sendFailure(Component.literal("Closing and opening can't be the same hour - switch the night break off in Settings for 24-hour service.")); return 0; }
                                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                                    j.closeHour = close; j.openHour = open; j.fixHours(); j.setDirty();
                                    c.getSource().sendSuccess(() -> Component.literal("Night break " + BuilderJob.hh(close) + " - " + BuilderJob.hh(open) + ": trains run " + BuilderJob.hh(open) + " to " + BuilderJob.hh(close) + ".")
                                            .withStyle(ChatFormatting.AQUA), true);
                                    return 1;
                                }))))
                .then(Commands.literal("rush").requires(OP)
                        .then(Commands.literal("on").executes(c -> rush(c, j -> j.rushOn = true, "Rush hour on")))
                        .then(Commands.literal("off").executes(c -> rush(c, j -> j.rushOn = false, "Rush hour off")))
                        .then(Commands.literal("express").then(Commands.argument("platform", IntegerArgumentType.integer(1, BuilderJob.TRACKS))
                                .then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                                    int bit = 1 << (IntegerArgumentType.getInteger(c, "platform") - 1);
                                    boolean on = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                                    BuilderJob j = BuilderJob.of(c.getSource().getServer());
                                    if (on && ((j.express | j.rushMask | bit) & 0b111) == 0b111) {
                                        c.getSource().sendFailure(Component.literal("Keep one main-line platform local at rush hour, or the stations in between get no trains."));
                                        return 0;
                                    }
                                    return rush(c, jj -> jj.rushMask = on ? jj.rushMask | bit : jj.rushMask & ~bit, "Rush hour express platforms updated");
                                }))))
                        .then(Commands.literal("morning").then(Commands.argument("hour", IntegerArgumentType.integer(0, 23))
                                .executes(c -> rush(c, j -> j.rushAm = IntegerArgumentType.getInteger(c, "hour"), "Morning rush hour set"))))
                        .then(Commands.literal("evening").then(Commands.argument("hour", IntegerArgumentType.integer(0, 23))
                                .executes(c -> rush(c, j -> j.rushPm = IntegerArgumentType.getInteger(c, "hour"), "Evening rush hour set"))))
                        .then(Commands.literal("length").then(Commands.argument("hours", IntegerArgumentType.integer(1, 6))
                                .executes(c -> rush(c, j -> j.rushLen = IntegerArgumentType.getInteger(c, "hours"), "Rush hours last longer/shorter now")))))
                .then(Commands.literal("service").requires(OP)
                        .then(Commands.argument("platform", IntegerArgumentType.integer(1, BuilderJob.TRACKS))
                                .then(Commands.literal("on").executes(c -> MaglevStart.setService(c.getSource(), IntegerArgumentType.getInteger(c, "platform") - 1, true)))
                                .then(Commands.literal("off").executes(c -> MaglevStart.setService(c.getSource(), IntegerArgumentType.getInteger(c, "platform") - 1, false)))))
                .then(Commands.literal("theme").requires(OP)
                        .then(Commands.argument("theme", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(BuilderJob.THEMES.keySet(), b))
                                .then(Commands.argument("station", com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(c -> {
                                    String th = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "theme").toLowerCase();
                                    String st = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "station").trim();
                                    String err = BuilderJob.setTheme(c.getSource().getServer(), st, th);
                                    if (err != null) { c.getSource().sendFailure(Component.literal(err)); return 0; }
                                    c.getSource().sendSuccess(() -> Component.literal(st + " now has the " + th + " look.").withStyle(ChatFormatting.AQUA), true);
                                    return 1;
                                }))))
                .then(Commands.literal("timetable")
                        .executes(c -> Timetable.give(c.getSource(), null))
                        .then(Commands.argument("station", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .executes(c -> Timetable.give(c.getSource(), com.mojang.brigadier.arguments.StringArgumentType.getString(c, "station")))))
                .then(Commands.literal("network").requires(OP)
                        .then(Commands.literal("reset").executes(c -> {
                            OpsStats.get(c.getSource().getServer()).reset(c.getSource().getServer());
                            c.getSource().sendSuccess(() -> Component.literal("Network dashboard counters reset.").withStyle(ChatFormatting.AQUA), true);
                            return 1;
                        })))
                .then(Commands.literal("autopilot").requires(OP).executes(c -> MaglevMenu.autopilot(c.getSource())))
                .then(Commands.literal("start").requires(OP).executes(c -> MaglevStart.run(c.getSource())))
                .then(Planner.command().requires(OP))
                .then(Commands.literal("status").executes(c -> MaglevStart.status(c.getSource())))
                .then(Commands.literal("phone").executes(c -> MaglevData.phone(c.getSource())))
                .then(Commands.literal("alert")
                        .then(Commands.argument("station", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .executes(c -> Announcer.setAlert(c.getSource(), com.mojang.brigadier.arguments.StringArgumentType.getString(c, "station"))))
                        .executes(c -> Announcer.setAlert(c.getSource(), "off")))
                .then(Commands.literal("return").requires(OP).executes(c -> MaglevStart.returnAll(c.getSource())))
                .then(Commands.literal("halt").requires(OP).executes(c -> MaglevStart.halt(c.getSource(), true)))
                .then(Commands.literal("resume").requires(OP).executes(c -> MaglevStart.halt(c.getSource(), false)))
                .then(Commands.literal("remove").requires(OP)
                        .executes(c -> { c.getSource().sendFailure(Component.literal("This deletes the line's trains and track. Type /maglev remove confirm")); return 0; })
                        .then(Commands.literal("confirm").executes(c -> MaglevStart.remove(c.getSource()))))
                .then(Commands.literal("schedule").requires(OP)
                        .then(Commands.argument("platform", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, BuilderJob.MAX_TRAINS))
                                .then(Commands.literal("reset").executes(c -> {
                                    BuilderJob.resetStops(c.getSource().getServer(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "platform") - 1);
                                    c.getSource().sendSuccess(() -> Component.literal("Stop pattern reset.").withStyle(ChatFormatting.AQUA), true);
                                    return 1;
                                }))
                                .then(Commands.argument("station", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                                        .then(Commands.literal("stop").executes(c -> setStop(c, true)))
                                        .then(Commands.literal("skip").executes(c -> setStop(c, false))))))
                .then(Commands.literal("build").requires(OP)
                        .then(Commands.argument("stations", com.mojang.brigadier.arguments.IntegerArgumentType.integer(2, BuilderJob.MAX_STATIONS))
                                .executes(c -> build(c.getSource(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "stations"))))
                        .executes(c -> build(c.getSource(), 0)))
                .then(Commands.literal("cars").requires(OP)
                        .then(Commands.argument("cars", com.mojang.brigadier.arguments.IntegerArgumentType.integer(BuilderJob.MIN_CARS, BuilderJob.MAX_CARS))
                                .executes(c -> MaglevStart.resize(c.getSource(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "cars")))))
                .then(Commands.literal("rebuild").requires(OP)
                        .then(Commands.literal("confirm").executes(c -> MaglevStart.rebuild(c.getSource())))
                        .executes(c -> { c.getSource().sendFailure(Component.literal("This deletes all tracks and trains and builds the line again. Type /maglev rebuild confirm")); return 0; }))
                .then(Commands.literal("addstation").requires(OP).executes(c -> {
                    if (BuilderJob.addStation(c.getSource().getServer())) return 1;
                    c.getSource().sendFailure(Component.literal("No maglev line yet - use /maglev build first."));
                    return 0;
                }))
                .then(Commands.literal("more").requires(OP).executes(c -> {
                    if (BuilderJob.more(c.getSource().getServer())) return 1;
                    c.getSource().sendFailure(Component.literal("No maglev line yet - use /maglev build first."));
                    return 0;
                }))
                .then(Commands.literal("stop").requires(OP).executes(c -> { BuilderJob.stop(c.getSource().getServer()); return 1; }))
                .then(Commands.literal("check").requires(OP).executes(c -> { NetworkGuardian.requestAll(BuilderJob.of(c.getSource().getServer()), true, "repair"); return LineChecker.start(c.getSource()); }))
                .then(Commands.literal("relink").requires(OP).executes(c -> NetworkGuardian.relinkCommand(c.getSource())))
                .then(Commands.literal("wait").requires(OP)
                        .then(Commands.argument("seconds", com.mojang.brigadier.arguments.IntegerArgumentType.integer(3, 600))
                                .executes(c -> {
                                    int v = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "seconds");
                                    MaglevConfig.STATION_WAIT.set(v);
                                    MaglevConfig.SPEC.save();
                                    BuilderJob.markScheduleDirty(c.getSource().getServer());
                                    c.getSource().sendSuccess(() -> Component.literal("Trains will stop " + v + " s at every station (running trains update automatically).")
                                            .withStyle(ChatFormatting.AQUA), true);
                                    return 1;
                                })))
                .then(Commands.literal("speed").requires(OP)
                        .then(Commands.argument("blocksPerSecond", DoubleArgumentType.doubleArg(10, 1000))
                                .executes(c -> {
                                    double v = DoubleArgumentType.getDouble(c, "blocksPerSecond");
                                    MaglevConfig.TOP_SPEED.set(v);
                                    MaglevConfig.SPEC.save();
                                    boolean ok = CreateSpeed.apply(v, MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
                                    c.getSource().sendSuccess(() -> Component.literal(ok
                                            ? "Train top speed set to " + v + " blocks/s (" + Math.round(v * 3.6) + " km/h)"
                                            : "Create isn't installed - nothing to change").withStyle(ok ? ChatFormatting.AQUA : ChatFormatting.RED), true);
                                    return ok ? 1 : 0;
                                }))));
    }

    private static int rush(CommandContext<CommandSourceStack> c, java.util.function.Consumer<BuilderJob> change, String msg) {
        BuilderJob j = BuilderJob.of(c.getSource().getServer());
        change.accept(j);
        j.fixHours();
        j.setDirty();
        BuilderJob.markScheduleDirty(c.getSource().getServer());
        String when = j.rushOn ? " - " + BuilderJob.hh(j.rushAm) + "-" + BuilderJob.hh(j.rushAm + j.rushLen) + " and " + BuilderJob.hh(j.rushPm) + "-" + BuilderJob.hh(j.rushPm + j.rushLen) : "";
        c.getSource().sendSuccess(() -> Component.literal(msg + when + ".").withStyle(ChatFormatting.AQUA), true);
        return 1;
    }

    private static int setStop(com.mojang.brigadier.context.CommandContext<CommandSourceStack> c, boolean stop) {
        int pl = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "platform");
        int st = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "station");
        String err = BuilderJob.setStop(c.getSource().getServer(), pl - 1, st - 1, stop);
        if (err != null) { c.getSource().sendFailure(Component.literal(err)); return 0; }
        c.getSource().sendSuccess(() -> Component.literal("Platform " + pl + " train will " + (stop ? "stop at" : "skip") + " station " + st + " (running train updates at its next stop).")
                .withStyle(ChatFormatting.AQUA), true);
        return 1;
    }

    private static int run(CommandContext<CommandSourceStack> c, String cmd) {
        c.getSource().getServer().getCommands().performPrefixedCommand(c.getSource(), cmd);
        return 1;
    }

    private static int help(CommandContext<CommandSourceStack> c) {
        c.getSource().sendSystemMessage(Component.literal(
                "Maglev commands:\n"
              + " /maglev build - build a station + trains here, then lay the planned line\n"
              + " /maglev more  - extend the line another 4 km\n"
              + " /maglev stop  - stop the guideway builder\n"
              + " /maglev check - (stand by the track) find and repair gaps along the whole line\n"
              + " /maglev speed <blocks/s> - set train top speed (now " + MaglevConfig.TOP_SPEED.get() + ")")
                .withStyle(ChatFormatting.AQUA));
        return 1;
    }

    /** /maglev build [stations]: build the planned line here (stations 2-15; the line gets longer if it needs to) */
    private static int build(CommandSourceStack src, int stations) {
        BuilderJob j = BuilderJob.of(src.getServer());
        if (stations > 0) { j.planStations = stations; j.fixPlan(); j.fitKm(); j.setDirty(); }
        String err = BuilderJob.planError(src.getServer());
        if (err != null) { src.sendFailure(Component.literal(err)); return 0; }
        int dir = j.planDir >= 0 ? j.planDir : src.getEntity() != null ? Frame.fromDirection(src.getEntity().getDirection()) : 0;
        BuilderJob.start(src, net.minecraft.core.BlockPos.containing(src.getPosition()), dir);
        return 1;
    }
}
