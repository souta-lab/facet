package org.soutalab.facet.forge.mixin.features.weather;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.util.EnumParticleTypes;
import org.soutalab.facet.vulkan.pack.ShaderPackRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * R-323: honors the shader pack {@code weatherParticles = false} directive by
 * suppressing rain-splash particle spawning inside {@code EntityRenderer.addRainParticles}.
 */
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRendererWeatherParticles {

    @Redirect(
            method = "addRainParticles",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/multiplayer/WorldClient;spawnParticle(Lnet/minecraft/util/EnumParticleTypes;DDDDDD[I)V"
            ),
            require = 0
    )
    private void facet$gateWeatherParticles(WorldClient world, EnumParticleTypes particleType,
                                            double xCoord, double yCoord, double zCoord,
                                            double xSpeed, double ySpeed, double zSpeed,
                                            int... parameters) {
        if (ShaderPackRuntime.shouldSuppressWeatherParticles()) {
            return;
        }
        world.spawnParticle(particleType, xCoord, yCoord, zCoord, xSpeed, ySpeed, zSpeed, parameters);
    }
}
