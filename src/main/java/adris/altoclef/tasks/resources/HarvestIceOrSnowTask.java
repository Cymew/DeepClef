package adris.altoclef.tasks.resources;

import adris.altoclef.AltoClef;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.MiningRequirement;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** Pick a tool for the requested drop before allowing the mining subtask to run. */
public final class HarvestIceOrSnowTask extends MineAndCollectTask {
    private final Item target;

    public HarvestIceOrSnowTask(Item target, int count) {
        super(target, count, target == Items.SNOWBALL ? new Block[]{Blocks.SNOW, Blocks.SNOW_BLOCK}
                : new Block[]{Block.byItem(target)}, MiningRequirement.HAND);
        this.target = target;
    }

    private boolean canHarvest(ItemStack stack) {
        boolean silk = stack.getEnchantments().keySet().stream().anyMatch(holder -> holder.is(Enchantments.SILK_TOUCH));
        return target == Items.SNOWBALL ? stack.is(ItemTags.SHOVELS) && !silk : silk;
    }

    @Override protected void onResourceStart(AltoClef mod) {
        super.onResourceStart(mod);
        mod.getBehaviour().forceUseTool((state, stack) -> canHarvest(stack) && (target == Items.SNOWBALL
                ? state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK) : state.is(Block.byItem(target))));
    }

    @Override protected boolean shouldAvoidPickingUp(AltoClef mod) { return false; }

    @Override protected Task onResourceTick(AltoClef mod) {
        if (mod.getPlayer().getInventory().getNonEquipmentItems().stream().noneMatch(this::canHarvest)) {
            if (target == Items.SNOWBALL) return TaskCatalogue.getItemTask(Items.WOODEN_SHOVEL, 1);
            setDebugState("Waiting for a Silk Touch tool");
            return null;
        }
        return super.onResourceTick(mod);
    }
}
