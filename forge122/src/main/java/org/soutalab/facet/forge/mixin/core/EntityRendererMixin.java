package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.FacetBackends;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Supplies the world projection from Minecraft's own numbers instead of mirroring the GL call that sets it.
 * <p>
 * The mirror cannot see the world projection: {@code GlStateManager.matrixMode} and {@code loadIdentity} are hooked, so the
 * mirrored projection becomes the identity, and the call that would fill it is {@code Project.gluPerspective}, whose class
 * sits outside the transforming loader - measured, not assumed: its counter has stayed at zero. What that call computes is
 * four numbers, three of which are Minecraft state and the fourth the result of {@code func_78481_a}, the field-of-view
 * modifier. Hooking that method's return gives the fourth without any accessor machinery, and the backend does the
 * {@code gluPerspective} arithmetic itself.
 * <p>
 * This is the shape the direction asks for: a renderer that knows what a world projection is, rather than a layer that
 * mirrors a GL call it cannot reach.
 */
// Priority far above the default 1000, as in every mixin class whose body anchors sit in a
// method other mods overwrite: a foreign @Overwrite only spares a body-anchor injection when
// the injector's priority is strictly greater than the priority the overwrite merged with
// (Mixin's merged-priority gate), so the classes anchoring into renderWorldPass sit high -
// the mirror image of the low seat the overwriting mixins take. The shape is pinned by
// InjectorPriorityContractTest; the per-case reasoning is in
// COMPAT-FP2-INJECTOR-TRIAGE-2026-11-30.
@Mixin(value = EntityRenderer.class, priority = 2000)
public abstract class EntityRendererMixin {

    /**
     * The frame's own bracket, and the top-level passes inside it.
     * <p>
     * This is the instrument the lag-spike decode asked for (plan §0.227): the profiler's {@code gameRenderer} self
     * time is 318.6 ms in spike frames against 25.0 ms in median frames and its named children explain only about
     * 72 ms of it, so roughly 246 ms belongs to no section. Bracketing the passes with our own wall clock gives that
     * residual a name - {@code world}, {@code hand}, {@code clouds}, {@code weather}, {@code gui} - and reports what
     * is left. It reads none of the profiler's numbers, so it cannot inherit their overlap: the profiler's self-time
     * sum is 4.01x the frame time and must never be added to this.
     */
    @Inject(method = "func_181560_a", at = @At("HEAD"), require = 0)
    private void facet$frameBegin(float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.beginFrame();
        try {
            // Outside every pass by construction: renderWorld opens the frame, renderWorldPass runs inside it.
            org.soutalab.facet.vulkan.FacetBackend backend =
                    org.soutalab.facet.vulkan.FacetBackends.current();
            if (backend instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan) {
                vulkan.facet$frameBoundary();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A hint must never break the frame.
        }
    }

    @Inject(method = "func_181560_a", at = @At("RETURN"), require = 0)
    private void facet$frameEnd(float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        // The post-world rest glue's frame-end bracket (q-facet-v040-1770, issue
        // #1654): this return hook runs inside the tail instrument's post-world
        // span with no bracket of its own, so its CPU filed as unnamed glue.
        org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketBegin(
                org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_FRAME_END);
        try {
            org.soutalab.facet.vulkan.FramePassTimings.endFrame();
            // The FFP layer's frame clocks advance from ShaderManager.endFrame, and this
            // bracket is its caller: without the call the FfpMatrixDump window clock never
            // leaves frame 0, so its Frame window could only ever match the process's
            // first frame. A clock must never break the frame it counts.
            try {
                org.soutalab.facet.glcompat.ffp.ShaderManager.endFrame();
            } catch (Throwable ignored) {
            }
        } finally {
            org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketEnd(
                    org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_FRAME_END);
        }
    }

    @Inject(method = "func_78471_a", at = @At("HEAD"), require = 0)
    private void facet$worldPassTimedBegin(float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("world");
        // D7 section 4.2 (iii): the pack's world-pass entry is driven from this head and nowhere else;
        // with no pack active it costs one packActive branch inside ShaderPackAccess.
        org.soutalab.facet.forge.ui.ShaderPackAccess.onWorldPassBegin(partialTicks);
    }

    @Inject(method = "func_78471_a", at = @At("RETURN"), require = 0)
    private void facet$worldPassTimedEnd(float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("world");
        // The tail render-stage split's world-pass checkpoint (q-facet-v040-1751): renderWorld's
        // return is where the capture remainder and the world pass end inside the render stage.
        org.soutalab.facet.vulkan.FrameBudgetTimings.renderStageWorldEnded();
        // Q-B ruling: the pack window closes at the world pass' return. Guarded like
        // the other hints here - a close must never break the frame; the frame-end
        // seat close is the backstop if this call somehow fails. The guard is not
        // silent (diagnosis T1-5a): the failure is counted and logged at the
        // access seat, so a pack that dies here leaves a trace and a stack.
        // The post-world split's pack pass-end bracket (q-facet-v040-1757): this call is
        // the one Facet-owned heavy seat inside the post-world span, so its CPU is
        // accumulated separately from the run loop's glue around it.
        org.soutalab.facet.vulkan.FrameBudgetTimings.postWorldBracketBegin();
        try {
            org.soutalab.facet.forge.ui.ShaderPackAccess.onWorldPassEnd();
        } catch (Throwable failure) {
            org.soutalab.facet.forge.ui.ShaderPackAccess.noteWorldPassEndFailure(failure);
        } finally {
            org.soutalab.facet.vulkan.FrameBudgetTimings.postWorldBracketEnd();
        }
    }

    // The world bracket's sub-parts that no other bracket names (r90split-intel: ~1.5 ms of the tick-frame excess sat in
    // the world pass outside every named bracket). updateLightmap, getMouseOver and renderWorldPass are the three calls
    // renderWorld makes; the lightmap is dirtied by every client tick.
    @Inject(method = "func_78472_g", at = @At("HEAD"), require = 0)
    private void facet$lightmapTimedBegin(float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("lightmap");
    }

    @Inject(method = "func_78472_g", at = @At("RETURN"), require = 0)
    private void facet$lightmapTimedEnd(float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("lightmap");
    }

    @Inject(method = "func_78473_a", at = @At("HEAD"), require = 0)
    private void facet$mouseOverTimedBegin(float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("mouseOver");
    }

    @Inject(method = "func_78473_a", at = @At("RETURN"), require = 0)
    private void facet$mouseOverTimedEnd(float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("mouseOver");
    }

    @Inject(method = "func_175068_a", at = @At("HEAD"), require = 0)
    private void facet$worldPassInnerTimedBegin(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("worldPass");
    }

    @Inject(method = "func_175068_a", at = @At("RETURN"), require = 0)
    private void facet$worldPassInnerTimedEnd(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("worldPass");
    }

    // pack-tail-2: the world pass' remainder (worldRest), named at its real seams. setupCameraTransform is
    // called only from renderWorldPass in vanilla, and the renderer's world snapshot is seeded at its
    // return (facet$seedMirrorAtCameraSetup below), so this one bracket holds the camera/frustum setup
    // plus the snapshot hand-off. renderRainSnow is likewise only called from renderWorldPass; its bracket
    // name "weather" already exists in the pass table but no call site ever opened it, so the weather span
    // sat inside worldRest while the name read a permanent zero.
    @Inject(method = "func_78479_a", at = @At("HEAD"), require = 0)
    private void facet$wpCameraTimedBegin(float partialTicks, int pass,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpCamera");
    }

    @Inject(method = "func_78479_a", at = @At("RETURN"), require = 0)
    private void facet$wpCameraTimedEnd(float partialTicks, int pass,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("wpCamera");
    }

    // q-facet-v040-0541: setupFog whole, timed like wpCamera/weather above. setupFog
    // (func_78468_a) runs inside renderWorldPass after the camera transform and again
    // around the entity/particle sections; none of it had a name, so it sat in the
    // worldPass residual (agera vanilla split 2026-12-07: ~1.1-1.7 ms unnamed).
    @Inject(method = "func_78468_a", at = @At("HEAD"), require = 0)
    private void facet$wpFogTimedBegin(int startCoords, float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpFog");
    }

    @Inject(method = "func_78468_a", at = @At("RETURN"), require = 0)
    private void facet$wpFogTimedEnd(int startCoords, float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("wpFog");
    }

    @Inject(method = "func_78474_d", at = @At("HEAD"), require = 0)
    private void facet$weatherTimedBegin(float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("weather");
    }

    @Inject(method = "func_78474_d", at = @At("RETURN"), require = 0)
    private void facet$weatherTimedEnd(float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("weather");
    }

    // Forge's RenderWorldLast dispatch: mod handlers run here, inside the world pass, after the translucent
    // entities and before the hand. In a pack frame this is where a mod's own per-frame world work lands,
    // and it had no name - it sat inside worldRest with the game's glue.
    @Inject(method = "func_175068_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/client/ForgeHooksClient;dispatchRenderLast(Lnet/minecraft/client/renderer/RenderGlobal;F)V"),
            require = 0)
    private void facet$wpRenderLastTimedBegin(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpRenderLast");
    }

    @Inject(method = "func_175068_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/client/ForgeHooksClient;dispatchRenderLast(Lnet/minecraft/client/renderer/RenderGlobal;F)V",
            shift = At.Shift.AFTER), require = 0)
    private void facet$wpRenderLastTimedEnd(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("wpRenderLast");
    }

    // Item 648: the last two vanilla call sites inside renderWorldPass that still ran unnamed - the
    // destroy-progress tail (drawBlockDamageTexture, after the outline and debug sections, before the
    // lit particles) and the world border (renderWorldBorder, right after the weather, before the
    // translucent layer). pack-tail-2's desk pass filed both under the remainder's glue and its census
    // showed the named glue was not where the residual lives; naming these two closes the vanilla side
    // of the pass, so what is left in worldRest afterwards is pack-side work or waiting by construction.
    @Inject(method = "func_175068_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;func_174981_a(Lnet/minecraft/client/renderer/Tessellator;Lnet/minecraft/client/renderer/BufferBuilder;Lnet/minecraft/entity/Entity;F)V"),
            require = 0)
    private void facet$wpDestroyProgressTimedBegin(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpDestroyProgress");
    }

    @Inject(method = "func_175068_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;func_174981_a(Lnet/minecraft/client/renderer/Tessellator;Lnet/minecraft/client/renderer/BufferBuilder;Lnet/minecraft/entity/Entity;F)V",
            shift = At.Shift.AFTER), require = 0)
    private void facet$wpDestroyProgressTimedEnd(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("wpDestroyProgress");
    }

    @Inject(method = "func_175068_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;func_180449_a(Lnet/minecraft/entity/Entity;F)V"),
            require = 0)
    private void facet$wpWorldBorderTimedBegin(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpWorldBorder");
    }

    @Inject(method = "func_175068_a", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderGlobal;func_180449_a(Lnet/minecraft/entity/Entity;F)V",
            shift = At.Shift.AFTER), require = 0)
    private void facet$wpWorldBorderTimedEnd(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("wpWorldBorder");
    }

    private float facet$handSavedLightmapX;
    private float facet$handSavedLightmapY;
    private boolean facet$handSavedLightmapUnitEnabled;
    private boolean facet$handSavedStateValid;

    @Inject(method = "func_78476_b", at = @At("HEAD"), require = 0)
    private void facet$handPassTimedBegin(float partialTicks, int pass,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("hand");
        org.soutalab.facet.vulkan.FrameBudgetTimings.renderStageBracketBegin(
                org.soutalab.facet.vulkan.FrameBudgetTimings.RENDER_BRACKET_HAND);
        try {
            this.facet$handSavedLightmapX = net.minecraft.client.renderer.OpenGlHelper.lastBrightnessX;
            this.facet$handSavedLightmapY = net.minecraft.client.renderer.OpenGlHelper.lastBrightnessY;
            FacetBackend backend = FacetBackends.current();
            this.facet$handSavedLightmapUnitEnabled = backend != null && backend.isLightmapUnitEnabled();
            this.facet$handSavedStateValid = true;
        } catch (Throwable ignored) {
            this.facet$handSavedStateValid = false;
        }
        facet$seedHandLightmapFromPlayer();
        facet$supplyHandLightToPayload();
    }

    /**
     * The forge122 host feeder for the hand payload seat (#2761): at the hand
     * pass' head - after the camera-setup frame feed and before any
     * hand-bracket draw - the frame's held-item light levels and the active
     * pack's directives are supplied to {@code GroupLighting} through its
     * public bridge {@code HandLightSupply}. The levels are the dynamic-light
     * service's stack light under its current policy, read through the one
     * held-light seat the frame feeder also uses
     * ({@code ShaderFrameStateFeeder.heldBlockLight}), so the payload, the
     * pack's held-light uniforms and the dynamic-light gather all value a
     * held stack the same way. The directives come from
     * {@code ShaderPackAccess.activePackDirectives()} - null when no pack is
     * active, which the seat reads as the era defaults. This seat only
     * supplies inputs; the dynamic contribution itself stays in the payload
     * builder (design D3). Guarded like the seed above: a supply must never
     * break the frame it feeds.
     */
    private static void facet$supplyHandLightToPayload() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            net.minecraft.entity.player.EntityPlayer player = mc == null ? null : mc.player;
            if (player == null) {
                org.soutalab.facet.vulkan.HandLightSupply.supply(0, 0,
                        org.soutalab.facet.forge.ui.ShaderPackAccess.activePackDirectives());
                return;
            }
            org.soutalab.facet.forge.light.DynamicLightPolicy policy =
                    org.soutalab.facet.forge.light.MinecraftDynamicLightService.currentPolicy();
            int mainLevel = org.soutalab.facet.forge.ShaderFrameStateFeeder.heldBlockLight(
                    player.getHeldItemMainhand(), policy);
            int offLevel = org.soutalab.facet.forge.ShaderFrameStateFeeder.heldBlockLight(
                    player.getHeldItemOffhand(), policy);
            org.soutalab.facet.vulkan.HandLightSupply.supply(mainLevel, offLevel,
                    org.soutalab.facet.forge.ui.ShaderPackAccess.activePackDirectives());
        } catch (RuntimeException | LinkageError ignored) {
            // A hint must never break the frame.
        }
    }

    /**
     * Pins the light-map residue to the local player's own brightness at the start of the hand section
     * (item 29(b): the GVCR2 family of held-item renderers).
     * <p>
     * A first-person renderer that supplies no light-map coordinate of its own - GVCLib's gun and arm meshes
     * write no per-vertex brightness at all (measured against the mod's own sources: no
     * {@code setLightmapTextureCoords} / {@code glMultiTexCoord} / {@code OpenGlHelper} anywhere in its render
     * path) - shades with whatever unit-1 coordinate happens to be resident when it draws. Real GL holds the
     * pair vanilla's own held-item supply wrote ({@code ItemRenderer} feeds {@code getBrightnessForRender()}
     * of the entity holding the item), but in this renderer's hand section that supply does not precede the
     * event-driven draws, so the residue is an unrelated draw's leftover - another entity's per-entity
     * brightness, a full-bright muzzle flash, the GUI's (240, 240) - and the gun alone stays noon-bright at
     * midnight while everything it sits in front of is dark.
     * <p>
     * Re-supplying the player's pair here restores exactly the residue real GL would hold for the whole
     * first-person scope: a renderer that does supply its own coordinate overwrites this pin later in the
     * section and is unaffected, and the Lane 2 ITEM path keeps preferring its captured per-group
     * coordinates, so the families that already render correctly (the Flan's guns among them) do not move.
     * The supply goes through {@code OpenGlHelper.setLightmapTextureCoords} itself, so the existing
     * {@code LightmapCoordsMixin} head hook performs the dual forward (backend coordinate and GLSM
     * mirror {@code lastBrightness}) - there is exactly one forwarding seat for this pair in the
     * codebase and this seed reuses it. The entity read is the render view entity, the same entity
     * vanilla's held-item supply reads. Guarded like every hint in this class: a seed must never
     * break the frame it feeds.
     */
    // FACET_HAND_LIGHT: the pair the pin last supplied, printed only when it changes
    // (item 29(b) re-separation: the acceptance leg had no log material proving the pin
    // fired at all - FACET_ITEM_LIGHT is gated on a debug frame the leg never armed, and
    // the gun batch never takes the Lane 2 ITEM path). Paired with FACET_DLREC_BRIGHT at
    // the replay point and FACET_FFP_LIGHTMAP at the draw, this separates "the pin never
    // fired" from "the pair arrived but the light-map term did not move the texel".
    private static int facet$handLightLastPacked = Integer.MIN_VALUE;
    private static int facet$handLightPrints;
    private static final int FACET_HAND_LIGHT_PRINT_LIMIT = 256;

    private static void facet$seedHandLightmapFromPlayer() {
        try {
            net.minecraft.entity.Entity viewEntity = Minecraft.getMinecraft().getRenderViewEntity();
            if (viewEntity == null) {
                return;
            }
            int packed = viewEntity.getBrightnessForRender();
            net.minecraft.client.renderer.OpenGlHelper.setLightmapTextureCoords(
                    net.minecraft.client.renderer.OpenGlHelper.lightmapTexUnit,
                    (float) (packed & 0xFFFF), (float) ((packed >> 16) & 0xFFFF));
            if (packed != facet$handLightLastPacked
                    && facet$handLightPrints < FACET_HAND_LIGHT_PRINT_LIMIT) {
                facet$handLightLastPacked = packed;
                facet$handLightPrints++;
                org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_HAND_LIGHT packed=" + packed
                        + " x=" + (packed & 0xFFFF)
                        + " y=" + ((packed >> 16) & 0xFFFF));
            }
        } catch (RuntimeException | LinkageError ignored) {
            // A hint must never break the frame.
        }
    }

    @Inject(method = "func_78476_b", at = @At("RETURN"), require = 0)
    private void facet$handPassTimedEnd(float partialTicks, int pass,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        // #1541/#1545: Restore the pre-hand lightmap state saved at HEAD so first-person mod
        // renderers (e.g. GVCR2 guns) cannot leak lightmap coords or the unit enable into the
        // subsequent HUD / hotbar pass or next frame; the canonical GL resets follow in
        // facet$restoreHandExitState().
        if (this.facet$handSavedStateValid) {
            this.facet$handSavedStateValid = false;
            try {
                net.minecraft.client.renderer.OpenGlHelper.setLightmapTextureCoords(
                        net.minecraft.client.renderer.OpenGlHelper.lightmapTexUnit,
                        this.facet$handSavedLightmapX,
                        this.facet$handSavedLightmapY);
                FacetBackend backend = FacetBackends.current();
                if (backend != null) {
                    backend.setLightmapUnitEnabled(this.facet$handSavedLightmapUnitEnabled);
                }
            } catch (Throwable ignored) {
            }
        }
        facet$restoreHandExitState();
        org.soutalab.facet.vulkan.FrameBudgetTimings.renderStageBracketEnd(
                org.soutalab.facet.vulkan.FrameBudgetTimings.RENDER_BRACKET_HAND);
        org.soutalab.facet.vulkan.FramePassTimings.end("hand");
    }

    /**
     * Restores canonical post-hand GL state at {@code renderHand} return (#1541): custom first-person
     * weapon renderers (e.g. GVCR2 direct-GL guns) can leave active texture unit, colour, masks, depth
     * function, or culling dirty across their Lane 3 excursion; restoring here prevents that residue
     * from leaking into the GUI or the next frame's world pass.
     */
    private static void facet$restoreHandExitState() {
        try {
            net.minecraft.client.renderer.GlStateManager.setActiveTexture(
                    net.minecraft.client.renderer.OpenGlHelper.defaultTexUnit);
            net.minecraft.client.renderer.GlStateManager.enableTexture2D();
            net.minecraft.client.renderer.GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            net.minecraft.client.renderer.GlStateManager.colorMask(true, true, true, true);
            net.minecraft.client.renderer.GlStateManager.depthMask(true);
            net.minecraft.client.renderer.GlStateManager.depthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
            net.minecraft.client.renderer.GlStateManager.enableDepth();
            net.minecraft.client.renderer.GlStateManager.enableCull();
        } catch (RuntimeException | LinkageError ignored) {
            // A state guard must never break the frame.
        }
    }

    /**
     * Seeds the mirror once the camera transform is complete.
     * <p>
     * The hooks cannot have seen everything: `func_78479_a` applies `loadIdentity` and the camera transform, and any of it
     * that ran before the backend existed is lost to the mirror. This runs at the end of that method, when GL holds the
     * finished world matrix - the right moment, unlike the first batch of a frame, which is offered during a pass that has
     * already reset both stacks.
     */
    /**
     * The pack's frame-state feed seat (diagnosis T0-4a): the world pass' head armed the
     * feed, and this is the first point where the GL matrices hold this frame's 3D world
     * state - at the head they still held the previous frame's 2D GUI state, which is what
     * the pack's gbuffer uniforms used to capture. Guarded like the world-pass end seat:
     * a feed must never break the frame, and its failures are counted, not silent.
     */
    @Inject(method = "func_78479_a", at = @At("RETURN"), require = 0)
    private void facet$feedPackStateAtCameraSetup(float partialTicks, int pass,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            org.soutalab.facet.forge.ui.ShaderPackAccess.onCameraSetupComplete(partialTicks);
        } catch (Throwable failure) {
            org.soutalab.facet.forge.ui.ShaderPackAccess.noteCameraFeedFailure(failure);
        }
    }

    /**
     * The pack's fog re-sample seat (hunt H1-09): {@code func_78468_a} is
     * {@code setupFog}, which the world pass runs after the camera transform -
     * and therefore after the frame-state feed at the camera setup's return -
     * has set this frame's GL fog state. Re-sampling the fog facts here, before
     * anything in the pass renders, replaces the previous frame's fog the feed
     * read with this frame's. Guarded like the feed seat: a re-sample must
     * never break the frame, and its failures are counted, not silent.
     */
    @Inject(method = "func_78468_a", at = @At("RETURN"), require = 0)
    private void facet$refreshPackFogAtFogSetup(int startCoords, float partialTicks,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            org.soutalab.facet.forge.ui.ShaderPackAccess.onFogSetupComplete();
        } catch (Throwable failure) {
            org.soutalab.facet.forge.ui.ShaderPackAccess.noteFogFeedFailure(failure);
        }
    }

    @Inject(method = "func_78479_a", at = @At("RETURN"), require = 0)
    private void facet$seedMirrorAtCameraSetup(float partialTicks, int pass,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                // The camera transform is complete here: this is the boundary the snapshot is taken at.
                backend.seedMirrorFromCameraSetup();
                backend.captureWorldSnapshot();
            }
        } catch (Throwable ignored) {
            // A hint must never break the frame.
        }
    }

    /** Set once, when the light map's unit has been handed to the renderer. */
    private static boolean facet$lightmapUnitSent;

    /**
     * The world pass's explicit boundaries.
     * <p>
     * The pass lifecycle is what decides whether a batch may be drawn natively: matrices are valid for drawing only between
     * these two points, and the snapshot taken at the camera boundary is what the batches inside them are drawn with. The
     * earlier flag was inferred from which projection was installed and proved unreliable - a first-person hand pass or a
     * custom framebuffer can install anything - so the lifecycle is stated rather than guessed.
     */
    @Inject(method = "func_175068_a", at = @At("HEAD"), require = 0)
    private void facet$worldPassBegin(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            // The light map's unit is a Minecraft constant and the renderer module does not depend on Minecraft, so the
            // number is handed over here. It is needed when the light map's GL id has been zeroed by a reallocation and a
            // batch arrives before the next announcement: the renderer then asks GL for the binding on this unit.
            if (!facet$lightmapUnitSent) {
                FacetBackend handover = FacetBackends.current();
                if (handover instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter) {
                    facet$lightmapUnitSent = true;
                    ((org.soutalab.facet.vulkan.VulkanBackendAdapter) handover)
                            .facet$setLightmapUnit(net.minecraft.client.renderer.OpenGlHelper.lightmapTexUnit);
                }
            }
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                // q-facet-v040-0541: the adapter's own pass-boundary dispatch, priced
                // under wpAdapter (with the endWorldPass half in facet$worldPassEnd).
                org.soutalab.facet.vulkan.FramePassTimings.begin("wpAdapter");
                try {
                    backend.beginWorldPass();
                } finally {
                    org.soutalab.facet.vulkan.FramePassTimings.end("wpAdapter");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * #1542: Snapshot vanilla world depth into the Hi-Z pyramid right before
     * {@code if (this.renderHand) { GlStateManager.clear(256); this.renderHand(...); }}
     * in {@code EntityRenderer.renderWorldPass} ({@code func_175068_a}).
     */
    @Inject(
            method = "func_175068_a",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/renderer/EntityRenderer;field_175074_C:Z",
                    shift = org.spongepowered.asm.mixin.injection.At.Shift.BEFORE
            ),
            require = 0
    )
    private void facet$preHandWorldHiZ(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                backend.recordPreHandWorldHiZ();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "func_175068_a", at = @At("RETURN"), require = 0)
    private void facet$worldPassEnd(int pass, float partialTicks, long finishTimeNano,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                org.soutalab.facet.vulkan.FramePassTimings.begin("wpAdapter");
                try {
                    backend.endWorldPass();
                } finally {
                    org.soutalab.facet.vulkan.FramePassTimings.end("wpAdapter");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * The light-map texture unit was enabled - the entity pass ({@code RenderGlobal.renderEntities}), the first-person
     * hand, or the block-entity section. The unit is what real OpenGL modulates a draw by, so the backend needs this to
     * tell a world-lit draw from one the light map does not reach at all (the whole GUI stage, where the unit is off).
     * <p>
     * {@code func_180436_i} is {@code EntityRenderer.enableLightmap} in the SRG table, resolved there rather than
     * guessed: a wrong name here is silently dropped under {@code require = 0}, and the two counters the backend keeps
     * ({@code lightmapUnitEnables}/{@code lightmapUnitDisables} in the verification summary) are what make that visible
     * - the rule itself defaults to "enabled", so a dropped injection leaves the captured coordinate in place instead
     * of drawing every entity full-bright.
     */
    @Inject(method = "func_180436_i", at = @At("HEAD"), require = 0)
    private void facet$lightmapUnitOn(org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                backend.setLightmapUnitEnabled(true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** {@code func_175072_h} is {@code EntityRenderer.disableLightmap}: see {@link #facet$lightmapUnitOn}. */
    @Inject(method = "func_175072_h", at = @At("HEAD"), require = 0)
    private void facet$lightmapUnitOff(org.spongepowered.asm.mixin.injection.callback.CallbackInfo info) {
        try {
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                backend.setLightmapUnitEnabled(false);
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "func_78481_a", at = @At("RETURN"), cancellable = true, require = 0)
    private void facet$reportFieldOfView(float partialTicks, boolean useFovSetting,
            CallbackInfoReturnable<Float> info) {
        try {
            float fov = info.getReturnValueF();
            float zoomedFov = org.soutalab.facet.forge.zoom.FacetZoom.applyZoomFov(fov, useFovSetting);
            if (zoomedFov != fov) {
                info.setReturnValue(zoomedFov);
                fov = zoomedFov;
            }
            FacetBackend backend = FacetBackends.current();
            if (backend == null) {
                return;
            }
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.displayHeight <= 0) {
                return;
            }
            float aspect = (float) mc.displayWidth / (float) mc.displayHeight;
            // farPlaneDistance is renderDistanceChunks * 16 and the world pass uses farPlaneDistance * SQRT_2.
            float farPlane = mc.gameSettings.renderDistanceChunks * 16.0F * 1.41421356F;
            backend.applyDerivedProjection(fov, aspect, 0.05F, farPlane);
        } catch (Throwable ignored) {
            // A hint must never break the frame; the mirror simply keeps whatever it had.
        }
    }
}
