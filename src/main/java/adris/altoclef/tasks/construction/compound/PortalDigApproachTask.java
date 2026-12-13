package adris.altoclef.tasks.construction.compound;

import adris.altoclef.AltoClef;
import adris.altoclef.tasksystem.ITaskRequiresGrounded;
import adris.altoclef.tasksystem.Task;
import baritone.api.pathing.goals.GoalBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

/** Reach an exact dry XYZ. No horizontal fallback, auto-boat, or mining straight down. */
final class PortalDigApproachTask extends Task implements ITaskRequiresGrounded {
    private final BlockPos stand;
    private final GoalBlock goal;
    private final boolean walkingOnly;
    private int nextRequestTick;

    PortalDigApproachTask(BlockPos stand, boolean walkingOnly) {
        this.stand = stand;
        this.walkingOnly = walkingOnly;
        goal = new GoalBlock(stand);
    }

    @Override
    protected void onStart(AltoClef mod) {
        mod.getClientBaritone().getPathingBehavior().forceCancel();
        mod.getBehaviour().push();
        mod.getBehaviour().requireSafeDigDescent();
        if (walkingOnly) {
            mod.getBehaviour().avoidBlockBreaking(p -> true);
            mod.getBehaviour().avoidBlockPlacing(p -> true);
        }
        mod.getBehaviour().avoidWalkingThrough(p -> PortalLavaSurvey.state(
                q -> ConstructNetherPortalBucketTask.loadedBlock(mod, q), p).is(Blocks.LAVA));
    }

    @Override
    protected Task onTick(AltoClef mod) {
        var process = mod.getClientBaritone().getCustomGoalProcess();
        int tick = mod.getPlayer().tickCount;
        if (!process.isActive() && tick >= nextRequestTick && !isFinished(mod)
                && mod.getClientBaritone().getPathingBehavior().isSafeToCancel()) {
            process.setGoalAndPath(goal);
            nextRequestTick = tick + 20;
        }
        return null;
    }

    @Override
    public boolean isFinished(AltoClef mod) {
        return mod.getPlayer().onGround() && !mod.getPlayer().isInWater() && stand.equals(mod.getPlayer().blockPosition());
    }

    @Override
    protected void onStop(AltoClef mod, Task interruptTask) {
        mod.getClientBaritone().getCustomGoalProcess().onLostControl();
        mod.getClientBaritone().getPathingBehavior().forceCancel();
        mod.getBehaviour().pop();
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof PortalDigApproachTask task && stand.equals(task.stand) && walkingOnly == task.walkingOnly;
    }

    @Override
    protected String toDebugString() {
        return (walkingOnly ? "Walk to dry portal waypoint " : "Dig a safe route to portal bank ") + stand.toShortString();
    }
}
