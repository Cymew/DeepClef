package adris.altoclef.util.helpers;

import adris.altoclef.AltoClef;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Conservative short-horizon envelope, not a replica of server fluid tick order.
 * Reverse search follows upstream connections: sideways and up, never down.
 * Solid barriers and water stop lava; unknown chunks don't invent fluid sources.
 */
public final class LavaNavigationGuard {
    private static final Direction[] UPSTREAM = {Direction.UP, Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int HORIZON = 4;
    private volatile View view;

    private record View(ClientLevel level, Function<BlockPos, BlockState> blocks,
                        Map<BlockPos, Boolean> wet, Map<BlockPos, Boolean> breach, Map<Long, Boolean> sections) {}
    private record Probe(BlockPos pos, int steps) {}

    public void observe(AltoClef mod) {
        var level = mod.level();
        view = level == null ? null : new View(level, p -> level.isOutsideBuildHeight(p) || !level.hasChunkAt(p)
                ? null : level.getBlockState(p), new ConcurrentHashMap<>(), new ConcurrentHashMap<>(), new ConcurrentHashMap<>());
    }

    public boolean hazardous(BlockPos pos) {
        View v = view;
        return v != null && cached(v.wet, pos, p -> hasLavaSections(v, p) && reaches(v.blocks, p));
    }

    public boolean opensLava(BlockPos pos) {
        View v = view;
        return v != null && cached(v.breach, pos, p -> opensLava(v.blocks, p));
    }

    private static boolean hasLavaSections(View v, BlockPos p) {
        for (int x = (p.getX() - HORIZON) >> 4; x <= (p.getX() + HORIZON) >> 4; x++)
            for (int z = (p.getZ() - HORIZON) >> 4; z <= (p.getZ() + HORIZON) >> 4; z++)
                for (int y = p.getY() >> 4; y <= (p.getY() + HORIZON) >> 4; y++) {
                    final int cx = x, cy = y, cz = z;
                    if (v.sections.computeIfAbsent(SectionPos.asLong(cx, cy, cz), key -> {
                        var chunk = v.level.getChunkSource().getChunkNow(cx, cz);
                        if (chunk == null) return false;
                        int index = cy - chunk.getMinSectionY();
                        var sections = chunk.getSections();
                        return index >= 0 && index < sections.length && sections[index] != null
                                && sections[index].maybeHas(LavaNavigationGuard::lava);
                    })) return true;
                }
        return false;
    }

    private static boolean cached(Map<BlockPos, Boolean> cache, BlockPos pos,
                                  Function<BlockPos, Boolean> compute) {
        // Baritone may check far beyond the next few moves on a worker; cap the per-tick memo.
        return cache.size() < 4096 ? cache.computeIfAbsent(pos.immutable(), compute) : compute.apply(pos);
    }

    public static boolean lava(BlockState b) {
        return b != null && (b.is(Blocks.LAVA) || b.getFluidState().is(FluidTags.LAVA));
    }

    public static boolean water(BlockState b) {
        return b != null && (b.is(Blocks.WATER) || b.getFluidState().is(FluidTags.WATER));
    }

    private static boolean permeable(BlockState b) {
        return b != null && !water(b) && (b.isAir() || b.canBeReplaced());
    }

    public static boolean reaches(Function<BlockPos, BlockState> world, BlockPos pos) {
        return reaches(world, pos, HORIZON);
    }

    private static boolean reaches(Function<BlockPos, BlockState> world, BlockPos pos, int horizon) {
        BlockState initial = world.apply(pos);
        if (lava(initial)) return true;
        if (!permeable(initial)) return false;
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<Probe> queue = new ArrayDeque<>();
        visited.add(pos.immutable());
        queue.add(new Probe(pos.immutable(), 0));
        while (!queue.isEmpty()) {
            Probe from = queue.removeFirst();
            for (Direction d : UPSTREAM) {
                BlockPos next = from.pos.relative(d);
                if (!visited.add(next)) continue;
                BlockState state = world.apply(next);
                if (lava(state)) return true;
                if (from.steps + 1 < horizon && permeable(state)) queue.addLast(new Probe(next, from.steps + 1));
            }
        }
        return false;
    }

    public static boolean opensLava(Function<BlockPos, BlockState> world, BlockPos pos) {
        BlockState barrier = world.apply(pos);
        if (barrier == null || barrier.isAir() || lava(barrier) || water(barrier) || barrier.canBeReplaced()) return false;
        // Only prevent opening immediate pocket walls; don't ban mining the entire vicinity.
        for (Direction d : UPSTREAM) if (lava(world.apply(pos.relative(d)))) return true;
        return false;
    }

    /** Recheck the active path as terrain updates, even when it was calculated in an earlier tick. */
    public void recheckPath(AltoClef mod) {
        if (view == null || mod.getPlayer().isInLava()) return;
        var behavior = mod.getClientBaritone().getPathingBehavior();
        var executor = behavior.getCurrent();
        if (executor == null) return;
        var path = executor.getPath().positions();
        BlockPos feet = mod.getPlayer().blockPosition();
        int start = Math.max(0, executor.getPosition() + 1);
        for (int i = start; i < Math.min(path.size(), start + 4); i++) {
            BlockPos step = path.get(i);
            if (step.equals(feet)) continue;
            if (mod.level().getBlockState(step.below()).is(Blocks.BRITTLE_ICE)
                    || hazardous(step) || hazardous(step.above())) {
                behavior.forceCancel();
                return;
            }
        }
    }
}
