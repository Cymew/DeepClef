package adris.altoclef.tasks.construction.compound;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

/** Portal-only terrain survey. Loaded chunk data supplies targets, not claims of visibility. */
public final class PortalLavaSurvey {
    static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int MIN_UNDERGROUND_DROP = 5;
    public record Site(PortalCastPlan plan, BlockPos stand, BlockPos supply, List<BlockPos> clearance) {}

    private PortalLavaSurvey() {}

    public static List<BlockPos> scan(BlockPos center, int radius, int minY, int maxY,
                                      BiFunction<Integer, Integer, LevelChunk> loadedChunk,
                                      Function<BlockPos, BlockState> world) {
        List<BlockPos> result = new ArrayList<>();
        int x0 = center.getX() - radius, x1 = center.getX() + radius;
        int z0 = center.getZ() - radius, z1 = center.getZ() + radius;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
            LevelChunk chunk = loadedChunk.apply(cx, cz);
            if (chunk == null) continue;
            LevelChunkSection[] sections = chunk.getSections();
            int bx = cx << 4, bz = cz << 4;
            for (int i = 0; i < sections.length; i++) {
                int by = chunk.getSectionYFromSectionIndex(i) << 4;
                LevelChunkSection section = sections[i];
                if (by > maxY || by + 15 < minY || section == null
                        || !section.maybeHas(PortalCastPlan::lavaSource)) continue;
                for (int y = Math.max(0, minY - by); y <= Math.min(15, maxY - by); y++)
                    for (int x = Math.max(0, x0 - bx); x <= Math.min(15, x1 - bx); x++)
                        for (int z = Math.max(0, z0 - bz); z <= Math.min(15, z1 - bz); z++) {
                            if (!PortalCastPlan.lavaSource(section.getBlockState(x, y, z))) continue;
                            cursor.set(bx + x, by + y, bz + z);
                            if (state(world, cursor.above()).isAir()) result.add(cursor.immutable());
                        }
            }
        }
        result.sort(Comparator.comparingDouble(p -> p.distSqr(center)));
        return result;
    }

    public static Site select(BlockPos player, List<BlockPos> sources, Function<BlockPos, BlockState> world,
                              Predicate<BlockPos> failedStand) {
        // Prefer a nearby, already clear shoreline. Only excavate when ordinary sites aren't available.
        for (int pass = 0; pass < 5; pass++) {
            Set<BlockPos> tried = new HashSet<>();
            for (BlockPos lava : sources) {
                boolean nearby = player.getY() - lava.getY() <= MIN_UNDERGROUND_DROP;
                if ((pass < 2 && !nearby) || (pass >= 2 && pass < 4 && nearby)) continue;
                boolean shore = pass == 0 || pass == 2;
                if (shore) {
                    for (Direction direction : HORIZONTAL) {
                        if (!PortalCastPlan.fullBlock(state(world, lava.relative(direction.getOpposite())))) continue;
                        Site candidate = candidate(new PortalCastPlan(lava, direction, true), lava,
                                sources, world, failedStand, false);
                        if (candidate != null) return candidate;
                    }
                } else {
                    for (Direction direction : HORIZONTAL) {
                        // Only shore-facing rays yield new banks; don't try every cell inside a big lake.
                        if (lava(world, lava.relative(direction))) continue;
                        for (int distance = 2; distance <= 6; distance++) {
                            BlockPos origin = lava.relative(direction, distance);
                            if (!tried.add(origin) || !PortalCastPlan.fullBlock(state(world, origin))) continue;
                            for (Direction face : HORIZONTAL) {
                                Site candidate = candidate(new PortalCastPlan(origin, face, false), lava,
                                        sources, world, failedStand, pass == 4);
                                if (candidate != null) return candidate;
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    private static Site candidate(PortalCastPlan plan, BlockPos supply, List<BlockPos> sources,
                                  Function<BlockPos, BlockState> world, Predicate<BlockPos> failedStand,
                                  boolean allowClearance) {
        Function<BlockPos, BlockState> blocks = p -> state(world, p);
        Set<BlockPos> clearance = new LinkedHashSet<>();
        if (allowClearance) {
            // This is a small dry chamber on the bank, never an opening into a fluid pocket.
            for (int y = 1; y <= 4; y++) for (int z = -2; z <= 1; z++) for (int x = -1; x <= 2; x++) {
                BlockPos pos = plan.at(x, y, z);
                if (blocks.apply(pos).isAir()) continue;
                if (!safeClearance(world, pos)) return null;
                clearance.add(pos);
            }
            if (clearance.isEmpty()) return null;
        }
        if (!plan.fits(p -> clearance.contains(p) ? Blocks.AIR.defaultBlockState() : blocks.apply(p))
                || !plan.hasEnoughLava(sources, blocks)) return null;
        for (int x : new int[]{0, 1, -1, 2}) {
            BlockPos stand = plan.at(x, 1, -2);
            if (!failedStand.test(stand) && dryStand(world, stand)) {
                // Both bottom frame cells will be opened later. Don't uncover a fluid pocket.
                for (int frameX = 0; frameX < 2; frameX++) {
                    BlockPos bottom = plan.at(frameX, -1, 0);
                    if (!plan.poolEdge && !safeBoundary(world, bottom)) return null;
                }
                return new Site(plan, stand, supply, List.copyOf(clearance));
            }
        }
        return null;
    }

    public static boolean dryStand(Function<BlockPos, BlockState> world, BlockPos pos) {
        return state(world, pos).isAir() && state(world, pos.above()).isAir()
                && PortalCastPlan.fullBlock(state(world, pos.below()))
                && !state(world, pos.below()).is(Blocks.BRITTLE_ICE)
                && !state(world, pos.below()).is(Blocks.MAGMA_BLOCK)
                && safeBoundary(world, pos) && safeBoundary(world, pos.above());
    }

    /** Pick a loaded dry exit above the waterline before allowing any excavation. */
    public static BlockPos dryExit(Function<BlockPos, BlockState> world, BlockPos feet, Predicate<BlockPos> rejected) {
        BlockPos best = null;
        double distance = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(feet.offset(-12, 0, -12), feet.offset(12, 3, 12))) {
            double cost = feet.distSqr(p) + 4 * (p.getY() - feet.getY());
            if (cost < distance && !p.equals(feet) && !rejected.test(p) && dryStand(world, p)) {
                best = p.immutable();
                distance = cost;
            }
        }
        return best;
    }

    /** Bound each deep route to a short stair flight. Baritone still verifies every movement. */
    public static BlockPos nextDescent(Function<BlockPos, BlockState> world, BlockPos feet, BlockPos bank,
                                       Predicate<BlockPos> rejected) {
        if (feet.getY() - bank.getY() <= 10) return bank;
        BlockPos best = null;
        double score = Double.MAX_VALUE;
        for (Direction direction : HORIZONTAL) {
            steps: for (int depth = 1; depth <= 8; depth++) {
                BlockPos step = feet.relative(direction, depth).below(depth);
                BlockState floor = world.apply(step.below());
                if (floor == null || !PortalCastPlan.fullBlock(floor) || floor.is(Blocks.BRITTLE_ICE)
                        || floor.is(Blocks.MAGMA_BLOCK)) break;
                for (int height = 0; height <= 2; height++) {
                    BlockPos cut = step.above(height);
                    if (!(state(world, cut).isAir() ? safeBoundary(world, cut) : safeClearance(world, cut))) {
                        break steps;
                    }
                }
                double cost = Math.sqrt(step.distSqr(bank)) - depth;
                if (depth >= 2 && cost < score && !rejected.test(step)) {
                    best = step;
                    score = cost;
                }
            }
        }
        return best;
    }

    public static boolean safeClearance(Function<BlockPos, BlockState> world, BlockPos pos) {
        BlockState b = state(world, pos);
        boolean natural = b.is(Blocks.STONE) || b.is(Blocks.DEEPSLATE) || b.is(Blocks.TUFF)
                || b.is(Blocks.ANDESITE) || b.is(Blocks.GRANITE) || b.is(Blocks.DIORITE)
                || b.is(Blocks.CALCITE) || b.is(Blocks.DIRT) || b.is(Blocks.GRASS_BLOCK);
        return natural && safeBoundary(world, pos)
                && !(state(world, pos.above()).getBlock() instanceof net.minecraft.world.level.block.FallingBlock);
    }

    private static boolean safeBoundary(Function<BlockPos, BlockState> world, BlockPos pos) {
        if (world.apply(pos) == null || !state(world, pos).getFluidState().isEmpty()) return false;
        for (Direction face : Direction.values()) {
            BlockState neighbor = world.apply(pos.relative(face));
            if (neighbor == null || !neighbor.getFluidState().isEmpty()) return false;
        }
        return true;
    }

    /** Avoid opening either lava pockets or aquifers while cutting stairs. */
    public static boolean avoidMining(Function<BlockPos, BlockState> world, BlockPos pos) {
        return !safeBoundary(world, pos);
    }

    private static boolean lava(Function<BlockPos, BlockState> world, BlockPos pos) {
        return state(world, pos).is(Blocks.LAVA);
    }

    static BlockState state(Function<BlockPos, BlockState> world, BlockPos pos) {
        BlockState block = world.apply(pos);
        return block == null ? Blocks.BEDROCK.defaultBlockState() : block;
    }
}
