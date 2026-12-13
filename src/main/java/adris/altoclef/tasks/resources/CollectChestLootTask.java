package adris.altoclef.tasks.resources;

import adris.altoclef.AltoClef;
import adris.altoclef.tasks.ResourceTask;
import adris.altoclef.tasksystem.Task;
import net.minecraft.world.item.Item;

/** ResourceTask already checks loose drops and known containers before this fallback. */
public final class CollectChestLootTask extends ResourceTask {
    private final Item item;

    public CollectChestLootTask(Item item, int count) {
        super(item, count);
        this.item = item;
    }

    @Override protected boolean shouldAvoidPickingUp(AltoClef mod) { return false; }
    @Override protected void onResourceStart(AltoClef mod) {}
    @Override protected void onResourceStop(AltoClef mod, Task interruptTask) {}
    @Override protected Task onResourceTick(AltoClef mod) {
        setDebugState("Flurry can be found in igloo basement chests. Waiting for a known source.");
        return null;
    }

    @Override protected boolean isEqualResource(ResourceTask other) {
        return other instanceof CollectChestLootTask task && task.item == item;
    }
    @Override protected String toDebugStringName() { return "Collect chest loot " + item; }
}
