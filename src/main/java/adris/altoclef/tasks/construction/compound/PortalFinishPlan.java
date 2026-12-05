package adris.altoclef.tasks.construction.compound;

import adris.altoclef.util.helpers.LavaNavigationGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/** Keep the casting mold except for the shortest opening needed on the bank side. */
public final class PortalFinishPlan {
    public record Entrance(BlockPos inside, BlockPos bank, List<BlockPos> clear) {}

    private PortalFinishPlan() {}

    public static Entrance entrance(PortalCastPlan plan, Function<BlockPos, BlockState> world,
                                    Predicate<BlockPos> removable, BlockPos player) {
        Entrance best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int x = 0; x <= 1; x++) {
            BlockPos inside = plan.at(x, 0, 0);
            BlockPos bank = plan.at(x, 1, -1), rear = plan.at(x, 1, -2);
            if (!dryInside(world, inside)) continue;
            List<BlockPos> clear = new ArrayList<>();
            if (!passage(world, removable, bank, clear) || !passage(world, removable, rear, clear)) continue;
            if (!(dryFloor(world, plan.at(x, 1, -3)) || dryFloor(world, plan.at(x - 1, 1, -2))
                    || dryFloor(world, plan.at(x + 1, 1, -2)) || player.equals(bank) || player.equals(rear)
                    || player.equals(inside))) continue;

            // Forecast with just the chosen opening removed. Do not break a wall that would admit lava.
            Function<BlockPos, BlockState> after = p -> clear.contains(p) ? Blocks.AIR.defaultBlockState() : world.apply(p);
            if (!dryInside(after, inside) || !safeColumn(after, bank) || !safeColumn(after, rear)) continue;
            double distance = bank.distSqr(player);
            if (best == null || clear.size() < best.clear().size()
                    || (clear.size() == best.clear().size() && distance < bestDistance)) {
                best = new Entrance(inside, bank, List.copyOf(clear));
                bestDistance = distance;
            }
        }
        return best;
    }

    public static boolean dryInside(Function<BlockPos, BlockState> world, BlockPos p) {
        BlockState floor = world.apply(p.below());
        return floor != null && floor.is(Blocks.OBSIDIAN) && safeColumn(world, p);
    }

    private static boolean safeColumn(Function<BlockPos, BlockState> world, BlockPos p) {
        return air(world, p) && air(world, p.above()) && !LavaNavigationGuard.reaches(world, p)
                && !LavaNavigationGuard.reaches(world, p.above());
    }

    private static boolean passage(Function<BlockPos, BlockState> world, Predicate<BlockPos> removable,
                                   BlockPos p, List<BlockPos> clear) {
        BlockState floor = world.apply(p.below());
        if (floor == null || !PortalCastPlan.fullBlock(floor)) return false;
        // Remove headroom first; leave the top of the mold and the other lane untouched.
        for (BlockPos cell : List.of(p.above(), p)) {
            BlockState state = world.apply(cell);
            if (state == null) return false;
            if (state.isAir()) continue;
            if (!removable.test(cell) || !state.getFluidState().isEmpty()) return false;
            clear.add(cell);
        }
        return true;
    }

    private static boolean dryFloor(Function<BlockPos, BlockState> world, BlockPos p) {
        BlockState floor = world.apply(p.below());
        return floor != null && PortalCastPlan.fullBlock(floor) && safeColumn(world, p);
    }

    private static boolean air(Function<BlockPos, BlockState> world, BlockPos p) {
        BlockState b = world.apply(p);
        return b != null && b.isAir();
    }
}
