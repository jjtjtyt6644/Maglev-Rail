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
    public static final int SECTION = 192;   // the start station section built by place.mcfunction
    public static final int TOTAL = 8192;
    public static final int MORE = 4096;
    private static final int SEG = 32, TERMINAL = 160, AHEAD = 96, Z_SPAN = 12, INTERVAL = 10;

    private String dim = Level.OVERWORLD.location().toString();
    private int x, y, z, left, built;
    private boolean hasLine;

    private static BuilderJob get(MinecraftServer s) {
        return s.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(BuilderJob::new, BuilderJob::load, null), "maglev_builder");
    }

    /** Start a fresh line whose station section begins at the given aligned position. */
    public static void start(CommandSourceStack src, BlockPos origin) {
        BuilderJob j = get(src.getServer());
        j.release(src.getServer());
        j.dim = src.getLevel().dimension().location().toString();
        j.x = origin.getX() + SECTION; j.y = origin.getY(); j.z = origin.getZ();
        j.left = TOTAL; j.built = 0; j.hasLine = true;
        j.setDirty();
        broadcast(src.getServer(), "Station + train built. Laying " + TOTAL + " blocks of guideway east... (you can ride while it builds)", ChatFormatting.WHITE);
    }

    public static boolean more(MinecraftServer s) {
        BuilderJob j = get(s);
        if (!j.hasLine) return false;
        j.left += MORE; j.setDirty();
        broadcast(s, "Extending the line another " + MORE + " blocks...", ChatFormatting.WHITE);
        return true;
    }

    public static void stop(MinecraftServer s) {
        BuilderJob j = get(s);
        j.left = 0; j.release(s); j.setDirty();
        broadcast(s, "Builder stopped. /maglev more continues from here.", ChatFormatting.YELLOW);
    }

    public static void tick(ServerTickEvent.Post e) {
        MinecraftServer s = e.getServer();
        if (s.getTickCount() % INTERVAL != 0) return;
        BuilderJob j = get(s);
        if (j.left > 0) j.step(s);
    }

    private ServerLevel level(MinecraftServer s) {
        return s.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(dim)));
    }

    private void step(MinecraftServer s) {
        ServerLevel lvl = level(s);
        if (lvl == null) { left = 0; return; }
        // keep the next few chunks loading in the background so the sync load below is usually instant
        for (int cx = x >> 4; cx <= (x + AHEAD) >> 4; cx++)
            for (int cz = (z - 1) >> 4; cz <= (z + Z_SPAN) >> 4; cz++)
                lvl.setChunkForced(cx, cz, true);
        // every chunk this piece touches must be fully loaded
        for (int cx = (x - 1) >> 4; cx <= (x + SEG) >> 4; cx++)
            for (int cz = (z - 1) >> 4; cz <= (z + Z_SPAN) >> 4; cz++)
                lvl.getChunk(cx, cz);
        run(s, lvl, left <= TERMINAL ? "function maglevtrain:segment_terminal" : "function maglevtrain:segment");
        // release chunks we've passed
        for (int cx = (x - SEG) >> 4; cx < (x - 1) >> 4; cx++)
            for (int cz = (z - 1) >> 4; cz <= (z + Z_SPAN) >> 4; cz++)
                lvl.setChunkForced(cx, cz, false);
        x += SEG; left -= SEG; built += SEG;
        if (built % 1024 == 0) broadcast(s, built + " blocks of guideway laid", ChatFormatting.GRAY);
        if (left <= 0) {
            left = 0;
            run(s, lvl, "function maglevtrain:finish");
            release(s);
            broadcast(s, "Line finished (" + (built + SECTION) + " blocks)! Name the end station 'Maglev East' and the start one 'Maglev West'.", ChatFormatting.GREEN);
        }
        setDirty();
    }

    private void run(MinecraftServer s, ServerLevel lvl, String cmd) {
        CommandSourceStack at = s.createCommandSourceStack().withLevel(lvl).withPosition(new Vec3(x, y, z))
                .withSuppressedOutput().withPermission(2);
        s.getCommands().performPrefixedCommand(at, cmd);
    }

    /** Un-force every chunk the builder may have forced around the head. */
    private void release(MinecraftServer s) {
        if (!hasLine) return;
        ServerLevel lvl = level(s);
        if (lvl == null) return;
        for (int cx = (x - SEG * 2) >> 4; cx <= (x + AHEAD + SEG) >> 4; cx++)
            for (int cz = (z - 1) >> 4; cz <= (z + Z_SPAN) >> 4; cz++)
                lvl.setChunkForced(cx, cz, false);
    }

    private static void broadcast(MinecraftServer s, String text, ChatFormatting color) {
        s.getPlayerList().broadcastSystemMessage(Component.literal("[Maglev] ").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                .append(Component.literal(text).withStyle(color)), false);
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putString("Dim", dim);
        tag.putInt("X", x); tag.putInt("Y", y); tag.putInt("Z", z);
        tag.putInt("Left", left); tag.putInt("Built", built); tag.putBoolean("HasLine", hasLine);
        return tag;
    }

    private static BuilderJob load(CompoundTag tag, HolderLookup.Provider registries) {
        BuilderJob j = new BuilderJob();
        j.dim = tag.getString("Dim");
        j.x = tag.getInt("X"); j.y = tag.getInt("Y"); j.z = tag.getInt("Z");
        j.left = tag.getInt("Left"); j.built = tag.getInt("Built"); j.hasLine = tag.getBoolean("HasLine");
        return j;
    }
}
