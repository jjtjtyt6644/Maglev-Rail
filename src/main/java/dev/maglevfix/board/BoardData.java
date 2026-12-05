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
        Result r = MaglevAccess.board(s, pos, big);
        // night break: every board says so straight away (the last trains heading home aren't departures any more)
        if (MaglevAccess.nightClosed(s))
            return new Result(r.title(), List.of("!NIGHT BREAK	Trains resume at " + MaglevAccess.openTime(s)));
        return r;
    }
}
