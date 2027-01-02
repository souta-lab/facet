package org.soutalab.facet.forge.mixin.core;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.vulkan.ServerTickTimings;

/**
 * ServerTickTimings' phase brackets (q-facet-0029): {@code srvWorldTick} over {@code WorldServer.tick}
 * (the top bracket, summed over every world the server ticks in one server tick), with {@code srvEnt}
 * ({@code World.updateEntities} on a server world) and {@code srvBlocks}
 * ({@code WorldServer.updateBlocks}) reported inside it.
 * <p>
 * The {@code updateEntities} hook sits on {@code World} beside the client split's own hook and gates on
 * {@code WorldServer}, so the client world's entity tick - already bracketed as {@code tickEnt} by
 * {@code WorldTickSplitMixin} - never enters this instrument, and vice versa: {@link ServerTickTimings}
 * is only open on the server thread.
 * <p>
 * {@code require = 0} throughout, the tick instruments' rule: a reshaped tree loses the split, not the
 * game, and the brackets' zero call counts in the {@code FACET_SERVER_TICK_SPLIT} line say so.
 */
@Mixin(WorldServer.class)
public abstract class WorldServerTickSplitMixin {

    @Inject(method = {"tick", "func_72835_b"}, at = @At("HEAD"), require = 0)
    private void facet$srvWorldTickBegin(CallbackInfo ci) {
        ServerTickTimings.begin(ServerTickTimings.SRV_WORLD_TICK);
    }

    @Inject(method = {"tick", "func_72835_b"}, at = @At("RETURN"), require = 0)
    private void facet$srvWorldTickEnd(CallbackInfo ci) {
        ServerTickTimings.end(ServerTickTimings.SRV_WORLD_TICK);
    }

    @Inject(method = {"updateBlocks", "func_147456_g"}, at = @At("HEAD"), require = 0)
    private void facet$srvBlocksBegin(CallbackInfo ci) {
        ServerTickTimings.begin(ServerTickTimings.SRV_BLOCKS);
    }

    @Inject(method = {"updateBlocks", "func_147456_g"}, at = @At("RETURN"), require = 0)
    private void facet$srvBlocksEnd(CallbackInfo ci) {
        ServerTickTimings.end(ServerTickTimings.SRV_BLOCKS);
    }
}
