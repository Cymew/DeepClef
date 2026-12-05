package adris.altoclef.tasks.movement;

import adris.altoclef.AltoClef;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.helpers.LavaEscapeRoute;
import adris.altoclef.util.helpers.LookHelper;
import baritone.api.utils.input.Input;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

public final class EscapeFromLavaTask extends Task {
    private BlockPos sampledAt;
    private LavaEscapeRoute.Route route;
    private int nextProbe;

    @Override
    protected void onStart(AltoClef mod) {
        mod.getFoodChain().shouldStop(true);
        mod.getClientBaritone().getExploreProcess().onLostControl();
        mod.getClientBaritone().getCustomGoalProcess().onLostControl();
        mod.getClientBaritone().getPathingBehavior().forceCancel();
        sampledAt = null;
    }

    @Override
    protected Task onTick(AltoClef mod) {
        var player = mod.getPlayer();
        BlockPos feet = player.blockPosition();
        if (player.isInWater() || isFinished(mod)) {
            release(mod);
            return null;
        }
        if (!feet.equals(sampledAt) || player.tickCount >= nextProbe) {
            sampledAt = feet;
            route = LavaEscapeRoute.find(p -> block(mod, p), feet, player.isInLava());
            nextProbe = player.tickCount + 4;
        }

        if (route == null) {
            mod.getInputControls().release(Input.MOVE_FORWARD);
            // Rise toward the surface if submerged. Never start a speculative downward dig.
            if (player.isInLava()) mod.getInputControls().hold(Input.JUMP);
            else mod.getInputControls().release(Input.JUMP);
            setDebugState("No verified escape step; not digging");
            return null;
        }

        BlockPos next = route.next();
        LookHelper.lookAt(mod, new Vec3(next.getX() + .5, player.getEyeY(), next.getZ() + .5));
        mod.getInputControls().hold(Input.MOVE_FORWARD);
        if (player.isInLava() || next.getY() > feet.getY()) mod.getInputControls().hold(Input.JUMP);
        else mod.getInputControls().release(Input.JUMP);
        setDebugState(route.water() ? "Using reachable water to extinguish fire" : "Escaping to a dry bank");
        return null;
    }

    private static BlockState block(AltoClef mod, BlockPos p) {
        var level = mod.level();
        return level == null || level.isOutsideBuildHeight(p) || !level.hasChunkAt(p) ? null : level.getBlockState(p);
    }

    private static void release(AltoClef mod) {
        mod.getInputControls().release(Input.JUMP);
        mod.getInputControls().release(Input.MOVE_FORWARD);
    }

    @Override
    protected void onStop(AltoClef mod, Task interruptTask) {
        mod.getFoodChain().shouldStop(false);
        release(mod);
    }

    @Override
    protected boolean isEqual(Task other) { return other instanceof EscapeFromLavaTask; }

    @Override
    public boolean isFinished(AltoClef mod) {
        return !mod.getPlayer().isInLava() && !mod.getPlayer().isOnFire();
    }

    @Override
    protected String toDebugString() { return "Escaping lava without mining"; }
}
