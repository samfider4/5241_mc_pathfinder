package com.vyroki.mod4511;

import net.minecraft.core.BlockPos;

public class BlockPosNode {
	public BlockPos block;
    public double f;
    public double g;
    public BlockPosNode parent;

    public BlockPosNode(BlockPos block, double h, double g) {
        this.block = block;
        this.f = 1.4 * h + g;
        this.g = g;
        this.parent = null;
    }
    
    public void setParent(BlockPosNode parent) {
    	this.parent = parent;
    }
    
    @Override
    public int hashCode() {
        return block.hashCode();
    }
    
    @Override
    public boolean equals(Object o) {
        if (!(o instanceof BlockPosNode)) return false;
        BlockPosNode other = (BlockPosNode) o;
        return this.block.equals(other.block);
    }
    
}
 