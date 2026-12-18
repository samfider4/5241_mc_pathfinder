package com.vyroki.mod4511;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;

/**
 * Drives a villager toward a goal, planning as it goes.
 *
 * Every so often (and whenever the plan stops making sense) it copies the blocks
 * around the villager, runs {@link StateAStar} inside a 13-block radius from the
 * villager's current state, and follows that local path with {@link MPPIController}.
 * Minecraft's own collision (Entity.move) still decides where the villager ends up.
 * Units are blocks and ticks (20 ticks = 1 second).
 */
public class VillagerMover {
    private static final double STEP = Dynamics.STEP;   // path spacing
    private static final int SEARCH_WINDOW = 12;        // samples searched for progress

    // Planning
    private static final int PLAN_RADIUS = StateAStar.DEFAULT_RADIUS;
    private static final int PLAN_SNAP_RADIUS = PLAN_RADIUS + 2;
    private static final int REPLAN_TICKS = 20;         // replan at least this often
    private static final int LOW_WATER = 60;            // replan when this few samples remain on a partial plan
    private static final double MAX_CROSS_TRACK = 1.5;  // replan when this far from the path
    private static final int PATH_CHECK_SAMPLES = 80;   // how far ahead to check the path is still standable

    // Blocks copied for the controller (small, refreshed often)
    private static final int CTRL_RADIUS = 6;
    private static final int CTRL_VERTICAL = 6;
    private static final int CTRL_RECAPTURE_TICKS = 3;

    // Giving up
    private static final int STUCK_LIMIT = 100;         // ticks without moving
    private static final int GOAL_PROGRESS_LIMIT = 1200; // ticks without getting closer to the goal (detours move away first)
    private static final double GOAL_PROGRESS_MIN = 0.5;

    private final Villager villager;
    private final BlockSampler sampler;
    private final BlockPos goal;
    private final String heuristic;
    private final MPPIController controller = new MPPIController(12345L);
    private final Dynamics.State state = new Dynamics.State();
    private final StateAStar.Memory memory = new StateAStar.Memory();   // learned costs, kept for the whole trip

    // Current local plan
    private List<VillagerNode> planNodes = new ArrayList<>();
    private final List<Vec3> samples = new ArrayList<>();
    private int[] sampleNode = new int[0];
    private boolean planTerminal = false;               // true if the plan ends at the goal
    private int progress = 0;
    private int ticksSincePlan = 0;
    private double trackError = 0;
    private GridSnapshot ctrlSnap;
    private int ctrlAge = 0;

    // Motion
    private double x, y, z;
    private double vx, vy, vz;
    private boolean onGround = true;

    // Progress and stuck tracking
    private double anchorX, anchorY, anchorZ;
    private int stuckTicks = 0;
    private double bestGoalDist = Double.MAX_VALUE;
    private int goalStallTicks = 0;
    private boolean stuck = false;

    // Statistics
    private int replans = 0;
    private int reachedGoalPlans = 0;
    private long totalClosed = 0;
    private double totalPlanMillis = 0;
    private double maxPlanMillis = 0;
    private double lastPlanMillis = 0;
    private int lastPlanClosed = 0;
    private VillagerNode lastPlanEnd;

    public VillagerMover(Villager villager, BlockPos goal, BlockSampler sampler, String heuristic) {
        this.villager = villager;
        this.goal = goal;
        this.sampler = sampler;
        this.heuristic = heuristic;
        x = anchorX = villager.getX();
        y = anchorY = villager.getY();
        z = anchorZ = villager.getZ();
    }

    /** Call once per server tick. Returns true when the villager has arrived or given up. */
    public boolean tick() {
        if (!villager.isAlive()) {
            return true;
        }

        x = villager.getX();
        y = villager.getY();
        z = villager.getZ();

        if (reachedGoal()) {
            villager.kill();
            return true;
        }
        if (checkStuck()) {
            stuck = true;
            villager.kill();
            return true;
        }

        refreshControlSnapshot();
        if (!samples.isEmpty()) {
            updateProgress();
        }
        ticksSincePlan++;
        if (needReplan()) {
            replan();
            updateProgress();
        }

        state.x = x; state.y = y; state.z = z;
        state.vx = vx; state.vy = vy; state.vz = vz;
        state.onGround = onGround;

        double ax, az;
        if (samples.size() >= 2) {
            controller.plan(state, ctrlSnap, samples, progress, planTerminal);
            ax = controller.ax();
            az = controller.az();
        } else {
            ax = -vx;   // nowhere to go: slow down
            az = -vz;
        }
        Dynamics.applyControl(state, ax, az, ctrlSnap);
        vx = state.vx;
        vy = state.vy;
        vz = state.vz;
        onGround = state.onGround;

        integrate();

        float yaw = villager.getYRot();
        if (Math.hypot(vx, vz) > 0.01) {
            yaw = (float) Math.toDegrees(Math.atan2(-vx, vz));
        }
        villager.setYRot(yaw);
        villager.setYHeadRot(yaw);
        villager.setYBodyRot(yaw);
        return false;
    }

    // ---- planning ----

    private boolean needReplan() {
        if (planNodes.isEmpty()) return true;
        if (!onGround) return false;                       // plan from solid ground, not mid-jump
        if (ticksSincePlan >= REPLAN_TICKS) return true;
        if (!planTerminal && samples.size() - 1 - progress < LOW_WATER) return true;
        if (trackError > MAX_CROSS_TRACK) return true;
        return pathBlocked();
    }

    /** True if a block on the next few path nodes has changed so it can no longer be stood on. */
    private boolean pathBlocked() {
        int last = Math.min(samples.size() - 1, progress + PATH_CHECK_SAMPLES);
        for (int k = progress; k <= last; k += 5) {
            int ni = Math.min(sampleNode[k] + 1, planNodes.size() - 1);
            if (ni == 0) continue;
            VillagerNode n = planNodes.get(ni);
            if (!ctrlSnap.known(n.x, n.y, n.z) || !ctrlSnap.known(n.x, n.y + 1, n.z)
                    || !ctrlSnap.known(n.x, n.y + 2, n.z)) {
                continue;   // outside the small snapshot, can't tell
            }
            if (!StateAStar.standable(ctrlSnap, n.x, n.y, n.z)) return true;
        }
        return false;
    }

    private void replan() {
        Dynamics.State now = new Dynamics.State();
        now.x = x; now.y = y; now.z = z;
        now.vx = vx; now.vy = vy; now.vz = vz;
        now.onGround = onGround;
        VillagerNode root = VillagerNode.fromState(now);

        GridSnapshot planSnap = GridSnapshot.capture(sampler, root.x, root.y, root.z,
                PLAN_SNAP_RADIUS, StateAStar.Y_RANGE, StateAStar.Y_RANGE);
        StateAStar astar = new StateAStar(planSnap, heuristic, replans + 1, memory);
        StateAStar.Result r = astar.plan(root, goal, PLAN_RADIUS);

        replans++;
        totalClosed += r.closedSize;
        totalPlanMillis += r.millis;
        maxPlanMillis = Math.max(maxPlanMillis, r.millis);
        lastPlanMillis = r.millis;
        lastPlanClosed = r.closedSize;
        if (r.reachesGoal) reachedGoalPlans++;
        lastPlanEnd = r.path.get(r.path.size() - 1);

        planNodes = r.path;
        planTerminal = r.reachesGoal;
        buildSamples(planNodes);
        progress = 0;
        ticksSincePlan = 0;
        trackError = 0;
    }

    /** Splits each node-to-node segment into pieces no longer than STEP. */
    private void buildSamples(List<VillagerNode> nodes) {
        samples.clear();
        int[] owner = new int[nodes.size() * 12 + 2];
        int count = 0;
        for (int i = 0; i < nodes.size(); i++) {
            Vec3 a = nodes.get(i).standingPos();
            if (i == nodes.size() - 1) {
                samples.add(a);
                owner = grow(owner, count + 1);
                owner[count++] = i;
                break;
            }
            Vec3 b = nodes.get(i + 1).standingPos();
            double length = Math.hypot(b.x - a.x, b.z - a.z);
            int n = Math.max(1, (int) Math.ceil(length / STEP - 1e-9));
            owner = grow(owner, count + n);
            for (int k = 0; k < n; k++) {
                double t = (double) k / n;
                // Height changes as a step at the block edge, not as a ramp.
                double height = t < 0.5 ? a.y : b.y;
                samples.add(new Vec3(a.x + (b.x - a.x) * t, height, a.z + (b.z - a.z) * t));
                owner[count++] = i;
            }
        }
        sampleNode = owner;
    }

    private static int[] grow(int[] a, int needed) {
        return needed <= a.length ? a : java.util.Arrays.copyOf(a, Math.max(needed, a.length * 2));
    }

    private void updateProgress() {
        int limit = Math.min(samples.size(), progress + SEARCH_WINDOW);
        double best = Double.MAX_VALUE;
        int bestIndex = progress;
        for (int i = progress; i < limit; i++) {
            Vec3 s = samples.get(i);
            double d = Math.hypot(s.x - x, s.z - z);
            if (d < best) {
                best = d;
                bestIndex = i;
            }
        }
        progress = bestIndex;
        trackError = best;
    }
    /** Hitboxes of live pigs near the villager, read once per tick. */
    private List<AABB> nearbyPigBoxes() {
        List<AABB> boxes = new ArrayList<>();
        AABB zone = villager.getBoundingBox().inflate(2.0);
        for (Pig pig : villager.level.getEntitiesOfClass(Pig.class, zone)) {
            if (pig.isAlive()) boxes.add(pig.getBoundingBox());
        }
        return boxes;
    }

    /** The villager's hitbox if it stood at (x, z), keeping its current height. */
    private AABB boxAt(double x, double z) {
        return villager.getBoundingBox().move(x - villager.getX(), 0, z - villager.getZ());
    }

    private static boolean hitsAny(List<AABB> pigs, AABB box) {
        for (AABB pig : pigs) {
            if (pig.intersects(box)) return true;
        }
        return false;
    }

    /** True if the move brought the villager's center closer to a pig it overlaps. */
    private static boolean approaching(List<AABB> pigs, AABB now, double x0, double z0, double x1, double z1) {
        for (AABB pig : pigs) {
            if (!pig.intersects(now)) continue;
            Vec3 c = pig.getCenter();
            if (Math.hypot(c.x - x1, c.z - z1) < Math.hypot(c.x - x0, c.z - z0)) return true;
        }
        return false;
    }

    /** Call right after villager.move(). Undoes the part of the move that put the villager inside a pig. */
    private void resolvePigs(List<AABB> pigs, double x0, double z0) {
        double x1 = villager.getX(), y1 = villager.getY(), z1 = villager.getZ();
        AABB now = villager.getBoundingBox();
        if (!hitsAny(pigs, now)) return;
        if (hitsAny(pigs, boxAt(x0, z0)) && !approaching(pigs, now, x0, z0, x1, z1)) return;

        if (!hitsAny(pigs, boxAt(x0, z1))) {
            villager.setPos(x0, y1, z1);      // keep the z movement, drop x
        } else if (!hitsAny(pigs, boxAt(x1, z0))) {
            villager.setPos(x1, y1, z0);      // keep the x movement, drop z
        } else {
            villager.setPos(x0, y1, z0);      // neither works: stay put horizontally
        }
    }

    // ---- goal and stuck checks ----

    private boolean reachedGoal() {
        double dx = goal.getX() + 0.5 - x;
        double dz = goal.getZ() + 0.5 - z;
        return Math.hypot(dx, dz) < 0.4 && Math.abs(y - (goal.getY() + 1)) < 0.6
                && Math.hypot(vx, vz) < 0.04 && onGround;
    }

    private boolean checkStuck() {
        if (Math.hypot(x - anchorX, z - anchorZ) > 0.5 || Math.abs(y - anchorY) > 0.5) {
            anchorX = x; anchorY = y; anchorZ = z;
            stuckTicks = 0;
        } else if (++stuckTicks > STUCK_LIMIT) {
            return true;
        }

        double d = Math.sqrt(Math.pow(goal.getX() + 0.5 - x, 2) + Math.pow(goal.getZ() + 0.5 - z, 2));
        if (d < bestGoalDist - GOAL_PROGRESS_MIN) {
            bestGoalDist = d;
            goalStallTicks = 0;
        } else if (++goalStallTicks > GOAL_PROGRESS_LIMIT) {
            return true;
        }
        return false;
    }

    // ---- movement ----

    /** Re-copies the surrounding blocks every few ticks so changes in the world are noticed. */
    private void refreshControlSnapshot() {
        int cx = (int) Math.floor(x), cy = (int) Math.floor(y), cz = (int) Math.floor(z);
        if (ctrlSnap == null || ++ctrlAge >= CTRL_RECAPTURE_TICKS || !ctrlSnap.containsXZ(cx, cz, 2)) {
            ctrlSnap = GridSnapshot.capture(sampler, cx, cy, cz, CTRL_RADIUS, CTRL_VERTICAL, CTRL_VERTICAL);
            ctrlAge = 0;
        }
    }

    /** Moves in sub-steps of at most STEP blocks, letting Minecraft resolve block collisions. */
    private void integrate() {
    	List<AABB> pigs = nearbyPigBoxes();
        double largest = Math.max(Math.hypot(vx, vz), Math.abs(vy));
        int n = Math.max(1, (int) Math.ceil(largest / STEP));
        double dx = vx / n, dy = vy / n, dz = vz / n;
        boolean landed = false;

        for (int k = 0; k < n; k++) {
            double beforeX = villager.getX();
            double beforeY = villager.getY();
            double beforeZ = villager.getZ();

            villager.move(MoverType.SELF, new Vec3(dx, dy, dz));
            if (!pigs.isEmpty()) {
                resolvePigs(pigs, beforeX, beforeZ);
            }

            // If a block cut the movement short, lose the momentum on that axis.
            if (Math.abs(villager.getX() - beforeX - dx) > 1e-6) {
                vx = 0;
                dx = 0;
            }
            if (Math.abs(villager.getZ() - beforeZ - dz) > 1e-6) {
                vz = 0;
                dz = 0;
            }
            if (Math.abs(villager.getY() - beforeY - dy) > 1e-6) {
                landed |= dy < 0;
                vy = 0;
                dy = 0;
            }
        }

        onGround = landed;
        x = villager.getX();
        y = villager.getY();
        z = villager.getZ();

        // Gravity applies even on the ground, so that walking off a ledge is detected.
        vy = (vy - Dynamics.GRAVITY) * Dynamics.AIR_DRAG;
    }
    

    // ---- results and statistics ----

    /** True if the villager gave up: it stopped moving or stopped getting closer to the goal. */
    public boolean isStuck() {
        return stuck;
    }

    public int replans() { return replans; }
    /** Replans whose path reached the goal (the rest ended at the window edge). */
    public int replansReachingGoal() { return reachedGoalPlans; }
    /** Total closed-set size over every replan (the old "Closed Set Length", summed). */
    public long totalClosed() { return totalClosed; }
    public double totalPlanMillis() { return totalPlanMillis; }
    public double maxPlanMillis() { return maxPlanMillis; }
    public double lastPlanMillis() { return lastPlanMillis; }
    public int lastPlanClosed() { return lastPlanClosed; }
    /** Last node of the most recent local plan: the goal, or the window-edge node being headed for. */
    public VillagerNode lastPlanEnd() { return lastPlanEnd; }
    /** Milliseconds the controller took on the most recent tick. */
    public double lastControlMillis() { return controller.lastPlanNanos() / 1e6; }
}