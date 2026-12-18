package com.vyroki.mod4511;

/**
 * The villager's motion model as a pure function: next state = f(state, control, world).
 * It never touches an entity or the real level, so the controller can call it
 * thousands of times per tick. Units are blocks and ticks.
 *
 * Control is a horizontal acceleration (ax, az). Jumping is automatic: if the
 * villager is pushing into a one-block step it jumps, like Minecraft's auto-jump.
 */
public final class Dynamics {
    public static final double STEP = 0.1;          // largest movement per sub-step
    public static final double MAX_SPEED = 0.15;    // blocks/tick
    public static final double MAX_ACCEL = 0.015;   // blocks/tick^2
    public static final double GRAVITY = 0.08;
    public static final double AIR_DRAG = 0.98;
    public static final double JUMP_SPEED = 0.42;
    public static final double AIR_CONTROL = 0.3;
    public static final double HALF_WIDTH = 0.3;    // villager hitbox is 0.6 x 1.95
    public static final double HEIGHT = 1.95;
    private static final double EPS = 1e-7;

    private Dynamics() {}

    public static final class State {
        public double x, y, z;
        public double vx, vy, vz;
        public boolean onGround = true;
        /** Set by move(): a block stopped horizontal movement this tick. */
        public boolean hit;

        public void set(State o) {
            x = o.x; y = o.y; z = o.z;
            vx = o.vx; vy = o.vy; vz = o.vz;
            onGround = o.onGround;
            hit = o.hit;
        }
    }

    /** Advances one tick: control, collision-checked movement, then gravity. */
    public static void step(State s, double ax, double az, WorldView w) {
        applyControl(s, ax, az, w);
        move(s, w);
        s.vy = (s.vy - GRAVITY) * AIR_DRAG;
    }

    /**
     * Applies the acceleration limit, the speed limit and auto-jump to the velocity.
     * The real villager calls this too, then moves with Minecraft's own collision.
     */
    public static void applyControl(State s, double ax, double az, WorldView w) {
        double limit = s.onGround ? MAX_ACCEL : MAX_ACCEL * AIR_CONTROL;
        double m = Math.hypot(ax, az);
        if (m > limit) {
            ax *= limit / m;
            az *= limit / m;
        }
        s.vx += ax;
        s.vz += az;

        double speed = Math.hypot(s.vx, s.vz);
        if (speed > MAX_SPEED) {
            s.vx *= MAX_SPEED / speed;
            s.vz *= MAX_SPEED / speed;
        }

        if (s.onGround && shouldJump(s, w)) {
            s.vy = JUMP_SPEED;
            s.onGround = false;
        }
    }

    private static boolean shouldJump(State s, WorldView w) {
        double speed = Math.hypot(s.vx, s.vz);
        // Low threshold: after bumping a step the villager has almost no speed,
        // but any push toward the step should still make it jump.
        if (speed < 0.005) return false;
        double reach = Math.max(speed, 0.1) / speed;
        double px = s.x + s.vx * reach;
        double pz = s.z + s.vz * reach;
        return hits(w, px, s.y, pz)               // blocked ahead at foot level
                && !hits(w, px, s.y + 1.0, pz)    // one block up is clear
                && !hits(w, s.x, s.y + 1.0, s.z); // and there is room to rise
    }

    /** Moves by the current velocity in sub-steps of at most STEP, stopping at solid blocks. */
    public static void move(State s, WorldView w) {
        double largest = Math.max(Math.hypot(s.vx, s.vz), Math.abs(s.vy));
        int n = Math.max(1, (int) Math.ceil(largest / STEP - 1e-9));
        double dx = s.vx / n, dy = s.vy / n, dz = s.vz / n;
        boolean landed = false;
        s.hit = false;

        for (int k = 0; k < n; k++) {
            if (dy != 0) {
                double c = clipY(w, s.x, s.y, s.z, dy);
                s.y += c;
                if (c != dy) {
                    landed |= dy < 0;
                    s.vy = 0;
                    dy = 0;
                }
            }
            if (dx != 0) {
                double c = clipX(w, s.x, s.y, s.z, dx);
                s.x += c;
                if (c != dx) {
                    s.vx = 0;
                    dx = 0;
                    s.hit = true;
                }
            }
            if (dz != 0) {
                double c = clipZ(w, s.x, s.y, s.z, dz);
                s.z += c;
                if (c != dz) {
                    s.vz = 0;
                    dz = 0;
                    s.hit = true;
                }
            }
        }
        s.onGround = landed;
    }

    /** True if the hitbox centered at (x, z) with feet at y overlaps a solid block. */
    public static boolean hits(WorldView w, double x, double y, double z) {
        int x0 = fl(x - HALF_WIDTH + EPS), x1 = fl(x + HALF_WIDTH - EPS);
        int y0 = fl(y + EPS), y1 = fl(y + HEIGHT - EPS);
        int z0 = fl(z - HALF_WIDTH + EPS), z1 = fl(z + HALF_WIDTH - EPS);
        for (int i = x0; i <= x1; i++)
            for (int j = y0; j <= y1; j++)
                for (int k = z0; k <= z1; k++)
                    if (w.solid(i, j, k)) return true;
        return false;
    }

    private static double clipY(WorldView w, double x, double y, double z, double dy) {
        int x0 = fl(x - HALF_WIDTH + EPS), x1 = fl(x + HALF_WIDTH - EPS);
        int z0 = fl(z - HALF_WIDTH + EPS), z1 = fl(z + HALF_WIDTH - EPS);
        if (dy < 0) {
            for (int cy = fl(y - EPS); cy >= fl(y + dy); cy--) {
                if (anySolidY(w, x0, x1, cy, z0, z1)) {
                    return Math.min(0, Math.max(dy, (cy + 1) - y));
                }
            }
        } else {
            double top = y + HEIGHT;
            for (int cy = fl(top + EPS); cy <= fl(top + dy); cy++) {
                if (anySolidY(w, x0, x1, cy, z0, z1)) {
                    return Math.max(0, Math.min(dy, cy - top));
                }
            }
        }
        return dy;
    }

    private static double clipX(WorldView w, double x, double y, double z, double dx) {
        int y0 = fl(y + EPS), y1 = fl(y + HEIGHT - EPS);
        int z0 = fl(z - HALF_WIDTH + EPS), z1 = fl(z + HALF_WIDTH - EPS);
        if (dx > 0) {
            double front = x + HALF_WIDTH;
            for (int cx = fl(front + EPS); cx <= fl(front + dx); cx++) {
                if (anySolidX(w, cx, y0, y1, z0, z1)) {
                    return Math.max(0, Math.min(dx, cx - front));
                }
            }
        } else {
            double back = x - HALF_WIDTH;
            for (int cx = fl(back - EPS); cx >= fl(back + dx); cx--) {
                if (anySolidX(w, cx, y0, y1, z0, z1)) {
                    return Math.min(0, Math.max(dx, (cx + 1) - back));
                }
            }
        }
        return dx;
    }

    private static double clipZ(WorldView w, double x, double y, double z, double dz) {
        int x0 = fl(x - HALF_WIDTH + EPS), x1 = fl(x + HALF_WIDTH - EPS);
        int y0 = fl(y + EPS), y1 = fl(y + HEIGHT - EPS);
        if (dz > 0) {
            double front = z + HALF_WIDTH;
            for (int cz = fl(front + EPS); cz <= fl(front + dz); cz++) {
                if (anySolidZ(w, x0, x1, y0, y1, cz)) {
                    return Math.max(0, Math.min(dz, cz - front));
                }
            }
        } else {
            double back = z - HALF_WIDTH;
            for (int cz = fl(back - EPS); cz >= fl(back + dz); cz--) {
                if (anySolidZ(w, x0, x1, y0, y1, cz)) {
                    return Math.min(0, Math.max(dz, (cz + 1) - back));
                }
            }
        }
        return dz;
    }

    private static boolean anySolidY(WorldView w, int x0, int x1, int y, int z0, int z1) {
        for (int i = x0; i <= x1; i++)
            for (int k = z0; k <= z1; k++)
                if (w.solid(i, y, k)) return true;
        return false;
    }

    private static boolean anySolidX(WorldView w, int x, int y0, int y1, int z0, int z1) {
        for (int j = y0; j <= y1; j++)
            for (int k = z0; k <= z1; k++)
                if (w.solid(x, j, k)) return true;
        return false;
    }

    private static boolean anySolidZ(WorldView w, int x0, int x1, int y0, int y1, int z) {
        for (int i = x0; i <= x1; i++)
            for (int j = y0; j <= y1; j++)
                if (w.solid(i, j, z)) return true;
        return false;
    }

    private static int fl(double v) {
        return (int) Math.floor(v);
    }
}