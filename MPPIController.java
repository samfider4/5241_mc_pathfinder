package com.vyroki.mod4511;

import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Sampling-based MPC (MPPI). Each tick it:
 *  1. samples many noisy acceleration sequences around the previous best one,
 *  2. rolls each out through {@link Dynamics} and scores it,
 *  3. blends the sequences, weighting low-cost ones more,
 *  4. returns the first acceleration and shifts the plan forward for next tick.
 *
 * The cost is the only place that knows about goals. To add new behavior
 * (avoid mobs, prefer known ground, keep distance from edges), add a term to stageCost().
 */
public class MPPIController {
    public static final int HORIZON = 20;           // ticks planned ahead (1 second)
    public static final int SAMPLES = 256;          // candidate sequences per iteration
    public static final int ITERATIONS = 2;

    private static final double SIGMA = 0.6 * Dynamics.MAX_ACCEL;  // exploration noise
    private static final double TEMPERATURE = 0.3;  // lower = trust the best sample more
    private static final double REF_SPEED = 0.15;   // blocks/tick along the path 0.13

    // Cost weights
    private static final double W_POS = 10.0;       // squared distance from the reference point
    private static final double W_STOP = 300.0;     // squared speed near the goal
    private static final double W_CTRL = 0.05;      // control effort, normalized to MAX_ACCEL
    private static final double W_HIT = 1.0;        // running into a block
    private static final double W_FALL = 100.0;     // dropping well below the path
    private static final double W_UNKNOWN = 2.0;    // standing in an unobserved cell
    private static final double COLLISION_COST = 500.0;    // pig collision weight
    private static final double FURTHER_WEIGHT = 0.96; // how much to avoid further out pig predictions

    private final double[] ux = new double[HORIZON];
    private final double[] uz = new double[HORIZON];
    private final double[][] sx = new double[SAMPLES][HORIZON];
    private final double[][] sz = new double[SAMPLES][HORIZON];
    private final double[] cost = new double[SAMPLES];

    private final double[] refX = new double[HORIZON];
    private final double[] refY = new double[HORIZON];
    private final double[] refZ = new double[HORIZON];
    private final boolean[] refEnd = new boolean[HORIZON];

    private final Dynamics.State sim = new Dynamics.State();
    private final Random rng;

    private double ax, az;
    private long lastNanos;

    public MPPIController(long seed) {
        this.rng = new Random(seed);
    }

    public double ax() { return ax; }
    public double az() { return az; }
    public long lastPlanNanos() { return lastNanos; }

    /** Plans from the given state and stores the first control in ax()/az(). */
    public void plan(Dynamics.State start, WorldView world, List<Vec3> path, int progress,
                     boolean pathEndsAtGoal) {
        long t0 = System.nanoTime();
        buildReference(path, progress, pathEndsAtGoal);
        ArrayList<Vec3[]> pigPos = PigTracker.pigPositions(new Vec3(start.x, start.y, start.z), HORIZON);

        for (int iter = 0; iter < ITERATIONS; iter++) {
            double best = Double.MAX_VALUE;
            double sum = 0;

            for (int k = 0; k < SAMPLES; k++) {
                sim.set(start);
                double c = 0;
                for (int t = 0; t < HORIZON; t++) {
                    double a = ux[t], b = uz[t];
                    if (k > 0) {   // sample 0 is the unperturbed plan
                        a += rng.nextGaussian() * SIGMA;
                        b += rng.nextGaussian() * SIGMA;
                    }
                    double m = Math.hypot(a, b);
                    if (m > Dynamics.MAX_ACCEL) {
                        a *= Dynamics.MAX_ACCEL / m;
                        b *= Dynamics.MAX_ACCEL / m;
                    }
                    sx[k][t] = a;
                    sz[k][t] = b;
                    Dynamics.step(sim, a, b, world);
                    c += stageCost(sim, t, a, b, world);
                    c += COLLISION_COST * determineCollisionCost(pigPos, new Vec3(sim.x, sim.y, sim.z), t);
                }
                cost[k] = c;
                best = Math.min(best, c);
                sum += c;
            }

            // Blend the samples. The temperature scales with how spread out the costs are.
//            double spread = Math.max(sum / SAMPLES - best, 1e-6);
            double[] sorted = cost.clone();
            java.util.Arrays.sort(sorted);
            double spread = Math.max(sorted[SAMPLES / 2] - best, 1e-6);
            double total = 0;
            for (int k = 0; k < SAMPLES; k++) {
                cost[k] = Math.exp(-(cost[k] - best) / (TEMPERATURE * spread));
                total += cost[k];
            }
            for (int t = 0; t < HORIZON; t++) {
                double a = 0, b = 0;
                for (int k = 0; k < SAMPLES; k++) {
                    a += cost[k] * sx[k][t];
                    b += cost[k] * sz[k][t];
                }
                ux[t] = a / total;
                uz[t] = b / total;
            }
        }

        ax = ux[0];
        az = uz[0];

        // Warm start: next tick's plan begins where this one was heading.
        for (int t = 0; t < HORIZON - 1; t++) {
            ux[t] = ux[t + 1];
            uz[t] = uz[t + 1];
        }
        ux[HORIZON - 1] = 0;
        uz[HORIZON - 1] = 0;
        lastNanos = System.nanoTime() - t0;
    }

    public double determineCollisionCost(ArrayList<Vec3[]> pigPositions, Vec3 villagerPos, int t) {
    	double cost = 0.0;
    	
    	for (Vec3[] pred : pigPositions) {
    		Vec3 pos = pred[t];
    		if (Math.hypot(pos.x-villagerPos.x, pos.z-villagerPos.z) < 0.8 + 0.05 * t) {
        		cost += Math.pow(FURTHER_WEIGHT, t) * (1/Math.max(Math.hypot(pos.x-villagerPos.x, pos.z-villagerPos.z), 0.1)-1.0/ (0.8 + 0.05 * t));
        		if (cost < 0.0) {
        			cost = 0.0;
        		}
    		}
    	}
    	
    	return cost;
    }
    /** Forget the previous plan, e.g. after replanning a new path. */
    public void reset() {
        java.util.Arrays.fill(ux, 0);
        java.util.Arrays.fill(uz, 0);
    }

    /** Reference point for each future tick: the path advanced at REF_SPEED. */
    private void buildReference(List<Vec3> path, int progress, boolean pathEndsAtGoal) {
        int last = path.size() - 1;
        for (int t = 0; t < HORIZON; t++) {
            int idx = Math.min(last, progress + (int) Math.round((t + 1) * REF_SPEED / Dynamics.STEP));
            Vec3 p = path.get(idx);
            refX[t] = p.x;
            refY[t] = p.y;
            refZ[t] = p.z;
            // Only brake at the end of the path if that end is the real goal, not a window edge.
            refEnd[t] = pathEndsAtGoal && idx >= last;
        }
    }

    private double stageCost(Dynamics.State s, int t, double a, double b, WorldView w) { // a = x pos,  b = z pos
        double dx = s.x - refX[t];
        double dz = s.z - refZ[t];
        double d2 = dx * dx + dz * dz;
        double c = W_POS * d2;

        // Be nearly stopped once at the goal.
        if (refEnd[t] && d2 < 0.36) {
            c += W_STOP * (s.vx * s.vx + s.vz * s.vz);
        }
        if (s.hit) c += W_HIT;
        if (s.y < refY[t] - 1.2) c += W_FALL;
        if (!w.known((int) Math.floor(s.x), (int) Math.floor(s.y), (int) Math.floor(s.z))) {
            c += W_UNKNOWN;
        }
        double an = Math.hypot(a, b) / Dynamics.MAX_ACCEL;
        return c + W_CTRL * an * an;
    }
}