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
        double[] buv = j.uv(pos.getX() + 0.5, pos.getZ() + 0.5);
        double bu = buv[0], bv = buv[1];
        for (int i = 0; i < m0.size(); i++)
            if (idx < 0 || Math.abs(j.su(m0.get(i)) - bu) < Math.abs(j.su(m0.get(idx)) - bu)) idx = i;
        if (idx < 0 || Math.abs(j.su(m0.get(idx)) - bu) > 300) return new BoardData.Result("", List.of());
        BuilderJob.Station near = m0.get(idx);
        List<Integer> tracks = new ArrayList<>();
        if (big) { for (int k = 0; k < j.trackCount(); k++) if (j.stationOn(k, near.name) != null) tracks.add(k); }
        else {   // a platform board shows its own platform: the platform whose station is nearest
            int best = -1;
            double bd = Double.MAX_VALUE;
            for (int k = 0; k < j.trackCount(); k++) {
                BuilderJob.Station st = j.stationOn(k, near.name);
                if (st == null) continue;
                double[] kuv = j.routeFor(k).uvAny(pos.getX() + 0.5, pos.getZ() + 0.5);
                double d = Math.abs(kuv[1] - j.sv(st));
                if (d < bd) { bd = d; best = k; }
            }
            if (best >= 0) tracks.add(best);
        }
        List<double[]> order = new ArrayList<>();   // [eta, row index]
        List<String> rows = new ArrayList<>();
        for (int k : tracks) {
            List<BuilderJob.Station> mk = j.mains(k);
            BuilderJob.Station here = j.stationOn(k, near.name);
            if (here == null) continue;
            String kind = BuilderJob.KIND[Math.min(k, BuilderJob.KIND.length - 1)];
            boolean stops = MaglevMenu.scheduleOrder(j, k).contains(here.createName());
            double eta = 1e9;
            String row;
            if (!stops) row = kind + "\t(does not stop here)\t" + (k + 1) + "\t-";
            else {
                Announcer.Next n = null;
                try { n = Announcer.nextTrain(s, k, near.name); } catch (Throwable ignored) { }
                if (n == null) row = kind + "\t-\t" + (k + 1) + "\tno service";
                else {
                    int towardsU = j.su(here);
                    for (BuilderJob.Station st : mk) if (st.name.equals(n.towards())) towardsU = j.su(st);
                    String dest = towardsU >= j.su(here) ? mk.get(mk.size() - 1).name : mk.get(0).name;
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

    /** the night break is on (23:00-06:00) */
    public static boolean nightClosed(net.minecraft.server.MinecraftServer s) { return BuilderJob.of(s).nightParked; }
}
