package com.vyroki.mod4511;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.client.resources.model.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

public class AStarPath {
	private static final double X_BOUND = -20.0;
	private static final double Z_BOUND = -20.0;
	private static final Logger LOGGER = LogManager.getLogger();
	private static ServerLevel level;
	private static BlockPos start, end;
	private List<BlockPos> path = new ArrayList<>();
	private PriorityQueue<BlockPosNode> openSet;
	private HashSet<BlockPosNode> closedSet = new HashSet<>();
	Map<BlockPos, Double> bestCost = new HashMap<>();
	private String h;
	private BlockPosNode end_node;
	private boolean verbose = false;
		
	public AStarPath(ServerLevel serverLevel, BlockPos startBlock, BlockPos endBlock, String heuristic) {
		start = startBlock;
		end = endBlock;
		level = serverLevel;
		h = heuristic;
		LOGGER.info("given heuristic:" + heuristic);
		path.add(start);
		openSet = new PriorityQueue<>(
		    Comparator.comparingDouble(n -> n.f)
		);
		openSet.add(new BlockPosNode(start, 0, 0));
	}
	
	public void setVerbose(boolean set) {
		this.verbose = set;
	}
	
	private static double manhattanDistHeuristic(BlockPos block) {
		return Math.abs((double)block.getX() - (double)start.getX()) + Math.abs((double)block.getY() - (double)start.getY()) + Math.abs((double)block.getZ() - (double)start.getZ()); 
	}
	
	private static double euclideanDistHeuristic(BlockPos block) {
		return Math.sqrt(Math.pow((double)block.getX() - (double)start.getX(), 2) + Math.pow((double)block.getY() - (double)start.getY(), 2) + Math.pow((double)block.getZ() - (double)start.getZ(), 2));
	}
	
	private static double randomHeuristic() {
		return Math.random() * 100.0;
	}
	
	private int elevationChange(BlockPos block) {
		return end.getY() - block.getY();
	}
	
	private double getImpassable(BlockPos block) {
		int ret = 0;
		List<BlockPos> options = new ArrayList<>();
		options.add(block.east());
		options.add(block.west());
		options.add(block.north());
		options.add(block.south());
		options.add(block.north().east());
		options.add(block.south().east());
		options.add(block.north().west());
		options.add(block.south().west());
		for (int i = 0; i < options.size(); i++) {
			int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, options.get(i).getX(), options.get(i).getZ()) - 1;
			if (y - options.get(i).getY() > 1) {
				ret++;
			}
			else if (options.get(i).getY() - y > 3) {
				ret++;
			}
			else if (!isWalkable(new BlockPos(options.get(i).getX(), y, options.get(i).getZ()))) {
				ret++;
			}
		}
		return (double)ret/4;
	}
	
	private double customHeuristic(BlockPos block) { //TODO
		return (euclideanDistHeuristic(block) + manhattanDistHeuristic(block))/2 + getImpassable(block) + elevationChange(block);
	}
	
	private double getH(BlockPos block) {
		if (h.equals("e")) {
			return euclideanDistHeuristic(block);
		} else if (h.equals("m")) {
			return manhattanDistHeuristic(block);
		} else if (h.equals("r")) {
			return randomHeuristic();
		} else if (h.equals("c")) {
			return customHeuristic(block);
		}else {
			return 0.0;
		}
	}
	
	private double getCost(BlockPos a, BlockPos b) {
		//TODO need to adjust for digging/ building
		return Math.sqrt(Math.pow(b.getX() - a.getX(), 2) + Math.pow(b.getZ() - a.getZ(), 2)) + (b.getY() - a.getY())/2;
	}
	
	public static boolean isInBounds(BlockPos block) {
		if(block.getX() < X_BOUND || block.getZ() < Z_BOUND) {
			return false;
		}
		return true;
	}
	
	private boolean isWalkable(BlockPos block) {
		if (!isInBounds(block)) {
			if(verbose) LOGGER.info("block out of bounds " + block);
			return false;
		}
		if (!level.getBlockState(block).getMaterial().isSolid()) {
			if(verbose) LOGGER.info("block not solid " + block);
			return false;
		}
		if(!level.getBlockState(block.above()).isAir() || !level.getBlockState(block.above(2)).isAir()) {
			if(verbose) LOGGER.info("block doesn't have space above " + block);
			return false;
		}
		return true;
	}
	
	private BlockPosNode childrenHelper(BlockPosNode parent, BlockPos next) {
		BlockPosNode newNode;
		double newH = getH(next);
		
		newNode = new BlockPosNode(next, newH, parent.g + getCost(parent.block, next));
		newNode.setParent(parent);
		
		if (closedSet.contains(newNode)) {
			if(verbose) LOGGER.info("in closed set, skipping");
			return null;
		}
		
		if (newNode.block.equals(end)) {
			if(verbose) LOGGER.info("solution found");
			return newNode;
		}
		
		if (!bestCost.containsKey(newNode.block) || newNode.f < bestCost.get(newNode.block)) {
		    bestCost.put(newNode.block, newH);
		    openSet.add(newNode);
		}
		return null;
	}
	
	private BlockPosNode generateChildren(BlockPosNode current) {
		if(verbose) LOGGER.info("generating children for " + current.block);
		//will have to change y to surface level and determine next steps based on that (build up, jump, etc.) TODO
		BlockPosNode curr = null;
		List<BlockPos> options = new ArrayList<>();
		options.add(current.block.east());
		options.add(current.block.west());
		options.add(current.block.north());
		options.add(current.block.south());
		options.add(current.block.north().east());
		options.add(current.block.south().east());
		options.add(current.block.north().west());
		options.add(current.block.south().west());
		for (int i = 0; i < options.size(); i++) {
			int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, options.get(i).getX(), options.get(i).getZ()) - 1;
			if (verbose) LOGGER.info("y: " + y);
			if (y - options.get(i).getY() > 1) {
				if(verbose) LOGGER.info("block too high " + options.get(i));
				continue;
			}
			if (options.get(i).getY() - y > 3) {
				if(verbose) LOGGER.info("Fall too high " + options.get(i));
				continue;
			}
			if (isWalkable(new BlockPos(options.get(i).getX(), y, options.get(i).getZ()))) {
				curr = childrenHelper(current, new BlockPos(options.get(i).getX(), y, options.get(i).getZ()));
				if (curr != null) {
					return curr;
				}
			} else if (verbose) LOGGER.info("block NOT WALKABLE");
		}
		return null;
	}
	
	private void popLowest() {
		BlockPosNode current = openSet.poll();
		if(verbose) LOGGER.info("popping " + current.block);
		closedSet.add(current);
		end_node = generateChildren(current);
		if(verbose) LOGGER.info("\n");
	}
	
	private void iterateToClosed() {
		while (!openSet.isEmpty() && end_node == null) {
			popLowest();
		}
		if (end_node == null) {
			LOGGER.info("couldn't reach goal");
		}
	}
	
	private void reversePath(List<BlockPos> oldPath) {
		if(verbose) LOGGER.info("making final path of length " + oldPath.size());
		for (int i = oldPath.size() - 1; i >= 0; i--) {
			if(verbose) LOGGER.info("adding idx " + i + " at " + oldPath.get(i));
			this.path.add(oldPath.get(i));
			if(verbose) LOGGER.info("successfully added");
		}
	}
	
	private void makePath() {
		List<BlockPos> reversePath = new ArrayList<>();
		BlockPosNode current = end_node;
		while (current.parent != null) {
			reversePath.add(current.block);
			current = current.parent;
		}
		if(verbose) LOGGER.info("reversed path retrieved from goal node");
		reversePath(reversePath);
		if(verbose) LOGGER.info("path reversed");
	}
	
	public List<BlockPos> getPath() {
		if(verbose) LOGGER.info("getting path");
		if(verbose) LOGGER.info("heuristic: " + h);
		iterateToClosed();
		if(end_node == null) return null;
		makePath();
		return path;
	}
	
	public double getCost() {
		return end_node.g;
	}
	
	public double getSize() {
		return closedSet.size();
	}
}
