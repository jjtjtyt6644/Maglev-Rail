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
        // night break: once nothing is due any more, say the service is closed instead of an empty board
        if (MaglevAccess.nightClosed(s) && r.rows().stream().noneMatch(BoardData::due))
            return new Result(r.title(), List.of("!SERVICE CLOSED	Trains resume at " + MaglevAccess.openTime(s)));
        return r;
    }

    private static boolean due(String row) {
        String[] c = row.split("	", -1);
        return c.length >= 4 && !c[3].equals("-") && !c[3].equals("no service");
    }
}
