package adris.altoclef.portal;

import adris.altoclef.tasks.construction.compound.PortalCastPlan;
import adris.altoclef.tasks.construction.compound.PortalFinishPlan;
import adris.altoclef.tasks.construction.PortalBucketTask;
import adris.altoclef.util.helpers.LavaNavigationGuard;
import adris.altoclef.util.helpers.LavaEscapeRoute;
import adris.altoclef.tasks.construction.compound.PortalLavaSurvey;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import sun.misc.Unsafe;

import java.lang.reflect.Method;
import java.util.*;

/** Runs vanilla water ticks and lava contact conversion on an in-memory block grid.
 * No client, network or user save is opened. Navigation remains an in-game test concern.
 */
public final class PortalCastingRegression {
    private static int checks;
    private static Method lavaContact;
    private static Unsafe unsafe;

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe) field.get(null);
        var bindTags = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
        bindTags.setAccessible(true);
        bindTags.invoke(BuiltInRegistries.FLUID.wrapAsHolder(Fluids.WATER), List.of(FluidTags.WATER));
        bindTags.invoke(BuiltInRegistries.FLUID.wrapAsHolder(Fluids.LAVA), List.of(FluidTags.LAVA));
        // These are the only washed-away block types present in the fixture.
        for (var b : List.of(Blocks.AIR, Blocks.WATER, Blocks.LAVA)) {
            bindTags.invoke(BuiltInRegistries.BLOCK.wrapAsHolder(b), List.of(BlockTags.WASHED_AWAY_BY_FLUIDS));
        }
        bindTags.invoke(BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OBSIDIAN), List.of(BlockTags.NETHER_PORTAL_FRAME));
        lavaContact = LiquidBlock.class.getDeclaredMethod("shouldSpreadLiquid", Level.class, BlockPos.class, BlockState.class);
        lavaContact.setAccessible(true);
        miningThroughWater();
        undergroundSurvey();
        pondAboveDeepBank();
        flowHazardsAndEscape();
        for (Direction face : List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST)) {
            for (int depth : new int[]{1, 2, 4}) run(face, depth, true);
            run(face, 3, true); // Mixed bottom: one natural obsidian, one block to cast.
            run(face, 1, false);
        }
        System.out.println("Portal casting checks passed: " + checks);
    }

    private static void pondAboveDeepBank() {
        BlockPos pond = new BlockPos(-56, 62, -173);
        BlockPos bank = new BlockPos(-51, -54, -175);
        var water = Blocks.WATER.defaultBlockState();
        var rock = Blocks.STONE.defaultBlockState();
        var air = Blocks.AIR.defaultBlockState();
        java.util.function.Function<BlockPos, BlockState> world = p -> {
            if (p.getY() > 62) return air;
            if (p.getY() >= 60 && Math.abs(p.getX() - pond.getX()) <= 3
                    && Math.abs(p.getZ() - pond.getZ()) <= 3) return water;
            if (p.getY() == 61) return Blocks.GRASS_BLOCK.defaultBlockState();
            return p.getY() == 62 ? air : rock;
        };
        check(PortalLavaSurvey.nextDescent(world, pond, bank, p -> false) == null,
                "a water column cannot start a staircase");
        check(PortalLavaSurvey.avoidMining(world, pond.below(3)), "do not breach an aquifer from below");
        BlockPos exit = PortalLavaSurvey.dryExit(world, pond, p -> false);
        check(exit != null && PortalLavaSurvey.dryStand(world, exit), "leave pond on dry ground");
        BlockPos alternate = PortalLavaSurvey.dryExit(world, pond, exit::equals);
        check(alternate != null && !alternate.equals(exit), "failed exit is not immediately reused");
        check(PortalLavaSurvey.dryExit(p -> null, pond, p -> false) == null, "no speculative unloaded exit");
        BlockPos feet = exit;
        for (int i = 0; i < 25 && !feet.equals(bank); i++) {
            BlockPos next = PortalLavaSurvey.nextDescent(world, feet, bank, p -> false);
            check(next != null && next.getY() < feet.getY() && feet.getY() - next.getY() <= 10,
                    "each segment makes bounded vertical progress");
            check(next.equals(bank) || next.getX() != feet.getX() || next.getZ() != feet.getZ(),
                    "stair waypoint is offset from the previous column");
            feet = next;
        }
        check(feet.equals(bank), "staged descent reaches the original bank elevation");
        check(!PortalBucketTask.safeCastingStand(p -> p.equals(exit.below())
                ? Blocks.BRITTLE_ICE.defaultBlockState() : air, exit, p -> false, null), "no scooping from brittle ice");
    }

    private static void flowHazardsAndEscape() {
        var cells = new HashMap<BlockPos, BlockState>();
        BlockState rock = Blocks.STONE.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
        BlockState lava = Blocks.LAVA.defaultBlockState(), water = Blocks.WATER.defaultBlockState();
        var at = (java.util.function.Function<BlockPos, BlockState>) p -> cells.getOrDefault(p, air);
        BlockPos scoop = new BlockPos(0, 10, 0);
        BlockPos bank = scoop.north().above();
        cells.put(scoop.below(), rock);
        cells.put(scoop.east(), lava);
        cells.put(bank.below(), rock);
        check(LavaNavigationGuard.reaches(at, scoop), "temporarily empty bucket hole is in the lava envelope");
        check(LavaNavigationGuard.reaches(at, scoop.west().west()), "horizontal spread includes short chained flow");
        check(LavaNavigationGuard.reaches(at, scoop.east().below()), "lava can fall into an apparently empty step");
        check(!LavaNavigationGuard.reaches(at, scoop.east().above()), "lava does not flow upward");
        check(!PortalBucketTask.safeCastingStand(at, scoop, p -> false, null), "bucket candidate rejects the refill hole");
        check(PortalBucketTask.safeCastingStand(at, bank, p -> false, null), "raised dry bank is still usable");
        check(!PortalBucketTask.safeCastingStand(at, bank, p -> false, bank.east()), "pending pour is previewed before taking a stance");
        cells.put(scoop.east(), air);
        check(!PortalBucketTask.safeCastingStand(at, scoop, scoop::equals, null), "known scooped pool cells remain reserved when the flow is temporarily gone");
        cells.put(scoop.east(), lava);
        cells.put(scoop, rock);
        check(!LavaNavigationGuard.reaches(at, scoop) && LavaNavigationGuard.opensLava(at, scoop), "solid wall blocks flow until mined");
        cells.put(scoop, water);
        check(!LavaNavigationGuard.reaches(at, scoop), "existing water is not marked as lava");
        var corridor = new HashMap<BlockPos, BlockState>();
        BlockPos start = new BlockPos(0, 20, 0);
        for (int x = 0; x <= 4; x++) {
            corridor.put(start.east(x).below(), rock);
            corridor.put(start.east(x), air);
            corridor.put(start.east(x).above(), air);
        }
        corridor.put(start.east(3), water);
        corridor.put(start.below(), rock);
        var known = (java.util.function.Function<BlockPos, BlockState>) corridor::get;
        var route = LavaEscapeRoute.find(known, start, false);
        check(route != null && route.water() && route.next().equals(start.east()), "burning on shore prefers connected water without breaking rock below");
        corridor.put(start.east(), rock);
        check(LavaEscapeRoute.find(known, start, false) == null, "visible but walled water does not cause a dig");
        corridor.put(start.east(), lava);
        check(LavaEscapeRoute.find(known, start, false) == null, "burning on dry land does not walk back through lava");
        corridor.put(start, lava);
        corridor.put(start.east(), water);
        route = LavaEscapeRoute.find(known, start, true);
        check(route != null && route.water() && route.next().equals(start.east()), "inside lava takes the existing adjacent water exit");
    }

    private static void undergroundSurvey() throws Exception {
        Grid world = (Grid) unsafe.allocateInstance(Grid.class);
        world.blocks = new HashMap<>();
        BlockPos surface = new BlockPos(-2, 72, -1);
        PortalCastPlan sample = new PortalCastPlan(new BlockPos(-4, -48, -1), Direction.SOUTH, true);
        List<BlockPos> pool = new ArrayList<>();
        for (int x = -7; x <= 7; x++) for (int z = -8; z <= 9; z++) {
            world.raw(sample.at(x, -2, z), Blocks.DEEPSLATE.defaultBlockState());
            world.raw(sample.at(x, -1, z), Blocks.DEEPSLATE.defaultBlockState());
            if (z >= 0 && z <= 3 && x >= -2 && x <= 3) {
                BlockPos source = sample.at(x, 0, z);
                world.raw(source, Blocks.LAVA.defaultBlockState());
                pool.add(source);
            } else {
                world.raw(sample.at(x, 0, z), Blocks.DEEPSLATE.defaultBlockState());
            }
        }

        // The source lies near negative coordinates across a chunk boundary. Populate only loaded chunks.
        Map<net.minecraft.world.level.ChunkPos, SurveyChunk> loaded = new HashMap<>();
        for (BlockPos source : pool) {
            var chunkPos = new net.minecraft.world.level.ChunkPos(source.getX() >> 4, source.getZ() >> 4);
            var chunk = loaded.get(chunkPos);
            if (chunk == null) {
                chunk = (SurveyChunk) unsafe.allocateInstance(SurveyChunk.class);
                chunk.sections = new net.minecraft.world.level.chunk.LevelChunkSection[24];
                // Non-lava sections must be skipped without reading their individual cells.
                var air = (SurveySection) unsafe.allocateInstance(SurveySection.class);
                air.cells = Map.of();
                chunk.sections[7] = air;
                loaded.put(chunkPos, chunk);
            }
            int index = (source.getY() >> 4) + 4;
            var section = (SurveySection) chunk.sections[index];
            if (section == null) {
                section = (SurveySection) unsafe.allocateInstance(SurveySection.class);
                section.cells = new HashMap<>();
                chunk.sections[index] = section;
            }
            section.cells.put(new BlockPos(source.getX() & 15, source.getY() & 15, source.getZ() & 15),
                    Blocks.LAVA.defaultBlockState());
        }
        java.util.function.BiFunction<Integer, Integer, net.minecraft.world.level.chunk.LevelChunk> chunks =
                (x, z) -> loaded.get(new net.minecraft.world.level.ChunkPos(x, z));
        check(PortalLavaSurvey.scan(surface, 32, 48, 96, chunks, world::getBlockState).isEmpty(),
                "old surface-height window misses deep lava");
        var sources = PortalLavaSurvey.scan(surface, 32, -64, 96, chunks, world::getBlockState);
        check(new HashSet<>(sources).equals(new HashSet<>(pool)), "loaded sections find every source at y=-48");
        check(loaded.get(new net.minecraft.world.level.ChunkPos(pool.getFirst().getX() >> 4, pool.getFirst().getZ() >> 4)).sections[7]
                instanceof SurveySection section && section.reads == 0, "non-lava palettes are skipped");
        check(PortalLavaSurvey.scan(surface, 32, -64, 96, (x,z) -> null, world::getBlockState).isEmpty(),
                "scanner never treats unloaded chunks as observations");
        var site = PortalLavaSurvey.select(surface, sources, world::getBlockState, p -> false);
        check(site != null && site.plan().poolEdge, "prefer a ready underground shore over excavation");
        check(site.stand().getY() == -47 && !pool.contains(site.stand().below())
                && PortalLavaSurvey.dryStand(world::getBlockState, site.stand()), "target is exact dry footing, not the pool or surface");
        var alternate = PortalLavaSurvey.select(surface, sources, world::getBlockState, site.stand()::equals);
        check(alternate != null && !alternate.stand().equals(site.stand()), "failed approach selects another stand");
        check(PortalLavaSurvey.select(surface, sources.subList(0, 2), world::getBlockState, p -> false) == null,
                "a couple of source cells are not enough to cast a portal");
        check(PortalLavaSurvey.avoidMining(world::getBlockState, pool.getFirst().below())
                && PortalLavaSurvey.avoidMining(world::getBlockState, pool.getFirst().above()),
                "do not breach above or below lava");
        BlockPos blocked = sample.at(6, 5, -7);
        world.raw(blocked, Blocks.DEEPSLATE.defaultBlockState());
        check(!PortalLavaSurvey.avoidMining(world::getBlockState, blocked), "unconnected dry rock can be tunnelled");
        check(PortalLavaSurvey.avoidMining(p -> p.equals(blocked.north()) ? null : world.getBlockState(p), blocked),
                "unknown chunk boundary is not mined through");
        world.raw(blocked.above(), Blocks.LAVA.defaultBlockState().setValue(LiquidBlock.LEVEL, 3));
        check(PortalLavaSurvey.avoidMining(world::getBlockState, blocked), "flowing lava is also hazardous");

        for (int x = -8; x <= 8; x++) for (int z = -8; z <= 9; z++) {
            world.raw(sample.at(x, 3, z), Blocks.DEEPSLATE.defaultBlockState());
            world.raw(sample.at(x, 4, z), Blocks.DEEPSLATE.defaultBlockState());
        }
        var cramped = PortalLavaSurvey.select(surface, sources, world::getBlockState, p -> false);
        check(cramped != null && !cramped.plan().poolEdge && !cramped.clearance().isEmpty(),
                "low cave ceiling can use an explicitly planned flat dry chamber");
        BlockPos plannedCut = cramped.clearance().getFirst();
        world.raw(plannedCut.above(), Blocks.WATER.defaultBlockState());
        check(!PortalLavaSurvey.safeClearance(world::getBlockState, plannedCut),
                "changed chamber is rechecked; do not open a new water or lava pocket");
        check(!PortalLavaSurvey.dryStand(p -> p.equals(cramped.stand().below()) ? null : world.getBlockState(p),
                cramped.stand()), "unloaded footing is not assumed to be solid");
    }

    private static final class SurveyChunk extends net.minecraft.world.level.chunk.LevelChunk {
        net.minecraft.world.level.chunk.LevelChunkSection[] sections;
        private SurveyChunk() { super((Level) null, null); }
        @Override public net.minecraft.world.level.chunk.LevelChunkSection[] getSections() { return sections; }
        @Override public int getSectionYFromSectionIndex(int i) { return i - 4; }
    }

    private static final class SurveySection extends net.minecraft.world.level.chunk.LevelChunkSection {
        Map<BlockPos, BlockState> cells;
        int reads;
        private SurveySection() { super((net.minecraft.world.level.chunk.PalettedContainerFactory) null); }
        @Override public boolean maybeHas(java.util.function.Predicate<BlockState> condition) {
            return cells.values().stream().anyMatch(condition);
        }
        @Override public BlockState getBlockState(int x, int y, int z) {
            reads++;
            return cells.getOrDefault(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
        }
    }

    private static void miningThroughWater() throws Exception {
        Grid world = (Grid) unsafe.allocateInstance(Grid.class);
        world.blocks = new HashMap<>();
        BlockPos stone = new BlockPos(0, 0, 0);
        world.raw(stone, Blocks.STONE.defaultBlockState());
        world.raw(stone.above(), Blocks.WATER.defaultBlockState());
        Vec3 eye = new Vec3(.5, 3, .5);
        for (var fluid : List.of(ClipContext.Fluid.SOURCE_ONLY, ClipContext.Fluid.NONE)) {
            var hit = world.clip(new ClipContext(eye, new Vec3(.5, .5, .5), ClipContext.Block.OUTLINE,
                    fluid, net.minecraft.world.phys.shapes.CollisionContext.empty()));
            check(hit.getBlockPos().equals(fluid == ClipContext.Fluid.NONE ? stone : stone.above()),
                    "mining ray bypasses the water source that blocks a bucket ray");
        }
        check(!adris.altoclef.tasks.construction.DestroyBlockTask.isClearedState(Blocks.STONE.defaultBlockState()), "stone still needs mining");
        check(adris.altoclef.tasks.construction.DestroyBlockTask.isClearedState(Blocks.WATER.defaultBlockState()), "water-filled mined hole is complete");
        check(adris.altoclef.tasks.construction.DestroyBlockTask.isClearedState(Blocks.AIR.defaultBlockState()), "dry mined hole is complete");
        check(!adris.altoclef.tasks.construction.DestroyBlockTask.isClearedState(Blocks.OAK_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true)), "waterlogged solid still needs mining");
        // A stone lip blocks the player's view, while the opposite bank sees into the wet hole.
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
            if (x != 0 || z != 0) world.raw(new BlockPos(x, 1, z), Blocks.STONE.defaultBlockState());
        }
        world.raw(new BlockPos(0, 2, -1), Blocks.STONE.defaultBlockState());
        BlockPos player = new BlockPos(0, 2, -2);
        var blocked = world.clip(new ClipContext(Vec3.atBottomCenterOf(player).add(0,1.62,0), Vec3.atCenterOf(stone),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
        check(!blocked.getBlockPos().equals(stone), "original position cannot see stone behind lip");
        BlockPos stand = adris.altoclef.tasks.construction.DestroyBlockTask.findMiningStand(world, stone, player, 4.5);
        check(stand != null && !stand.equals(player), "choose a different visible mining stance across water");
        for (Direction side : Direction.values()) world.raw(stone.relative(side), Blocks.STONE.defaultBlockState());
        check(adris.altoclef.tasks.construction.DestroyBlockTask.findMiningStand(world, stone, player, 4.5) == null,
                "do not pretend to see a completely enclosed stone");
    }

    private static void run(Direction face, int depth, boolean shore) throws Exception {
        var plan = new PortalCastPlan(new BlockPos(31, 64, -17), face, shore);
        Grid world = (Grid) unsafe.allocateInstance(Grid.class);
        world.blocks = new HashMap<>();
        world.rules = new GameRules(FeatureFlags.VANILLA_SET);
        world.randomSource = RandomSource.create(1);
        for (int x = -10; x <= 10; x++) for (int z = -10; z <= 14; z++) {
            for (int y = -6; y <= 0; y++) {
                boolean pool = shore && x >= -3 && x <= 5 && z >= 0 && z <= 8 && y > -depth;
                world.raw(plan.at(x, y, z), pool ? Blocks.LAVA.defaultBlockState() : Blocks.STONE.defaultBlockState());
            }
        }
        if (depth == 3) {
            world.raw(plan.at(0, -1, 0), Blocks.STONE.defaultBlockState());
            world.raw(plan.at(0, -2, 0), Blocks.STONE.defaultBlockState());
        }
        if (!shore) {
            for (int x = 5; x <= 9; x++) for (int z = 3; z <= 8; z++) {
                world.raw(plan.at(x, 0, z), Blocks.LAVA.defaultBlockState());
            }
        }
        check(plan.fits(world::getBlockState), "site accepted " + face + " depth=" + depth + " shore=" + shore);
        int pours = plan.poursNeededAfterPriming(world::getBlockState);
        check(pours == (shore ? depth == 3 ? 7 : depth > 1 ? 6 : 8 : 10), "reuse budget");
        List<BlockPos> supply = world.blocks.entrySet().stream()
                .filter(e -> PortalCastPlan.lavaSource(e.getValue()) && world.getBlockState(e.getKey().above()).isAir())
                .map(Map.Entry::getKey).filter(p -> !plan.primedCells().contains(p)).toList();
        check(plan.hasEnoughLava(supply, world::getBlockState), "adequate supply accepted");
        check(!plan.hasEnoughLava(supply.subList(0, pours - 1), world::getBlockState), "one source short rejected");
        check(plan.hasEnoughLava(supply.subList(0, pours), world::getBlockState), "exact supply accepted");
        check(!plan.hasEnoughLava(Collections.nCopies(pours, supply.getFirst()), world::getBlockState), "duplicate sources not counted twice");
        BlockState originalFloor = world.getBlockState(plan.at(0, -1, 0));
        world.raw(plan.at(0, -1, 0), Blocks.BEDROCK.defaultBlockState());
        check(!plan.fits(world::getBlockState), "unbreakable bottom rejected");
        world.raw(plan.at(0, -1, 0), originalFloor);
        world.raw(plan.at(0, 3, 0), Blocks.STONE.defaultBlockState());
        check(!plan.fits(world::getBlockState), "low ceiling rejected");
        world.raw(plan.at(0, 3, 0), Blocks.AIR.defaultBlockState());
        world.raw(plan.at(0, 0, -2), Blocks.AIR.defaultBlockState());
        check(!plan.fits(world::getBlockState), "hole behind the water source rejected");
        world.raw(plan.at(0, 0, -2), Blocks.STONE.defaultBlockState());
        if (shore) {
            world.setBlockAndUpdate(plan.starter(), Blocks.DIRT.defaultBlockState());
            world.setBlockAndUpdate(plan.primerWater(), Blocks.WATER.defaultBlockState());
            world.settle();
            world.setBlockAndUpdate(plan.starter(), Blocks.AIR.defaultBlockState());
            world.settle();
            check(world.getBlockState(plan.at(-1, 0, 0)).is(Blocks.OBSIDIAN), "left side primed");
            check(world.getBlockState(plan.at(2, 0, 0)).is(Blocks.OBSIDIAN), "right side primed");
            world.setBlockAndUpdate(plan.primerWater(), Blocks.AIR.defaultBlockState());
            world.settle();
        } else {
            for (int x = 0; x < 2; x++) world.setBlockAndUpdate(plan.at(x, 0, 0), Blocks.AIR.defaultBlockState());
        }
        Set<BlockPos> reserve = new HashSet<>();
        // Budget/keep the exposed supply. Cooling covered lava beside a mixed-depth
        // bottom is harmless and must not be confused with flooding the surface pool.
        world.blocks.forEach((p, s) -> { if (s.is(Blocks.LAVA) && world.getBlockState(p.above()).isAir()) reserve.add(p); });
        for (BlockPos p : plan.mold()) world.setBlockAndUpdate(p, Blocks.DIRT.defaultBlockState());
        world.setBlockAndUpdate(plan.waterSource(), Blocks.WATER.defaultBlockState());
        world.settle();
        int actualPours = 0;
        for (var placement : plan.frame()) {
            check(placement.support().relative(placement.face()).equals(placement.target()), "face targets correct cell");
            BlockPos pos = placement.target();
            if (world.getBlockState(pos).is(Blocks.OBSIDIAN)) continue;
            if (!world.getBlockState(pos).getFluidState().isEmpty() || world.getBlockState(pos).isAir()) {
                // Water is replaced by the bucket, with adjacent flowing water left intact.
            } else {
                world.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                world.settle();
            }
            check(PortalCastPlan.fullBlock(world.getBlockState(placement.support())), "casting face exists");
            check(PortalCastPlan.facesFor(placement, world::getBlockState).stream()
                    .anyMatch(p -> reachable(world, p.support(), p.face(), false)),
                    "dry standing position can reach casting face " + face + " depth=" + depth + " target=" + pos);
            check(wet(world, pos), "target has adjacent water " + pos + " local face=" + face);
            BlockPos take = reserve.stream().filter(p -> PortalCastPlan.lavaSource(world.getBlockState(p))
                    && world.getBlockState(p.above()).isAir() && reachable(world, p, null, true))
                    .findFirst().orElseThrow(() -> new AssertionError("no lava reachable from dry bank at " + pos));
            world.setBlockAndUpdate(take, Blocks.AIR.defaultBlockState());
            reserve.remove(take);
            world.setBlockAndUpdate(pos, Blocks.LAVA.defaultBlockState());
            world.settle();
            check(world.getBlockState(pos).is(Blocks.OBSIDIAN), "native lava contact produced obsidian");
            check(world.getFluidState(plan.waterSource()).isSource(), "water source preserved");
            actualPours++;
        }
        check(actualPours == pours, "no redundant lava pours");
        check(reachable(world, plan.waterSource(), null, true), "completed frame still permits water recovery");
        for (BlockPos p : reserve) check(world.getBlockState(p).is(Blocks.LAVA), "water did not flood remaining pool " + p);
        world.setBlockAndUpdate(plan.waterSource(), Blocks.AIR.defaultBlockState());
        world.settle();
        for (BlockPos p : plan.interior()) check(world.getBlockState(p).isAir(), "portal interior drains completely");
        for (var p : plan.frame()) check(world.getBlockState(p.target()).is(Blocks.OBSIDIAN), "ten final frame blocks");
        var finish = PortalFinishPlan.entrance(plan, world::getBlockState, plan.mold()::contains, plan.at(0, 1, -4));
        check(finish != null && finish.inside().equals(plan.at(0, 0, 0)), "choose less obstructed lane");
        check(new HashSet<>(finish.clear()).equals(Set.of(plan.at(0, 1, -2), plan.at(0, 2, -2))),
                "remove only two blocks of doorway headroom, not the mold");
        check(PortalFinishPlan.entrance(plan, world::getBlockState, p -> false, plan.at(0, 1, -4)) == null,
                "never choose a natural wall as a mold obstruction");
        for (BlockPos p : finish.clear()) world.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
        check(PortalFinishPlan.entrance(plan, world::getBlockState, plan.mold()::contains, plan.at(0, 1, -4))
                .clear().isEmpty(), "no additional work when doorway is open");
        for (BlockPos p : plan.mold()) {
            if (!finish.clear().contains(p)) check(PortalCastPlan.fullBlock(world.getBlockState(p)), "keep nonblocking mold");
        }
        BlockPos ignition = finish.inside();
        Vec3 eye = Vec3.atBottomCenterOf(ignition).add(0, 1.62, 0);
        var down = world.clip(new ClipContext(eye, eye.add(0, -4.5, 0), ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
        check(down.getBlockPos().equals(ignition.below()) && down.getDirection() == Direction.UP,
                "look straight down from inside and hit the top of the obsidian");
        check(PortalFinishPlan.dryInside(world::getBlockState, ignition), "inside footing accepted before ignition");
        world.raw(ignition.above(), Blocks.WATER.defaultBlockState());
        check(!PortalFinishPlan.dryInside(world::getBlockState, ignition), "wet head space blocks ignition");
        world.raw(ignition.above(), Blocks.AIR.defaultBlockState());
        var vanillaShape = net.minecraft.world.level.portal.PortalShape.findEmptyPortalShape(
                world, ignition, plan.right.getAxis());
        check(vanillaShape.isPresent(), "vanilla validates the portal with the remaining mold in place");
        vanillaShape.orElseThrow().createPortalBlocks(world);
        check(plan.interior().stream().allMatch(p -> world.getBlockState(p).is(Blocks.NETHER_PORTAL)),
                "all six interior blocks become a portal with the mold still in place");
        // Reject unsupported banks and low ceilings, in every rotation.
        Grid emptySite = (Grid) unsafe.allocateInstance(Grid.class);
        emptySite.blocks = new HashMap<>();
        check(!plan.fits(emptySite::getBlockState), "floating site rejected");
        System.out.println("PASS " + face + " " + (shore ? "pool depth " + depth : "flat ground") + ", pours=" + actualPours);
    }

    private static boolean wet(Grid world, BlockPos pos) {
        for (Direction d : Direction.values()) if (d != Direction.DOWN
                && world.getBlockState(pos.relative(d)).is(Blocks.WATER)) return true;
        return false;
    }

    private static boolean reachable(Grid world, BlockPos click, Direction side, boolean pickup) {
        Vec3 point = Vec3.atCenterOf(click);
        if (side != null) point = point.add(Vec3.atLowerCornerOf(side.getUnitVec3i()).scale(.5));
        for (BlockPos p : BlockPos.betweenClosed(click.offset(-4,-3,-4), click.offset(4,2,4))) {
            if (!PortalBucketTask.safeCastingStand(world::getBlockState, p, q -> false,
                    side == null ? null : click.relative(side))) continue;
            Vec3 eye = Vec3.atBottomCenterOf(p).add(0,1.62,0);
            Vec3 delta = point.subtract(eye);
            if (delta.length() > 4.35) continue;
            var hit = world.clip(new ClipContext(eye, point.add(delta.normalize().scale(.02)), ClipContext.Block.OUTLINE,
                    pickup ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE, net.minecraft.world.phys.shapes.CollisionContext.empty()));
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(click)
                    && (side == null || hit.getDirection() == side)) return true;
        }
        return false;
    }

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    /** Constructor is never called: only the block/fluid API used by vanilla ticks is backed. */
    public static final class Grid extends ServerLevel {
        Map<BlockPos, BlockState> blocks;
        GameRules rules;
        RandomSource randomSource;
        long changes;
        private Grid() { super(null, null, null, null, null, null, List.of(), false); }
        void raw(BlockPos p, BlockState state) { blocks.put(p.immutable(), state); }
        @Override public BlockState getBlockState(BlockPos p) { return blocks.getOrDefault(p, Blocks.AIR.defaultBlockState()); }
        @Override public FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
        @Override public int getMinY() { return -64; }
        @Override public GameRules getGameRules() { return rules; }
        @Override public RandomSource getRandom() { return randomSource; }
        @Override public boolean setBlock(BlockPos p, BlockState state, int flags, int recursion) {
            if (getBlockState(p) == state) return false;
            raw(p, state);
            changes++;
            react(p);
            for (Direction d : Direction.values()) react(p.relative(d));
            return true;
        }
        void react(BlockPos p) {
            if (!getBlockState(p).is(Blocks.LAVA)) return;
            try { lavaContact.invoke(Blocks.LAVA, this, p, getBlockState(p)); }
            catch (Exception e) { throw new RuntimeException(e); }
        }
        @Override public void scheduleTick(BlockPos p, Fluid fluid, int delay) {}
        @Override public void levelEvent(Entity entity, int type, BlockPos p, int data) {}
        void settle() {
            for (int round = 0; round < 100; round++) {
                long before = changes;
                List<BlockPos> water = blocks.entrySet().stream().filter(e -> e.getValue().is(Blocks.WATER))
                        .map(Map.Entry::getKey).sorted(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed()
                                .thenComparingInt(p -> p.getX()).thenComparingInt(p -> p.getZ())).toList();
                for (BlockPos p : water) {
                    BlockState state = getBlockState(p);
                    if (state.is(Blocks.WATER)) state.getFluidState().tick(this, p, state);
                }
                if (before == changes) return;
            }
            throw new AssertionError("Fluid grid did not settle");
        }
    }
}
