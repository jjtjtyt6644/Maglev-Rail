package dev.maglevfix;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

public final class MaglevCommands {
    private MaglevCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("maglev")
                .requires(s -> s.hasPermission(2))
                .executes(c -> MaglevData.open(c.getSource()))
                .then(Commands.literal("menu").executes(c -> MaglevData.open(c.getSource())))
                .then(Commands.literal("chat").executes(c -> MaglevMenu.show(c.getSource())))
                .then(Commands.literal("rename")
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
                .then(Commands.literal("colour")
                        .then(Commands.argument("scheme", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(MaglevConfig.SCHEMES, b))
                                .executes(c -> {
                                    String v = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "scheme").toLowerCase();
                                    if (!MaglevConfig.SCHEMES.contains(v)) { c.getSource().sendFailure(Component.literal("Colours: " + String.join(", ", MaglevConfig.SCHEMES))); return 0; }
                                    MaglevConfig.COLOUR.set(v); MaglevConfig.SPEC.save();
                                    c.getSource().sendSuccess(() -> Component.literal("New trains will be " + v + ".").withStyle(ChatFormatting.AQUA), true);
                                    return 1;
                                })))
                .then(Commands.literal("toggle")
                        .then(Commands.argument("option", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((c, b) -> net.minecraft.commands.SharedSuggestionProvider.suggest(java.util.List.of("sounds", "autoseat", "screens"), b))
                                .executes(c -> {
                                    String o = com.mojang.brigadier.arguments.StringArgumentType.getString(c, "option").toLowerCase();
                                    var val = switch (o) { case "sounds" -> MaglevConfig.SOUNDS; case "autoseat" -> MaglevConfig.AUTOSEAT; case "screens" -> MaglevConfig.SCREENS; default -> null; };
                                    if (val == null) { c.getSource().sendFailure(Component.literal("Options: sounds, autoseat, screens")); return 0; }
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
                .then(Commands.literal("manualspeed")
                        .then(Commands.argument("blocksPerSecond", DoubleArgumentType.doubleArg(5, 1000)).executes(c -> {
                            MaglevConfig.MANUAL_SPEED.set(DoubleArgumentType.getDouble(c, "blocksPerSecond")); MaglevConfig.SPEC.save();
                            CreateSpeed.apply(MaglevConfig.TOP_SPEED.get(), MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
                            c.getSource().sendSuccess(() -> Component.literal("Manual driving speed set.").withStyle(ChatFormatting.AQUA), true);
                            return 1;
                        })))
                .then(Commands.literal("accel")
                        .then(Commands.argument("blocksPerSecond2", DoubleArgumentType.doubleArg(1, 200)).executes(c -> {
                            MaglevConfig.ACCELERATION.set(DoubleArgumentType.getDouble(c, "blocksPerSecond2")); MaglevConfig.SPEC.save();
                            CreateSpeed.apply(MaglevConfig.TOP_SPEED.get(), MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
                            c.getSource().sendSuccess(() -> Component.literal("Acceleration set.").withStyle(ChatFormatting.AQUA), true);
                            return 1;
                        })))
                .then(Commands.literal("boost")
                        .then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                            boolean on = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                            MaglevConfig.BOOST.set(on); MaglevConfig.SPEC.save();
                            if (on) CreateSpeed.apply(MaglevConfig.TOP_SPEED.get(), MaglevConfig.ACCELERATION.get(), MaglevConfig.MANUAL_SPEED.get());
                            c.getSource().sendSuccess(() -> Component.literal(on ? "Speed boost ON." : "Speed boost OFF (takes effect after a restart).").withStyle(ChatFormatting.AQUA), true);
                            return 1;
                        })))
                .then(Commands.literal("autopilot").executes(c -> MaglevMenu.autopilot(c.getSource())))
                .then(Commands.literal("start").executes(c -> MaglevStart.run(c.getSource())))
                .then(Planner.command())
                .then(Commands.literal("status").executes(c -> MaglevStart.status(c.getSource())))
                .then(Commands.literal("build").executes(c -> {
                    String err = BuilderJob.planError(c.getSource().getServer());
                    if (err != null) { c.getSource().sendFailure(Component.literal(err)); return 0; }
                    BuilderJob.start(c.getSource(), net.minecraft.core.BlockPos.containing(c.getSource().getPosition()));
                    return 1;
                }))
                .then(Commands.literal("more").executes(c -> {
                    if (BuilderJob.more(c.getSource().getServer())) return 1;
                    c.getSource().sendFailure(Component.literal("No maglev line yet - use /maglev build first."));
                    return 0;
                }))
                .then(Commands.literal("stop").executes(c -> { BuilderJob.stop(c.getSource().getServer()); return 1; }))
                .then(Commands.literal("check").executes(c -> LineChecker.start(c.getSource())))
                .then(Commands.literal("wait")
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
                .then(Commands.literal("speed")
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

    private static int run(CommandContext<CommandSourceStack> c, String cmd) {
        c.getSource().getServer().getCommands().performPrefixedCommand(c.getSource(), cmd);
        return 1;
    }

    private static int help(CommandContext<CommandSourceStack> c) {
        c.getSource().sendSystemMessage(Component.literal(
                "Maglev commands:\n"
              + " /maglev build - build a station + 4-car maglev here, then lay 8 km of guideway east\n"
              + " /maglev more  - extend the line another 4 km\n"
              + " /maglev stop  - stop the guideway builder\n"
              + " /maglev check - (stand by the track) find and repair gaps along the whole line\n"
              + " /maglev speed <blocks/s> - set train top speed (now " + MaglevConfig.TOP_SPEED.get() + ")")
                .withStyle(ChatFormatting.AQUA));
        return 1;
    }
}
