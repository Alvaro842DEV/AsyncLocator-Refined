package brightspark.asynclocator.mixins;

import brightspark.asynclocator.logic.PendingMaps;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void asyncLocator$resolveVisiblePendingMaps(CallbackInfo ci) {
        PendingMaps.observe((ServerPlayer) (Object) this);
    }
}
