package dev.maglevfix.board;

import dev.maglevfix.MaglevAccess;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

/** Works out what a departure board shows, from the line's stations and live trains. */
public final class BoardData {
    public record Result(String title, List<String> rows) {}

    private BoardData() {}

    public static Result compute(MinecraftServer s, BlockPos pos, boolean big) {
        if (s == null) return new Result("", List.of());
        return MaglevAccess.board(s, pos, big);
    }
}
