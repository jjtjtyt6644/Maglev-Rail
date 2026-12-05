package dev.maglevfix;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

/** The clickable chat menu shown by /maglev. */
public final class MaglevMenu {
    private MaglevMenu() {}

    static MutableComponent button(String label, String command, String hover) {
        return Component.literal(label).withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    private static MutableComponent suggest(String label, String command, String hover) {
        return Component.literal(label).withStyle(Style.EMPTY.withColor(ChatFormatting.YELLOW)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    private static MutableComponent gray(String s) { return Component.literal(s).withStyle(ChatFormatting.GRAY); }

    public static int show(CommandSourceStack src) {
        BuilderJob j = BuilderJob.of(src.getServer());
        MutableComponent m = Component.literal("\n===== MAGLEV RAIL =====\n").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD);

        m.append(gray("Line: "));
        if (!j.hasLine()) m.append(Component.literal("none yet").withStyle(ChatFormatting.WHITE));
        else if (j.left() > 0) m.append(Component.literal("building... " + j.built() + " laid, " + j.left() + " to go").withStyle(ChatFormatting.YELLOW));
        else m.append(Component.literal((j.built() + BuilderJob.SECTION) + " blocks, finished").withStyle(ChatFormatting.GREEN));
        m.append("\n");

        m.append(button("[Build here]", "/maglev build", "Build a station + maglev trains where you stand, then lay the planned line"))
         .append(" ").append(button("[Extend +4 km]", "/maglev more", "Keep building the line further east"))
         .append(" ").append(button("[Pause]", "/maglev stop", "Pause the builder (Extend resumes)"))
         .append(" ").append(button("[Repair]", "/maglev check", "Stand by the track: finds and fixes gaps in the whole line"))
         .append("\n");

        m.append(gray("Speed (now " + Math.round(MaglevConfig.TOP_SPEED.get()) + " b/s = " + Math.round(MaglevConfig.TOP_SPEED.get() * 3.6) + " km/h): "));
        for (int v : new int[]{60, 100, 150, 200})
            m.append(button("[" + v + "]", "/maglev speed " + v, v + " blocks/s = " + Math.round(v * 3.6) + " km/h")).append(" ");
        m.append(suggest("[custom]", "/maglev speed ", "Type your own speed")).append("\n");

        m.append(gray("Stop time at stations (now " + MaglevConfig.STATION_WAIT.get() + " s): "));
        for (int v : new int[]{10, 20, 30, 60})
            m.append(button("[" + v + "s]", "/maglev wait " + v, "Autopilot waits " + v + " seconds at every station (get a new Autopilot after changing)")).append(" ");
        m.append(suggest("[custom]", "/maglev wait ", "Type your own stop time in seconds")).append("\n");

        m.append(button("[Start train]", "/maglev start", "Assemble the train at Maglev West and switch on the autopilot - no clicking needed"))
         .append(" ").append(button("[Get Autopilot]", "/maglev autopilot", "A schedule that stops at every station, there and back. Right-click the Blaze Burner (conductor) behind the front controls with it."))
         .append(gray("  (sit in a seat when it goes fast!)\n"));

        if (!j.stations.isEmpty()) {
            m.append(gray("Stations:\n"));
            for (BuilderJob.Station st : j.stations) {
                if (st.twin) continue;
                m.append(Component.literal("  - " + st.name + " ").withStyle(st.named ? ChatFormatting.WHITE : ChatFormatting.DARK_GRAY))
                 .append(button("[TP]", "/tp @s " + st.x + " " + (st.y + 1) + " " + st.z, "Teleport to the platform"))
                 .append(st.named ? Component.empty() : gray(" (naming...)"))
                 .append("\n");
            }
        }
        src.sendSystemMessage(m);
        return 1;
    }

    /** Gives a schedule visiting every station west -> east -> west. */
    public static int autopilot(CommandSourceStack src) {
        BuilderJob j = BuilderJob.of(src.getServer());
        java.util.List<BuilderJob.Station> mains = j.mains(0);
        if (mains.size() < 2) {
            src.sendFailure(Component.literal("Need at least 2 stations - build the line first (it adds stations as it goes)."));
            return 0;
        }
        String sb = scheduleSnbt(j);
        src.getServer().getCommands().performPrefixedCommand(src,
                "give @s create:schedule[create:train_schedule=" + sb + ",minecraft:custom_name='\"Maglev Autopilot\"'] 1");
        src.sendSuccess(() -> Component.literal("Autopilot: " + mains.size() + " stations, " + MaglevConfig.STATION_WAIT.get() + " s stop at each, back and forth forever. Right-click the Blaze Burner (conductor) behind the front controls with it, then sit down.")
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    /** Schedule SNBT: every station west -> east -> back, waiting the configured time at each. */
    static String scheduleSnbt(BuilderJob j) { return scheduleSnbt(j, 0); }

    static String scheduleSnbt(BuilderJob j, int track) { return scheduleSnbt(j, track, null); }

    /** known: the station names on the train's own track network (null = don't check) - see scheduleOrder */
    static String scheduleSnbt(BuilderJob j, int track, java.util.Set<String> known) {
        java.util.List<String> order = scheduleOrder(j, track, known);
        StringBuilder sb = new StringBuilder("{Entries:[");
        for (int i = 0; i < order.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append("{Instruction:{Id:\"create:destination\",Data:{Text:\"").append(order.get(i).replace("\"", ""))
              .append("\"}},Conditions:[[{Id:\"create:delay\",Data:{Value:" + MaglevConfig.STATION_WAIT.get() + ",TimeUnit:1}}]]}");
        }
        sb.append("],Cyclic:1b}");
        return sb.toString();
    }

    static java.util.List<String> scheduleOrder(BuilderJob j) { return scheduleOrder(j, 0); }

    /** Stop order for a platform's train: west -> east -> back, starting with the stop AFTER Maglev West.
     *  The express (platform 2) only stops at the ends and every other station in between. */
    static java.util.List<String> scheduleOrder(BuilderJob j, int track) { return scheduleOrder(j, track, null); }

    /**
     * known = the station names on the train's own track network (null = the full plan). Stops Create doesn't have
     * there (not built or named yet, or cut off from this track) are left out, so the train never asks for a station
     * it can't find ("No station on graph matches") - it gets them as soon as they exist (the schedule is refreshed).
     */
    static java.util.List<String> scheduleOrder(BuilderJob j, int track, java.util.Set<String> known) {
        java.util.List<BuilderJob.Station> all = j.mains(track);
        java.util.List<BuilderJob.Station> mains = new java.util.ArrayList<>();
        for (int i = 0; i < all.size(); i++)
            if (j.stopsAt(track, i) && (known == null || known.contains(all.get(i).createName()))) mains.add(all.get(i));
        if (known != null && mains.size() < 2) return scheduleOrder(j, track, null);   // nothing to run between yet: the plan as it is
        java.util.List<String> order = new java.util.ArrayList<>();
        for (BuilderJob.Station st : mains) order.add(st.createName());
        for (int i = mains.size() - 2; i >= 1; i--) order.add(mains.get(i).createName());
        if (order.size() > 1) order.add(order.remove(0));
        // platform 3 runs the other way round: it heads straight for the far end first, then works back
        if (track == 2 && order.size() > 2) {
            String far = mains.get(mains.size() - 1).createName();
            int at = order.indexOf(far);
            if (at > 0) for (int i = 0; i < at; i++) order.add(order.remove(0));
        }
        return order;
    }
}
