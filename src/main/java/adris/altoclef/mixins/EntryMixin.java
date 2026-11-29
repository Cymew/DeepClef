package adris.altoclef.mixins;

import adris.altoclef.Debug;
import adris.altoclef.eventbus.EventBus;
import adris.altoclef.eventbus.events.TitleScreenEntryEvent;
import net.minecraft.client.gui.screens.TitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TitleScreen.class)
public abstract class EntryMixin extends net.minecraft.client.gui.screens.Screen {
    protected EntryMixin(net.minecraft.network.chat.Component title) { super(title); }

    @Inject(at = @At("TAIL"), method = "init()V")
    private void deepclefConfig(CallbackInfo info) {
        addRenderableWidget(net.minecraft.client.gui.components.Button.builder(
                net.minecraft.network.chat.Component.literal("DeepClef 配置"),
                b -> net.minecraft.client.Minecraft.getInstance().gui.setScreen(new adris.altoclef.ui.DeepClefHub(this)))
                .bounds(6, 6, 88, 20).build());
    }


    private static boolean _initialized = false;

    @Inject(at = @At("HEAD"), method = "init()V")
    private void init(CallbackInfo info) {
        if (!_initialized) {
            _initialized = true;
            Debug.logMessage("Global Init");
            EventBus.publish(new TitleScreenEntryEvent());
        }
    }
}

