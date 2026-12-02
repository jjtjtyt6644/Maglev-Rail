package dev.maglevfix;

import dev.maglevfix.board.BoardData;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

/** Bridge for other packages (the departure boards) into the line's data. */
public final class MaglevAccess {
    private MaglevAccess() {}

    public static BoardData.Result board(MinecraftServer s, BlockPos pos, boolean big) {
        BuilderJob j = BuilderJob.of(s);
        List<BuilderJob.Station> m0 = j.mains(0);
        int idx = -1;
        double bu = j.frame().u(pos.getX() + 0.5, pos.getZ() + 0.5), bv = j.frame().v(pos.getX() + 0.5, pos.getZ() + 0.5);
        for (int i = 0; i < m0.size(); i++)
            if (idx < 0 || Math.abs(j.su(m0.get(i)) - bu) < Math.abs(j.su(m0.get(idx)) - bu)) idx = i;
        if (idx < 0 || Math.abs(j.su(m0.get(idx)) - bu) > 300) return new BoardData.Result("", List.of());
        BuilderJob.Station near = m0.get(idx);
        List<Integer> tracks = new ArrayList<>();
        if (big) for (int k = 0; k < BuilderJob.TRACKS; k++) tracks.add(k);
        else {   // a platform board shows its own platform: the track whose station row is closest
            int best = 0;
            for (int k = 0; k < BuilderJob.TRACKS; k++)
                if (j.mains(k).size() > idx && Math.abs(j.sv(j.mains(k).get(idx)) - bv) < Math.abs(j.sv(j.mains(best).get(idx)) - bv)) best = k;
            tracks.add(best);
        }
        List<double[]> order = new ArrayList<>();   // [eta, row index]
        List<String> rows = new ArrayList<>();
        for (int k : tracks) {
            List<BuilderJob.Station> mk = j.mains(k);
            if (mk.size() <= idx) continue;
            String kind = BuilderJob.KIND[Math.min(k, BuilderJob.KIND.length - 1)];
            boolean stops = MaglevMenu.scheduleOrder(j, k).contains(mk.get(idx).createName());
            double eta = 1e9;
            String row;
            if (!stops) row = kind + "\t(does not stop here)\t" + (k + 1) + "\t-";
            else {
                Announcer.Next n = null;
                try { n = Announcer.nextTrain(s, k, near.name); } catch (Throwable ignored) { }
                if (n == null) row = kind + "\t-\t" + (k + 1) + "\tno service";
                else {
                    int towardsU = j.su(near);
                    for (BuilderJob.Station st : mk) if (st.name.equals(n.towards())) towardsU = j.su(st);
                    String dest = towardsU >= j.su(near) ? mk.get(mk.size() - 1).name : mk.get(0).name;
                    if (dest.equals(near.name)) dest = n.towards();
                    String due;
                    if (n.present()) { due = n.departIn() >= 0 ? "boarding " + n.departIn() + "s" : "boarding"; eta = 0; }
                    else { eta = n.eta(); int sec = (int) Math.round(eta); due = sec < 20 ? "arriving" : sec / 60 + ":" + String.format("%02d", sec % 60); }
                    row = kind + "\t" + dest + "\t" + (k + 1) + "\t" + due;
                }
            }
            order.add(new double[]{eta, rows.size()});
            rows.add(row);
        }
        order.sort((a, b) -> Double.compare(a[0], b[0]));
        List<String> sorted = new ArrayList<>();
        for (double[] o : order) sorted.add(rows.get((int) o[1]));
        return new BoardData.Result(near.name, sorted);
    }
}
