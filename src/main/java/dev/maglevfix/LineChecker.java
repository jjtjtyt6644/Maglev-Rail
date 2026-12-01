package dev.maglevfix;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * /maglev check: walks a maglev line (east-west Create track) from where you stand to both ends,
 * a few hundred blocks per tick, and rebuilds any piece where the track is missing.
 */
public final class LineChecker {
    private static final int PER_TICK = 256;      // blocks inspected per tick
    private static final int END_GAP = 48;        // this many missing blocks in a row = end of the line
    private static LineChecker active;

    private final CommandSourceStack src;
    private final ServerLevel level;
    private final Block track;
    private final int y, z, startX;
    private int dir = 1, x, missing, gapStart = Integer.MIN_VALUE, repaired, east, west;

    private LineChecker(CommandSourceStack src, ServerLevel level, Block track, BlockPos start) {
        this.src = src; this.level = level; this.track = track;
        this.y = start.getY(); this.z = start.getZ(); this.startX = start.getX(); this.x = startX;
    }

    public static int start(CommandSourceStack src) {
        Block track = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("create", "track"));
        ServerLevel level = src.getLevel();
        BlockPos at = BlockPos.containing(src.getPosition());
        BlockPos found = null;
        for (int r = 0; r <= 12 && found == null; r++)
            for (BlockPos p : BlockPos.betweenClosed(at.offset(-r, -6, -r), at.offset(r, 3, r)))
                if (level.getBlockState(p).is(track)) { found = p.immutable(); break; }
        if (found == null) {
            src.sendFailure(Component.literal("Stand next to the maglev track (within 12 blocks) and try again."));
            return 0;
        }
        if (active != null) { src.sendFailure(Component.literal("Already checking a line - wait for it to finish.")); return 0; }
        active = new LineChecker(src, level, track, found);
        src.sendSuccess(() -> Component.literal("Checking the maglev line from " + active.x + " " + active.y + " " + active.z + "...")
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    public static void tick(ServerTickEvent.Post e) {
        if (active != null && active.step()) active = null;
    }

    /** @return true when done */
    private boolean step() {
        BuilderJob.sweep(src.getServer(), level, Math.min(x, x + dir * PER_TICK), Math.max(x, x + dir * PER_TICK), y, z - 6);
        for (int i = 0; i < PER_TICK; i++) {
            BlockPos p = new BlockPos(x, y, z);
            level.getChunk(p);   // load/generate if needed
            if (level.getBlockState(p).is(track)) {
                if (gapStart != Integer.MIN_VALUE) {   // a hole between two pieces of track: rebuild it
                    repair(dir > 0 ? gapStart : x + 1, dir > 0 ? x - 1 : gapStart);
                    gapStart = Integer.MIN_VALUE;
                }
                missing = 0;
            } else {
                if (gapStart == Integer.MIN_VALUE) gapStart = x;
                if (++missing >= END_GAP) {            // reached the end of the line in this direction
                    int end = x - dir * END_GAP;
                    if (dir > 0) { east = end; dir = -1; x = startX; missing = 0; gapStart = Integer.MIN_VALUE; continue; }
                    west = end;
                    finish();
                    return true;
                }
            }
            x += dir;
        }
        return false;
    }

    private void repair(int from, int to) {
        // re-run the guideway piece builder at the hole; it is relative to the line (track sits at z+6)
        for (int sx = from; sx <= to; sx += 32) {
            for (int cx = sx - 2; cx <= sx + 34; cx += 16) level.getChunk(new BlockPos(cx, y, z));
            CommandSourceStack at = src.getServer().createCommandSourceStack().withLevel(level)
                    .withPosition(new Vec3(sx, y, z - 6)).withSuppressedOutput().withPermission(2);
            src.getServer().getCommands().performPrefixedCommand(at, "function maglevtrain:segment");
        }
        repaired++;
    }

    private void finish() {
        int len = east - west + 1;
        String msg = repaired == 0
                ? "Line OK: " + len + " blocks of unbroken track (x " + west + " to " + east + "), loose items cleared."
                : "Fixed " + repaired + " broken piece" + (repaired == 1 ? "" : "s") + ". Line is now " + len + " blocks (x " + west + " to " + east + ").";
        src.sendSuccess(() -> Component.literal(msg).withStyle(repaired == 0 ? ChatFormatting.GREEN : ChatFormatting.GOLD), false);
        src.sendSuccess(() -> Component.literal("Autopilot needs both stations named exactly 'Maglev West' and 'Maglev East' (capital M and W/E).")
                .withStyle(ChatFormatting.GRAY), false);
    }
}
