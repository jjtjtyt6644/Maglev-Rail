package dev.maglevfix;

import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Builds (and removes) a curved corner of the guideway: the same cross-section as a straight piece (deck, walls,
 * piers, lights) swept around the corner centre, and a Create curved track (bezier) for each of the 3 tracks
 * from the last straight track block of leg A to the first one of leg B.
 */
final class Corner {
    private static final Logger LOG = LogUtils.getLogger();
    static final int COLS = 10;   // columns of the corner box built per builder step
    private static final String P = "com.simibubi.create.";
    private Corner() {}

    private static BlockState block(String id) {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.parse(id)).defaultBlockState();
    }

    /** carry a pier on down from 'from' (the first block under the fixed part) to solid ground or the bottom of the world */
    static void pierDown(ServerLevel lvl, BlockPos from) {
        BlockState concrete = block("minecraft:light_gray_concrete");
        BlockPos.MutableBlockPos p = from.mutable();
        int min = lvl.getMinBuildHeight();
        while (p.getY() > min && soft(lvl.getBlockState(p))) { lvl.setBlock(p, concrete, 2); p.move(0, -1, 0); }
    }
    /** take a deep pier away again (water comes back where the pier stood in water) */
    static void pierUp(ServerLevel lvl, BlockPos from) {
        BlockState concrete = block("minecraft:light_gray_concrete");
        BlockPos.MutableBlockPos p = from.mutable();
        int min = lvl.getMinBuildHeight();
        while (p.getY() > min && lvl.getBlockState(p).is(concrete.getBlock())) {
            boolean wet = false;
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL)
                if (lvl.getFluidState(p.relative(d)).is(Fluids.WATER)) { wet = true; break; }
            lvl.setBlock(p, wet ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2);
            p.move(0, -1, 0);
        }
    }

    private static boolean soft(BlockState s) { return s.isAir() || s.canBeReplaced() || s.getFluidState().is(Fluids.WATER) || s.getFluidState().is(Fluids.FLOWING_WATER); }

    /**
     * Build (or clear) columns [col, col + COLS) of corner i. Returns true when the whole corner is done.
     * The straight cross-section is a function of v (sideways): on the curve v = distance from the centre.
     */
    static boolean build(ServerLevel lvl, Route r, int i, int col, boolean clear) {
        Route.Leg a = r.legs.get(i);
        int t = r.legs.get(i + 1).turn, cv = Route.cv(t);
        Frame f = r.frame(a);
        int[] box = r.cornerBox(i);
        int uA = a.end - a.shift;
        BlockState deck = block("minecraft:light_gray_concrete"), under = block("minecraft:gray_concrete"),
                light = block("alexscaves:magnetic_light").trySetValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING, net.minecraft.core.Direction.UP),
                air = Blocks.AIR.defaultBlockState();
        int u1 = Math.min(box[1], box[0] + col + COLS - 1);
        for (int u = box[0] + col; u <= u1; u++) {
            for (int v = box[2]; v <= box[3]; v++) {
                double du = u + 0.5 - uA, dv = v + 0.5 - cv;
                if (du < 0 || (t > 0 ? dv > 0 : dv < 0)) continue;
                double dist = Math.hypot(du, dv), veq = t > 0 ? cv - dist : cv + dist;
                int ve = (int) Math.floor(veq);
                if (ve < -2 || ve > r.span() + 2) continue;
                BlockPos base = f.at(u, 0, v);
                lvl.getChunk(base);
                double frac = Math.atan2(du, Math.abs(dv)) / (Math.PI / 2);
                boolean pierSpot = Math.abs(frac * 4 - Math.round(frac * 4)) < 0.05 && Math.round(frac * 4) >= 1 && Math.round(frac * 4) <= 3;
                if (clear) {
                    if (ve >= 1) for (int y = -2; y <= 9; y++) set(lvl, base.above(y), air);
                    else for (int y = -1; y <= 1; y++) set(lvl, base.above(y), air);
                    for (int y = -3; y >= lvl.getMinBuildHeight() - base.getY(); y--) {   // piers go as deep as they had to
                        BlockPos p = base.above(y);
                        if (!lvl.getBlockState(p).is(deck.getBlock())) break;
                        set(lvl, p, air);
                    }
                    continue;
                }
                if (ve >= 1 && ve <= 9 + BuilderJob.DZ * (r.tracks - 1)) for (int y = 0; y <= 7; y++) set(lvl, base.above(y), air);   // headroom (up to the walls - branches sit flush next door)
                if (ve >= 3 && ve <= 9 + BuilderJob.DZ * (r.tracks - 1)) set(lvl, base.below(), deck);
                for (int k = 0; k < r.tracks; k++) {
                    int dz = BuilderJob.DZ * k;
                    if (ve >= 4 + dz && ve <= 8 + dz && soft(lvl.getBlockState(base.below(2)))) set(lvl, base.below(2), under);
                    if (ve == 3 + dz || ve == 9 + dz) {          // guideway walls (+ a light now and then)
                        set(lvl, base, deck); set(lvl, base.above(), deck);
                        if (pierSpot) set(lvl, base.above(2), light);
                    }
                    if (ve == 6 + dz && pierSpot) {               // pier down to the ground / sea floor
                        for (int y = -3; y >= lvl.getMinBuildHeight() - base.getY(); y--) {   // all the way down: never floating
                            BlockPos p = base.above(y);
                            if (!soft(lvl.getBlockState(p))) break;
                            set(lvl, p, deck);
                        }
                    }
                }
            }
        }
        return u1 >= box[1];
    }

    private static void set(ServerLevel lvl, BlockPos p, BlockState s) {
        if (lvl.getBlockState(p) != s) lvl.setBlock(p, s, 2);
    }

    /** Join leg A's last track block to leg B's first with a Create curve, on every track. */
    static boolean connect(ServerLevel lvl, Route r, int i) {
        try {
            Route.Leg a = r.legs.get(i), b = r.legs.get(i + 1);
            Frame fa = r.frame(a), fb = r.frame(b);
            Block track = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("create", "track"));
            Class<?> trackBlock = Class.forName(P + "content.trains.track.TrackBlock");
            Class<?> tbe = Class.forName(P + "content.trains.track.TrackBlockEntity");
            Class<?> bezier = Class.forName(P + "content.trains.track.BezierConnection");
            Class<?> material = Class.forName(P + "content.trains.track.TrackMaterial");
            Class<?> couple = Class.forName("net.createmod.catnip.data.Couple");
            Class<?> propagator = Class.forName(P + "content.trains.track.TrackPropagator");
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            BooleanProperty hasBe = (BooleanProperty) pub.findStaticGetter(trackBlock, "HAS_BE", BooleanProperty.class).invoke();
            Object andesite = pub.findStaticGetter(material, "ANDESITE", material).invoke();
            MethodHandle pair = pub.findStatic(couple, "create", MethodType.methodType(couple, Object.class, Object.class));
            MethodHandle curveStart = pub.findVirtual(trackBlock, "getCurveStart", MethodType.methodType(Vec3.class, BlockGetter.class, BlockPos.class, BlockState.class, Vec3.class));
            MethodHandle make = pub.findConstructor(bezier, MethodType.methodType(void.class, couple, couple, couple, couple, boolean.class, boolean.class, material));
            MethodHandle secondary = pub.findVirtual(bezier, "secondary", MethodType.methodType(bezier));
            MethodHandle add = pub.findVirtual(tbe, "addConnection", MethodType.methodType(void.class, bezier));
            MethodHandle onAdded = pub.findStatic(propagator, "onRailAdded", MethodType.methodType(Class.forName(P + "content.trains.graph.TrackGraph"),
                    net.minecraft.world.level.LevelAccessor.class, BlockPos.class, BlockState.class));
            Vec3 up = new Vec3(0, 1, 0);
            for (int k = 0; k < r.tracks; k++) {
                int v = 6 + BuilderJob.DZ * k;
                BlockPos p1 = fa.at(a.end - a.shift - 1, 0, v), p2 = fb.at(0, 0, v);
                lvl.getChunk(p1); lvl.getChunk(p2);
                BlockState s1 = lvl.getBlockState(p1), s2 = lvl.getBlockState(p2);
                if (!s1.is(track) || !s2.is(track)) { LOG.warn("[Maglev] corner {}: track {} has no straight track to curve from ({} / {})", i, k + 1, s1, s2); continue; }
                s1 = s1.setValue(hasBe, true); s2 = s2.setValue(hasBe, true);
                lvl.setBlock(p1, s1, 3); lvl.setBlock(p2, s2, 3);
                Object e1 = lvl.getBlockEntity(p1), e2 = lvl.getBlockEntity(p2);
                if (!tbe.isInstance(e1) || !tbe.isInstance(e2)) { LOG.warn("[Maglev] corner {}: no track block entity", i); continue; }
                Vec3 ax1 = new Vec3(fa.fx(), 0, fa.fz()), ax2 = new Vec3(-fb.fx(), 0, -fb.fz());   // both point into the curve
                Vec3 st1 = (Vec3) curveStart.invoke(s1.getBlock(), (BlockGetter) lvl, p1, s1, ax1);
                Vec3 st2 = (Vec3) curveStart.invoke(s2.getBlock(), (BlockGetter) lvl, p2, s2, ax2);
                Object curve = make.invoke(pair.invoke(p1, p2), pair.invoke(st1, st2), pair.invoke(ax1, ax2), pair.invoke(up, up), true, false, andesite);
                add.invoke(e1, curve);
                add.invoke(e2, secondary.invoke(curve));
                onAdded.invoke((net.minecraft.world.level.LevelAccessor) lvl, p1, s1);
                onAdded.invoke((net.minecraft.world.level.LevelAccessor) lvl, p2, s2);
            }
            return true;
        } catch (Throwable ex) {
            LOG.warn("[Maglev] couldn't lay the curved track: {}", ex.toString());
            return false;
        }
    }
}
