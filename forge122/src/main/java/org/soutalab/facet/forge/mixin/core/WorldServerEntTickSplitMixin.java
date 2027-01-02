package org.soutalab.facet.forge.mixin.core;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.vulkan.ServerTickTimings;

/**
 * ServerTickTimings' {@code srvEnt} bracket (q-facet-0029): {@code World.updateEntities} when the world
 * is a server world. The hook sits on {@code World} beside the client split's {@code tickEnt} hook in
 * {@code WorldTickSplitMixin} and gates on {@code WorldServer}; {@link ServerTickTimings} is only open
 * on the server thread, so the client world's entity tick never enters it.
 * <p>
 * {@code require = 0}, the tick instruments' rule: a reshaped tree loses the split, not the game.
 */
@Mixin(World.class)
public abstract class WorldServerEntTickSplitMixin {

    @Inject(method = {"updateEntities", "func_72939_s"}, at = @At("HEAD"), require = 0)
    private void facet$srvEntBegin(CallbackInfo ci) {
        if ((Object) this instanceof WorldServer) {
            ServerTickTimings.begin(ServerTickTimings.SRV_ENT);
        }
    }

    @Inject(method = {"updateEntities", "func_72939_s"}, at = @At("RETURN"), require = 0)
    private void facet$srvEntEnd(CallbackInfo ci) {
        if ((Object) this instanceof WorldServer) {
            ServerTickTimings.end(ServerTickTimings.SRV_ENT);
        }
    }
}
