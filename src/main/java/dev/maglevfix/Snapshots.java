package dev.maglevfix;

import com.mojang.logging.LogUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

/**
 * The ground the line was built on: before the builder first touches a chunk, its blocks from 32 below the line to
 * 13 above are saved (world/data/maglevrail_terrain/x_z.dat). Remove line puts them back afterwards - only inside the
 * line's own footprint and only where the block is now air or a line block, so builds next to the line are never touched.
 */
final class Snapshots {
    private static final Logger LOG = LogUtils.getLogger();
    static final int DOWN = 32, UP = 13;

    private Snapshots() {}

    private static Path dir(ServerLevel lvl) {
        return lvl.getServer().getWorldPath(LevelResource.ROOT).resolve("data").resolve("maglevrail_terrain");
    }
    private static Path file(ServerLevel lvl, int cx, int cz) { return dir(lvl).resolve(cx + "_" + cz + ".dat"); }

    /** save a chunk's ground (once, before the line changes it). Call only when the chunk is loaded. */
    static void capture(ServerLevel lvl, BuilderJob j, int cx, int cz) {
        if (!j.snapshotsOn() || lvl == null) return;
        long key = ChunkPos.asLong(cx, cz);
        if (j.snapped.contains(key)) return;
        LevelChunk ch = lvl.getChunkSource().getChunkNow(cx, cz);
        if (ch == null) return;
        int y0 = j.lineY() - DOWN, h = DOWN + UP + 1;
        java.util.Map<BlockState, Integer> pal = new java.util.LinkedHashMap<>();
        int[] data = new int[256 * h];
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int i = 0;
        for (int y = 0; y < h; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) {
                    BlockState st = ch.getBlockState(p.set((cx << 4) + x, y0 + y, (cz << 4) + z));
                    data[i++] = pal.computeIfAbsent(st, k -> pal.size());
                }
        CompoundTag tag = new CompoundTag();
        tag.putInt("Y0", y0); tag.putInt("H", h);
        ListTag pl = new ListTag();
        for (BlockState st : pal.keySet()) pl.add(NbtUtils.writeBlockState(st));
        tag.put("Palette", pl);
        tag.putIntArray("Data", data);
        Path f = file(lvl, cx, cz);
        j.snapped.add(key);
        j.setDirty();
        net.minecraft.Util.ioPool().execute(() -> {
            try { Files.createDirectories(f.getParent()); NbtIo.writeCompressed(tag, f); }
            catch (Exception e) { LOG.warn("[Maglev] couldn't save the ground under the line ({}): {}", f.getFileName(), e.toString()); }
        });
    }

    /** a block the line put there (so it may be replaced by the original ground) */
    static boolean lineBlock(BlockState s) {
        if (s.isAir()) return true;
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(s.getBlock());
        if (!id.getNamespace().equals("minecraft")) return id.getNamespace().equals("create") || id.getNamespace().equals("alexscaves") || id.getNamespace().equals("maglevfix");
        String n = id.getPath();
        return n.contains("concrete") || n.contains("quartz") || n.contains("glass") || n.contains("sea_lantern") || n.contains("redstone_lamp")
                || n.endsWith("_sign") || n.contains("iron_bars") || n.equals("birch_door") || n.contains("light");
    }

    /** put one chunk's ground back. false = its chunk isn't loaded yet (try again). */
    static boolean restore(ServerLevel lvl, BuilderJob j, long key) {
        int cx = ChunkPos.getX(key), cz = ChunkPos.getZ(key);
        BuilderJob.force(lvl, cx, cz, true);
        LevelChunk ch = lvl.getChunkSource().getChunkNow(cx, cz);
        if (ch == null) return false;
        Path f = file(lvl, cx, cz);
        if (!Files.exists(f)) return true;
        try {
            CompoundTag tag = NbtIo.readCompressed(f, NbtAccounter.unlimitedHeap());
            int y0 = tag.getInt("Y0"), h = tag.getInt("H");
            ListTag pl = tag.getList("Palette", Tag.TAG_COMPOUND);
            BlockState[] pal = new BlockState[pl.size()];
            var blocks = lvl.holderLookup(Registries.BLOCK);
            for (int k = 0; k < pal.length; k++) pal[k] = NbtUtils.readBlockState(blocks, pl.getCompound(k));
            int[] data = tag.getIntArray("Data");
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            boolean[] inside = new boolean[256];
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) inside[z * 16 + x] = j.inFootprint((cx << 4) + x, (cz << 4) + z);
            int changed = 0;
            for (int y = 0; y < h; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++) {
                        if (!inside[z * 16 + x]) continue;
                        int idx = data[(y * 16 + z) * 16 + x];
                        if (idx < 0 || idx >= pal.length) continue;
                        BlockState orig = pal[idx];
                        p.set((cx << 4) + x, y0 + y, (cz << 4) + z);
                        BlockState now = ch.getBlockState(p);
                        if (now == orig || !lineBlock(now)) continue;   // unchanged, or someone built here since
                        if (orig.is(Blocks.AIR) && now.isAir()) continue;
                        lvl.setBlock(p, orig, 2 | 16);
                        changed++;
                    }
            Files.deleteIfExists(f);
            if (changed > 0) LOG.debug("[Maglev] put back {} blocks of ground in chunk {} {}", changed, cx, cz);
        } catch (Exception e) {
            LOG.warn("[Maglev] couldn't put the ground back ({}): {}", f.getFileName(), e.toString());
        }
        return true;
    }

    /** forget all saved ground (after it was put back, or when a line is dropped) */
    static void deleteAll(ServerLevel lvl) {
        try (var st = Files.list(dir(lvl))) { st.forEach(f -> { try { Files.deleteIfExists(f); } catch (Exception ignored) {} }); }
        catch (Exception ignored) {}
    }
}
