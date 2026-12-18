package com.vyroki.mod4511;

/**
 * A copy of the blocks around the villager, stored in a flat array.
 * The controller makes thousands of block lookups per tick, so it reads this
 * copy instead of asking the real level each time. Anything outside the copy
 * is reported as unknown.
 */
public final class GridSnapshot implements WorldView {
    private final int ox, oy, oz;
    private final int sx, sy, sz;
    private final byte[] cells;

    private GridSnapshot(int ox, int oy, int oz, int sx, int sy, int sz) {
        this.ox = ox;
        this.oy = oy;
        this.oz = oz;
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        this.cells = new byte[sx * sy * sz];
    }

    public static GridSnapshot capture(BlockSampler sampler, int cx, int cy, int cz,
                                       int radius, int below, int above) {
        GridSnapshot g = new GridSnapshot(cx - radius, cy - below, cz - radius,
                2 * radius + 1, below + above + 1, 2 * radius + 1);
        for (int i = 0; i < g.sx; i++) {
            for (int j = 0; j < g.sy; j++) {
                for (int k = 0; k < g.sz; k++) {
                    g.cells[(i * g.sy + j) * g.sz + k] =
                            sampler.sample(g.ox + i, g.oy + j, g.oz + k);
                }
            }
        }
        return g;
    }

    /** True if (x, z) is at least margin cells inside the captured area. */
    public boolean containsXZ(int x, int z, int margin) {
        return x - ox >= margin && ox + sx - 1 - x >= margin
                && z - oz >= margin && oz + sz - 1 - z >= margin;
    }

    private byte at(int x, int y, int z) {
        int i = x - ox, j = y - oy, k = z - oz;
        if (i < 0 || j < 0 || k < 0 || i >= sx || j >= sy || k >= sz) {
            return BlockSampler.UNKNOWN;
        }
        return cells[(i * sy + j) * sz + k];
    }

    @Override
    public boolean solid(int x, int y, int z) {
        return at(x, y, z) == BlockSampler.SOLID;
    }

    @Override
    public boolean known(int x, int y, int z) {
        return at(x, y, z) != BlockSampler.UNKNOWN;
    }
}