package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.renderer.entity.RenderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The glowing-entity bracket for the Lane 2 capture: while the outline pass
 * runs, the draws it replays are glowing entities, and the pack gives them
 * their own program ({@code gbuffers_entities_glowing}) that the capture seat
 * classifies them under instead of plain {@code gbuffers_entities}.
 * <p>
 * {@code RenderManager.setRenderOutlines(boolean)} (SRG {@code func_178632_c})
 * is the single toggle vanilla's outline loop wraps itself in:
 * {@code RenderGlobal.renderEntities} sets it true around the second entity
 * loop (the silhouette pass drawn into the outline framebuffer) and false
 * right after ({@code RenderGlobal.java:688/695} in the decompiled sources).
 * A {@code true} argument opens the section, a {@code false} closes it, and
 * the depth counter the section keeps tolerates a nested or re-opened
 * bracket on the same rule as the other world sections.
 * <p>
 * {@code require = 0}, like every other capture in this package: a build
 * without the method degrades to "no glowing kind", never to a client that
 * will not start.
 */
@Mixin(RenderManager.class)
public class RenderManagerOutlineMixin {

    @Inject(method = {"setRenderOutlines(Z)V",
            "func_178632_c(Z)V"}, at = @At("HEAD"), require = 0)
    private void facet$outlineBracket(boolean renderOutlinesIn, CallbackInfo info) {
        if (renderOutlinesIn) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("entityGlowing");
        } else {
            org.soutalab.facet.vulkan.FramePassTimings.end("entityGlowing");
        }
    }
}
