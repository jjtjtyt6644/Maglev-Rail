package dev.maglevfix;

import com.mojang.logging.LogUtils;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Runs the builder's pieces (written facing EAST with relative ~ coordinates) in any direction:
 * every coordinate goes through a Frame and every block state is rotated by Minecraft itself
 * (stairs, signs, doors, track shape, rails, bogeys, station bindings...).
 */
public final class Placer {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Map<String, List<String>> FILES = new HashMap<>();
    private static final Map<String, String> STATES = new HashMap<>();   // "rot|state" -> rotated state text
    private static final Pattern TARGET = Pattern.compile("TargetTrack:\\[I;(-?\\d+),(-?\\d+),(-?\\d+)\\]");
    private static final Pattern GLUE_TO = Pattern.compile("To:\\[([\\d.]+)d,([\\d.]+)d,([\\d.]+)d\\]");
    private static final Pattern BOX = Pattern.compile("dx=(-?\\d+),dy=(-?\\d+),dz=(-?\\d+)");

    private Placer() {}

    /** run a builder function (maglevtrain:<name>) with its origin at local (u, y, v) of the frame */
    public static void run(MinecraftServer s, ServerLevel lvl, Frame f, String name, int u, int y, int v) {
        runLines(s, lvl, f, lines(s, name), u, y, v);
    }

    public static void runLines(MinecraftServer s, ServerLevel lvl, Frame f, List<String> lines, int u, int y, int v) {
        CommandSourceStack src = s.createCommandSourceStack().withLevel(lvl).withPosition(Vec3.atLowerCornerOf(f.at(0, 0, 0)))
                .withSuppressedOutput().withPermission(2);
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            String cmd;
            try { cmd = transform(lvl, f, t, u, y, v); } catch (Exception e) { LOG.warn("[Maglev] skipped '{}': {}", t, e.toString()); continue; }
            if (cmd != null) s.getCommands().performPrefixedCommand(src, cmd);
        }
    }

    static List<String> lines(MinecraftServer s, String name) {
        return FILES.computeIfAbsent(name, n -> {
            List<String> out = new ArrayList<>();
            var res = s.getResourceManager().getResource(ResourceLocation.fromNamespaceAndPath("maglevtrain", "function/" + n + ".mcfunction"));
            if (res.isEmpty()) { LOG.warn("[Maglev] missing builder piece {}", n); return out; }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(res.get().open(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) out.add(l);
            } catch (Exception e) { LOG.warn("[Maglev] couldn't read {}: {}", n, e.toString()); }
            return out;
        });
    }

    private static double rel(String tok) { return tok.length() <= 1 ? 0 : Double.parseDouble(tok.substring(1)); }

    private static String block(BlockPos p) { return p.getX() + " " + p.getY() + " " + p.getZ(); }

    /** rotate a block state (+ keep its {nbt}); TargetTrack offsets are rotated as vectors */
    private static String state(ServerLevel lvl, Frame f, String text) throws Exception {
        if (f.dir() == 0) return text;
        String key = f.dir() + "|" + text;
        String cached = STATES.get(key);
        if (cached != null) return cached;
        int brace = text.indexOf('{');
        String st = brace >= 0 ? text.substring(0, brace) : text, nbt = brace >= 0 ? text.substring(brace) : "";
        BlockState bs = BlockStateParser.parseForBlock(lvl.holderLookup(Registries.BLOCK), st, false).blockState().rotate(f.rotation());
        Matcher m = TARGET.matcher(nbt);
        if (m.find()) {
            int[] w = f.vec(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(3)));
            nbt = m.replaceFirst("TargetTrack:[I;" + w[0] + "," + m.group(2) + "," + w[1] + "]");
        }
        // a station's scan direction is +/- along the track's axis: for west/north lines "behind" flips sign
        if (f.dir() >= 2) nbt = nbt.replace("TargetDirection:0b", "TargetDirection:#").replace("TargetDirection:1b", "TargetDirection:0b").replace("TargetDirection:#", "TargetDirection:1b");
        String out = BlockStateParser.serialize(bs) + nbt;
        STATES.put(key, out);
        return out;
    }

    private static String transform(ServerLevel lvl, Frame f, String t, int u0, int y0, int v0) throws Exception {
        String[] p = t.split(" ");
        switch (p[0]) {
            case "fill" -> {
                BlockPos a = f.at(u0 + (int) rel(p[1]), y0 + (int) rel(p[2]), v0 + (int) rel(p[3]));
                BlockPos b = f.at(u0 + (int) rel(p[4]), y0 + (int) rel(p[5]), v0 + (int) rel(p[6]));
                StringBuilder sb = new StringBuilder("fill ").append(block(a)).append(' ').append(block(b)).append(' ').append(state(lvl, f, p[7]));
                for (int i = 8; i < p.length; i++) {   // keep / replace <filter>  (plain filters are direction-free)
                    sb.append(' ').append(i == 9 && p[i].contains("[") ? state(lvl, f, p[i]) : p[i]);
                }
                return sb.toString();
            }
            case "setblock" -> {
                BlockPos a = f.at(u0 + (int) rel(p[1]), y0 + (int) rel(p[2]), v0 + (int) rel(p[3]));
                String rest = t.substring(t.indexOf(p[4], t.indexOf(p[3]) + p[3].length()));
                return "setblock " + block(a) + " " + state(lvl, f, rest);
            }
            case "summon" -> {   // super glue: centre point + box size (size swaps for north/south)
                Vec3 c = f.point(u0 + rel(p[2]), y0 + rel(p[3]), v0 + rel(p[4]));
                String nbt = t.substring(t.indexOf('{'));
                Matcher m = GLUE_TO.matcher(nbt);
                if (m.find()) {
                    double L = Double.parseDouble(m.group(1)), H = Double.parseDouble(m.group(2)), W = Double.parseDouble(m.group(3));
                    double dx = Math.abs(L * f.fx() + W * f.rx()), dz = Math.abs(L * f.fz() + W * f.rz());
                    nbt = m.replaceFirst("To:[" + dx + "d," + H + "d," + dz + "d]");
                }
                return "summon " + p[1] + " " + c.x + " " + c.y + " " + c.z + " " + nbt;
            }
            case "execute" -> {   // execute positioned ~a ~b ~c run kill @e[...,dx=,dy=,dz=]
                if (p.length < 7 || !p[1].equals("positioned")) return null;
                Vec3 c = f.point(u0 + rel(p[2]), y0 + rel(p[3]), v0 + rel(p[4]));
                String rest = t.substring(t.indexOf(" run ") + 5);
                Matcher m = BOX.matcher(rest);
                if (m.find()) {
                    int[] w = f.vec(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(3)));
                    rest = m.replaceFirst("dx=" + w[0] + ",dy=" + m.group(2) + ",dz=" + w[1]);
                }
                return "execute positioned " + c.x + " " + c.y + " " + c.z + " run " + rest;
            }
            default -> { return null; }   // anything else isn't part of building
        }
    }
}
