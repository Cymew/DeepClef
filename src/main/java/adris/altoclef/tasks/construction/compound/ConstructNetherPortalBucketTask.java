package adris.altoclef.tasks.construction.compound;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.tasks.construction.DestroyBlockTask;
import adris.altoclef.tasks.construction.PlaceBlockTask;
import adris.altoclef.tasks.construction.PortalBucketTask;
import adris.altoclef.tasks.movement.TimeoutWanderTask;
import adris.altoclef.tasksystem.Task;
import baritone.api.utils.Rotation;
import baritone.api.utils.input.Input;
import adris.altoclef.util.time.TimerGame;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Single-bucket shore casting: prime a drain, leave water running, then shuttle lava. */
public class ConstructNetherPortalBucketTask extends Task {
    private enum Phase { FIND_SITE, STARTER, PRIME, OPEN_DRAIN, RECOVER_PRIMER, MOLD, WATER, CAST, RECOVER_WATER, DRAIN, LIGHT, LEAVE }
    private static final int SEARCH_RADIUS = 32;
    private static final int SEARCH_ABOVE = 24;
    private static final int RETRY_TICKS = 20 * 90;
    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final Item[] BUILD_ITEMS = {Items.DIRT, Items.COBBLESTONE, Items.NETHERRACK, Items.COBBLED_DEEPSLATE};
    private final TimerGame searchTimer = new TimerGame(5);
    private final TimerGame fluidTimer = new TimerGame(0.75);
    private final TimerGame warningTimer = new TimerGame(10);
    private final TimeoutWanderTask searchWander = new TimeoutWanderTask(5);
    private volatile Phase phase = Phase.FIND_SITE;
    private volatile PortalFinishPlan.Entrance entrance;
    private BlockPos ignitionTarget;
    private boolean lit;
    private PortalCastPlan plan;
    private boolean firstSearch = true;
    private PortalLavaSurvey.Site site;
    private PortalDigApproachTask approach;
    private final Map<BlockPos, Integer> rejectedStands = new HashMap<>();
    private Object searchWorld;
    private BlockPos lastProgressPos;
    private BlockPos clearing;
    private boolean arrivedAtBank;
    private int stageStarted, lastProgressTick;
    private final Set<BlockPos> ownedMold = new HashSet<>();
    private volatile Set<BlockPos> reservedPool = Set.of();
    private BlockPos lavaTarget;
    private BlockPos lastFrame;
    private PortalBucketTask pourTask;

    @Override
    protected void onStart(AltoClef mod) {
        mod.getBlockTracker().trackBlock(Blocks.LAVA);
        mod.getBehaviour().push();
        mod.getBehaviour().addProtectedItems(Items.BUCKET, Items.WATER_BUCKET, Items.LAVA_BUCKET,
                Items.FLINT_AND_STEEL, Items.FIRE_CHARGE);
        mod.getBehaviour().avoidBlockBreaking(pos -> plan != null && (
                (plan.isFrame(pos) && block(mod, pos).is(Blocks.OBSIDIAN))
                || (plan.mold().contains(pos) && (phase.ordinal() < Phase.DRAIN.ordinal()
                        || entrance == null || !entrance.clear().contains(pos)))
                || (phase.ordinal() >= Phase.PRIME.ordinal() && phase.ordinal() <= Phase.RECOVER_WATER.ordinal()
                    && (pos.equals(plan.at(0, 0, 1)) || pos.equals(plan.at(1, 0, 1))))));
        mod.getBehaviour().avoidBlockPlacing(pos -> plan != null && plan.isFluidSpace(pos)
                && !(phase == Phase.STARTER && pos.equals(plan.starter())));
        // Navigation must not pave over the supply or mine the bank holding the water.
        mod.getBehaviour().avoidBlockPlacing(pos -> block(mod, pos).is(Blocks.LAVA)
                && !(plan != null && phase == Phase.STARTER && pos.equals(plan.starter())));
        mod.getBehaviour().avoidBlockBreaking(pos -> plan != null && plan.isBank(pos));
        mod.getBehaviour().avoidWalkingThrough(this::reservedPoolCell);
        // Protect the pool wall/floor while tunnelling; the casting phases own their own protections.
        mod.getBehaviour().avoidBlockBreaking(pos -> searchWorld == mod.level() && site != null && plan == null
                && PortalLavaSurvey.avoidMining(p -> loadedBlock(mod, p), pos));
        if (site != null && searchWorld == mod.level()) {
            stageStarted = lastProgressTick = mod.getPlayer().tickCount;
            lastProgressPos = mod.getPlayer().blockPosition();
        }
        fluidTimer.reset();
    }

    @Override
    protected Task onTick(AltoClef mod) {
        if (isFinished(mod)) return null;
        if (searchWorld != mod.level()) {
            searchWorld = mod.level();
            plan = null;
            phase = Phase.FIND_SITE;
            ownedMold.clear();
            entrance = null;
            ignitionTarget = null;
            lit = false;
            reservedPool = Set.of();
            lavaTarget = lastFrame = null;
            pourTask = null;
            rejectedStands.clear();
            resetSite();
        }
        if (plan == null) return findSite(mod);
        if (!mod.level().hasChunkAt(plan.origin)) return waiting("Waiting for the portal construction chunk to load");
        if (phase.ordinal() >= Phase.DRAIN.ordinal() && phase != Phase.LEAVE && portalLit(mod)) {
            lit = true;
            advance(Phase.LEAVE);
            return null;
        }
        setDebugState("Single-bucket portal: " + phase);
        switch (phase) {
            case STARTER -> {
                if (!PortalCastPlan.fullBlock(block(mod, plan.starter()))) return placeMold(mod, plan.starter());
                advance(Phase.PRIME);
            }
            case PRIME -> {
                if (!waterSource(mod, plan.primerWater())) {
                    return pourWater(mod, plan.primerWater(), plan.starter(), plan.right);
                }
                if (!fluidTimer.elapsed() || !block(mod, plan.at(2, 0, 0)).is(Blocks.OBSIDIAN)
                        || !block(mod, plan.at(1, 0, 1)).is(Blocks.OBSIDIAN)) return null;
                advance(Phase.OPEN_DRAIN);
            }
            case OPEN_DRAIN -> {
                if (PortalCastPlan.fullBlock(block(mod, plan.starter()))) return new DestroyBlockTask(plan.starter());
                if (!fluidTimer.elapsed() || !block(mod, plan.at(-1, 0, 0)).is(Blocks.OBSIDIAN)
                        || !block(mod, plan.at(0, 0, 1)).is(Blocks.OBSIDIAN)) return null;
                advance(Phase.RECOVER_PRIMER);
            }
            case RECOVER_PRIMER -> {
                if (waterSource(mod, plan.primerWater())) return pickupWater(mod, plan.primerWater());
                if (!has(mod, Items.WATER_BUCKET) || !fluidTimer.elapsed()) return null;
                advance(Phase.MOLD);
            }
            case MOLD -> {
                for (BlockPos channel : plan.channels()) {
                    if (block(mod, channel).is(Blocks.OBSIDIAN)) return waiting("Obsidian obstructs the water channel at " + channel.toShortString());
                    if (PortalCastPlan.fullBlock(block(mod, channel))) return new DestroyBlockTask(channel);
                }
                for (BlockPos pos : plan.mold()) {
                    if (!PortalCastPlan.fullBlock(block(mod, pos))) return placeMold(mod, pos);
                }
                advance(Phase.WATER);
            }
            case WATER -> {
                if (!waterSource(mod, plan.waterSource())) {
                    return pourWater(mod, plan.waterSource(), plan.at(-1, 3, -1), plan.right);
                }
                if (!fluidTimer.elapsed() || !water(mod, plan.at(0, 0, 0)) || !water(mod, plan.at(1, 0, 0))) return null;
                advance(Phase.CAST);
            }
            case CAST -> { return cast(mod); }
            case RECOVER_WATER -> {
                if (waterSource(mod, plan.waterSource())) return pickupWater(mod, plan.waterSource());
                if (!has(mod, Items.WATER_BUCKET)) return waiting("Waiting for recovered water bucket");
                advance(Phase.DRAIN);
            }
            case DRAIN -> {
                for (BlockPos pos : plan.interior()) {
                    BlockState state = loadedBlock(mod, pos);
                    if (state == null || !state.getFluidState().isEmpty()) return waiting("Waiting for a dry portal opening");
                    if (!state.isAir()) return new DestroyBlockTask(pos);
                }
                entrance = PortalFinishPlan.entrance(plan, p -> loadedBlock(mod, p), ownedMold::contains,
                        mod.getPlayer().blockPosition());
                if (entrance == null) return waiting("No dry bank-side entrance to this portal");
                if (!entrance.clear().isEmpty()) return new DestroyBlockTask(entrance.clear().getFirst());
                ignitionTarget = entrance.inside();
                advance(Phase.LIGHT);
                return null;
            }
            case LIGHT -> {
                if (plan.frame().stream().anyMatch(p -> !block(mod, p.target()).is(Blocks.OBSIDIAN))) {
                    advance(Phase.MOLD);
                    return null;
                }
                return igniteFromInside(mod);
            }
            case LEAVE -> {
                var player = mod.getPlayer();
                if (!inOpening(mod)) return null;
                BlockPos bank = entrance.bank();
                LookHelper.lookAt(mod, new Vec3(bank.getX() + .5, player.getEyeY(), bank.getZ() + .5));
                mod.getInputControls().hold(Input.MOVE_FORWARD);
                if (bank.getY() > player.blockPosition().getY()) mod.getInputControls().hold(Input.JUMP);
                else mod.getInputControls().release(Input.JUMP);
                return null;
            }
            default -> { }
        }
        return null;
    }

    private Task igniteFromInside(AltoClef mod) {
        var player = mod.getPlayer();
        var level = mod.level();
        BlockPos feet = player.blockPosition();
        if (ignitionTarget == null || !PortalFinishPlan.dryInside(p -> loadedBlock(mod, p), ignitionTarget)
                || PortalShape.findEmptyPortalShape(level, ignitionTarget, plan.right.getAxis()).isEmpty()) {
            return waiting("Portal opening changed; refusing to light an invalid frame");
        }
        if (!feet.equals(ignitionTarget) || !player.onGround()) {
            setDebugState("Walking into the portal opening to light it");
            return new PortalDigApproachTask(ignitionTarget, true);
        }
        if (thisOrChildSatisfies(t -> t != this && t instanceof PortalDigApproachTask && t.isActive() && !t.stopped())) return null;
        if (!fluidTimer.elapsed() || mod.getFoodChain().isTryingToEat() || player.isBlocking()
                || mod.getExtraBaritoneSettings().isInteractionPaused()) return null;

        Item tool = has(mod, Items.FLINT_AND_STEEL) ? Items.FLINT_AND_STEEL
                : has(mod, Items.FIRE_CHARGE) ? Items.FIRE_CHARGE : null;
        if (tool == null) return waiting("Missing the flint and steel or fire charge");
        if (!mod.getSlotHandler().forceEquipItem(tool)) return null;
        LookHelper.lookAt(mod, new Rotation(player.getYRot(), 90f));
        Vec3 eye = player.getEyePosition(1f);
        double range = mod.getClientBaritone().getPlayerContext().playerController().getBlockReachDistance();
        var hit = level.clip(new ClipContext(eye, eye.add(player.getViewVector(1f).scale(range)),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(feet.below())
                && hit.getDirection() == Direction.UP && block(mod, feet.below()).is(Blocks.OBSIDIAN)) {
            setDebugState("Lighting the obsidian directly beneath the player");
            mod.getInputControls().tryPress(Input.CLICK_RIGHT);
            fluidTimer.reset();
        }
        return null;
    }

    private boolean inOpening(AltoClef mod) {
        var body = mod.getPlayer().getBoundingBox();
        return plan.interior().stream().anyMatch(p -> body.intersects(new AABB(p)));
    }

    private Task findSite(AltoClef mod) {
        if (!has(mod, Items.FLINT_AND_STEEL) && !has(mod, Items.FIRE_CHARGE)) {
            return TaskCatalogue.getItemTask(Items.FLINT_AND_STEEL, 1);
        }
        if (!has(mod, Items.BUCKET) && !has(mod, Items.WATER_BUCKET) && !has(mod, Items.LAVA_BUCKET)) {
            return TaskCatalogue.getItemTask(Items.BUCKET, 1);
        }
        if (mod.getItemStorage().getItemCount(BUILD_ITEMS) < 15) return PlaceBlockTask.getMaterialTask(15);
        if (!has(mod, Items.WATER_BUCKET)) {
            if (!has(mod, Items.BUCKET)) return waiting("Bring water or an empty bucket before starting the cast");
            return TaskCatalogue.getItemTask(Items.WATER_BUCKET, 1);
        }
        if (site != null) return approachSite(mod);
        if (firstSearch || searchTimer.elapsed()) {
            firstSearch = false;
            searchTimer.reset();
            var player = mod.getPlayer();
            BlockPos feet = player.blockPosition();
            rejectedStands.values().removeIf(expiry -> expiry <= player.tickCount);
            List<BlockPos> sources = exposedSources(mod, feet, SEARCH_RADIUS,
                    mod.level().getMinY(), Math.min(mod.level().getMaxY(), feet.getY() + SEARCH_ABOVE));
            site = PortalLavaSurvey.select(feet, sources, p -> loadedBlock(mod, p), rejectedStands::containsKey);
            if (site != null) {
                approach = new PortalDigApproachTask(site.stand());
                stageStarted = lastProgressTick = player.tickCount;
                lastProgressPos = feet;
                Debug.logMessage("[DeepClef portal] verified lava at " + site.supply().toShortString()
                        + "; approaching the dry bank " + site.stand().toShortString());
                return approachSite(mod);
            }
            Debug.logMessage("[DeepClef portal] surveyed loaded chunks; no supported bank with enough exposed source lava");
        }
        setDebugState("Surveying loaded chunks for usable lava and a safe casting bank");
        return searchWander;
    }

    private Task approachSite(AltoClef mod) {
        var player = mod.getPlayer();
        BlockPos feet = player.blockPosition();
        int tick = player.tickCount;
        if (!PortalLavaSurvey.dryStand(p -> loadedBlock(mod, p), site.stand())
                || !PortalCastPlan.lavaSource(PortalLavaSurvey.state(p -> loadedBlock(mod, p), site.supply()))) {
            return rejectSite(mod, "bank or lava source changed");
        }
        if (!feet.equals(lastProgressPos)) {
            lastProgressPos = feet;
            lastProgressTick = tick;
        }
        if (tick - stageStarted > 20 * 180 || tick - lastProgressTick > 20 * 25) {
            return rejectSite(mod, "no usable route or clearing progress");
        }
        if (!arrivedAtBank) {
            if (!approach.isFinished(mod)) {
                if (feet.getY() > site.stand().getY() + 2 && !hasPickaxe(mod)) {
                    setDebugState("Getting a pickaxe for the route to underground lava");
                    // The crafting prerequisite has its own task; do not count it as a failed approach.
                    stageStarted = lastProgressTick = tick;
                    return TaskCatalogue.getItemTask(Items.STONE_PICKAXE, 1);
                }
                setDebugState("Descending to the dry lava bank at " + site.stand().toShortString());
                return approach;
            }
            arrivedAtBank = true;
            lastProgressTick = tick;
            return null; // Stop path input before clearing or casting.
        }

        for (BlockPos p : site.clearance()) {
            BlockState state = loadedBlock(mod, p);
            if (state != null && state.isAir()) continue;
            if (!PortalLavaSurvey.safeClearance(q -> loadedBlock(mod, q), p)) {
                return rejectSite(mod, "chamber is no longer dry and safe to clear");
            }
            if (!p.equals(clearing)) { clearing = p; lastProgressTick = tick; }
            if (!hasPickaxe(mod)) {
                stageStarted = lastProgressTick = tick;
                return TaskCatalogue.getItemTask(Items.STONE_PICKAXE, 1);
            }
            setDebugState("Clearing safe headroom beside the lava pool");
            return new DestroyBlockTask(p);
        }

        PortalCastPlan candidate = site.plan();
        var sources = exposedSources(mod, candidate.origin, 16);
        if (!candidate.fits(p -> PortalLavaSurvey.state(q -> loadedBlock(mod, q), p))
                || !candidate.hasEnoughLava(sources, p -> PortalLavaSurvey.state(q -> loadedBlock(mod, q), p))) {
            return rejectSite(mod, "casting footprint or lava supply changed");
        }
        var reserved = new HashSet<>(sources);
        if (candidate.poolEdge) reserved.addAll(candidate.primedCells());
        reservedPool = Set.copyOf(reserved);
        plan = candidate;
        resetSite();
        Debug.logMessage("[DeepClef portal] single bucket " + (plan.poolEdge ? "shore" : "flat-ground")
                + " cast at " + plan.origin.toShortString() + " facing " + plan.forward
                + ", remaining pours=" + plan.poursNeededAfterPriming(p -> block(mod, p)));
        advance(plan.poolEdge ? Phase.STARTER : Phase.MOLD);
        return null;
    }

    private Task rejectSite(AltoClef mod, String reason) {
        Debug.logMessage("[DeepClef portal] reselecting bank " + site.stand().toShortString() + ": " + reason);
        rejectedStands.put(site.stand(), mod.getPlayer().tickCount + RETRY_TICKS);
        resetSite();
        return null;
    }

    private void resetSite() {
        site = null;
        approach = null;
        clearing = null;
        arrivedAtBank = false;
        firstSearch = true;
    }

    private Task cast(AltoClef mod) {
        if (!waterSource(mod, plan.waterSource())) {
            if (has(mod, Items.WATER_BUCKET)) { advance(Phase.MOLD); return null; }
            if (has(mod, Items.BUCKET)) return TaskCatalogue.getItemTask(Items.WATER_BUCKET, 1);
            // Store the carried lava back in its original pool cell before reusing the bucket for water.
            if (has(mod, Items.LAVA_BUCKET) && lavaTarget != null
                    && (block(mod, lavaTarget).isAir() || block(mod, lavaTarget).is(Blocks.LAVA))) {
                for (Direction face : Direction.values()) {
                    BlockPos support = lavaTarget.relative(face.getOpposite());
                    if (PortalCastPlan.fullBlock(block(mod, support))) return bucket(Items.LAVA_BUCKET, support, face);
                }
            }
            return waiting("Casting water source missing; restore water at " + plan.waterSource().toShortString());
        }
        for (PortalCastPlan.Placement placement : plan.frame()) {
            BlockPos pos = placement.target();
            if (block(mod, pos).is(Blocks.OBSIDIAN)) continue;
            if (!pos.equals(lastFrame)) {
                lastFrame = pos;
                pourTask = null;
                fluidTimer.reset();
                Debug.logMessage("[DeepClef portal] casting frame " + pos.toShortString());
            }
            BlockState state = block(mod, pos);
            if (state.is(Blocks.LAVA)) {
                if (fluidTimer.elapsed() && !touchesWater(mod, pos) && has(mod, Items.BUCKET)) {
                    return bucket(Items.BUCKET, pos, null);
                }
                return waiting("Waiting for lava to cool at " + pos.toShortString());
            }
            if (!state.isAir() && !state.is(Blocks.WATER)) return new DestroyBlockTask(pos);
            if (!touchesWater(mod, pos)) {
                if (fluidTimer.elapsed()) advance(Phase.MOLD);
                return waiting("Restoring casting water at " + pos.toShortString());
            }
            if (!has(mod, Items.LAVA_BUCKET)) {
                if (!has(mod, Items.BUCKET)) return waiting("Waiting for the empty casting bucket");
                if (lavaTarget == null || !PortalCastPlan.lavaSource(block(mod, lavaTarget))) {
                    lavaTarget = exposedSources(mod, plan.origin, 16).stream()
                            .filter(p -> !plan.isFrame(p) && !plan.isFluidSpace(p))
                            .sorted(Comparator.comparingDouble(p -> p.distSqr(mod.getPlayer().blockPosition())))
                            .filter(p -> bucket(Items.BUCKET, p, null).hasSafeReach(mod)).findFirst().orElse(null);
                }
                if (lavaTarget == null) return waiting("No exposed lava sources remain near this portal");
                return bucket(Items.BUCKET, lavaTarget, null);
            }
            if (pourTask == null || !pourTask.canContinue(mod)) {
                pourTask = null;
                for (PortalCastPlan.Placement face : PortalCastPlan.facesFor(placement, p -> block(mod, p))) {
                    PortalBucketTask candidate = bucket(Items.LAVA_BUCKET, face.support(), face.face());
                    if (candidate.hasSafeReach(mod)) { pourTask = candidate; break; }
                }
            }
            return pourTask != null ? pourTask : waiting("No dry casting angle at " + pos.toShortString());
        }
        advance(Phase.RECOVER_WATER);
        return null;
    }

    private boolean reservedPoolCell(BlockPos p) {
        // Once scooped, its block state may briefly be air: it is still part of the pool.
        var entry = entrance;
        return reservedPool.contains(p)
                && !(phase.ordinal() >= Phase.LIGHT.ordinal() && entry != null && p.equals(entry.inside()));
    }

    private PortalBucketTask bucket(Item item, BlockPos target, Direction face) {
        return new PortalBucketTask(item, target, face, this::reservedPoolCell);
    }

    private Task placeMold(AltoClef mod, BlockPos pos) {
        for (Item item : BUILD_ITEMS) if (has(mod, item)) {
            ownedMold.add(pos);
            return new PlaceBlockTask(pos, net.minecraft.world.level.block.Block.byItem(item));
        }
        return PlaceBlockTask.getMaterialTask(15);
    }

    private Task pourWater(AltoClef mod, BlockPos target, BlockPos support, Direction face) {
        fluidTimer.reset();
        if (!has(mod, Items.WATER_BUCKET)) return waiting("Waiting for water bucket to place at " + target.toShortString());
        return bucket(Items.WATER_BUCKET, support, face);
    }

    private Task pickupWater(AltoClef mod, BlockPos source) {
        fluidTimer.reset();
        if (!has(mod, Items.BUCKET)) return waiting("Waiting for empty bucket to recover the water source");
        return bucket(Items.BUCKET, source, null);
    }

    private static List<BlockPos> exposedSources(AltoClef mod, BlockPos center, int radius) {
        return exposedSources(mod, center, radius, center.getY() - radius, center.getY() + radius);
    }

    private static List<BlockPos> exposedSources(AltoClef mod, BlockPos center, int radius, int minY, int maxY) {
        return PortalLavaSurvey.scan(center, radius, minY, maxY, mod.level().getChunkSource()::getChunkNow,
                p -> loadedBlock(mod, p));
    }

    static BlockState loadedBlock(AltoClef mod, BlockPos p) {
        var level = mod.level();
        return level == null || level.isOutsideBuildHeight(p) || !level.hasChunkAt(p) ? null : level.getBlockState(p);
    }

    private static boolean touchesWater(AltoClef mod, BlockPos pos) {
        if (water(mod, pos.above())) return true;
        for (Direction side : HORIZONTAL) if (water(mod, pos.relative(side))) return true;
        return false;
    }

    private static BlockState block(AltoClef mod, BlockPos pos) { return mod.level().getBlockState(pos); }
    private static boolean water(AltoClef mod, BlockPos pos) { return block(mod, pos).is(Blocks.WATER); }
    private static boolean waterSource(AltoClef mod, BlockPos pos) { return water(mod, pos) && block(mod, pos).getFluidState().isSource(); }
    private static boolean hasPickaxe(AltoClef mod) {
        var inv = mod.getPlayer().getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) if (inv.getItem(i).is(ItemTags.PICKAXES)) return true;
        return false;
    }

    private static boolean has(AltoClef mod, Item item) { return PortalBucketTask.hasItem(mod, item); }

    private Task waiting(String message) {
        setDebugState(message);
        if (warningTimer.elapsed()) {
            warningTimer.reset();
            Debug.logWarning("[DeepClef portal] " + message);
        }
        return null;
    }

    private void advance(Phase next) {
        phase = next;
        fluidTimer.reset();
        Debug.logMessage("[DeepClef portal] phase=" + next);
    }

    @Override
    public boolean isFinished(AltoClef mod) {
        if (!lit || mod.level() == null) return false;
        return mod.level() != searchWorld || entrance == null || !inOpening(mod);
    }

    private boolean portalLit(AltoClef mod) {
        BlockPos portal = plan.origin.above();
        if (!block(mod, portal).is(Blocks.NETHER_PORTAL)) return false;
        mod.getBlockTracker().addBlock(Blocks.NETHER_PORTAL, portal);
        return true;
    }

    @Override
    protected void onStop(AltoClef mod, Task interruptTask) {
        mod.getInputControls().release(Input.CLICK_RIGHT);
        if (phase == Phase.LEAVE) {
            mod.getInputControls().release(Input.MOVE_FORWARD);
            mod.getInputControls().release(Input.JUMP);
        }
        mod.getBlockTracker().stopTracking(Blocks.LAVA);
        mod.getBehaviour().pop();
    }

    @Override
    protected boolean isEqual(Task other) { return other instanceof ConstructNetherPortalBucketTask; }

    @Override
    protected String toDebugString() { return "Construct Nether Portal (single bucket)"; }
}
