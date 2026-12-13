package adris.altoclef.util.helpers;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import java.util.*;
import java.util.function.Function;

/** A short escape on existing terrain. No action here may mine, bridge, or jump into a shaft. */
public final class LavaEscapeRoute {
    private static final int MAX_STEPS = 9;
    public record Route(BlockPos next, BlockPos end, boolean water) {}
    private record Node(BlockPos pos, BlockPos next, int steps, int cost) {}

    private LavaEscapeRoute() {}

    public static Route find(Function<BlockPos, BlockState> blocks, BlockPos start, boolean inLava) {

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingInt(Node::cost).thenComparingInt(Node::steps));
        Map<BlockPos, Integer> cost = new HashMap<>();
        Map<BlockPos, Boolean> hazard = new HashMap<>();
        open.add(new Node(start, null, 0, 0));
        cost.put(start, 0);
        Route dryExit = null;
        while (!open.isEmpty()) {
            Node node = open.remove();
            if (node.cost != cost.get(node.pos)) continue;
            if (node.next != null) {
                if (LavaNavigationGuard.water(blocks.apply(node.pos))) {
                    return new Route(node.next, node.pos, true);
                }
                if (dryExit == null && !unsafe(blocks, hazard, node.pos)) {
                    dryExit = new Route(node.next, node.pos, false);
                    // Still inside lava: do not swim through a whole pool to reach water on the far side.
                    if (inLava && node.cost > 18) return dryExit;
                }
            }
            if (node.steps >= MAX_STEPS || (inLava && dryExit != null && node.cost > 18)) continue;
            for (Direction d : Direction.Plane.HORIZONTAL) for (int height : new int[]{0, 1, -1}) {
                BlockPos side = node.pos.relative(d);
                BlockPos next = side.above(height);
                BlockState ground = blocks.apply(next.below());
                boolean wet = LavaNavigationGuard.water(blocks.apply(next));
                boolean lava = LavaNavigationGuard.lava(blocks.apply(next)) || LavaNavigationGuard.lava(blocks.apply(next.above()));
                boolean fromLava = node.next == null ? inLava : LavaNavigationGuard.lava(blocks.apply(node.pos))
                        || LavaNavigationGuard.lava(blocks.apply(node.pos.above()));
                if (!open(blocks.apply(next), fromLava) || !open(blocks.apply(next.above()), fromLava)) continue;
                if (height == 1 && !open(blocks.apply(node.pos.above(2)), fromLava)) continue;
                if (height == -1 && !open(blocks.apply(side.above()), fromLava)) continue;
                if (!wet && !lava && (ground == null || ground.is(Blocks.BRITTLE_ICE) || !ground.isSolidRender() || !ground.getFluidState().isEmpty())) continue;
                boolean risk = unsafe(blocks, hazard, next);
                if (risk && !fromLava && !unsafe(blocks, hazard, node.pos)) continue;
                int score = node.cost + 1 + (height == 1 ? 1 : 0) + (lava ? 6 : risk ? 2 : 0);
                if (score >= cost.getOrDefault(next, Integer.MAX_VALUE)) continue;
                cost.put(next, score);
                open.add(new Node(next, node.next == null ? next : node.next, node.steps + 1, score));
            }
        }
        return inLava || unsafe(blocks, hazard, start) ? dryExit : null;
    }

    private static boolean unsafe(Function<BlockPos, BlockState> blocks, Map<BlockPos, Boolean> hazard, BlockPos p) {
        return hazard.computeIfAbsent(p, q -> LavaNavigationGuard.reaches(blocks, q))
                || hazard.computeIfAbsent(p.above(), q -> LavaNavigationGuard.reaches(blocks, q));
    }

    private static boolean open(BlockState state, boolean lavaAllowed) {
        // Waterlogged solid blocks are not swim-through space.
        return state != null && (state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.BUBBLE_COLUMN)
                || (lavaAllowed && LavaNavigationGuard.lava(state)));
    }
}
