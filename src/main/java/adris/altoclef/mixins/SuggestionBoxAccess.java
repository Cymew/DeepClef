package adris.altoclef.mixins;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.suggestions.SuggestionContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(SuggestionBox.class)
public interface SuggestionBoxAccess {
    @Invoker("<init>")
    static SuggestionBox deepclefCreate(CommandDispatcher<SuggestionContext> dispatcher) {
        throw new AssertionError();
    }
}
