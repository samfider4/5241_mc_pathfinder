package com.vyroki.mod4511;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A* over villager states (block + heading), limited to a radius around the villager.
 *
 * It searches a {@link WorldView} snapshot, so it only plans through cells that
 * have actually been observed. If the goal is inside the radius it plans to the
 * goal. If not, it plans to the best node on the edge of the window: the one
 * with the lowest f = g + 1.4 * h, i.e. the cheapest way to start heading for
 * the goal. The caller replans from the new position as the villager moves.
 */
public final class StateAStar {
    public static final int DEFAULT_RADIUS = 13;
    public static final int Y_RANGE = 10;                  // vertical window around the start
    public static final int DEFAULT_MAX_EXPANSIONS = 6000;
    public static final double X_BOUND = -20.0;            // same arena limits as the old AStarPath
    public static final double Z_BOUND = -20.0;

    private static final int MAX_DROP = 3;
    private static final double HEURISTIC_WEIGHT = 1.4;    // same weight BlockPosNode used
    private static final double TURN_COST = 0.2;           // per 45 degrees of change in heading
    private static final double JUMP_COST = 1.0;           // per block climbed
    private static final double DROP_COST = 0.4;           // per block dropped
    private static final double SQRT2 = Math.sqrt(2);
    // Cost per radian of turning away from the direction the previous search was heading.
    // Keeps the villager following a wall one way instead of flipping when two edges nearly tie.
    private static final double KEEP_DIRECTION = 4.0;

    public static final class Result {
        public final List<VillagerNode> path;   // start first; ends at the goal or the best frontier node
        public final boolean reachesGoal;
        public final int closedSize;
        public final double cost;
        public final double millis;

        Result(List<VillagerNode> path, boolean reachesGoal, int closedSize, double cost, double millis) {
            this.path = path;
            this.reachesGoal = reachesGoal;
            this.closedSize = closedSize;
            this.cost = cost;
            this.millis = millis;
        }
    }

    /**
     * What earlier searches learned about the cost to the goal from each block (real-time A* learning).
     * Keep one per trip and pass it to every search. Without it a windowed search can flip back and
     * forth along a wall, because the straight-line heuristic cannot see that the wall is in the way.
     */
    public static final class Memory {
        private final HashMap<Long, Double> learned = new HashMap<>();

        private static long k(int x, int y, int z) {
            return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (z & 0x3FFFFFF);
        }

        double get(int x, int y, int z) {
            Double v = learned.get(k(x, y, z));
            return v == null ? 0.0 : v;
        }

        void raise(int x, int y, int z, double h) {
            learned.merge(k(x, y, z), h, Math::max);
        }

        // Where the previous search was heading, so the next one can prefer the same direction.
        private boolean hasEdge = false;
        private int edgeX, edgeZ;

        void setEdge(int x, int z) {
            hasEdge = true;
            edgeX = x;
            edgeZ = z;
        }

        public int size() {
            return learned.size();
        }
    }

    private final WorldView world;
    private final String heuristic;     // "e" euclidean, "m" manhattan, "r" random, "c" custom, else none
    private final Random rng;
    private final Memory memory;        // may be null

    // State of the search in progress
    private int gx, gy, gz;
    private int sx, sy, sz, radius;
    private int ox, oy, oz, width, height;
    private double prevBearing;     // NaN if there is no previous direction to keep
    private PriorityQueue<VillagerNode> open;
    private HashMap<Long, VillagerNode> best;
    private HashSet<Long> closed;

    public StateAStar(WorldView world, String heuristic, long seed) {
        this(world, heuristic, seed, null);
    }

    public StateAStar(WorldView world, String heuristic, long seed, Memory memory) {
        this.world = world;
        this.heuristic = heuristic;
        this.rng = new Random(seed);
        this.memory = memory;
    }

    public Result plan(VillagerNode start, BlockPos goal, int radius) {
        return plan(start, goal, radius, DEFAULT_MAX_EXPANSIONS);
    }

    public Result plan(VillagerNode start, BlockPos goal, int radius, int maxExpansions) {
        long t0 = System.nanoTime();
        gx = goal.getX();
        gy = goal.getY();
        gz = goal.getZ();
        sx = start.x;
        sy = start.y;
        sz = start.z;
        this.radius = radius;
        width = 2 * radius + 1;
        height = 2 * Y_RANGE + 1;
        ox = sx - radius;
        oy = sy - Y_RANGE;
        oz = sz - radius;
        prevBearing = Double.NaN;
        if (memory != null && memory.hasEdge
                && Math.hypot(memory.edgeX - sx, memory.edgeZ - sz) > 3) {
            prevBearing = Math.atan2(memory.edgeZ - sz, memory.edgeX - sx);
        }
        open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        best = new HashMap<>();
        closed = new HashSet<>();

        start.g = 0;
        start.h = heuristic(start);
        start.f = HEURISTIC_WEIGHT * start.h;
        open.add(start);
        best.put(key(start.x, start.y, start.z, start.heading), start);

        VillagerNode nearest = start;
        double nearestDist = distToGoal(start);
        VillagerNode result = null;
        boolean reaches = false;

        while (!open.isEmpty() && closed.size() < maxExpansions) {
            VillagerNode cur = open.poll();
            long k = key(cur.x, cur.y, cur.z, cur.heading);
            if (best.get(k) != cur) continue;     // a cheaper route to this state was queued later
            if (!closed.add(k)) continue;

            if (cur.x == gx && cur.y == gy && cur.z == gz) {
                result = cur;
                reaches = true;
                break;
            }
            double d = distToGoal(cur);
            if (d < nearestDist - 1e-9 || (Math.abs(d - nearestDist) <= 1e-9 && cur.g < nearest.g)) {
                nearest = cur;
                nearestDist = d;
            }
            if (cur != start && onEdge(cur)) {
                result = cur;       // lowest f on the window edge: best place to head for
                learn(cur);
                break;
            }
            expand(cur);
        }
        if (result == null) {
            result = nearest;       // search ran out (enclosed or capped): closest reachable node
        }

        List<VillagerNode> path = new ArrayList<>();
        for (VillagerNode n = result; n != null; n = n.parent) {
            path.add(n);
        }
        Collections.reverse(path);
        return new Result(path, reaches, closed.size(), result.g, (System.nanoTime() - t0) / 1e6);
    }

    /**
     * Real-time A* update: every explored block's cost-to-go is at least the cost of going
     * through the chosen edge node and on from there.
     */
    private void learn(VillagerNode edge) {
        if (memory == null) return;
        memory.setEdge(edge.x, edge.z);
        // Use the smallest unweighted g + h on the frontier. The edge node was chosen by the
        // weighted f, so its own g + h can be too high to be a valid lower bound.
        double through = edge.g + edge.h;
        for (VillagerNode n : open) {
            through = Math.min(through, n.g + n.h);
        }
        for (long k : closed) {
            VillagerNode n = best.get(k);
            memory.raise(n.x, n.y, n.z, through - n.g);
        }
    }

    private void expand(VillagerNode cur) {
        for (int dir = 0; dir < 8; dir++) {
            int nx = cur.x + VillagerNode.DX[dir];
            int nz = cur.z + VillagerNode.DZ[dir];
            if (!inWindow(nx, nz)) continue;

            if ((dir & 1) == 1) {
                // Diagonal: flat only, and both side columns must be clear so the hitbox fits past the corner.
                if (!walkable(nx, cur.y, nz)) continue;
                if (!clear(nx, cur.z, cur.y + 1, cur.y + 2)) continue;
                if (!clear(cur.x, nz, cur.y + 1, cur.y + 2)) continue;
                push(cur, nx, cur.y, nz, dir, VillagerNode.Move.WALK);
            } else {
                for (int dy = 1; dy >= -MAX_DROP; dy--) {
                    int ny = cur.y + dy;
                    if (ny < oy || ny > sy + Y_RANGE) continue;
                    if (!walkable(nx, ny, nz)) continue;
                    if (dy == 1 && !free(cur.x, cur.y + 3, cur.z)) continue;      // no headroom to jump
                    if (dy < 0 && !clear(nx, nz, ny + 3, cur.y + 2)) continue;    // column to drop through
                    push(cur, nx, ny, nz, dir,
                            dy > 0 ? VillagerNode.Move.JUMP : dy < 0 ? VillagerNode.Move.DROP : VillagerNode.Move.WALK);
                    break;
                }
            }
        }
    }

    private void push(VillagerNode cur, int nx, int ny, int nz, int dir, VillagerNode.Move move) {
        long k = key(nx, ny, nz, dir);
        if (closed.contains(k)) return;

        int turn = 0;
        if (cur.heading != VillagerNode.NO_HEADING) {
            int diff = Math.abs(cur.heading - dir);
            turn = Math.min(diff, 8 - diff);
        }
        double cost = ((dir & 1) == 1 ? SQRT2 : 1.0)
                + (move == VillagerNode.Move.JUMP ? JUMP_COST * (ny - cur.y) : 0)
                + (move == VillagerNode.Move.DROP ? DROP_COST * (cur.y - ny) : 0)
                + TURN_COST * turn;
        double g = cur.g + cost;

        VillagerNode old = best.get(k);
        if (old != null && old.g <= g) return;

        VillagerNode node = new VillagerNode(nx, ny, nz, dir, move);
        node.g = g;
        node.h = heuristic(node);
        node.f = HEURISTIC_WEIGHT * node.h + g;
        if (!Double.isNaN(prevBearing) && inWindowEdge(nx, nz)) {
            double turn2 = Math.atan2(nz - sz, nx - sx) - prevBearing;
            node.f += KEEP_DIRECTION * Math.abs(Math.atan2(Math.sin(turn2), Math.cos(turn2)));
        }
        node.parent = cur;
        best.put(k, node);
        open.add(node);
    }

    // ---- world queries ----

    /** True if a villager can stand on this block: solid floor with two free cells above, all observed. */
    public static boolean standable(WorldView w, int x, int y, int z) {
        return w.known(x, y, z) && w.solid(x, y, z) && free(w, x, y + 1, z) && free(w, x, y + 2, z);
    }

    private static boolean free(WorldView w, int x, int y, int z) {
        return w.known(x, y, z) && !w.solid(x, y, z);
    }

    private boolean free(int x, int y, int z) {
        return free(world, x, y, z);
    }

    private boolean clear(int x, int z, int y0, int y1) {
        for (int y = y0; y <= y1; y++) {
            if (!free(x, y, z)) return false;
        }
        return true;
    }

    private static boolean inArena(int x, int z) {
        return x >= X_BOUND && z >= Z_BOUND;
    }

    private boolean walkable(int x, int y, int z) {
        return inArena(x, z) && standable(world, x, y, z);
    }

    private boolean inWindow(int x, int z) {
        int dx = x - sx, dz = z - sz;
        return dx * dx + dz * dz <= radius * radius && inArena(x, z);
    }

    private boolean onEdge(VillagerNode n) {
        return inWindowEdge(n.x, n.z);
    }

    private boolean inWindowEdge(int x, int z) {
        int dx = x - sx, dz = z - sz;
        return dx * dx + dz * dz >= (radius - 1) * (radius - 1);
    }

    private long key(int x, int y, int z, int heading) {
        return (((long) (x - ox) * height + (y - oy)) * width + (z - oz)) * 9 + (heading + 1);
    }

    // ---- heuristics (all measured to the goal) ----

    private double distToGoal(VillagerNode n) {
        double dx = gx - n.x, dy = gy - n.y, dz = gz - n.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private double manhattan(VillagerNode n) {
        return Math.abs(gx - n.x) + Math.abs(gy - n.y) + Math.abs(gz - n.z);
    }

    private double heuristic(VillagerNode n) {
        double h = baseHeuristic(n);
        return memory == null ? h : Math.max(h, memory.get(n.x, n.y, n.z));
    }

    private double baseHeuristic(VillagerNode n) {
        switch (heuristic) {
            case "e":
                return distToGoal(n);
            case "m":
                return manhattan(n);
            case "r":
                return rng.nextDouble() * 100.0;
            case "c":
                return (distToGoal(n) + manhattan(n)) / 2 + impassable(n) + (gy - n.y);
            default:
                return 0.0;
        }
    }

    /** How boxed in this node is: neighbor directions with nowhere to step, divided by 4. */
    private double impassable(VillagerNode n) {
        int blocked = 0;
        for (int dir = 0; dir < 8; dir++) {
            int nx = n.x + VillagerNode.DX[dir];
            int nz = n.z + VillagerNode.DZ[dir];
            boolean ok = false;
            for (int dy = 1; dy >= -MAX_DROP && !ok; dy--) {
                ok = walkable(nx, n.y + dy, nz);
            }
            if (!ok) blocked++;
        }
        return blocked / 4.0;
    }
}