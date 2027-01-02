package org.soutalab.facet.forge.mixin.core;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.vulkan.ServerTickTimings;

/**
 * ServerTickTimings' total bracket (q-facet-0029): the integrated server thread's per-tick work,
 * {@code MinecraftServer.updateTimeLightAndEntities} head to return. q-facet-0028 showed gate0025e's
 * {@code serverCpu} p95 10.689 ms sits on this thread while no instrument bracketed its phases; this
 * mixin plus {@link WorldServerTickSplitMixin} are that instrument's only hooks.
 * <p>
 * {@code require = 0}, the tick instruments' rule: if a patched tree reshapes the method, the split is
 * lost, not the game, and the report's zero tick count says so.
 */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerTickSplitMixin {

    @Inject(method = {"updateTimeLightAndEntities", "func_71190_q"}, at = @At("HEAD"), require = 0)
    private void facet$srvTickBegin(CallbackInfo ci) {
        ServerTickTimings.beginServerTick(((MinecraftServer) (Object) this).getWorld(0) != null);
    }

    @Inject(method = {"updateTimeLightAndEntities", "func_71190_q"}, at = @At("RETURN"), require = 0)
    private void facet$srvTickEnd(CallbackInfo ci) {
        ServerTickTimings.endServerTick();
    }
}
