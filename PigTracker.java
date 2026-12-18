package com.vyroki.mod4511;

import net.minecraft.commands.Commands;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;

/**
 * Spawns pigs and keeps track of where they are.
 *
 * Positions and velocities are refreshed every server tick. Nothing here is connected to the
 * villager's planner or controller: pigs are not part of the block snapshots
 * and do not change any path.
 *
 * Commands (permission level 2):
 *   /spawnPig x y z   spawn a pig at that position and start tracking it
 *   /pigPositions     print the latest position and velocity of every pig
 *   /killPigs         remove every tracked pig
 *
 * From code: PigTracker.spawn(level, x, y, z), PigTracker.positions() and PigTracker.velocities().
 */
@Mod.EventBusSubscriber(modid = mod4511.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public class PigTracker {
	// uncomment to use learn weights
	public static boolean learning = false;
	public static ArrayList<double[][]> learnVelocities = new ArrayList<>();
	public static double[][] W = {
			{0.1, 0.0, 0.0, 0.0, 0.0, 0.0},
			{0.0,0.1, 0.0, 0.0, 0.0, 0.0}
	};
	public static double[][] W_saved = {
			{0.97, 0.0, 0.0, 0.0, 0.0, 0.0},
			{0.0,0.97, 0.0, 0.0, 0.0, 0.0}
	};
	public static double[][] P = {
			{100.0, 0.0, 0.0, 0.0, 0.0, 0.0},
			{0.0, 100.0, 0.0, 0.0, 0.0, 0.0},
			{0.0, 0.0, 100.0, 0.0, 0.0, 0.0},
			{0.0, 0.0, 0.0, 100.0, 0.0, 0.0},
			{0.0, 0.0, 0.0, 0.0, 100.0, 0.0},
			{0.0, 0.0, 0.0, 0.0, 0.0, 100.0}
	};

	private static final class Tracked {
		final ServerLevel level;
		Vec3 position;
		Vec3 pastVelocity2 = Vec3.ZERO;
		Vec3 pastVelocity1 = Vec3.ZERO;
		Vec3 velocity = Vec3.ZERO;   // blocks per tick, from the last two updates

		Tracked(ServerLevel level, Vec3 position) {
			this.level = level;
			this.position = position;
		}
	}
	
	// gemini created this function
	public static double[][] multiply(double[][] matrixA, double[][] matrixB) {
        int rowsA = matrixA.length;
        int colsA = matrixA[0].length;
        int rowsB = matrixB.length;
        int colsB = matrixB[0].length;

        // Check if multiplication is mathematically possible
        if (colsA != rowsB) {
            throw new IllegalArgumentException(
                "Columns in Matrix A must equal rows in Matrix B."
            );
        }

        // Resulting matrix has dimensions: rowsA x colsB
        double[][] result = new double[rowsA][colsB];

        // Perform multiplication
        for (int i = 0; i < rowsA; i++) {
            for (int j = 0; j < colsB; j++) {
                for (int k = 0; k < colsA; k++) {
                    result[i][j] += matrixA[i][k] * matrixB[k][j];
                }
            }
        }

        return result;
	}

	private static final Map<UUID, Tracked> pigs = new LinkedHashMap<>();

	/** Spawns a pig and starts tracking it. Pigs keep their normal AI, so they wander. */
	public static UUID spawn(ServerLevel level, double x, double y, double z) {
		Pig pig = new Pig(EntityType.PIG, level);
		pig.setPos(x, y+2, z);
		// pig.setNoAi(true);   // uncomment to keep pigs standing still
		level.addFreshEntity(pig);
		pigs.put(pig.getUUID(), new Tracked(level, pig.position()));
		return pig.getUUID();
	}

	/** Refreshes every tracked position. Pigs that died or were removed are dropped. */
	public static void update() {
		Iterator<Map.Entry<UUID, Tracked>> it = pigs.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<UUID, Tracked> e = it.next();
			Entity pig = e.getValue().level.getEntity(e.getKey());
			if (pig == null || !pig.isAlive()) {
				it.remove();
			} else {
				Tracked t = e.getValue();
				Vec3 now = pig.position();
				t.pastVelocity2 = t.pastVelocity1.add(0,0,0);
				t.pastVelocity1 = t.velocity.add(0,0,0); // i think life hack for cloning... potentially unneccesasaary
				t.velocity = now.subtract(t.position);   // moved since the last update = blocks per tick
				t.position = now;
				if (learning) {
					double[][] vel = {{t.velocity.x}, {t.velocity.z}};
					learnVelocities.add(vel);
				}
			}
		}
	}
	
	public static Vec3 calcPosition(Vec3 initPos, Vec3 initVelocity, Vec3 currVelocity) {
		double x = initPos.x + (currVelocity.x - initVelocity.x)/2;
		double z = initPos.z + (currVelocity.z - initVelocity.z)/2;
		
		return new Vec3(x, 0, z);
	}
	
	private static Vec3[] getPigHorizon(Tracked t, int H) {
		// change to add random noise
		// change to use calc position not just adding the new velocity
		Vec3[] out = new Vec3[H];
		double hist[] = {t.velocity.x, t.velocity.z,t.pastVelocity1.x,t.pastVelocity1.z,t.pastVelocity2.x,t.pastVelocity2.z};
		double px = t.position.x, pz= t.position.z;
		for (int h = 0; h < H; h++) {
            double nx = 0.0, nz= 0.0;
            for (int k = 0; k < 6; k++) {
                nx += W[0][k] * hist[k];
                nz += W[1][k] * hist[k];
            }
            px += (hist[0] - nx)/2;
            pz += (hist[1] - nz)/2;
            out[h] = new Vec3(px, t.position.y, pz);
            System.arraycopy(hist, 0, hist, 2, 4);
            hist[0] = nx;
            hist[1] = nz;
		}
		return out;
	}
	public static boolean withinRadius(Vec3 pos1, Vec3 pos2) {
		
		return (Math.hypot(pos1.x, pos2.x) < 13 && Math.hypot(pos1.z,  pos2.z) < 13);
	}
	
	public static ArrayList<Vec3[]> pigPositions(Vec3 villagerPos, int h){
		ArrayList<Vec3[]> out  = new ArrayList<>();
		for (Map.Entry<UUID, Tracked> e : pigs.entrySet()) {
			if (!withinRadius(e.getValue().position, villagerPos)) {
				continue;
			}
			out.add(getPigHorizon(e.getValue(), h));
		}
		
		return out;
	}

	/** Latest known position of each tracked pig, in the order they were spawned. */
	public static Map<UUID, Vec3> positions() {
		Map<UUID, Vec3> out = new LinkedHashMap<>();
		for (Map.Entry<UUID, Tracked> e : pigs.entrySet()) {
			out.put(e.getKey(), e.getValue().position);
		}
		return out;
	}
	
	public static void learnWeights() {
		double lambda = 1.0;
		double[][] prediction = {{0}, {0}};
		int n = learnVelocities.size();
		for (int i = 15; i < (int) (n * 0.75); i++) {
			if (learnVelocities.get(i)[0][0] < 0.001 && learnVelocities.get(i)[0][0] > -0.001 && learnVelocities.get(i)[1][0] < 0.001 && learnVelocities.get(i)[1][0] > -0.001) {
				continue;
			}
			double[][] x = {
					{learnVelocities.get(i-1)[0][0]}, 
					{learnVelocities.get(i-1)[1][0]},
					{learnVelocities.get(i-2)[0][0]}, 
					{learnVelocities.get(i-2)[1][0]},
					{learnVelocities.get(i-3)[0][0]}, 
					{learnVelocities.get(i-3)[1][0]}
			};
			double[][] x_t = {
					{learnVelocities.get(i-1)[0][0], learnVelocities.get(i-1)[1][0], learnVelocities.get(i-2)[0][0], learnVelocities.get(i-2)[1][0], learnVelocities.get(i-3)[0][0], learnVelocities.get(i-3)[1][0]}
			};
			prediction = multiply(W, x);
			
			double[][] error = {
					{learnVelocities.get(i)[0][0] - prediction[0][0]}, {learnVelocities.get(i)[1][0] - prediction[1][0]}
			};
			
			double[][] gain = multiply(P, x);
			double[][] temp = multiply(x_t, P);
			double[][] temp2 = multiply(temp, x);
			for (int j = 0; j < gain.length; j++) {
				for (int k = 0; k < gain[j].length; k++) {
					gain[j][k] = gain[j][k] / (lambda+temp2[0][0]);
				}
			}
			double[][] gain_t = {
					{gain[0][0], gain[1][0], gain[2][0], gain[3][0], gain[4][0], gain[5][0]}
			};
			double[][] w_update = multiply(error, gain_t);
			double[][] p_update = multiply(gain, temp);
			
			for (int j = 0; j < W.length; j++) {
				for (int k = 0; k < W[j].length; k++) {
					W[j][k] = W[j][k] + w_update[j][k];
				}
			}
			
			for (int j = 0; j < P.length; j++) {
				for (int k = 0; k < P[j].length; k++) {
					P[j][k] = (P[j][k] - p_update[j][k]) / lambda;
				}
			}
		}
		testModels();
	}
	
	// claude wrote this test, I just edited it a bit for variable names etc.
	static final int H = 20;                 // forecast horizon in ticks
    static final int STRIDE = 5;             // spacing between test start points
    static final double MOVING = 0.001;      // speed threshold, blocks/tick

    public static void testModels() {
        int n = learnVelocities.size();
        int split = (int) (n * 0.75);

        double[][] learned = new double[2][6];
        for (int j = 0; j < 2; j++) learned[j] = W[j].clone();

        double[][] decayed = new double[2][6];
        for (int j = 0; j < 2; j++) decayed[j] = W_saved[j].clone();
        decayed[0][0] = 0.97;
        decayed[1][1] = 0.97;
        
        System.out.println("decayed=" + decayed[0][0]);
        System.out.println("constant=" + W_saved[0][0]);

        String[] names = {"constant velocity", "decayed (0.97)", "learned"};
        double[][][] models = {W_saved, decayed, learned};

        double[][][] sse = new double[3][2][H];   // [model][0 = all, 1 = moving only][horizon]
        int[] count = new int[2];
 
        for (int i = split; i + H < n; i += STRIDE) {
            boolean moving = false;
            for (int k = 1; k <= 3; k++) {
                double vx = learnVelocities.get(i - k)[0][0], vz = learnVelocities.get(i - k)[1][0];
                if (Math.abs(vx) > MOVING || Math.abs(vz) > MOVING) moving = true;
            }
            count[0]++;
            if (moving) count[1]++;

            for (int m = 0; m < 3; m++) {
                double[] hist = new double[6];       // [vx1, vz1, vx2, vz2, vx3, vz3]
                for (int k = 0; k < 3; k++) {
                    hist[2 * k]     = learnVelocities.get(i - 1 - k)[0][0];
                    hist[2 * k + 1] = learnVelocities.get(i - 1 - k)[1][0];
                }
                double px = 0, pz = 0, ax = 0, az = 0;   // displacement since the position at i-1
                for (int h = 0; h < H; h++) {
                    double nx = 0, nz = 0;
                    for (int k = 0; k < 6; k++) {
                        nx += models[m][0][k] * hist[k];
                        nz += models[m][1][k] * hist[k];
                    }
                    px += nx;  pz += nz;
                    ax += learnVelocities.get(i + h)[0][0];
                    az += learnVelocities.get(i + h)[1][0];
                    double e2 = (px - ax) * (px - ax) + (pz - az) * (pz - az);
                    sse[m][0][h] += e2;
                    if (moving) sse[m][1][h] += e2;
                    // feed the prediction back in as the newest lag
                    System.arraycopy(hist, 0, hist, 2, 4);
                    hist[0] = nx;  hist[1] = nz;
                }
            }
        }

        System.out.println("samples=" + n + " train=" + split + " test starts=" + count[0] + " (moving " + count[1] + ")");
        int[] horizons = {1, 5, 10, 20};
        for (int s = 0; s < 2; s++) {
            System.out.println(s == 0 ? "\nAll starts, RMSE in blocks:" : "\nMoving starts only, RMSE in blocks:");
            System.out.printf("%-20s", "ticks ahead");
            for (int h : horizons) System.out.printf("%10d", h);
            System.out.println();
            for (int m = 0; m < 3; m++) {
                System.out.printf("%-20s", names[m]);
                for (int h : horizons) System.out.printf("%10.4f", Math.sqrt(sse[m][s][h - 1] / Math.max(1, count[s])));
                System.out.println();
            }
        }
    }
	

	/**
	 * Latest velocity of each tracked pig, in blocks per tick (the same units the villager model uses).
	 * It is the change in position over the last server tick, so it is zero until a pig has been
	 * updated twice, and its y part is noisy while a pig falls or hops.
	 */
	public static Map<UUID, Vec3> velocities() {
		Map<UUID, Vec3> out = new LinkedHashMap<>();
		for (Map.Entry<UUID, Tracked> e : pigs.entrySet()) {
			out.put(e.getKey(), e.getValue().velocity);
		}
		return out;
	}

	/** Removes every tracked pig from the world and stops tracking them. */
	public static void killAll() {
		for (Map.Entry<UUID, Tracked> e : pigs.entrySet()) {
			Entity pig = e.getValue().level.getEntity(e.getKey());
			if (pig != null) {
				pig.kill();
			}
		}
		pigs.clear();
	}

	private static String format(Vec3 p) {
		return String.format("(%.2f, %.2f, %.2f)", p.x, p.y, p.z);
	}

	private static String shortId(UUID id) {
		return id.toString().substring(0, 8);
	}

	@SubscribeEvent
	public static void onServerTick(TickEvent.ServerTickEvent event) {
		if (event.phase != TickEvent.Phase.END) return;
		update();
		
		//uncomment to do learning
//		if (learning){
//			if (learnVelocities.size() > 3000) {
//				learning = false;
//				learnWeights();
//			}
//		}
	}

	@SubscribeEvent
	public static void onRegisterCommands(RegisterCommandsEvent event) {
		event.getDispatcher().register(
			Commands.literal("spawnPig")
				.requires(source -> source.hasPermission(2))
				.then(Commands.argument("x", DoubleArgumentType.doubleArg())
					.then(Commands.argument("y", DoubleArgumentType.doubleArg())
						.then(Commands.argument("z", DoubleArgumentType.doubleArg())
							.executes(context -> {
								double x = DoubleArgumentType.getDouble(context, "x");
								double y = DoubleArgumentType.getDouble(context, "y");
								double z = DoubleArgumentType.getDouble(context, "z");
								for (int i = 0; i < 30; i++) {
									UUID id = spawn(context.getSource().getLevel(), x, y, z);
									context.getSource().sendSuccess(new TextComponent(
										"Spawned pig " + shortId(id) + " at " + format(new Vec3(x, y, z))), false);
								}
								return 1;
							})
						)
					)
				)
		);
		event.getDispatcher().register(
			Commands.literal("pigPositions")
				.requires(source -> source.hasPermission(2))
				.executes(context -> {
					if (pigs.isEmpty()) {
						context.getSource().sendSuccess(new TextComponent("No pigs tracked"), false);
						return 1;
					}
					for (Map.Entry<UUID, Tracked> e : pigs.entrySet()) {
						Vec3 v = e.getValue().velocity;
						double speed = v.length();
						context.getSource().sendSuccess(new TextComponent(
							"Pig " + shortId(e.getKey()) + " at " + format(e.getValue().position)
							+ ", velocity " + format(v) + " blocks/tick (speed "
							+ String.format("%.3f", speed) + " = " + String.format("%.2f", speed * 20) + " blocks/s)"), false);
					}
					return 1;
				})
		);
		event.getDispatcher().register(
			Commands.literal("killPigs")
				.requires(source -> source.hasPermission(2))
				.executes(context -> {
					int count = pigs.size();
					killAll();
					context.getSource().sendSuccess(new TextComponent("Removed " + count + " pig(s)"), false);
					return 1;
				})
		);
		event.getDispatcher().register(
				Commands.literal("learnWeights")
					.requires(source -> source.hasPermission(2))
					.executes(context -> {
	                	ServerLevel level = context.getSource().getLevel();
						int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, -30, -30) + 1;
						spawn(level, -30, y, -30);
						learning = true;
						return 1;
					})
			);
		event.getDispatcher().register(
				Commands.literal("getWeights")
					.requires(source -> source.hasPermission(2))
					.executes(context -> {
	                	if (learning) {
	                		context.getSource().sendSuccess(new TextComponent("still learning " + learnVelocities.size()), false);
	                	}
	                	else {
	                		context.getSource().sendSuccess(new TextComponent("W = [" + W[0][0] + ", " + W[0][1] + ", " + W[0][2] + ", "  + W[0][3] + ", " + W[0][4] + ", " + W[0][5] + " "), false);
	                		context.getSource().sendSuccess(new TextComponent("     " + W[1][0] + ", " + W[1][1] + ", " + W[1][2] + ", "  + W[1][3] + ", " + W[1][4] + ", " + W[1][5] + "] "), false);
	                		
	                		context.getSource().sendSuccess(new TextComponent("P = [" + P[0][0] + ", " + P[0][1] + ", " + P[0][2] + ", "  + P[0][3] + ", " + P[0][4] + ", " + P[0][5] + " "), false);
	                		context.getSource().sendSuccess(new TextComponent("     " + P[1][0] + ", " + P[1][1] + ", " + P[1][2] + ", "  + P[1][3] + ", " + P[1][4] + ", " + P[1][5] + "] "), false);
	                		context.getSource().sendSuccess(new TextComponent("     " + P[2][0] + ", " + P[2][1] + ", " + P[2][2] + ", "  + P[2][3] + ", " + P[2][4] + ", " + P[2][5] + "] "), false);
	                		context.getSource().sendSuccess(new TextComponent("     " + P[3][0] + ", " + P[3][1] + ", " + P[3][2] + ", "  + P[3][3] + ", " + P[3][4] + ", " + P[3][5] + "] "), false);
	                		context.getSource().sendSuccess(new TextComponent("     " + P[4][0] + ", " + P[4][1] + ", " + P[4][2] + ", "  + P[4][3] + ", " + P[4][4] + ", " + P[4][5] + "] "), false);
	                		context.getSource().sendSuccess(new TextComponent("     " + P[5][0] + ", " + P[5][1] + ", " + P[5][2] + ", "  + P[5][3] + ", " + P[5][4] + ", " + P[5][5] + "] "), false);
	                		killAll();
	                	}
	                	return 1;
					})
			);
	}
}