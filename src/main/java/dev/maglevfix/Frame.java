package dev.maglevfix;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.Vec3;

/**
 * Line coordinates: u = distance along the line (forward), v = sideways (to the right of forward), y = up.
 * The builder's pieces are designed facing EAST (u = +x, v = +z); a frame turns them to any direction.
 */
public record Frame(int ox, int oy, int oz, int dir) {
    /** dir: 0 east, 1 south, 2 west, 3 north (clockwise, like Minecraft's Rotation) */
    public static final String[] NAMES = {"east", "south", "west", "north"};

    public int fx() { return new int[]{1, 0, -1, 0}[dir]; }
    public int fz() { return new int[]{0, 1, 0, -1}[dir]; }
    public int rx() { return new int[]{0, -1, 0, 1}[dir]; }
    public int rz() { return new int[]{1, 0, -1, 0}[dir]; }

    public Rotation rotation() { return new Rotation[]{Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180, Rotation.COUNTERCLOCKWISE_90}[dir]; }

    public static int fromDirection(Direction d) {
        return switch (d) { case SOUTH -> 1; case WEST -> 2; case NORTH -> 3; default -> 0; };
    }

    /** world point of a continuous local position */
    public Vec3 point(double u, double y, double v) {
        return new Vec3(ox + u * fx() + v * rx(), oy + y, oz + u * fz() + v * rz());
    }

    /** world block of local block (u, y, v) - rotates the block's centre so blocks map onto blocks */
    public BlockPos at(int u, int y, int v) {
        Vec3 c = point(u + 0.5, y, v + 0.5);
        return BlockPos.containing(c.x, oy + y, c.z);
    }

    /** local u (along the line) of a world position */
    public double u(double x, double z) { return (x - ox) * fx() + (z - oz) * fz(); }

    /** local v (sideways) of a world position */
    public double v(double x, double z) { return (x - ox) * rx() + (z - oz) * rz(); }

    /** rotate a local horizontal vector (du, dv) to world (dx, dz) */
    public int[] vec(int du, int dv) { return new int[]{du * fx() + dv * rx(), du * fz() + dv * rz()}; }

    /** every chunk covered by the local box u0..u1, v0..v1 */
    public void chunks(int u0, int u1, int v0, int v1, java.util.function.BiConsumer<Integer, Integer> each) {
        BlockPos a = at(u0, 0, v0), b = at(u1, 0, v1);
        for (int cx = Math.min(a.getX(), b.getX()) >> 4; cx <= Math.max(a.getX(), b.getX()) >> 4; cx++)
            for (int cz = Math.min(a.getZ(), b.getZ()) >> 4; cz <= Math.max(a.getZ(), b.getZ()) >> 4; cz++)
                each.accept(cx, cz);
    }
}
