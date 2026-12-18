package com.vyroki.mod4511;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * A search node that describes the villager, not just a block.
 *
 * The lattice state is (standing block, heading): where the villager stands and
 * which of the 8 directions it was last moving in. Including heading lets the
 * planner charge for turns, so paths prefer gentle curves a moving villager can
 * actually follow. The root node also carries the real measured state
 * (position, velocity, on-ground), which later code can use directly.
 */
public final class VillagerNode {
    public enum Move { START, WALK, JUMP, DROP }

    public static final int NO_HEADING = -1;
    /** Heading index 0..7 = E, SE, S, SW, W, NW, N, NE (x is east, z is south). */
    public static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    public static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};

    private static final double CRUISE = 0.12;       // blocks/tick, for estimated velocities
    private static final double MIN_HEADING_SPEED = 0.03;

    public final int x, y, z;          // block the villager stands on (feet are at y + 1)
    public final int heading;          // direction of the move that reached this node
    public final Move move;
    public final Dynamics.State measured;   // real state, root node only

    public double g, h, f;
    public VillagerNode parent;

    public VillagerNode(int x, int y, int z, int heading, Move move) {
        this(x, y, z, heading, move, null);
    }

    private VillagerNode(int x, int y, int z, int heading, Move move, Dynamics.State measured) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.heading = heading;
        this.move = move;
        this.measured = measured;
    }

    /** Root node from the villager's real state, with heading taken from its velocity. */
    public static VillagerNode fromState(Dynamics.State s) {
        Dynamics.State copy = new Dynamics.State();
        copy.set(s);
        int heading = NO_HEADING;
        if (Math.hypot(s.vx, s.vz) >= MIN_HEADING_SPEED) {
            double eighths = Math.atan2(s.vz, s.vx) / (Math.PI / 4);
            heading = Math.floorMod((int) Math.round(eighths), 8);
        }
        return new VillagerNode((int) Math.floor(s.x), (int) Math.floor(s.y - 1e-3),
                (int) Math.floor(s.z), heading, Move.START, copy);
    }

    /** Root node for a villager standing still on the given block. */
    public static VillagerNode at(BlockPos block) {
        return new VillagerNode(block.getX(), block.getY(), block.getZ(), NO_HEADING, Move.START, null);
    }

    public BlockPos blockPos() {
        return new BlockPos(x, y, z);
    }

    /** Where the villager's feet are when standing at the center of this node. */
    public Vec3 standingPos() {
        return new Vec3(x + 0.5, y + 1, z + 0.5);
    }

    /** Measured state for the root, otherwise an estimate: block center, cruising along the heading. */
    public Dynamics.State toState() {
        Dynamics.State s = new Dynamics.State();
        if (measured != null) {
            s.set(measured);
            return s;
        }
        s.x = x + 0.5;
        s.y = y + 1;
        s.z = z + 0.5;
        if (heading != NO_HEADING) {
            double len = Math.hypot(DX[heading], DZ[heading]);
            s.vx = DX[heading] / len * CRUISE;
            s.vz = DZ[heading] / len * CRUISE;
        }
        s.onGround = true;
        return s;
    }

    @Override
    public int hashCode() {
        return ((x * 31 + y) * 31 + z) * 31 + heading;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof VillagerNode)) return false;
        VillagerNode n = (VillagerNode) o;
        return x == n.x && y == n.y && z == n.z && heading == n.heading;
    }
}