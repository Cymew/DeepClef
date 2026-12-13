package adris.altoclef.tasks.construction;

import adris.altoclef.AltoClef;
import adris.altoclef.tasks.movement.CustomBaritoneGoalTask;
import adris.altoclef.util.helpers.LavaNavigationGuard;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.util.time.TimerGame;
import baritone.api.utils.input.Input;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.HitResult;
import java.util.Objects;

/** A single bucket operation. Never obtains another bucket after the held one changes type.
 * The owner verifies the resulting block before advancing the construction phase.
 */
public final class PortalBucketTask extends Task {
    private final Item item;
    private final BlockPos click;
    private final Direction face;
    private final TimerGame clickTimer = new TimerGame(0.4);
    private BlockPos stand;
    private final Predicate<BlockPos> restricted;
    private final Set<BlockPos> failed = new HashSet<>();
    private final TimerGame standTimer = new TimerGame(8);
    private int attempts, retryAfter;
    private BlockPos attemptFrom;
    private boolean exhausted, centering;

    public PortalBucketTask(Item item, BlockPos click, Direction face) {
        this(item, click, face, p -> false);
    }

    public PortalBucketTask(Item item, BlockPos click, Direction face, Predicate<BlockPos> restricted) {
        this.restricted = restricted;
        this.item = item;
        this.click = click;
        this.face = face;
    }

    @Override
    protected void onStart(AltoClef mod) {
        mod.getBehaviour().push();
        mod.getBehaviour().setRayTracingFluidHandling(item == Items.BUCKET
                ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE);
        clickTimer.reset();
    }

    @Override
    protected Task onTick(AltoClef mod) {
        stopCentering(mod);
        if (!hasItem(mod, item)) return null;
        if (item == Items.BUCKET && !mod.level().getFluidState(click).isSource()) return null;
        var player = mod.getPlayer();
        BlockPos feet = player.blockPosition();
        if (exhausted) {
            if (player.tickCount < retryAfter) return null;
            failed.clear();
            exhausted = false;
        }
        if (!feet.equals(attemptFrom)) {
            attemptFrom = feet;
            attempts = 0;
        }
        if (attempts >= 3 && clickTimer.elapsed()) {
            failed.add(feet);
            attempts = 0;
            stand = null;
        }
        boolean grounded = player.onGround() && !failed.contains(feet) && canStand(mod, feet);
        Vec3 eye = player.getEyePosition(1.0F);
        double range = mod.getClientBaritone().getPlayerContext().playerController().getBlockReachDistance();
        Vec3 source = grounded && item == Items.BUCKET ? sourceAim(mod, eye, range) : null;
        var reach = grounded && item != Items.BUCKET
                ? LookHelper.getReach(click, face) : java.util.Optional.<baritone.api.utils.Rotation>empty();
        if (source == null && reach.isEmpty()) {
            if (stand != null && standTimer.elapsed()) {
                failed.add(stand);
                stand = null;
            }
            if (stand == null || !canStand(mod, stand)) {
                stand = findStand(mod);
                standTimer.reset();
            }
            if (stand == null) {
                exhausted = true;
                retryAfter = player.tickCount + 40;
                setDebugState("No safe position with a clear view of the bucket target");
                return null;
            }
            if (stand.equals(feet) && grounded) {
                if (movingChild()) return null;
                Vec3 center = Vec3.atBottomCenterOf(feet);
                if (center.subtract(player.position()).horizontalDistance() < .08) {
                    failed.add(feet);
                    stand = null;
                    return null;
                }
                // GoalBlock accepts the near edge of the cell. Finish the last fraction
                // of the move on the previously checked dry block, away from the lip.
                LookHelper.lookAt(mod, center.add(0, player.getEyeY() - player.getY(), 0));
                mod.getInputControls().hold(Input.SNEAK);
                mod.getInputControls().hold(Input.MOVE_FORWARD);
                centering = true;
                return null;
            }
            return new BankApproach(stand);
        }
        // Stop the movement child before using its view/input for an interaction.
        if (movingChild()) return null;
        if (mod.getFoodChain().isTryingToEat() || mod.getPlayer().isBlocking()
                || mod.getExtraBaritoneSettings().isInteractionPaused()) return null;
        mod.getClientBaritone().getCustomGoalProcess().onLostControl();
        if (!mod.getSlotHandler().forceEquipItem(item)) return null;
        if (source != null) LookHelper.lookAt(mod, source);
        else LookHelper.lookAt(mod, reach.orElseThrow());
        // Check the actual view and face, not merely a reachable planned rotation.
        if (clickTimer.elapsed()) {
            if (hits(mod, eye, eye.add(player.getViewVector(1.0F).scale(range)))) {
                mod.getInputControls().tryPress(Input.CLICK_RIGHT);
            }
            attempts++;
            clickTimer.reset();
        }
        return null;
    }

    private boolean movingChild() {
        return thisOrChildSatisfies(t -> t != this && t.isActive() && !t.stopped());
    }

    private void stopCentering(AltoClef mod) {
        if (!centering) return;
        mod.getInputControls().release(Input.MOVE_FORWARD);
        mod.getInputControls().release(Input.SNEAK);
        centering = false;
    }

    private Vec3 sourceAim(AltoClef mod, Vec3 eye, double range) {
        // The bank can hide the centre of the source while its top remains visible.
        Vec3 point = Vec3.atCenterOf(click).add(0, .32, 0);
        if (point.distanceTo(eye) <= range - .1 && hits(mod, eye, point)) return point;
        point = Vec3.atCenterOf(click);
        return point.distanceTo(eye) <= range - .1 && hits(mod, eye, point) ? point : null;
    }

    public boolean exhausted() { return exhausted; }

    public boolean hasSafeReach(AltoClef mod) { return findStand(mod) != null; }

    public boolean canContinue(AltoClef mod) {
        return face != null && mod.level().getBlockState(click).isSolidRender()
                && (stand == null ? failed.isEmpty() || hasSafeReach(mod) : canStand(mod, stand));
    }

    private BlockPos findStand(AltoClef mod) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        Vec3 point = Vec3.atCenterOf(click);
        if (face != null) point = point.add(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5));
        double range = mod.getClientBaritone().getPlayerContext().playerController().getBlockReachDistance();
        for (BlockPos p : BlockPos.betweenClosed(click.offset(-4, -3, -4), click.offset(4, 2, 4))) {
            if (failed.contains(p) || !canStand(mod, p)) continue;
            Vec3 eye = Vec3.atBottomCenterOf(p).add(0, 1.62, 0);
            Vec3 ray = point.subtract(eye);
            if (item == Items.BUCKET) {
                if (sourceAim(mod, eye, range) == null) continue;
            } else if (ray.length() > range - 0.15 || !hits(mod, eye, point.add(ray.normalize().scale(0.02)))) continue;
            double distance = p.distSqr(mod.getPlayer().blockPosition());
            if (item == Items.BUCKET) distance += .4 * p.distSqr(click);
            if (distance < bestDistance) { bestDistance = distance; best = p.immutable(); }
        }
        return best;
    }

    private boolean canStand(AltoClef mod, BlockPos p) {
        var level = mod.level();
        Function<BlockPos, BlockState> world = q -> level.isOutsideBuildHeight(q) || !level.hasChunkAt(q)
                ? null : level.getBlockState(q);
        BlockPos pendingLava = item == Items.LAVA_BUCKET && face != null ? click.relative(face) : null;
        return safeCastingStand(world, p, restricted, pendingLava);
    }

    public static boolean safeCastingStand(Function<BlockPos, BlockState> world, BlockPos p,
                                           Predicate<BlockPos> restricted, BlockPos pendingLava) {
        var feet = world.apply(p);
        var head = world.apply(p.above());
        var floor = world.apply(p.below());
        if (feet == null || !feet.isAir() || head == null || !head.isAir()
                || floor == null || !floor.isSolidRender() || !floor.getFluidState().isEmpty()
                || floor.is(Blocks.BRITTLE_ICE) || floor.is(Blocks.MAGMA_BLOCK)
                || restricted.test(p) || restricted.test(p.above())) return false;
        Function<BlockPos, BlockState> forecast = pendingLava == null ? world
                : q -> pendingLava.equals(q) ? Blocks.LAVA.defaultBlockState() : world.apply(q);
        return !LavaNavigationGuard.reaches(forecast, p) && !LavaNavigationGuard.reaches(forecast, p.above());
    }

    private static final class BankApproach extends CustomBaritoneGoalTask {
        private final BlockPos stand;
        BankApproach(BlockPos stand) { super(false); this.stand = stand; }
        @Override protected Goal newGoal(AltoClef mod) { return new GoalBlock(stand); }
        @Override protected boolean isEqual(Task other) {
            return other instanceof BankApproach move && stand.equals(move.stand);
        }
        @Override protected String toDebugString() { return "Move along dry bank to " + stand.toShortString(); }
    }

    private boolean hits(AltoClef mod, Vec3 eye, Vec3 end) {
        var hit = mod.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
                item == Items.BUCKET ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE, mod.getPlayer()));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(click)
                && (face == null || hit.getDirection() == face);
    }

    /** Bypass the storage tracker's one-tick bucket lag after use. */
    public static boolean hasItem(AltoClef mod, Item item) {
        var inventory = mod.getPlayer().getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).is(item)) return true;
        }
        return false;
    }

    @Override
    protected void onStop(AltoClef mod, Task interruptTask) {
        stopCentering(mod);
        mod.getInputControls().release(Input.CLICK_RIGHT);
        mod.getBehaviour().pop();
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof PortalBucketTask task && task.item == item
                && task.click.equals(click) && Objects.equals(task.face, face);
    }

    @Override
    protected String toDebugString() { return "Portal bucket " + item + " at " + click.toShortString(); }
}
