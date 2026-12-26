package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.Minecraft;
import net.minecraft.client.LoadingScreenRenderer;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.harness.HarnessConfig;
import org.objectweb.asm.Opcodes;
import org.soutalab.facet.impl.profile.GameLoopTiming;
import org.soutalab.facet.interfaces.LoadingProgressState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.FacetMod;

@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Unique private int facet$pendingScreenshots;

    // F2 arrives between frames, when WSI owns the previous image. Wait for a live
    // frame, retaining vanilla key handling, Forge screenshot events and chat feedback.
    @Inject(method = {"dispatchKeypresses", "func_152348_aa"},
            slice = @org.spongepowered.asm.mixin.injection.Slice(
                    from = @At(value = "FIELD", target = "Lnet/minecraft/client/settings/GameSettings;field_151447_Z:Lnet/minecraft/client/settings/KeyBinding;"),
                    to = @At(value = "INVOKE", target = "Lnet/minecraft/util/ScreenShotHelper;func_148260_a(Ljava/io/File;IILnet/minecraft/client/shader/Framebuffer;)Lnet/minecraft/util/text/ITextComponent;")),
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
                    target = "Lnet/minecraft/client/Minecraft;field_71456_v:Lnet/minecraft/client/gui/GuiIngame;"),
            cancellable = true, require = 0)
    private void facet$queueScreenshot(CallbackInfo ci) {
        if (org.soutalab.facet.vulkan.FacetBackends.current()
                instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter) {
            facet$pendingScreenshots++;
            ci.cancel();
        }
    }

    /** {@code -Dfacet.vulkan.displaySync=true} restores the game's fps-sync sleep under the GL-less renderer. */
    private static final boolean GL_LESS_SYNC_SKIPPED =
            !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.displaySync");


    /**
     * Whether the swap redirect pumps the window messages itself.
     * <p>
     * A presented frame still needs the events a GL swap would have delivered, so this is on by default. It is a switch
     * because the launcher session measured the pump crash inside SDL on Wayland while the headless X11 leg does not, and
     * turning one flag off is the way to tell "the pump is the fault" from "the pump is a casualty" without a build.
     */
    private static final boolean PUMP_IN_REDIRECT = facet$pumpInRedirectEnabled(
            org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.pumpInRedirect", "true"));

    /**
     * Whether a written {@code facet.vulkan.pumpInRedirect} value leaves the
     * swap-redirect window-message pump enabled: only an ASCII any-case
     * {@code false} disables it. {@code String.equalsIgnoreCase} also folds
     * Unicode case, so a long-s spelling (fal\u017fe) disabled the pump
     * instead of reading as an unrecognised value and staying enabled like
     * any other mistyped opt-out. Pure; {@code @Unique} and private per the
     * mixin visibility contract, so the contract test drives it by reflection.
     */
    @Unique
    private static boolean facet$pumpInRedirectEnabled(String value) {
        return !facet$asciiEqualsIgnoreCase("false", value);
    }

    @Unique
    private static boolean facet$asciiEqualsIgnoreCase(String expected, String value) {
        if (value == null || value.length() != expected.length()) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            char a = expected.charAt(i);
            char b = value.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a = (char) (a + ('a' - 'A'));
            }
            if (b >= 'A' && b <= 'Z') {
                b = (char) (b + ('a' - 'A'));
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = {"resize(II)V", "func_71370_a(II)V"},
            at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
                    target = "Lnet/minecraft/client/Minecraft;field_71461_s:Lnet/minecraft/client/LoadingScreenRenderer;"))
    private void facet$replaceLoadingScreen(Minecraft mc, LoadingScreenRenderer replacement) {
        // Scope the handover to resize, not arbitrary progress-renderer construction by other mods.
        if (mc.loadingScreen instanceof LoadingProgressState
                && replacement instanceof LoadingProgressState) {
            ((LoadingProgressState) replacement).facet$copyLoadingTask((LoadingProgressState) mc.loadingScreen);
        }
        mc.loadingScreen = replacement;
    }

    /*
     * The game loop and the present path inside it, timed for the frame-time work (P1 #6): the frame brackets cover
     * only updateCameraAndRender, so the interval minus the frame was unattributed - tick is measured separately by
     * MinecraftTickTimingMixin, and updateDisplay carries the swapchain's acquire/vsync wait. require = 0 for the
     * same reason the tick hooks carry it.
     * <p>
     * Method names in this file are written in both forms (MCP and SRG): the item-430 lesson was a hook that
     * named only one form and silently never bound in the other environment, and require = 0 hides exactly
     * that failure. @At targets name a single string, so they carry the SRG form.
     */
    @Inject(method = {"runGameLoop", "func_71411_J"}, at = @At("HEAD"), require = 0)
    private void facet$loopStarted(CallbackInfo ci) {
        GameLoopTiming.loopStarted();
    }

    @Inject(method = {"runGameLoop", "func_71411_J"}, at = @At("RETURN"), require = 0)
    private void facet$loopEnded(CallbackInfo ci) {
        GameLoopTiming.loopEnded();
    }

    @Inject(method = {"updateDisplay", "func_175601_h"}, at = @At("HEAD"), require = 0)
    private void facet$displayUpdateStarted(CallbackInfo ci) {
        GameLoopTiming.displayUpdateStarted();
    }

    @Inject(method = {"updateDisplay", "func_175601_h"}, at = @At("RETURN"), require = 0)
    private void facet$displayUpdateEnded(CallbackInfo ci) {
        GameLoopTiming.displayUpdateEnded();
    }

    /*
     * The remaining named loop segments, timed the same way: the framebuffer blit draws the offscreen target to the
     * screen through the immediate path (its submit cost is real and was part of the ~26 ms/loop residual measured
     * on leg perf-attrib1-amd), and the fps-limit Display.sync is where a capped loop spends its tail. Both run only
     * inside runGameLoop, so the loop-open gate inside GameLoopTiming is belt-and-braces.
     */
    /**
     * The post-world glue's blit-head bracket (q-facet-v040-1774, issue #1654):
     * the screenshot drain and the borrow check in the redirect below run
     * before the blit bracket opens - and on the borrow-live path instead of
     * it - so their CPU filed as unnamed glue rest. The bracket closes where
     * the blit bracket opens (fall-through path) or at the early return
     * (borrow-live path); the redirect's finally re-closes it after a drain
     * failure (the close is a no-op once the depth is back to zero). Kept as
     * one-line seats so the redirect's pinned body shape stays compact.
     */
    @Unique
    private static void facet$glueBlitHeadBegin() {
        org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketBegin(
                org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_BLIT_HEAD);
    }

    @Unique
    private static void facet$glueBlitHeadEnd() {
        org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketEnd(
                org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_BLIT_HEAD);
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/shader/Framebuffer;func_147615_c(II)V"), require = 0)
    private void facet$timedFramebufferRender(net.minecraft.client.shader.Framebuffer fb,
            int width, int height) {
        facet$glueBlitHeadBegin();
        try {
        while (facet$pendingScreenshots > 0) {
            facet$pendingScreenshots--;
            Minecraft mc = (Minecraft) (Object) this;
            mc.ingameGUI.getChatGUI().printChatMessage(net.minecraft.util.ScreenShotHelper.saveScreenshot(
                    mc.gameDir, width, height, fb));
        }
        GameLoopTiming.blitStarted();
        try {
            if (SKIP_SELF_COMPOSITE_BLIT && facet$mainPresentBorrowLive()) {
                // q-facet-v040-1764 (#1654): file the borrow state beside the blit bracket, so a
                // strong type-B frame's FACET_FRAME_TAIL row says whether its closing blit was
                // skipped over a live borrow or fell through to the immediate-path composite.
                org.soutalab.facet.vulkan.FrameBudgetTimings.restBorrowObserved(true);
                // Final-form Step 3: the frame drew straight into the borrowed swapchain image, so the
                // composite's only possible output - the main image copied onto itself - is one the
                // compositor already refuses downstream (NativeFramebufferCompositor's self-copy skip).
                // What issuing the call still cost was the GL capture and group processing of that final
                // window on every borrowed frame; the probe removes the call itself. The present path
                // (updateDisplay) owns delivery of the image either way.
                if (facet$selfCompositeSkips++ < 4) {
                    System.out.println("[Facet] FACET_SELF_COMPOSITE_SKIPPED borrow=live skips="
                            + facet$selfCompositeSkips);
                }
                facet$glueBlitHeadEnd();
                return;
            }
            org.soutalab.facet.vulkan.FrameBudgetTimings.restBorrowObserved(false);
            facet$glueBlitHeadEnd();
            org.soutalab.facet.vulkan.FrameBudgetTimings.restBracketBegin(
                    org.soutalab.facet.vulkan.FrameBudgetTimings.REST_BRACKET_BLIT);
            try {
                fb.framebufferRender(width, height);
            } finally {
                org.soutalab.facet.vulkan.FrameBudgetTimings.restBracketEnd(
                        org.soutalab.facet.vulkan.FrameBudgetTimings.REST_BRACKET_BLIT);
            }
        } finally {
            GameLoopTiming.blitEnded();
        }
        } finally {
            facet$glueBlitHeadEnd();
        }
    }

    /**
     * Final-form Step 3 probe: cancel the closing self-composite while the swapchain image is directly
     * borrowed. Off (the default) the redirect above is byte-identical to the pre-Step-3 timing wrapper.
     */
    @Unique
    private static final boolean SKIP_SELF_COMPOSITE_BLIT =
            true;

    /** Composite calls cancelled by the Step 3 probe (bounded log above reads the early ones). */
    @Unique
    private static long facet$selfCompositeSkips;

    /** Whether the active backend's main target holds a live present borrow right now. */
    @Unique
    private static boolean facet$mainPresentBorrowLive() {
        return org.soutalab.facet.vulkan.FacetBackends.current()
                instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter backend
                && backend.facet$mainTargetPresentBorrowLive();
    }

    /**
     * The scheduled-executables drain inside the loop, timed per task: chunk-mesh uploads, world updates and mod
     * tasks all queue there, so their share of the frame is named rather than folded into the unnamed remainder.
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/util/Util;func_181617_a(Ljava/util/concurrent/FutureTask;Lorg/apache/logging/log4j/Logger;)Ljava/lang/Object;"),
            require = 0)
    private Object facet$timedScheduledTask(java.util.concurrent.FutureTask<Object> task,
            org.apache.logging.log4j.Logger logger) {
        long started = GameLoopTiming.scheduledTaskStarted();
        try {
            return net.minecraft.util.Util.runTask(task, logger);
        } finally {
            GameLoopTiming.scheduledTaskEnded(started);
        }
    }

    /**
     * The render section's non-frame pieces, each timed on its own invoke: the framebuffer bind+clear wrapper, the
     * toast draw and Forge's render-tick hooks. Together with the render-section span they name "render minus frame"
     * - the share the frame bracket cannot see.
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/shader/Framebuffer;func_147610_a(Z)V"), require = 0)
    private void facet$timedRenderFramebufferBind(net.minecraft.client.shader.Framebuffer framebuffer,
            boolean setViewport) {
        long started = GameLoopTiming.renderPieceStarted();
        try {
            framebuffer.bindFramebuffer(setViewport);
        } finally {
            GameLoopTiming.renderPieceEnded(0, started);
        }
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/toasts/GuiToast;func_191783_a(Lnet/minecraft/client/gui/ScaledResolution;)V"),
            require = 0)
    private void facet$timedToastDraw(net.minecraft.client.gui.toasts.GuiToast toastGui,
            net.minecraft.client.gui.ScaledResolution resolution) {
        long started = GameLoopTiming.renderPieceStarted();
        // The post-world rest glue's toast bracket (q-facet-v040-1770, issue
        // #1654): the render-piece timing above is the loop span's, which the
        // tail instrument's render-stage split never subtracts, so the toast
        // draw's CPU filed as unnamed glue inside the post-world span.
        org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketBegin(
                org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_TOAST);
        try {
            toastGui.drawToast(resolution);
        } finally {
            org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketEnd(
                    org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_TOAST);
            GameLoopTiming.renderPieceEnded(1, started);
        }
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/fml/common/FMLCommonHandler;onRenderTickStart(F)V"), require = 0)
    private void facet$timedFmlRenderTickStart(net.minecraftforge.fml.common.FMLCommonHandler handler,
            float partialTicks) {
        long started = GameLoopTiming.renderPieceStarted();
        try {
            handler.onRenderTickStart(partialTicks);
        } finally {
            GameLoopTiming.renderPieceEnded(2, started);
        }
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraftforge/fml/common/FMLCommonHandler;onRenderTickEnd(F)V"), require = 0)
    private void facet$timedFmlRenderTickEnd(net.minecraftforge.fml.common.FMLCommonHandler handler,
            float partialTicks) {
        long started = GameLoopTiming.renderPieceStarted();
        org.soutalab.facet.vulkan.FrameBudgetTimings.restBracketBegin(
                org.soutalab.facet.vulkan.FrameBudgetTimings.REST_BRACKET_FML_END);
        try {
            handler.onRenderTickEnd(partialTicks);
        } finally {
            org.soutalab.facet.vulkan.FrameBudgetTimings.restBracketEnd(
                    org.soutalab.facet.vulkan.FrameBudgetTimings.REST_BRACKET_FML_END);
            GameLoopTiming.renderPieceEnded(2, started);
        }
    }

    /**
     * The render section of the loop, timed as the loop sees it: the frame brackets live inside
     * {@code updateCameraAndRender}, so {@code loop minus render} names what the brackets cannot - the tick,
     * display and "everything else" shares of a frame.
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/EntityRenderer;func_181560_a(FJ)V"), require = 0)
    private void facet$timedRenderSection(net.minecraft.client.renderer.EntityRenderer entityRenderer,
            float partialTicks, long finishTimeNano) {
        GameLoopTiming.renderStarted();
        try {
            entityRenderer.updateCameraAndRender(partialTicks, finishTimeNano);
        } finally {
            GameLoopTiming.renderEnded();
        }
    }

    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/Display;sync(I)V"), require = 0)
    private void facet$timedFpsSync(int fps) {
        GameLoopTiming.syncStarted();
        try {
            // GL-less: the swapchain owns pacing. Display.sync is a sleep-to-target built for a GL swap chain, and it
            // measures 9 ms a frame in the 1080p menu - a slot it believes is 33 ms - so the native path presents when
            // the frame is done and the present mode decides when that reaches the screen.
            if (GL_LESS_SYNC_SKIPPED) {
                // The stand-in sleep no longer lives here: vanilla reaches this call only below the limit
                // option's maximum (isFramerateLimitBelowMax), so at the "max" setting this redirect never
                // fires and a sleep placed here never happens - the pacing call moved to
                // facet$paceAfterDisplayUpdate, which every frame passes through. Only the timing bracket
                // and the restored-sync escape hatch below remain at this call site.
                return;
            }
            org.lwjgl.opengl.Display.sync(fps);
        } finally {
            GameLoopTiming.syncEnded();
        }
    }

    /**
     * The frame-pacing stand-in, actuated once per game loop right after {@code updateDisplay} - the point every
     * frame passes through once it has been presented, at every frame-limit setting. It used to ride the
     * {@code Display.sync} redirect above, but that call site is conditional in vanilla: {@code runGameLoop} calls
     * {@code Display.sync} only when {@code isFramerateLimitBelowMax()} (the limit against
     * {@code Options.FRAMERATE_LIMIT}'s maximum, 260 - verified in the vanilla class and in Cleanroom
     * 0.7.14-alpha's binary patch of it, which leaves both the call and the guard untouched). At the player's
     * "max" setting the redirect therefore never fired: the baseline limiter did not sleep there (long-standing),
     * and the idle cap (item 388) pushed its settings only on menu frames, so it announced itself in the report
     * yet never engaged in a world - measured in the item 522 acceptance legs, where the cap held ~30 fps at
     * limits 30 and 120 and did nothing at 260.
     * <p>
     * The target mirrors what the sync call would have been handed: in a world, the player's own limit - or -1
     * at the maximum, where the game leaves the loop unpaced and only an engaged idle cap may slow it; out of a
     * world, 0, the refresh-rate target the menus have always paced to. The idle cap's settings are pushed here
     * every frame instead (item 388): default off, and the pacing class applies min(frame limit, cap) only while
     * the window is unfocused or input has gone quiet, so an option change is honoured on the next frame wherever
     * the loop is. The sleep sits inside the same timing bracket the sync call used, so the fps-sync instrument
     * keeps measuring the loop's pacing sleep wherever it happens. With
     * {@code -Dfacet.vulkan.displaySync=true} the game's own sync is restored by the redirect above and this
     * hook stands down, so the two never pace the same frame.
     */
    private static final boolean SKIP_GAME_LOOP_YIELD =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.skipGameLoopYield", true);

    /**
     * Wave 17: vanilla calls {@code Thread.yield()} unconditionally after {@code updateDisplay()} in
     * {@code runGameLoop}, burning ~30 us/frame (~8% client CPU) in {@code sched_yield()} at high FPS.
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE", target = "Ljava/lang/Thread;yield()V"), require = 0)
    private void facet$skipGameLoopYield() {
        if (!SKIP_GAME_LOOP_YIELD) {
            Thread.yield();
        }
    }

    @Inject(method = {"runGameLoop", "func_71411_J"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;func_175601_h()V",
                    shift = At.Shift.AFTER), require = 0)
    private void facet$paceAfterDisplayUpdate(CallbackInfo ci) {
        if (!GL_LESS_SYNC_SKIPPED) {
            return;
        }
        Minecraft mc = (Minecraft) (Object) this;
        org.soutalab.facet.forge.ui.FacetConfig.PerformanceSettings facet$perf =
                FacetMod.options().performance;
        org.soutalab.facet.vulkan.FacetFramePacing.setIdleCapConfig(
                facet$perf.useIdleFrameCap, facet$perf.unfocusedFrameLimit,
                facet$perf.idleFrameLimit, facet$perf.idleDelaySeconds);
        GameLoopTiming.syncStarted();
        try {
            org.soutalab.facet.vulkan.FacetFramePacing.pace(mc.world != null
                    ? (mc.isFramerateLimitBelowMax() ? mc.getLimitFramerate() : -1)
                    : 0);
        } finally {
            GameLoopTiming.syncEnded();
        }
    }

    /** Latched after the saved VSync option has been handed to the present policy once (task-56). */
    @Unique
    private static boolean facet$vsyncPushed;
    /** The value last pushed, so a change made after startup is honoured too. */
    private static boolean facet$vsyncPushedValue;
    /** The value last pushed, so a change made after startup is honoured too. */
    @Unique
    private static boolean facet$windowRendererCreated;
    @Unique
    private static int facet$windowRendererAttempts;
    /** Attempts are spaced this far apart, so a transient failure does not cost the session. */
    @Unique
    private static int facet$windowRendererNextTick;
    @Unique
    private static final int facet$WINDOW_RENDERER_ATTEMPTS = 8;
    @Unique
    private static final int facet$WINDOW_RENDERER_RETRY_TICKS = 40;
    /** Which stage asked: the display creation, or a later tick. Printed so the two are not confused in a log. */
    @Unique
    private static String facet$windowRendererStage = "none";

    /**
     * Requests the presented dump for the loading phase, from the splash's own <em>head</em>.
     * <p>
     * No existing switch can land in this window: the tick-keyed dumps need a world or the main menu, and the loading
     * phase runs inside {@code Minecraft.startGame} before the first client tick
     * ({@code Minecraft.java:517} -> {@code SplashProgress.drawVanillaScreen} -> {@code drawSplashScreen}). The fixture
     * is a separate mod jar, so the call is reflective and silent when it is absent; the stage name is {@code loading}
     * and the request is latched once inside the fixture.
     * <p>
     * <b>HEAD, not RETURN, and that is the whole measurement.</b> The swapchain is created lazily on the present path,
     * so a request made at the splash's return - after its last {@code updateDisplay()} has already presented - has no
     * swapchain to write through and was refused. Requested at the head instead, the request is pending when that first
     * present runs, and the frame it writes is the splash's own. Measured before this change: the request line existed
     * with no PNG beside it ({@code pictureRequested_loading … after 0 presented frames}); the backend now holds such a
     * request instead of refusing it.
     */
    /**
     * Gives the Client thread its own LWJGL3 GLCapabilities before mod pre-initialisation runs on it.
     * <p>
     * LWJGL3 stores them per thread, so the install the mixin plugin does on {@code main} does not reach this
     * thread - and a mod that calls LWJGL3 GL entry points here aborts the JVM
     * ({@code No context is current or a function that is not available in the current context was called}).
     * Measured 2026-10-15: Thaumcraft's {@code ClientProxy.preInit} does exactly that from this thread.
     * {@code startGame} is the earliest Client-thread point before {@code Loader.preinitializeMods}, and the call is
     * idempotent.
     */

    /**
     * The same install on the thread that actually calls GL.
     * <p>
     * Measured 2026-10-15 (leg {@code gv-e2e-268-fix128g}): {@code startGame} runs on {@code main}, while the game's
     * GL calls come from a separate thread named {@code Client thread} (thread #3 in the abort message, distinct from
     * the launcher's #1) - so the {@code startGame} hook installed capabilities for the wrong thread and Thaumcraft's
     * {@code ClientProxy.preInit} aborted anyway. This injection and the one below run on that thread:
     * {@code createDisplay} is the first Client-thread point that touches the window (the leg logs its window lines at
     * 02:04:46 while the abort comes at 02:05:1x), and {@code runTick} covers anything that starts calling GL after
     * the window exists. Both are idempotent.
     */



    /**
     * The control anchor: {@code startGame} runs on every launch, so a leg that shows no splash line at all can be
     * read as "the mixin did not apply" rather than "the splash method was not reached" - the two have different
     * fixes and the same silence otherwise. The method is {@code func_71384_a} in SRG form: the
     * decompiled sources this hook was written against name it {@code startGame}, but the build's own
     * mapping table (mcp_stable 39) names the same method {@code init}, so all three names are listed -
     * with only {@code startGame} the hook matched nothing in either environment.
     */
    @Inject(method = {"init", "startGame", "func_71384_a"}, at = @At("HEAD"), require = 0)
    private void facet$splashHookControl(CallbackInfo ci) {
        System.out.println("[Facet] FACET_SPLASH_HOOK startGame=true (mixin applied; the splash hook is live)");
    }

    /**
     * Item 387: {@code refreshResources} runs every reload listener synchronously (the initial load goes
     * through it too), so RETURN is the one point where every {@code TextureMap} has finished loading - the
     * moment the frame census/release pass is defined to run at, never per atlas.
     */
    @Inject(method = {"refreshResources", "func_110436_a"}, at = @At("RETURN"), require = 0)
    private void facet$frameReleasePass(CallbackInfo ci) {
        org.soutalab.facet.impl.FacetFrameRelease.onResourceReloadComplete();
    }

    /** Read once: this hook runs per splash frame, and the fixture switch cannot change mid-run. */
    private static final boolean facet$VALIDATION = HarnessConfig.enabled();

    @Inject(method = {"drawSplashScreen", "func_180510_a"}, at = @At("HEAD"), require = 0)
    private void facet$dumpLoadingFrame(CallbackInfo ci) {
        System.out.println("[Facet] FACET_SPLASH_HOOK drawSplashScreen=true");
        // The validation fixture is omitted from production jars. Avoid a ClassNotFoundException
        // and reflective lookup every splash frame outside the explicitly opt-in validation runs.
        if (!facet$VALIDATION) {
            return;
        }
        try {
            Class<?> fixture = Class.forName("org.soutalab.facet.validation.ValidationClient");
            fixture.getMethod("requestLoadingDump").invoke(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException absent) {
            // No fixture, or one that cannot answer: a measurement lost, never a frame lost - but the *reason* is
            // printed, bounded. "The fixture is absent" and "the fixture is present and the call failed" are different
            // findings with different fixes, and swallowing the exception made them look the same: a round of legs ran
            // with the splash line present and the fixture's own line missing, and nothing in the log said why.
            if (facet$splashHookFailures < 3) {
                facet$splashHookFailures++;
                System.out.println("[Facet] FACET_SPLASH_HOOK fixture call failed: "
                        + absent.getClass().getName() + ": " + absent.getMessage());
                Throwable cause = absent.getCause();
                if (cause != null) {
                    System.out.println("[Facet] FACET_SPLASH_HOOK fixture call cause: "
                            + cause.getClass().getName() + ": " + cause.getMessage());
                }
            }
        }
    }

    /** Bounded lines for {@link #facet$dumpLoadingFrame}'s failure path. */
    @Unique
    private static int facet$splashHookFailures;

    /**
     * Reports the LWJGL3 GL dispatch state once the display exists, so a leg can say why a mod's GL call aborts.
     * <p>
     * The aborts this project has chased (legs {@code gv-e2e-268-fix128g..k}) happen in mod code calling LWJGL3's
     * generated GL classes, and the two candidate explanations - our function provider not being the one LWJGL3
     * uses, and a capabilities object that is not ours - look identical from the outside. This line separates them:
     * the provider's class name says whether {@code GL.create(provider)} took effect, and the capabilities identity
     * plus its address buffer say what the native dispatch would use. Reflection keeps this module free of an LWJGL3
     * compile-time dependency, and the report is one bounded line at the point where the window exists and mod
     * pre-init has not run yet.
     */
    @Inject(method = {"createDisplay", "func_175609_am"}, at = @At("RETURN"), require = 0)
    private void facet$reportLwjgl3DispatchState(CallbackInfo ci) {
        try {
            Class<?> gl = Class.forName("org.lwjgl.opengl.GL");
            Object provider = gl.getMethod("getFunctionProvider").invoke(null);
            String capabilitiesState;
            try {
                Object capabilities = gl.getMethod("getCapabilities").invoke(null);
                if (capabilities == null) {
                    capabilitiesState = "null";
                } else {
                    Object addresses = capabilities.getClass().getMethod("getAddressBuffer").invoke(capabilities);
                    // How many of the first entries are non-zero is what separates "a capabilities table built from
                    // our provider" from "a table that exists but is empty", and the write-once ICD means the first
                    // one created wins for the whole process - so the count matters more than the buffer's metadata.
                    long nonZero = -1;
                    long sampled = 0;
                    try {
                        // PointerBuffer has get(int) and capacity(); the first version of this called getBuffer(),
                        // which does not exist, and every leg reported nonZeroFirst0=unknown because of it.
                        java.lang.reflect.Method get = addresses.getClass().getMethod("get", int.class);
                        java.lang.reflect.Method capacityMethod = addresses.getClass().getMethod("capacity");
                        int capacity = ((Number) capacityMethod.invoke(addresses)).intValue();
                        sampled = Math.min(capacity, 256);
                        nonZero = 0;
                        for (int i = 0; i < sampled; i++) {
                            if (((Number) get.invoke(addresses, Integer.valueOf(i))).longValue() != 0L) {
                                nonZero++;
                            }
                        }
                    } catch (Throwable ignored) {
                        // leave the count as unknown
                    }
                    // The two values that decide the fix, and they are different fixes: whether the capabilities
                    // object was built with the ARB shader-object extension in its set at all (our stub answers
                    // glGetString(GL_EXTENSIONS) with an empty string on purpose, so a set derived from it contains
                    // nothing and LWJGL leaves every extension function at zero), and what address that function
                    // actually has. false means "install a capabilities built from our own 427-extension set first";
                    // true-with-zero means the write-once ICD is holding an older object.
                    String arbState = "unknown";
                    try {
                        Object flag = capabilities.getClass().getField("GL_ARB_shader_objects").get(capabilities);
                        Object address = capabilities.getClass().getField("glCreateShaderObjectARB").get(capabilities);
                        arbState = "GL_ARB_shader_objects=" + flag + " glCreateShaderObjectARB=0x"
                                + Long.toHexString(((Number) address).longValue());
                    } catch (Throwable ignored) {
                        // leave it as unknown
                    }
                    capabilitiesState = capabilities.getClass().getName() + "@"
                            + Integer.toHexString(System.identityHashCode(capabilities))
                            + " addresses=" + addresses
                            + " nonZeroFirst" + sampled + "=" + (nonZero < 0 ? "unknown" : Long.toString(nonZero))
                            + " " + arbState;
                }
            } catch (Throwable error) {
                Throwable cause = error.getCause() == null ? error : error.getCause();
                capabilitiesState = "throws(" + cause.getClass().getSimpleName() + ")";
            }
            org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.info(
                    "FACET_GLSTUB LWJGL3 dispatch on thread={} provider={} capabilities={}",
                    Thread.currentThread().getName(),
                    provider == null ? "null" : provider.getClass().getName(),
                    capabilitiesState);
        } catch (Throwable error) {
            org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.warn(
                    "FACET_GLSTUB LWJGL3 dispatch report failed: {}", error.toString());
        }
    }

    /**
     * The earliest install point: the tail of {@code Minecraft.createDisplay()}, before {@code startGame} reaches the
     * loading screen.
     * <p>
     * Measured from the sources: {@code startGame} calls {@code createDisplay} (Minecraft.java:505), then
     * {@code FMLClientHandler.beginMinecraftLoading} (:514) and {@code SplashProgress.drawVanillaScreen} (:517) - and
     * Forge's splash is disabled under GL-less, so that call runs {@code Minecraft.drawSplashScreen} (:959-1005), which
     * draws the Mojang logo through the immediate path and ends in {@code updateDisplay()}. With the renderer installed
     * only at {@code runTick} HEAD, every one of those draws arrived with {@code TerrainGpuBackends.current() == null}
     * and was refused as "no terrain backend is installed", so the loading screen could not exist. The window itself is
     * already up here ({@code Display.create} was patched to a GLFW_NO_API window by LwjglxDisplayMixin), which is what
     * the surface needs; the device and swapchain are created before the framebuffer and the resource load, and the
     * world legs see the same single renderer as before because this is the same latch the tick path uses.
     */
    @Inject(method = {"createDisplay", "func_175609_am"}, at = @At("RETURN"), require = 0)
    private void facet$ensureWindowRendererAtDisplay(CallbackInfo ci) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null) {
            if (mc.displayWidth > 0 && mc.displayHeight > 0) {
                org.soutalab.facet.vulkan.FramebufferViewportState.current()
                        .initialize(0, 0, mc.displayWidth, mc.displayHeight);
                org.soutalab.facet.vulkan.NativeRasterState.current()
                        .initializeScissor(mc.displayWidth, mc.displayHeight);
            }
        }
        facet$windowRendererStage = "createDisplay";
        facet$ensureWindowRenderer();
    }

    @Inject(method = {"runTick", "func_71407_l"}, at = @At("HEAD"), require = 0)
    private void facet$ensureWindowRendererAtTick(CallbackInfo ci) {
        if (!"createDisplay".equals(facet$windowRendererStage)) {
            facet$windowRendererStage = "runTick";
        }
        facet$ensureWindowRenderer();
    }

    @Unique
    private static String facet$windowRendererLastFailure = "no diagnostic recorded";

    @Unique
    private static void facet$ensureWindowRenderer() {
        // Latched on success, not on the attempt: latching the attempt would leave the menu blank for the whole session
        // after one transient device-creation failure. The retries are bounded and spaced so a configuration that
        // cannot have a window renderer prints its reason a handful of times instead of every tick.
        if (facet$windowRendererCreated) {
            return;
        }
        // A GL-less window has no OpenGL fallback. Leaving it alive after every Vulkan
        // attempt fails produces an endless black screen and a deceptively successful exit.
        // Terminate with an actionable crash report after the bounded retry window.
        if (facet$windowRendererAttempts >= facet$WINDOW_RENDERER_ATTEMPTS) {
            IllegalStateException failure = new IllegalStateException("Facet could not start the Vulkan renderer after "
                    + facet$windowRendererAttempts + " attempts. Last failure: "
                    + facet$windowRendererLastFailure
                    + ". Check the Vulkan driver and Facet's bundled LWJGL Vulkan bindings.");
            // Reported here rather than left to the main loop's catch: that catch unloads the world first, and when
            // the integrated server is parked on Forge's startup query (a save written with missing mods) the unload
            // waits on it forever - r88-norenderer hung after the throw with no report. displayCrashReport saves the
            // report and exits through Forge's handleExit without touching the server.
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc != null) {
                mc.displayCrashReport(net.minecraft.crash.CrashReport.makeCrashReport(failure,
                        "Facet could not start its Vulkan renderer"));
            }
            throw failure;
        }
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
        // The saved VSync option is pushed once, here, before anything creates a swapchain: the option page's setter
        // only runs when the player opens the video-settings screen, so without this a saved `enableVsync=false`
        // began as FIFO (the policy's default) and only a press of the row could change the mode. Pushed at the same
        // early point the window renderer is created, which is before the first present - so the first swapchain is
        // built with the player's own value. Measured need: task-56's `vsync-toggle2` leg, where the row's press was
        // the only thing that reached the policy.
        // Pushed when it changes, not once. With only the startup push, whether the renderer sees the saved value
        // depended on where the value was set relative to the renderer's creation: the validation fixture's legs
        // reported `vsyncEnabled=false` while the renderer's own log said `requested=vsync-on(FIFO)` in some runs and
        // `vsync-off(MAILBOX)` in others, which makes the present path a race rather than a setting. A boolean compare
        // per frame is what honouring a runtime setting costs.
        if (mc != null && (!facet$vsyncPushed || facet$vsyncPushedValue != mc.gameSettings.enableVsync)) {
            facet$vsyncPushed = true;
            facet$vsyncPushedValue = mc.gameSettings.enableVsync;
            org.soutalab.facet.vulkan.VulkanSwapchain.setVSyncRequested(mc.gameSettings.enableVsync);
        }
        if (mc != null && mc.world != null) {
            // Past the menu already; the world-time creation is the right path there.
            return;
        }
        long ticks = mc == null || mc.world == null ? 0L : mc.world.getTotalWorldTime();
        int now = (int) (System.nanoTime() / 1000000L);
        if (facet$windowRendererAttempts > 0 && now < facet$windowRendererNextTick) {
            return;
        }
        java.util.List<String> reasons = new java.util.ArrayList<String>();
        try {
            if (org.soutalab.facet.vulkan.FacetBackends.current() != null) {
                facet$windowRendererCreated = true;
                return;
            }
            facet$windowRendererAttempts++;
            facet$windowRendererNextTick = now + facet$WINDOW_RENDERER_RETRY_TICKS * 50;
            Class<?> factory = Class.forName("org.soutalab.facet.vulkan.VulkanTerrainFactory");
            Object backend = factory.getMethod("createForWindow", java.util.List.class).invoke(null, reasons);
            facet$windowRendererCreated = backend != null;
            if (backend == null) {
                facet$windowRendererLastFailure = reasons.toString();
            }
            System.out.println("[Facet] FACET_WINDOW_RENDERER created=" + (backend != null)
                    + " attempt=" + facet$windowRendererAttempts + " ticks=" + ticks
                    + " stage=" + facet$windowRendererStage + " reasons=" + reasons);
        } catch (ClassNotFoundException | NoSuchMethodException absent) {
            facet$windowRendererAttempts = facet$WINDOW_RENDERER_ATTEMPTS;
            facet$windowRendererLastFailure = absent.toString();
            System.out.println("[Facet] FACET_WINDOW_RENDERER unavailable: " + absent);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            // Fail-closed: without a renderer the menu is blank, which is the state this replaces, and the reason is on
            // the line rather than in a stack trace nobody reads. The next attempt is a few dozen ticks away.
            // The cause chain is printed too: the call is reflective, so what arrives here is an
            // InvocationTargetException whose own message names nothing - measured on the user's own launch, where six
            // attempts all reported exactly that and the reason the renderer could not be created was invisible.
            Throwable cause = error;
            StringBuilder chain = new StringBuilder();
            int depth = 0;
            while (cause != null && depth < 6) {
                chain.append(depth == 0 ? "" : " <- ").append(cause.getClass().getName());
                String message = cause.getMessage();
                if (message != null) {
                    chain.append(": ").append(message);
                }
                cause = cause.getCause();
                depth++;
            }
            facet$windowRendererLastFailure = chain.toString() + " " + reasons;
            System.out.println("[Facet] FACET_WINDOW_RENDERER failed: attempt=" + facet$windowRendererAttempts
                    + " error=" + chain + " reasons=" + reasons);
            error.printStackTrace(System.out);
        }
    }




    /**
     * Presents the frame from Vulkan at the game's own swap point.
     * <p>
     * The world render is the wrong place for the GL-less window: it runs only when a world is loaded, so the menu, the
     * loading screens and every GUI-only frame reached the window with nothing to show. {@code updateDisplay} is the
     * one point every frame passes through on its way to the screen, and it is also where the GL swap below sits, so
     * the present and the swap decision happen in the same place and in the right order: this presents first, and the
     * redirect on {@code Display.update()} then consumes the fact and skips the swap it replaced.
     */
    @Unique
    private static int facet$swapPointCalls;

    @Inject(method = "func_175601_h", at = @At("HEAD"), require = 0)
    private void facet$presentAtSwapPoint(CallbackInfo ci) {
        // The post-world glue's swap-prologue bracket (q-facet-v040-1774,
        // issue #1654): the tail instrument's swap stamp fires inside the
        // flush below, so everything this hook runs before that call - the
        // window-renderer check, the swapchain-failure poll and the bounded
        // swap-point print - filed as unnamed glue rest. The bracket closes
        // immediately before the flush call; the finally covers the crash
        // paths above it and a frame with no Vulkan backend installed.
        org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketBegin(
                org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_SWAP_PROLOGUE);
        boolean facet$prologueOpen = true;
        try {
        // The bounded retry-then-crash also runs here, outside the try below (which would swallow its throw): modal
        // loops draw frames without running runTick. Measured (r86-norenderer: a renderer that cannot be created, on a
        // save that stops at Forge's missing-registry prompt): two attempts, then the prompt's loop kept drawing
        // refused frames for the whole leg and the game never stopped - a black window waiting on a question nobody
        // can see. After a successful creation this is one latched return.
        facet$ensureWindowRenderer();
        // The swapchain's own bounded escalation, polled at the same outside-the-try point for the same
        // reason: a surface that refuses swapchain creation forever otherwise keeps this loop presenting
        // skipped frames - a black window, loading screen included - for the whole session, with the
        // refusal's reasons sitting in the backend's log. The backend only latches the consecutive
        // refusals (it cannot throw past the catch below, and facet-vulkan cannot call
        // displayCrashReport), so the report and the throw live here, in the renderer's shape.
        org.soutalab.facet.vulkan.FacetBackend installed =
                org.soutalab.facet.vulkan.FacetBackends.current();
        if (installed instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkanBackend) {
            String swapchainFailure = vulkanBackend.facet$swapchainCreationFailure();
            if (swapchainFailure != null) {
                IllegalStateException failure = new IllegalStateException(swapchainFailure);
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
                if (mc != null) {
                    mc.displayCrashReport(net.minecraft.crash.CrashReport.makeCrashReport(failure,
                            "Facet could not create its Vulkan swapchain"));
                }
                throw failure;
            }
        }
        facet$swapPointCalls++;
        if (facet$swapPointCalls <= 3 || (facet$swapPointCalls % 300 == 0 && org.soutalab.facet.vulkan.PeriodicLog.enabled())) {
            org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_SWAPPOINT calls=" + facet$swapPointCalls);
        }
        try {
            org.soutalab.facet.vulkan.FacetBackend current =
                    org.soutalab.facet.vulkan.FacetBackends.current();
            if (current instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan) {
                // The frame's pending work is flushed at GL draw and bind boundaries, and a GL-less frame crosses none
                // of them - measured on legs gv-cohort-fix154/155, where submitCommands was never entered and every
                // present skipped with "no completed frame waiting". This is the boundary both paths do reach, so the
                // flush happens here, before the present that needs its result.
                org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketEnd(
                        org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_SWAP_PROLOGUE);
                facet$prologueOpen = false;
                vulkan.facet$flushPendingAtFrameBoundary();
                vulkan.facet$presentFrame();
            }
        } catch (RuntimeException | LinkageError error) {
            // A failed present must not stop the frame from being shown, and the swap below still runs.
            // The failure itself is counted and reported on the backend (drawpath audit DP-14): this
            // catch used to discard it without a trace, so a present that threw every frame - in
            // GL-less, where the swap below is a no-op - silently deleted the frame's presentation.
            org.soutalab.facet.vulkan.VulkanBackendAdapter.facet$noteSwapPointException("present", error);
        }
        } finally {
            if (facet$prologueOpen) {
                org.soutalab.facet.vulkan.FrameBudgetTimings.glueBracketEnd(
                        org.soutalab.facet.vulkan.FrameBudgetTimings.GLUE_BRACKET_SWAP_PROLOGUE);
            }
        }
    }

    /**
     * Replaces the GL swap with nothing for a frame Vulkan already presented.
     * <p>
     * A redirect is used rather than cancelling the method at this call, so only the swap itself is replaced and the
     * profiler sections and window-resize check the same method performs still run. {@code Display.update()} is static, so
     * the handler takes no arguments; a frame that was not presented calls it through exactly as before.
     */
    @org.spongepowered.asm.mixin.injection.Redirect(method = "func_175601_h",
            at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/Display;update()V"), require = 0)
    private void facet$maybeSkipGlSwap() {
        try {
            org.soutalab.facet.vulkan.FacetBackend current =
                    org.soutalab.facet.vulkan.FacetBackends.current();
            if (current instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan
                    && vulkan.facet$consumeSwapPendingFromVulkan()) {
                // The frame is already on the swapchain, so only the swap is skipped: processMessages() is
                // everything Display.update() does besides it - GLFW's events, the mouse position and the resize
                // bookkeeping Minecraft.checkWindowResize reads - and skipping all of that froze input and resizes.
                if (PUMP_IN_REDIRECT) {
                    org.lwjgl.opengl.Display.processMessages();
                }
                return;
            }
        } catch (RuntimeException | LinkageError error) {
            // A frame must still be shown if this fails, so the swap below happens.
            // Counted and reported like the present catch above (DP-14): a boundary flush or consume
            // that throws here otherwise leaves no record that the swap decision was ever reached.
            org.soutalab.facet.vulkan.VulkanBackendAdapter.facet$noteSwapPointException("swap", error);
        }
        org.lwjgl.opengl.Display.update();
    }
}
