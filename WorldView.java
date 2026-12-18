package com.vyroki.mod4511;

/**
 * What the controller is allowed to know about the world.
 * Cells outside the observed region are "unknown" rather than assumed empty,
 * so a cost function can penalize risk once the villager has a limited view.
 */
public interface WorldView {
    /** True if the cell blocks movement. Unknown cells count as not solid. */
    boolean solid(int x, int y, int z);

    /** False for cells that have not been observed. */
    boolean known(int x, int y, int z);
}