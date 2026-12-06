package mcai.fabric26.mixin;

import java.util.function.BooleanSupplier;
import mcai.fabric26.Fabric26Mod;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Loader-only hooks (no Fabric API): the first server tick initializes the
 * adapter once worlds exist; stopServer tears it down.
 */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    @Inject(method = "tickServer", at = @At("TAIL"))
    private void mcai$afterTick(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        Fabric26Mod mod = Fabric26Mod.instance();
        if (mod == null) return;
        MinecraftServer self = (MinecraftServer) (Object) this;
        if (!mod.started) {
            mod.started = true;
            mod.onServerStarted(self);
        }
        mod.onTickEnd();
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void mcai$beforeStop(CallbackInfo ci) {
        Fabric26Mod mod = Fabric26Mod.instance();
        if (mod != null) mod.onServerStopping();
    }
}
