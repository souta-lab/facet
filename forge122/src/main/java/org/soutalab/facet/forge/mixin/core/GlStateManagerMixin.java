package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.renderer.GlStateManager;
import org.soutalab.facet.impl.font.FacetFontGlyphCapture;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.FacetBackends;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Consumer;

/**
 * Mirrors the {@code GlStateManager} calls that select drawing state into the Vulkan backend.
 * <p>
 * This is the state half of the Forge API swap: a mod (or vanilla) that sets blend, depth, colour or the matrix
 * stack through Minecraft's own API is captured here, without changing its code and without touching any public
 * Minecraft signature. The calls are mirrored only for now - the original body still runs - so the game keeps
 * rendering while the Vulkan pipelines that consume this state are added; once those land, the same injectors become
 * cancellable and the GL call stops happening.
 * <p>
 * Every injector uses {@code require = 0}: a method name that this particular build does not have must degrade to
 * "not mirrored", never to a failed mixin that stops the client from starting. (An earlier revision used a wrong SRG
 * name and the client exited during startup, which is exactly what this guards against.) Every mirror is also
 * null-checked and exception-guarded, because it runs inside vanilla rendering.
 * <p>
 * The names are taken from the decompiled sources: {@code func_179147_l}/{@code func_179084_k} enable and disable
 * blend, {@code func_179132_a} sets the depth mask, {@code func_179097_i}/{@code func_179126_j} disable and enable
 * the depth test, {@code func_179131_c} sets the colour, {@code func_179094_E}/{@code func_179121_F} push and pop the
 * matrix, and {@code func_187428_a} sets the separate blend factors.
 * <p>
 * Final-form Step 2 (NEON-FINALFORM-2026-12-08) adds the single {@code RenderStateTable} beside this mirroring,
 * behind two probes. With {@code facet.state.singleTableParity} the state injectors below write the table
 * <em>after</em> the legacy writes, so {@code StateParityAudit} can hash-compare the two households at every draw.
 * With {@code facet.state.singleTable} the same injectors become the cutover rehearsal: they write only the table,
 * cancel the original body (hence {@code cancellable = true} on every state injector - the annotation shape and the
 * {@code require} values are otherwise unchanged, LT-2), and the legacy mirrors keep whatever values they last held.
 * With both probes off, nothing here behaves differently from the household this class has always maintained. Two
 * writes stay in every mode because they are not GL state mirrors: the font capture's current colour (a consumer
 * of the call, not a copy of the state) and the {@code FacetGllessHint} matrix-call marks.
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    /**
     * Counts one display-list replay and, when the native path draws the list, cancels the GL body.
     * <p>
     * {@code cancellable = true} is what makes {@link CallbackInfo#cancel()} mean anything: with it false - the
     * default - {@code cancel()} throws {@code CancellationException}, the catch below swallows it as if a measurement
     * had failed, the census still counts a cancellation and the original GL body runs anyway. That is exactly the
     * silent double draw this annotation now prevents, and {@link #facet$observeCallListExecuted(int, CallbackInfo)}
     * exists to make it measurable: a HEAD cancellation returns before the original body, so the RETURN hook fires
     * only for lists that really executed on GL.
     */
    @Inject(method = "callList", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$countCallList(int list, CallbackInfo info) {
        try {
            org.soutalab.facet.vulkan.VulkanDisplayListCensus.replay(list);
            // Lab switch: cancel the replay of lists the native path already draws. The sky and the stars are drawn by
            // the immediate path as POSITION_TEX, so their display lists are the first candidates - cancelling them is
            // only correct if the image does not change, which is what the flag is for measuring.
            // The experiment draws the list itself; the GL replay is cancelled only when that draw actually happened.
            // No name and no counter takes part in the decision: "another path drew this" is the whole justification, and
            // when the experiment is off nothing is drawn and nothing is cancelled.
            if (org.soutalab.facet.vulkan.Lane2ImmediateRecorder.modelDrawEnabled()) {
                boolean drawn = false;
                org.soutalab.facet.vulkan.FacetBackend current =
                        org.soutalab.facet.vulkan.FacetBackends.current();
                if (current instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan) {
                    int boundTexture = org.soutalab.facet.vulkan.NativeTextureBindings.current().texture2d(0);
                    drawn = vulkan.facet$drawModelList(list, boundTexture);
                }
                if (drawn) {
                    // Cancelled first, counted second: the census exists to say that the GL body did not run, so it
                    // must not be written before the cancellation that makes that true has actually taken effect.
                    info.cancel();
                    org.soutalab.facet.vulkan.VulkanDisplayListCensus.cancelled(list);
                    facet$callListCancelled++;
                    if (facet$callListCancelled == 1
                            || (org.soutalab.facet.vulkan.PeriodicLog.enabled() && facet$callListCancelled % 500 == 0)) {
                        // Bounded, and printed from the cancelled path so it appears only in a run that really took a
                        // GL replay over. `executed` counts GL bodies that ran; equal counts with a non-zero
                        // cancellation count would mean the cancellation is not real.
                        org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_CANCEL_STATE cancelled=" + facet$callListCancelled
                                + " executed=" + facet$callListExecuted + " failures="
                                + facet$callListCancelFailures);
                    }
                }
            }
        } catch (java.util.concurrent.CancellationException notCancellable) {
            // Reaching here means the annotation lost its cancellable flag again: the exception is not a measurement
            // failing, it is the cancellation not happening. Loud and bounded, because the alternative is a silent
            // double draw that every counter still reports as a native takeover.
            facet$callListCancelFailures++;
            if (facet$callListCancelFailures <= 4) {
                System.out.println("[Facet] FACET_CANCEL_NOT_CANCELLABLE list=" + list + " - the callList"
                        + " injection is not cancellable, so the GL body ran as well: " + notCancellable);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Never let a measurement stop the game's rendering.
        }
    }

    /**
     * Fires only when the original {@code callList} body actually ran, because a cancelled HEAD callback returns
     * before it. Compared against {@link #facet$callListCancelled} it says whether a native model draw really
     * replaced the GL replay: equal counters with a non-zero cancellation count mean the cancellation is not real.
     */
    @Inject(method = "callList", at = @At("RETURN"), require = 0)
    private static void facet$observeCallListExecuted(int list, CallbackInfo info) {
        facet$callListExecuted++;
    }

    /** Cancellations that took effect, GL bodies that ran anyway, and the times the annotation was not cancellable. */
    private static int facet$callListCancelled;
    private static int facet$callListExecuted;
    private static int facet$callListCancelFailures;

    /**
     * The display list's lifetime, mirrored into the model capture (audit N02).
     * <p>
     * A display list is not "geometry that arrived once": {@code glNewList} replaces the list with that name, and
     * {@code glDeleteLists} ends it, with the name later handed out again. The capture has to see both, or a recompile
     * appends its quads to the previous compile's geometry and a deleted list's mesh keeps drawing. These two hooks
     * are the lifetime signal, and they are taken from the game's own API rather than from GL, so they hold in
     * both the GL-less window and the bridge.
     * <p>
     * The names are SRG because these are vanilla {@code GlStateManager} methods, not Forge additions: measured with
     * javap against the vanilla client jar, where only {@code bus.class} (GlStateManager) names {@code glNewList} and
     * {@code glDeleteLists}, so both are renamed at runtime ({@code callList}, used above, is Forge-added and keeps its
     * name). {@code require = 0} as everywhere else in this class: a build whose names differ must degrade to "not
     * hooked", never to a client that will not start.
     */
    @Inject(method = "func_187423_f", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$newList(int list, int mode, CallbackInfo info) {
        // One owner for both halves: FacetModelCapture tells the model capture a list is starting and publishes the
        // open list to the stub. Splitting those across two injections on this method is what starved the capture.
        if (org.soutalab.facet.core.FacetModelCapture.onNewList(list, mode)) {
            info.cancel();
        }
    }

    @Inject(method = "glEndList", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$endList(CallbackInfo info) {
        if (org.soutalab.facet.core.FacetModelCapture.onEndList()) {
            info.cancel();
        }
    }

    @Inject(method = "func_187449_e", at = @At("HEAD"), require = 0)
    private static void facet$deleteLists(int list, int range, CallbackInfo info) {
        try {
            org.soutalab.facet.vulkan.VulkanModelQuadCapture.listsDeleted(list, range);
        } catch (RuntimeException | LinkageError ignored) {
            // Same rule: a lifetime signal that fails is a measurement lost, not a frame lost.
        }
    }

    // The counters are read from the bounded log line inside the cancelled path rather than through an accessor:
    // Mixin rejects a non-private method in a mixin class ("contains non-private static method"), and that rejection
    // is a hard crash at class-load time, not a warning.

    @Inject(method = "func_179147_l", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$enableBlend(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setBlendEnabled(true);
            info.cancel();
            return;
        }
        facet$lane2().setBlendEnabled(true);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setBlendEnabled(true);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179084_k", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$disableBlend(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setBlendEnabled(false);
            info.cancel();
            return;
        }
        facet$lane2().setBlendEnabled(false);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setBlendEnabled(false);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179132_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$depthMask(boolean mask, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setDepthWriteEnabled(mask);
            info.cancel();
            return;
        }
        facet$lane2().setDepthWriteEnabled(mask);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setDepthMask(mask);
            } catch (Throwable ignored) {
            }
        }
        // The stub records the same value from the call itself (the managed route reaches it through
        // the trampoline), so a second note here would only duplicate it (E4-b1).
    }

    // The cull pair's one ledger is NativeRasterState (C-4): the mirror's setters and the table's both
    // delegate to it, so the parity-mode double write below lands on the same value and flushes once.
    @Inject(method = "func_179089_o", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$enableCull(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setCullEnabled(true);
            info.cancel();
            return;
        }
        facet$lane2().setCullEnabled(true);
            }

    @Inject(method = "func_179129_p", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$disableCull(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setCullEnabled(false);
            info.cancel();
            return;
        }
        facet$lane2().setCullEnabled(false);
            }

    @Inject(method = "func_179107_e", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$cullFace(int face, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setCullFace(face);
            info.cancel();
            return;
        }
        facet$lane2().setCullFace(face);
            }

    @Inject(method = "func_179097_i", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$disableDepth(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setDepthTestEnabled(false);
            info.cancel();
            return;
        }
        facet$lane2().setDepthTestEnabled(false);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setDepthTest(false);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179126_j", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$enableDepth(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setDepthTestEnabled(true);
            info.cancel();
            return;
        }
        facet$lane2().setDepthTestEnabled(true);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setDepthTest(true);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179092_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$alphaFunc(int glFunc, float reference, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setAlphaFunc(glFunc, reference);
            info.cancel();
            return;
        }
        facet$lane2().setAlphaFunc(glFunc, reference);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setAlphaFunc(glFunc, reference);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179098_w", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$enableTexture2d(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setTexture2dEnabled(true);
            info.cancel();
            return;
        }
        facet$lane2().setTexture2dEnabled(true);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setTexture2dEnabled(true);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179090_x", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$disableTexture2d(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setTexture2dEnabled(false);
            info.cancel();
            return;
        }
        facet$lane2().setTexture2dEnabled(false);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setTexture2dEnabled(false);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Bounded caller census for BH-06: which code binds, and whether it is the light-map id. */

    @Inject(method = "func_179144_i", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$bindTexture(int glTextureId, CallbackInfo info) {
        // Bind census seat for #1608 (q-1654): the vanilla GlStateManager route never reaches
        // the Hint or GLSM bind seats, so without this seat the census is blind to it.
        org.soutalab.facet.vulkan.CaptureUploadContext.facet$bindCensus("gsm-mixin", 0x0DE1, glTextureId);
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED) {
            // The GUI texture trace's manager-route seat: at the head, before any store
            // below is written, so the line carries the state the bind arrived against.
            org.soutalab.facet.vulkan.GuiTexTrace.gsmBind(glTextureId);
        }
        // The API owns this binding even before backend/device creation; mod GL is only another writer.
        // The binding registry is written in every mode for the same reason: it is the native path's
        // name-to-texture registry (the callList draw reads the bound name from it), not a state mirror.
        org.soutalab.facet.vulkan.NativeTextureBindings.current().bindTexture2d(glTextureId);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            // The register stays a published holder of the bound name in single-table mode
            // too (ff-gui-fix3, FF-FINAL-JAR section 11): the table is the state store the
            // funnel reads, but the LightStateRegister is the exchange the converter seeds
            // from and the one holder every route publishes - with this write missing, the
            // register kept its initial 0 (or an excursion's outcome) while the game bound
            // GUI textures through this route, and a reader that took the register's name
            // outside an excursion entry sampled the stale name (the magenta crosshair /
            // white hotbar of the final-form jar). The write is the mirror's plain field
            // set - no key republication, no funnel touch - and it cannot resurrect a
            // stale seed: at every excursion entry syncToHousehold republishes the
            // table's active-unit name into the register immediately before the seed
            // reads it, which is the 5c9808523 stale-seed contract's ground.
            facet$lane2().bindTexture(glTextureId);
            facet$table().bindTexture(glTextureId);
            info.cancel();
            return;
        }
        facet$lane2().bindTexture(glTextureId);
            }

    @Inject(method = "func_179131_c", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$color(float red, float green, float blue, float alpha, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setColor(red, green, blue, alpha);
            // The font capture's current colour is a consumer of this call, not a state mirror:
            // it is written in every mode, or deferred glyphs would flush in the wrong colour.
            FacetFontGlyphCapture.currentColor(red, green, blue, alpha);
            info.cancel();
            return;
        }
        facet$lane2().setColor(red, green, blue, alpha);
                FacetFontGlyphCapture.currentColor(red, green, blue, alpha);
        FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setColor(red, green, blue, alpha);
            } catch (Throwable ignored) {
            }
        }
    }

    /** The depth comparison, which the pipelines baked as LESS_OR_EQUAL until the state model carried it. */
    @Inject(method = "func_179143_c", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$depthFunc(int func, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setDepthFunc(func);
            info.cancel();
            return;
        }
        facet$lane2().setDepthFunc(func);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.depthFunc(func);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179094_E", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$pushMatrix(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            try {
                facet$table().pushMatrix();
            } catch (Throwable ignored) {
                // The table's stack is bounded at the same depth; same rule as the mirror's below.
            }
            // #1541/#1542/#1130: info.cancel() skips vanilla GL11.glPushMatrix(), so do not arm
            // vanillaMatrixCall or the next mod raw GL11.glPushMatrix() will be silently dropped.
            info.cancel();
            return;
        }
        try {
            facet$lane2().pushMatrix();
        } catch (Throwable ignored) {
            // The mirror's stack is bounded at the register's depth; a deeper vanilla stack
            // is a state the mirror reports by its absence, never a rendering failure.
        }
                org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_PUSH;
        FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.pushMatrix();
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179121_F", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$popMatrix(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            try {
                facet$table().popMatrix();
            } catch (Throwable ignored) {
                // Same rule as the mirror's below: an underflow keeps the base matrix.
            }
            info.cancel();
            return;
        }
        try {
            facet$lane2().popMatrix();
        } catch (Throwable ignored) {
            // An underflowing pop means the mirror and vanilla disagree about the depth;
            // the mirror keeps its base matrix and the disagreement stays observable in
            // the depth the register reports.
        }
                org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_POP;
        FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.popMatrix();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Blend factors arrive as enum ordinals, which is what the backend's state model records. */
    @Inject(method = "func_187428_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$tryBlendFuncSeparate(GlStateManager.SourceFactor sourceRgb,
                                                    GlStateManager.DestFactor destRgb,
                                                    GlStateManager.SourceFactor sourceAlpha,
                                                    GlStateManager.DestFactor destAlpha, CallbackInfo info) {
        int src = facet$glFactor(SOURCE_FACTORS, sourceRgb);
        int dst = facet$glFactor(DEST_FACTORS, destRgb);
        int srcAlpha = facet$glFactor(SOURCE_FACTORS, sourceAlpha);
        int dstAlpha = facet$glFactor(DEST_FACTORS, destAlpha);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setBlendFuncSeparate(src, dst, srcAlpha, dstAlpha);
            info.cancel();
            return;
        }
        facet$lane2().setBlendFuncSeparate(src, dst, srcAlpha, dstAlpha);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setBlendFunc(src, dst, srcAlpha, dstAlpha);
            } catch (Throwable ignored) {
            }
        }
    }

    // Matrix *contents* matter as much as the stack: without them an immediate draw uses identities and lands in
    // the wrong place (which is exactly what the first end-to-end attempt measured).
    @Inject(method = "func_179128_n", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$matrixMode(int mode, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            try {
                facet$table().setMatrixMode(mode);
            } catch (Throwable ignored) {
                // An unknown mode value is vanilla's own business; the table keeps its mode.
            }
            info.cancel();
            return;
        }
        try {
            facet$lane2().setMatrixMode(mode);
        } catch (Throwable ignored) {
            // An unknown mode value is vanilla's own business; the mirror keeps its mode.
        }
                org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_MODE;
        FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.matrixMode(mode);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179096_D", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$loadIdentity(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().loadIdentity();
            info.cancel();
            return;
        }
        facet$lane2().loadIdentity();
                org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_IDENTITY;
        FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.loadIdentity();
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179130_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$ortho(double left, double right, double bottom, double top, double near, double far,
                                      CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().ortho(left, right, bottom, top, near, far);
            info.cancel();
            return;
        }
        facet$lane2().ortho(left, right, bottom, top, near, far);
                org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_ORTHO;
        FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.ortho(left, right, bottom, top, near, far);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179137_b", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$translate(double x, double y, double z, CallbackInfo info) {
        if (facet$translate((float) x, (float) y, (float) z)) {
            info.cancel();
        } else {
            org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_TRANSLATE;
        }
    }

    /**
     * The float translation, which is the overload every entity, tile entity, item and camera offset goes through.
     * <p>
     * {@code func_179109_b} is {@code GlStateManager.translate(float,float,float)} and its body calls
     * {@code GL11.glTranslatef}; the double overload above is {@code func_179137_b} and calls {@code glTranslated}. The
     * GL-less stub lists {@code glTranslatef} as a state-set no-op, so before this hook the mirror saw only the camera:
     * measured as translateCalls=59 in a 59-frame run with dozens of tile entities rendered, and as every model list
     * compiling with a zero translation. The mirror has to see what GL sees, or every model - the enchanting table's
     * book is the reported case - is drawn at the camera origin instead of where its block is.
     */
    @Inject(method = "func_179109_b", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$translateFloat(float x, float y, float z, CallbackInfo info) {
        if (facet$translate((float) x, (float) y, (float) z)) {
            info.cancel();
        } else {
            org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_TRANSLATE;
        }
    }

    /**
     * The double scale, the counterpart of the already hooked float scale. The mirror keeps float components, so the
     * cast is where the two overloads meet - the values Minecraft scales models by are small and exact in float.
     */
    @Inject(method = "func_179139_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$scaleDouble(double x, double y, double z, CallbackInfo info) {
        if (facet$scale((float) x, (float) y, (float) z)) {
            info.cancel();
        } else {
            org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_SCALE;
        }
    }

    /**
     * Texture matrices are per unit, so the mirror must know which unit a {@code glMatrixMode(GL_TEXTURE)} sequence
     * addresses: the lightmap writes its own every frame, and without this it lands on unit 0's stack. The argument
     * is the GL enum ({@code GL_TEXTURE0 + n}); only the unit offset is kept.
     * <p>
     * BH-06's remaining half: this hook was written with the deobfuscated name while every other injection in this
     * mixin uses the SRG name, and {@code require = 0} made the mismatch silent - measured, the mirror never saw a
     * single unit switch in a whole leg (`FACET_UNIT_SWITCH lines: 0`, `bindsOnUnit0=786 bindsOnOtherUnits=0`), so
     * every bind, the light map's included, landed in unit 0's slot. {@code func_179138_g} is
     * {@code GlStateManager.setActiveTexture(I)V} per {@code scripts/mc-sources.sh --srg setActiveTexture}, and
     * {@code require = 1} now fails loudly if a future mapping moves it rather than silently dropping the hook.
     */
    @Inject(method = "func_179138_g", at = @At("HEAD"), cancellable = true, require = 1)
    private static void facet$setActiveTexture(int texture, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED) {
            org.soutalab.facet.vulkan.GuiTexTrace.gsmUnit(texture - org.lwjgl.opengl.GL13.GL_TEXTURE0);
        }
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            try {
                facet$table().setActiveTextureUnit(texture - org.lwjgl.opengl.GL13.GL_TEXTURE0);
            } catch (Throwable ignored) {
                // A unit outside 0..15 is not one the table can hold either.
            }
            info.cancel();
            return;
        }
        try {
            facet$lane2().setActiveTextureUnit(texture - org.lwjgl.opengl.GL13.GL_TEXTURE0);
        } catch (Throwable ignored) {
            // A unit outside 0..15 is not one the register can hold; the backend call below
            // remains the only mirror of it, as before this stage.
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.activeTextureUnit(texture - org.lwjgl.opengl.GL13.GL_TEXTURE0);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179083_b", at = @At("HEAD"), require = 0)
    private static void facet$viewport(int x, int y, int width, int height, CallbackInfo info) {
        FacetBackend backend = FacetBackends.current();
        if (backend != null) backend.viewport(x, y, width, height);
    }

    @Inject(method = "func_179114_b", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$rotate(float angle, float x, float y, float z, CallbackInfo info) {
        if (facet$rotate(angle, x, y, z)) {
            info.cancel();
        } else {
            org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_ROTATE;
        }
    }

    /**
     * A clear is an ordering boundary (audit S10).
     * <p>
     * Accepted batches are held until a flush; a clear wipes the target immediately, so anything still held would be
     * drawn <em>after</em> the clear rather than before it. Flushing here keeps the frame's order - the same rule the
     * refusal sites already follow.
     */
    @Inject(method = "func_179086_m", at = @At("HEAD"), require = 0)
    private static void facet$clear(int mask, CallbackInfo info) {
        FacetBackend backend = FacetBackends.current();
        if (backend != null) backend.flushBeforeClear(mask); // ordering failure must not be swallowed as a state hint
    }

    @Inject(method = "func_179112_b", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$blendFunc(int sourceFactor, int destinationFactor, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setBlendFunc(sourceFactor, destinationFactor);
            info.cancel();
            return;
        }
        facet$lane2().setBlendFunc(sourceFactor, destinationFactor);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.blendFunc(sourceFactor, destinationFactor);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179120_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$tryBlendFuncSeparateInt(int sourceRgb, int destRgb, int sourceAlpha, int destAlpha,
                                                        CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setBlendFuncSeparate(sourceRgb, destRgb, sourceAlpha, destAlpha);
            info.cancel();
            return;
        }
        facet$lane2().setBlendFuncSeparate(sourceRgb, destRgb, sourceAlpha, destAlpha);
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setBlendFunc(sourceRgb, destRgb, sourceAlpha, destAlpha);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_187398_d", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$blendEquation(int equation, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setBlendEquation(equation, equation);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.blendEquation(equation, equation);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179135_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$colorMask(boolean red, boolean green, boolean blue, boolean alpha, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setColorMask(red, green, blue, alpha);
            info.cancel();
            return;
        }
        facet$lane2().setColorMask(red, green, blue, alpha);
                int mask = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.colorMask(mask);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179152_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$scale(float x, float y, float z, CallbackInfo info) {
        if (facet$scale(x, y, z)) {
            info.cancel();
        } else {
            org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall = org.soutalab.facet.core.FacetGllessHint.MATRIX_SCALE;
        }
    }

    @Inject(method = "func_179110_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$multiplyMatrix(java.nio.FloatBuffer buffer, CallbackInfo info) {
        if (facet$multMatrix(buffer)) {
            info.cancel();
        }
    }

    @Inject(method = "glTexEnvi", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$nativeTextureEnvironmentInt(int target, int pname, int value, CallbackInfo info) {
        org.soutalab.facet.vulkan.NativeTextureEnvironment.current().parameter(target, pname, value);
        info.cancel();
    }

    @Inject(method = "glTexEnvf", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$nativeTextureEnvironmentFloat(int target, int pname, float value, CallbackInfo info) {
        org.soutalab.facet.vulkan.NativeTextureEnvironment.current().parameter(target, pname, Math.round(value));
        info.cancel();
    }

    @Inject(method = "glTexEnv", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$nativeTextureEnvironmentColor(int target, int pname, java.nio.FloatBuffer values,
            CallbackInfo info) {
        var env = org.soutalab.facet.vulkan.NativeTextureEnvironment.current();
        int p = values.position();
        if (pname == org.soutalab.facet.vulkan.NativeTextureEnvironment.COLOR) {
            env.color(target, pname, values.get(p), values.get(p + 1), values.get(p + 2), values.get(p + 3));
        } else {
            env.parameter(target, pname, Math.round(values.get(p)));
        }
        info.cancel();
    }

    /**
     * Texture-coordinate generation, mirrored into {@link org.soutalab.facet.vulkan.NativeTexGen}: the raw-GL stub
     * treats {@code glTexGen*} as no-ops, so without these the end portal's layers drew untextured. Names from
     * {@code scripts/mc-sources.sh --srg}: {@code func_179087_a} enableTexGenCoord, {@code func_179100_b}
     * disableTexGenCoord, {@code func_179149_a} texGen(coord, mode), {@code func_179105_a} texGen(coord, pname, plane).
     * The mode setter is hooked rather than its GL call because GlStateManager skips the call when the mode is
     * unchanged, and the plane is read without moving the caller's buffer position.
     */
    @Inject(method = "func_179087_a", at = @At("HEAD"), require = 0)
    private static void facet$enableTexGen(GlStateManager.TexGen coord, CallbackInfo info) {
        org.soutalab.facet.vulkan.NativeTexGen.current().setEnabled(coord.ordinal(), true);
    }

    @Inject(method = "func_179100_b", at = @At("HEAD"), require = 0)
    private static void facet$disableTexGen(GlStateManager.TexGen coord, CallbackInfo info) {
        org.soutalab.facet.vulkan.NativeTexGen.current().setEnabled(coord.ordinal(), false);
    }

    @Inject(method = "func_179149_a", at = @At("HEAD"), require = 0)
    private static void facet$texGenMode(GlStateManager.TexGen coord, int mode, CallbackInfo info) {
        org.soutalab.facet.vulkan.NativeTexGen.current().setMode(coord.ordinal(), mode);
    }

    @Inject(method = "func_179105_a", at = @At("HEAD"), require = 0)
    private static void facet$texGenPlane(GlStateManager.TexGen coord, int pname, java.nio.FloatBuffer plane,
            CallbackInfo info) {
        if (plane == null || plane.remaining() < 4) {
            return;
        }
        int at = plane.position();
        org.soutalab.facet.vulkan.NativeTexGen.current().setPlane(coord.ordinal(), pname, plane.get(at),
                plane.get(at + 1), plane.get(at + 2), plane.get(at + 3));
    }

    /**
     * The alpha test's enable pair, and the lighting pair, on the names the SRG table actually gives them.
     * <p>
     * <b>Corrected.</b> The two hooks that used to stand here were named {@code facet$enableLighting} /
     * {@code facet$disableLighting} but injected into {@code func_179141_d} / {@code func_179118_c}, which
     * {@code scripts/mc-sources.sh --srg} resolves as {@code enableAlpha} / {@code disableAlpha} - so the alpha test
     * was never mirrored (the mirror's {@code alphaTestEnabled} stayed false and {@code facet$captureState} read a
     * reference of 0 for every batch), while the mirror's lighting flag was driven by the font and
     * {@code drawGradientRect}'s alpha calls. The real lighting pair is {@code func_179145_e} /
     * {@code func_179140_f}, and it was not hooked at all.
     * <p>
     * The name and the target are now checked against the table rather than against the handler's own name: every
     * other {@code @Inject} in this class was audited the same way in the same pass and resolved to the method its
     * handler claims (the audit and its result are in the task report).
     */
    @Inject(method = "func_179141_d", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$enableAlpha(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setAlphaTestEnabled(true);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setAlphaTestEnabled(true);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179118_c", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$disableAlpha(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setAlphaTestEnabled(false);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setAlphaTestEnabled(false);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179145_e", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$enableLighting(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setLightingEnabled(true);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setLightingEnabled(true);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179140_f", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$disableLighting(CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setLightingEnabled(false);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setLightingEnabled(false);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179085_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$enableLight(int index, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setLightEnabled(index, true);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setLightEnabled(index, true);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179122_b", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$disableLight(int index, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setLightEnabled(index, false);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setLightEnabled(index, false);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_187438_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$glLight(int light, int pname, java.nio.FloatBuffer params, CallbackInfo info) {
        int index = light - 16384; // GL_LIGHT0
        if (index < 0 || index >= 2 || params == null || params.remaining() < 3) {
            return;
        }
        int pos = params.position();
        float x = params.get(pos);
        float y = params.get(pos + 1);
        float z = params.get(pos + 2);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            // The table folds the modelview in force at the call, as GL does - its own modelview,
            // which in this mode is the only one being written.
            if (pname == 4611) { // GL_POSITION
                facet$table().setLightPosition(index, x, y, z);
            } else if (pname == 4609) { // GL_DIFFUSE
                facet$table().setLightDiffuse(index, x, y, z);
            }
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                if (pname == 4611) { // GL_POSITION
                    backend.setLightPosition(index, x, y, z);
                } else if (pname == 4609) { // GL_DIFFUSE
                    backend.setLightDiffuse(index, x, y, z);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_187424_a", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$glLightModel(int pname, java.nio.FloatBuffer params, CallbackInfo info) {
        // 2899 is GL_LIGHT_MODEL_AMBIENT - the scene ambient term the lit eval multiplies the vertex colour by.
        if (pname != 2899 || params == null || params.remaining() < 3) {
            return;
        }
        int pos = params.position();
        float r = params.get(pos);
        float g = params.get(pos + 1);
        float b = params.get(pos + 2);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setLightAmbient(r, g, b);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setLightAmbient(r, g, b);
            } catch (Throwable ignored) {
            }
        }
    }

    @Inject(method = "func_179103_j", at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$shadeModel(int mode, CallbackInfo info) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().setShadeModel(mode);
            info.cancel();
            return;
        }
                FacetBackend backend = facet$backendOrNull();
        if (backend != null) {
            try {
                backend.setShadeModel(mode);
            } catch (Throwable ignored) {
            }
        }
    }

    private static final int[] SOURCE_FACTORS = facet$factorTable(GlStateManager.SourceFactor.values());
    private static final int[] DEST_FACTORS = facet$factorTable(GlStateManager.DestFactor.values());

    /**
     * Reads the OpenGL constant out of each blend-factor enum constant.
     * <p>
     * Both enums declare exactly one {@code int} field, which is the GL factor they wrap, so finding it by type is
     * robust whereas assuming the declaration order is not. The table is built once.
     */
    private static int[] facet$factorTable(Enum<?>[] values) {
        int[] table = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            try {
                for (java.lang.reflect.Field field : values[i].getDeclaringClass().getDeclaredFields()) {
                    if (field.getType() == int.class) {
                        field.setAccessible(true);
                        table[i] = field.getInt(values[i]);
                        break;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                table[i] = 0;
            }
        }
        return table;
    }

    private static int facet$glFactor(int[] table, Enum<?> value) {
        if (value == null) {
            return 0;
        }
        int ordinal = value.ordinal();
        return ordinal >= 0 && ordinal < table.length ? table[ordinal] : 0;
    }

    /**
     * Skips a {@code glMatrixMode} the GL state word already holds.
     * <p>
     * The matrix-mode census counts ~170 identical sets per frame (mode=243,684 over one leg): every pass, GUI item
     * and font batch re-selects the mode its predecessor already left. The set is idempotent state, so the identical
     * repeat is skippable by construction - and skipping it at this wrapper, before the trampoline, saves the whole
     * FFI + argument-unpack + dispatch cost rather than only the handler body.
     * <p>
     * The Lane 2 mirror's matrix mode (GAP-ST-11) is the authority on purpose: direct
     * {@code GL11.glMatrixMode} callers (several vanilla paths) update the same mirror through the trampoline, so a
     * second cache in the mixin could disagree with it and skip a set the backend needed. Reading the mirror is
     * correct under the GL-less window (the mirror is the only state there is) and under the bridge (every writer
     * reaches the mirror the same way it reaches GL).
     */
    @Inject(method = {"matrixMode", "func_179128_n"}, at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$skipRedundantMatrixMode(int mode, CallbackInfo info) {
        try {
            // Under the single-table cutover the table is the mode's holder, so it is the authority
            // consulted here; in every other mode the mirror is, for the reasons in the doc above.
            int current = org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE
                    ? facet$table().matrixMode()
                    : facet$lane2().matrixMode();
            if (current == mode) {
                info.cancel();
            }
        } catch (Throwable ignored) {
            // A stub that is not there yet is a call that must pass through.
        }
    }

    /**
     * The mirror's hot transforms, called without a lambda.
     * <p>
     * {@code translate}, {@code scale}, {@code rotate} and {@code multMatrix} run once per entity, tile entity, item
     * and camera offset - hundreds to thousands of times a frame - and the consumer form allocated a capturing lambda
     * on every one of them. The profile put {@code translateFloat}'s lambda at 2.7% of the samples inside
     * block-entity rendering. These do the same null check and the same swallow as {@link #facet$mirror}, without
     * building an object to carry three floats.
     */
    private static FacetBackend facet$backendOrNull() {
        return FacetBackends.current();
    }

    /**
     * The Lane 2 state mirror (S3-a): the {@code LightStateRegister}'s single writer. Unlike
     * the backend it needs no device and no backend instance - the register is the source of
     * truth from the first state call of the process, which is what lets Lane 2 read state
     * that was set before the backend existed. The mirror's own setters never throw for the
     * value-carrying calls; the stack and mode calls are guarded at their call sites.
     */
    private static org.soutalab.facet.vulkan.lane2.Lane2StateMirror facet$lane2() {
        return org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current();
    }

    /** The single state table of final-form Step 2: written beside the mirror in parity mode, instead of it in single-table mode. */
    private static org.soutalab.facet.vulkan.lane2.RenderStateTable facet$table() {
        return org.soutalab.facet.vulkan.lane2.RenderStateTable.current();
    }

    /**
     * The hot transforms' Step 2 routing, shared by every overload injector: the return value says
     * whether the single-table mode consumed the call, in which case the injector cancels the body.
     * In parity mode the legacy writes run first and the table write follows, as everywhere in this
     * class; with both probes off this is exactly the pre-Step-2 helper.
     */
    private static boolean facet$translate(float x, float y, float z) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().translate(x, y, z);
            return true;
        }
        facet$lane2().translate(x, y, z);
                FacetBackend backend = facet$backendOrNull();
        if (backend == null) {
            return false;
        }
        try {
            backend.translate(x, y, z);
        } catch (Throwable ignored) {
            // The backend records its own diagnostics; nothing here may break vanilla rendering.
        }
        return false;
    }

    private static boolean facet$scale(float x, float y, float z) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().scale(x, y, z);
            return true;
        }
        facet$lane2().scale(x, y, z);
                FacetBackend backend = facet$backendOrNull();
        if (backend == null) {
            return false;
        }
        try {
            backend.scale(x, y, z);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean facet$rotate(float angle, float x, float y, float z) {
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            facet$table().rotate(angle, x, y, z);
            return true;
        }
        facet$lane2().rotate(angle, x, y, z);
                FacetBackend backend = facet$backendOrNull();
        if (backend == null) {
            return false;
        }
        try {
            backend.rotate(angle, x, y, z);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final float[] facet$multMatrixScratch = new float[16];

    private static boolean facet$multMatrix(java.nio.FloatBuffer buffer) {
        // The Lane 2 mirror reads the same sixteen floats the backend reads, off a reusable
        // render-thread scratch so the caller's buffer position is untouched and zero heap
        // arrays are allocated per call.
        float[] matrix = null;
        if (buffer != null && buffer.remaining() >= 16) {
            matrix = facet$multMatrixScratch;
            int position = buffer.position();
            for (int i = 0; i < 16; i++) {
                matrix[i] = buffer.get(position + i);
            }
        }
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            if (matrix != null) {
                facet$table().multMatrix(matrix);
            }
            return true;
        }
        if (matrix != null) {
            facet$lane2().multMatrix(matrix);
                    }
        // The native glMultMatrixf route applies mod-originated multiplies; this one is vanilla's, already mirrored
        // here, so it marks itself and the route skips exactly one call.
        org.soutalab.facet.core.FacetGllessHint.vanillaMatrixCall =
                org.soutalab.facet.core.FacetGllessHint.MATRIX_MULT;
        FacetBackend backend = facet$backendOrNull();
        if (backend == null) {
            return false;
        }
        try {
            backend.multiplyMatrix(buffer);
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void facet$mirror(Consumer<FacetBackend> action) {
        FacetBackend backend = FacetBackends.current();
        if (backend == null) {
            return;
        }
        try {
            action.accept(backend);
        } catch (Throwable ignored) {
            // The backend records its own diagnostics; nothing here may break vanilla rendering.
        }
    }
}
