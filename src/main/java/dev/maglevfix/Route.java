package dev.maglevfix;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.phys.Vec3;

/**
 * The shape of a line: straight legs joined by 90-degree curved corners. Everything along the line is measured in
 * "chainage" (u) - blocks from the start - so stations, the map and the builder head don't care how often it bends.
 * Inside a leg, chainage u is the leg's local u + its shift. A corner between leg A and leg B takes the chainage
 * [A.end, B.shift) (ARC blocks of bookkeeping) and bends the 3 tracks around a centre point C beside the line.
 */
public final class Route {
    /** corner centre, sideways from leg A's end (A's v): right turns bend round v = CV_R, left turns round v = CV_L */
    public static final int CV_R = 64, CV_L = -40, ARC = 96, SPAN = 30;

    public static final class Leg {
        public int ox, oz, dir, shift, end = Integer.MAX_VALUE, turn;   // turn: how we got here (+1 right, -1 left, 0 start)
        Leg(int ox, int oz, int dir, int shift, int turn) { this.ox = ox; this.oz = oz; this.dir = dir; this.shift = shift; this.turn = turn; }
    }

    public final List<Leg> legs = new ArrayList<>();
    public int oy;
    /** tracks side by side on this route: 3 on the main line, 1 on a branch */
    public int tracks = 3;
    /** sideways width of the guideway (v 0..span) */
    public int span() { return 9 * tracks + 3; }

    public Route(int ox, int oy, int oz, int dir) { this.oy = oy; legs.add(new Leg(ox, oz, dir, 0, 0)); }

    public Frame frame(Leg l) { return new Frame(l.ox, oy, l.oz, l.dir); }
    public Frame frame(int i) { return frame(legs.get(i)); }
    public Leg last() { return legs.get(legs.size() - 1); }

    /** the leg a chainage belongs to (a corner counts as the end of the leg before it) */
    public Leg legFor(double u) {
        for (int i = legs.size() - 1; i > 0; i--) if (u >= legs.get(i).shift) return legs.get(i);
        return legs.get(0);
    }

    /** index of the leg BEFORE the corner this chainage is in, or -1 */
    public int cornerAt(double u) {
        for (int i = 0; i + 1 < legs.size(); i++) if (u >= legs.get(i).end && u < legs.get(i + 1).shift) return i;
        return -1;
    }

    public static int cv(int turn) { return turn > 0 ? CV_R : CV_L; }

    /** block at chainage u (inside a leg), line-height y, sideways v */
    public BlockPos at(int u, int y, int v) {
        Leg l = legFor(u);
        return frame(l).at(u - l.shift, y, v);
    }

    /** a point at chainage u - follows the arc through corners (for particles, the map, the preview) */
    public Vec3 point(double u, double y, double v) {
        int c = cornerAt(u);
        if (c < 0) { Leg l = legFor(u); return frame(l).point(u - l.shift, y, v); }
        Leg a = legs.get(c);
        int t = legs.get(c + 1).turn, cv = cv(t);
        double uA = a.end - a.shift, ang = (u - a.end) / ARC * Math.PI / 2;
        double r = t > 0 ? cv - v : v - cv;
        return frame(a).point(uA + r * Math.sin(ang), y, t > 0 ? cv - r * Math.cos(ang) : cv + r * Math.cos(ang));
    }

    /** {chainage, v} of a world position, or null when it isn't on/next to the line */
    public double[] uv(double x, double z) {
        for (int i = 0; i < legs.size(); i++) {
            Leg l = legs.get(i);
            Frame f = frame(l);
            double lu = f.u(x, z), lv = f.v(x, z);
            double lo = i == 0 ? -400 : 0, hi = l.end == Integer.MAX_VALUE ? 1e9 : l.end - l.shift;
            if (lu >= lo && lu < hi && lv >= -8 && lv <= span() + 8) return new double[]{l.shift + lu, lv};
            if (i + 1 < legs.size()) {   // the corner after this leg
                int t = legs.get(i + 1).turn, cv = cv(t);
                double du = lu - hi, dv = lv - cv;
                if (du >= 0 && (t > 0 ? dv <= 0 : dv >= 0)) {
                    double dist = Math.hypot(du, dv), veq = t > 0 ? cv - dist : cv + dist;
                    if (veq >= -8 && veq <= span() + 8)
                        return new double[]{l.end + Math.atan2(du, Math.abs(dv)) / (Math.PI / 2) * ARC, veq};
                }
            }
        }
        return null;
    }

    /** like uv, but never null (falls back to the first leg's straight line) */
    public double[] uvAny(double x, double z) {
        double[] r = uv(x, z);
        if (r != null) return r;
        Frame f = frame(0);
        return new double[]{f.u(x, z), f.v(x, z)};
    }

    /** A-local box {u0, u1, v0, v1} of corner number i (between leg i and i+1) */
    public int[] cornerBox(int i) {
        Leg a = legs.get(i);
        int t = legs.get(i + 1).turn, cv = cv(t), uA = a.end - a.shift;
        return t > 0 ? new int[]{uA, uA + cv + 2, -2, cv + 2} : new int[]{uA, uA + span() + 2 - cv, cv - 2, span() + 2};
    }

    /** every chunk around the line between chainage u0 and u1 (sideways v0..v1), corners included */
    public void chunks(int u0, int u1, int v0, int v1, java.util.function.BiConsumer<Integer, Integer> each) {
        for (int i = 0; i < legs.size(); i++) {
            Leg l = legs.get(i);
            int lo = Math.max(u0, i == 0 ? Integer.MIN_VALUE : l.shift), hi = l.end == Integer.MAX_VALUE ? u1 : Math.min(u1, l.end - 1);
            if (lo <= hi) frame(l).chunks(lo - l.shift, hi - l.shift, v0, v1, each);
            if (i + 1 < legs.size() && u1 >= l.end && u0 < legs.get(i + 1).shift) {
                int[] b = cornerBox(i);
                frame(l).chunks(b[0], b[1], b[2], b[3], each);
            }
        }
    }

    /** bend the line at chainage u: leg A ends there, the corner follows, then a new leg. t = +1 right, -1 left */
    public Leg turn(int u, int t) {
        Leg a = last();
        a.end = u;
        int uA = u - a.shift, cv = cv(t);
        Vec3 o = frame(a).point(t > 0 ? uA + cv : uA - cv, 0, cv);
        Leg b = new Leg((int) Math.round(o.x), (int) Math.round(o.z), (a.dir + (t > 0 ? 1 : 3)) % 4, u + ARC, t);
        legs.add(b);
        return b;
    }

    /** Where bends go: half-way between stations (never near the ends or a platform), alternating right / left. */
    public static boolean turnDue(int u, int left, int stopEvery, int startClear, int endClear) {
        int at = (stopEvery / 2) / 32 * 32;
        return stopEvery >= 640 && u % stopEvery == at && u > startClear && left > endClear + ARC + 256;
    }

    public int nextTurnSign() { return legs.size() % 2 == 1 ? 1 : -1; }

    public ListTag save() {
        ListTag list = new ListTag();
        for (Leg l : legs) {
            CompoundTag t = new CompoundTag();
            t.putInt("OX", l.ox); t.putInt("OZ", l.oz); t.putInt("Dir", l.dir); t.putInt("Shift", l.shift); t.putInt("End", l.end); t.putInt("Turn", l.turn);
            list.add(t);
        }
        return list;
    }

    public void load(ListTag list) {
        if (list.isEmpty()) return;
        legs.clear();
        for (Tag t0 : list) {
            CompoundTag t = (CompoundTag) t0;
            Leg l = new Leg(t.getInt("OX"), t.getInt("OZ"), t.getInt("Dir"), t.getInt("Shift"), t.getInt("Turn"));
            l.end = t.getInt("End");
            legs.add(l);
        }
    }
}
