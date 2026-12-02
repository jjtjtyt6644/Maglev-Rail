package dev.maglevfix;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * /maglev check: walks a maglev line (any direction) from where you stand to both ends,
 * a few hundred blocks per tick, and rebuilds any piece where the track is missing.
 */
public final class LineChecker {
    private static final int PER_TICK = 256;      // blocks inspected per tick
    private static final int END_GAP = 48;        // this many missing blocks in a row = end of the line
    private static LineChecker active;

    private final CommandSourceStack src;
    private final ServerLevel level;
    private final Block track;
    private final BuilderJob job;
    private final Route r;
    private final int y, v, startU;   // y relative to the line, v = which track we walk
    private int dir = 1, u, missing, gapStart = Integer.MIN_VALUE, repaired, ahead, behind;

    private LineChecker(CommandSourceStack src, ServerLevel level, Block track, BuilderJob job, BlockPos start) {
        this.src = src; this.level = level; this.track = track; this.job = job; this.r = job.route;
        this.y = start.getY() - r.oy;
        double[] uv = job.uv(start.getX() + 0.5, start.getZ() + 0.5);
        this.v = (int) Math.floor(uv[1]);
        this.startU = (int) Math.floor(uv[0]);
        this.u = startU;
    }

    public static int start(CommandSourceStack src) {
        BuilderJob job = BuilderJob.of(src.getServer());
        if (!job.hasLine()) { src.sendFailure(Component.literal("There is no maglev line to check yet.")); return 0; }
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
        active = new LineChecker(src, level, track, job, found);
        BlockPos f0 = found;
        src.sendSuccess(() -> Component.literal("Checking the maglev line from " + f0.getX() + " " + f0.getY() + " " + f0.getZ() + "...")
                .withStyle(ChatFormatting.AQUA), false);
        return 1;
    }

    public static void tick(ServerTickEvent.Post e) {
        if (active != null && active.step()) active = null;
    }

    /** @return true when done */
    private boolean step() {
        job.sweepU(src.getServer(), level, Math.min(u, u + dir * PER_TICK), Math.max(u, u + dir * PER_TICK));
        for (int i = 0; i < PER_TICK; i++) {
            int c = r.cornerAt(u);
            if (c >= 0) {   // curves are Create bezier track (no blocks in between): jump over the corner
                u = dir > 0 ? r.legs.get(c + 1).shift : r.legs.get(c).end - 1;
                missing = 0; gapStart = Integer.MIN_VALUE;
                continue;
            }
            BlockPos p = r.at(u, y, v);
            level.getChunk(p);   // load/generate if needed
            if (level.getBlockState(p).is(track)) {
                if (gapStart != Integer.MIN_VALUE) {   // a hole between two pieces of track: rebuild it
                    repair(dir > 0 ? gapStart : u + 1, dir > 0 ? u - 1 : gapStart);
                    gapStart = Integer.MIN_VALUE;
                }
                missing = 0;
            } else {
                if (gapStart == Integer.MIN_VALUE) gapStart = u;
                if (++missing >= END_GAP) {            // reached the end of the line in this direction
                    int end = u - dir * END_GAP;
                    if (dir > 0) { ahead = end; dir = -1; u = startU; missing = 0; gapStart = Integer.MIN_VALUE; continue; }
                    behind = end;
                    finish();
                    return true;
                }
            }
            u += dir;
        }
        return false;
    }

    private void repair(int from, int to) {
        // re-run the guideway piece builder at the hole, in the line's own direction
        for (int su = from; su <= to; su += 32) {
            r.chunks(su - 2, su + 34, -2, BuilderJob.DZ * BuilderJob.TRACKS + 4, (cx, cz) -> level.getChunk(cx, cz));
            job.keepLoaded(level, r, su - 2, su + 34, BuilderJob.DZ * BuilderJob.TRACKS + 4, 200, src.getServer());   // so Create links the new track up
            job.place(src.getServer(), level, "segment", su, 0, 0);
        }
        repaired++;
    }

    private void finish() {
        int len = ahead - behind + 1;
        String msg = repaired == 0
                ? "Line OK: " + len + " blocks of unbroken track, loose items cleared."
                : "Fixed " + repaired + " broken piece" + (repaired == 1 ? "" : "s") + ". Line is now " + len + " blocks of track.";
        src.sendSuccess(() -> Component.literal(msg).withStyle(repaired == 0 ? ChatFormatting.GREEN : ChatFormatting.GOLD), false);
    }
}
