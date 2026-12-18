package com.vyroki.mod4511;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Reads blocks from the real level for GridSnapshot. This is the only class that
 * depends on Minecraft's world API (written for 1.18-era Forge mappings; adjust
 * the method names if your version differs).
 *
 * Any block with a collision shape counts as a full solid cube, so slabs and
 * stairs are treated as walls for now. Unloaded chunks are reported as unknown.
 */
public class LevelSampler implements BlockSampler {
    private final ServerLevel level;
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

    public LevelSampler(ServerLevel level) {
        this.level = level;
    }

    @Override
    public byte sample(int x, int y, int z) {
        pos.set(x, y, z);
        if (!level.hasChunkAt(pos)) return UNKNOWN;
        BlockState state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty() ? EMPTY : SOLID;
    }
}