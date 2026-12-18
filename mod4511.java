package com.vyroki.mod4511;

import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;

@Mod(value = mod4511.MODID)
public class mod4511 {
	public static final String MODID = "mod4511";
	public static final double X_BOUND = -21.0;
	public static final double Z_BOUND = -21.0;
	private static final Logger LOGGER = LogManager.getLogger();
	public static int ticks = 10;
	public static UUID villagerID;
	public static BlockPos goal;
	public static boolean active = false;
	public static VillagerMover move;
	public static boolean verbose = false;

	// fullRun plans once, with a much larger window than the walking villager uses
	private static final int FULL_RADIUS = 40;
	private static final BlockPos START_BLOCK = new BlockPos(0, 63, 0);   // block under the villager's spawn point


	public mod4511() {
		LOGGER.info("mod loaded");
	}

	@Mod.EventBusSubscriber(modid = MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
	public static class WorldLoadHandler {

		@SubscribeEvent
	    public static void onRegisterCommands(RegisterCommandsEvent event) {
	        event.getDispatcher().register(
	            Commands.literal("spawnVillager")
	                .requires(source -> source.hasPermission(2))
	                .executes(context -> {
	                    Villager villager = new Villager(EntityType.VILLAGER, context.getSource().getLevel());
	    	            villager.setPos(0.5, 64, 0.5);
	    	            villager.setNoAi(true);
	    	            villager.setYRot(135f);
	    	            context.getSource().getLevel().addFreshEntity(villager);
	    	            villagerID = villager.getUUID();

	    	            return 1;
	                })
	        );
	        event.getDispatcher().register(
		            Commands.literal("setGoal")
		            	.then(Commands.argument("x", IntegerArgumentType.integer())
				            	.then(Commands.argument("z", IntegerArgumentType.integer())
					                .requires(source -> source.hasPermission(2))
					                .executes(context -> {
					                	ServerLevel level = context.getSource().getLevel();
					                	int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, IntegerArgumentType.getInteger(context, "x"), IntegerArgumentType.getInteger(context, "z")) - 1;

				                        goal = new BlockPos(IntegerArgumentType.getInteger(context, "x"), y, IntegerArgumentType.getInteger(context, "z"));
					    	            context.getSource().sendSuccess(new TextComponent("New goal: " + goal), false);
				                        return 1;
					                })
				            	)
			            )
		        );
	        event.getDispatcher().register(
		            Commands.literal("killVillager")
		                .requires(source -> source.hasPermission(2))
		                .executes(context -> {
		                	ServerLevel level = context.getSource().getLevel();
		    	            Villager villager = (Villager)level.getEntity(villagerID);
		    	            villager.kill();
		    	            active = false;
		    	            return 1;
		                })
		        );
	        event.getDispatcher().register(
		            Commands.literal("tryAstar")
                	.then(Commands.argument("h", StringArgumentType.string())
		                .requires(source -> source.hasPermission(2))
		                .executes(context -> {
		                	if (goal == null) {
		                		context.getSource().sendFailure(new TextComponent("Set a goal first: /setGoal x z"));
		                		return 0;
		                	}
		                	ServerLevel level = context.getSource().getLevel();
		                	String h = StringArgumentType.getString(context, "h");

		                	//spawn villager
		                	Villager villager = new Villager(EntityType.VILLAGER, level);
		    	            villager.setPos(0.5, level.getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0) + 1, 0.5);
		    	            villager.setNoAi(true);
		    	            villager.setYRot(135f);
		    	            context.getSource().getLevel().addFreshEntity(villager);
		    	            villagerID = villager.getUUID();

		    	            // No path up front: the mover plans a 13-block window around itself as it walks.
		    	            context.getSource().sendSuccess(new TextComponent("Atempting a*: " + h + " (local planning toward " + goal + ")"), false);
		    	            move = new VillagerMover(villager, goal, new LevelSampler(level), h);
		    	            active = true;
		    	            return 1;
		                })
		            )
		        );
	        event.getDispatcher().register(
		            Commands.literal("toggleVerbose")
		                .requires(source -> source.hasPermission(2))
		                .executes(context -> {
		                    verbose = !verbose;
		                    context.getSource().sendSuccess(new TextComponent("Verbose set to " + verbose), false);

		    	            return 1;
		                })
		        );
	        event.getDispatcher().register(
		            Commands.literal("fullRun")
		                .requires(source -> source.hasPermission(2))
		                .executes(context -> {
		                	if (goal == null) {
		                		context.getSource().sendFailure(new TextComponent("Set a goal first: /setGoal x z"));
		                		return 0;
		                	}
		                	ServerLevel level = context.getSource().getLevel();

		                	// One snapshot shared by every heuristic, so they all search the same blocks.
		                	GridSnapshot snap = GridSnapshot.capture(new LevelSampler(level),
		                			START_BLOCK.getX(), START_BLOCK.getY(), START_BLOCK.getZ(),
		                			FULL_RADIUS + 2, StateAStar.Y_RANGE, StateAStar.Y_RANGE);

		                	String[] heuristics = {"r", "e", "m", "c"};
		                	String[] names = {"random", "eucl", "manh", "cust"};
		                	for (int i = 0; i < heuristics.length; i++) {
		                		context.getSource().sendSuccess(new TextComponent("Atempting a*: " + names[i]), false);
		                		StateAStar finder = new StateAStar(snap, heuristics[i], 1L);
		                		StateAStar.Result r = finder.plan(VillagerNode.at(START_BLOCK), goal, FULL_RADIUS, 200000);
		                		context.getSource().sendSuccess(new TextComponent("Reached goal: " + r.reachesGoal), false);
		                		context.getSource().sendSuccess(new TextComponent("Cost: " + r.cost), false);
		                		context.getSource().sendSuccess(new TextComponent("Closed Set Length: " + r.closedSize), false);
		                	}
		    	            return 1;
		                })
		        );

	    }

		@SubscribeEvent
		public static void onServerTick(TickEvent.ServerTickEvent event) {
		    if (event.phase != TickEvent.Phase.END) return;
		    if (active) {
			    if(move.tick()) {
			    	active = false;
			    	LOGGER.info(String.format("run finished: %s, replans=%d (%d reached goal), total closed set=%d, plan ms avg=%.2f max=%.2f",
			    			move.isStuck() ? "gave up" : "arrived",
			    			move.replans(), move.replansReachingGoal(), move.totalClosed(),
			    			move.replans() == 0 ? 0.0 : move.totalPlanMillis() / move.replans(), move.maxPlanMillis()));
			    }
		    }
		}
	}
}