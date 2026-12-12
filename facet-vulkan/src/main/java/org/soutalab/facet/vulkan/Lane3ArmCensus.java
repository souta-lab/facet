package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;

/**
 * C-03 seat instrument, second layer (stacked on q-facet-v040-1613): the per-draw /
 * per-frame census the facet-c03seat2-1213 separation (RESULT-2026-12-13 section 3)
 * requires before a re-run leg can decide between the ranked seats S1-S4 instead of
 * re-confirming "0px". {@link Lane3FrameTargetCensus} names which target Lane 3 main
 * draws record into and which image the present serves; this census names, for the
 * same accepted main draws, the state they record under and the frame they belong
 * to, so one leg run separates:
 * <ul>
 *   <li><b>S1 (depth)</b> - the first main draw's {@code depthTest}/{@code depthFunc}
 *       per frame, read beside the deferred main depth clear census below: a frame
 *       whose clear was deferred but never consumed before its first main draw (or
 *       consumed by Lane 2 instead) leaves its GUI shapes testing against the
 *       retained world depth;</li>
 *   <li><b>S2 (transform)</b> - the draw's vertex NDC bounds under the GLSM
 *       fixed-function matrices (projection x modelView) as they stand at the
 *       sink's acceptance seat, the exact snapshot the streaming re-issue takes.
 *       Bounds are computed only when the span's location-0 attribute is a float3 /
 *       float4 position readable in the persistently mapped buffer; every other
 *       draw counts as {@code ndcUnknown} rather than inventing a number. The
 *       projection itself runs only under the per-draw line gate below (a leg
 *       reading S2 enables it; the state / clear / pairing census is always on,
 *       so a draw noted with the gate off counts {@code ndcUnknown}). Draws of
 *       a guest-shader program whose transform does not ride the GLSM matrices
 *       read as the GLSM snapshot too - the field is named {@code ndcGlsm} for
 *       exactly that reason;</li>
 *   <li><b>S3 (frame boundary)</b> - per frame: whether the frame's command buffer
 *       reached the submit queue ({@code noteFrameSubmitted}) and whether a present
 *       consumed it ({@code notePresent}), paired with the opener census: frames
 *       the GUI bracket opened ({@code noteOpenerOpened}) that never reached a
 *       submit are counted apart as {@code openerNotSubmitted} once a later frame
 *       has submitted past them;</li>
 *   <li><b>S4 (fixed-function mapping)</b> - the first main draw's cull mode,
 *       effective front face (PresentFlip applied, as the pipeline resolves it),
 *       colour write mask and blend enable/factors per frame.</li>
 * </ul>
 * The deferred main depth clear census is per frame: {@code clearDeferred} counts
 * deferrals (Lane 2's {@code facet$deferDepthOnlyMainClear}), consumption is split
 * by consumer ({@code lane3} = the sink consumed it ahead of a main draw,
 * {@code lane2} = a Lane 2 group/window/rescue took it), and a consumption that
 * lands before the frame's first Lane 3 main draw is counted apart - that ordering
 * is S1's deciding observation. A frame that deferred a clear and shows no
 * consumption at all counts as {@code clearUnconsumedFrames}.
 * <p>
 * The recording-vs-present image pairing of q-1613 is re-checked per frame here:
 * a present whose served image differs from the colour image that frame's main
 * draws recorded into counts {@code presentImageMismatch} (S5's final drop-out).
 * <p>
 * Output discipline: the aggregates ride the {@code FACET_VERIFY} line through
 * {@link #summary()} (always on, like the target census). The per-draw lines the
 * seat analysis asks for - one line per accepted Lane 3 main draw carrying frame,
 * depth/cull/mask/blend state, NDC bounds and the frame's submit/present outcome
 * as known at print time - print under {@code -Dfacet.debug.c03ArmCensus=true}
 * (registered in {@code FacetDebugFlags}), capped per frame with suppression
 * counted, in the {@link GuiDrawCensus} discipline. Frame outcomes that resolve
 * after the draw (submit / present) are carried on the summary's per-frame tail
 * ({@code lastFrame{...}}) and in the aggregate pairing counters.
 */
public final class Lane3ArmCensus {

    /** The per-draw line gate: one static-final boolean read per seat while off. */
    public static final boolean LINES = DebugProps.bool("facet.debug.c03ArmCensus");

    /** Most per-draw lines printed per frame; suppression is counted, never silent. */
    static final int MAX_LINES_PER_FRAME = 128;

    /** Frame records retained for pairing; older records fold into the closed aggregates. */
    private static final int MAX_FRAME_RECORDS = 128;

    private static final java.util.LinkedHashMap<Long, FrameRec> FRAMES =
            new java.util.LinkedHashMap<Long, FrameRec>();

    private static long draws;
    private static long ndcKnownDraws;
    private static long ndcUnknownDraws;
    private static long ndcOutsideDraws;
    private static long depthTestDraws;
    private static long clearDeferred;
    private static long clearConsumedLane3;
    private static long clearConsumedLane2;
    private static long clearConsumedBeforeFirstMain;
    private static long presentImageMismatch;
    private static long lastSubmittedFrame = Long.MIN_VALUE;
    private static long closedFramesWithMain;
    private static long closedSubmitted;
    private static long closedPresented;
    private static long closedOpener;
    private static long closedOpenerSubmitted;
    private static long closedClearUnconsumedFrames;
    private static FrameRec lastFrameWithMain;

    private Lane3ArmCensus() {
    }

    /** One frame's pairing record: draws, first-draw state, clear, submit, present. */
    static final class FrameRec {
        final long frameId;
        long mainDraws;
        boolean firstStateTaken;
        boolean depthTest;
        int depthFunc;
        int cullMode;
        int frontFace;
        int colorWriteMask;
        boolean blendEnabled;
        int blendSrcRgb;
        int blendDstRgb;
        int blendSrcAlpha;
        int blendDstAlpha;
        float ndcMinX;
        float ndcMinY;
        float ndcMaxX;
        float ndcMaxY;
        boolean ndcAny;
        long recordImage;
        boolean clearDeferredHere;
        String clearConsumer;
        boolean clearBeforeFirstMain;
        boolean openerOpened;
        boolean submitted;
        boolean presented;
        long presentedImage;
        int linesPrinted;
        int linesSuppressed;

        FrameRec(long frameId) {
            this.frameId = frameId;
        }
    }

    private static FrameRec rec(long frameId) {
        FrameRec rec = FRAMES.get(frameId);
        if (rec == null) {
            rec = new FrameRec(frameId);
            FRAMES.put(frameId, rec);
            while (FRAMES.size() > MAX_FRAME_RECORDS) {
                java.util.Iterator<FrameRec> it = FRAMES.values().iterator();
                FrameRec eldest = it.next();
                it.remove();
                foldClosed(eldest);
            }
        }
        return rec;
    }

    private static void foldClosed(FrameRec rec) {
        if (rec.mainDraws > 0) {
            closedFramesWithMain++;
            if (rec.submitted) {
                closedSubmitted++;
            }
            if (rec.presented) {
                closedPresented++;
            }
            if (rec.clearDeferredHere && rec.clearConsumer == null) {
                closedClearUnconsumedFrames++;
            }
        }
        if (rec.openerOpened) {
            closedOpener++;
            if (rec.submitted) {
                closedOpenerSubmitted++;
            }
        }
    }

    /**
     * Notes one accepted Lane 3 main draw at the sink's census seat (beside the
     * target census note). {@code ndc} is {minX, minY, maxX, maxY} under the GLSM
     * matrices, or null when the draw's positions could not be projected at the
     * seat; {@code mainColorImage} is the frame target's colour image the draw
     * records into, or 0 when unreadable.
     */
    public static void noteMainDraw(long frameId, boolean depthTest, int depthFunc, int cullMode,
            int frontFace, int colorWriteMask, boolean blendEnabled, int blendSrcRgb, int blendDstRgb,
            int blendSrcAlpha, int blendDstAlpha, float[] ndc, long mainColorImage) {
        FrameRec rec = rec(frameId);
        draws++;
        rec.mainDraws++;
        if (!rec.firstStateTaken) {
            rec.firstStateTaken = true;
            rec.depthTest = depthTest;
            rec.depthFunc = depthFunc;
            rec.cullMode = cullMode;
            rec.frontFace = frontFace;
            rec.colorWriteMask = colorWriteMask;
            rec.blendEnabled = blendEnabled;
            rec.blendSrcRgb = blendSrcRgb;
            rec.blendDstRgb = blendDstRgb;
            rec.blendSrcAlpha = blendSrcAlpha;
            rec.blendDstAlpha = blendDstAlpha;
        }
        if (depthTest) {
            depthTestDraws++;
        }
        if (mainColorImage != 0L) {
            rec.recordImage = mainColorImage;
        }
        if (ndc == null) {
            ndcUnknownDraws++;
        } else {
            ndcKnownDraws++;
            if (!rec.ndcAny) {
                rec.ndcAny = true;
                rec.ndcMinX = ndc[0];
                rec.ndcMinY = ndc[1];
                rec.ndcMaxX = ndc[2];
                rec.ndcMaxY = ndc[3];
            } else {
                rec.ndcMinX = Math.min(rec.ndcMinX, ndc[0]);
                rec.ndcMinY = Math.min(rec.ndcMinY, ndc[1]);
                rec.ndcMaxX = Math.max(rec.ndcMaxX, ndc[2]);
                rec.ndcMaxY = Math.max(rec.ndcMaxY, ndc[3]);
            }
            if (ndc[0] > 1.0f || ndc[2] < -1.0f || ndc[1] > 1.0f || ndc[3] < -1.0f) {
                ndcOutsideDraws++;
            }
        }
        lastFrameWithMain = rec;
        if (LINES) {
            if (rec.linesPrinted < MAX_LINES_PER_FRAME) {
                rec.linesPrinted++;
                System.out.println("[Facet] FACET_C03_ARM_DRAW frame=" + frameId
                        + " depthTest=" + (depthTest ? 1 : 0)
                        + " depthFunc=" + depthFunc
                        + " cull=" + cullMode
                        + " frontFace=" + frontFace
                        + " colorMask=" + colorWriteMask
                        + " blend=" + (blendEnabled ? 1 : 0)
                        + " blendFunc=" + blendSrcRgb + "," + blendDstRgb
                        + "," + blendSrcAlpha + "," + blendDstAlpha
                        + " ndcGlsm=" + (ndc == null ? "unknown"
                                : "[" + round2(ndc[0]) + "," + round2(ndc[1]) + ".."
                                        + round2(ndc[2]) + "," + round2(ndc[3]) + "]")
                        + " recordImage=0x" + Long.toHexString(mainColorImage)
                        + " clearDeferred=" + (rec.clearDeferredHere ? 1 : 0)
                        + " clearConsumer=" + (rec.clearConsumer == null ? "none" : rec.clearConsumer));
            } else {
                rec.linesSuppressed++;
            }
        }
    }

    /** Notes one deferred main depth clear issued in {@code frameId} (Lane 2's deferral seat). */
    public static void noteDeferredClearDeferred(long frameId) {
        clearDeferred++;
        rec(frameId).clearDeferredHere = true;
    }

    /**
     * Notes one consumption of a deferred main depth clear. {@code consumer} is
     * {@code "lane3"} when the sink applied it ahead of a main draw, {@code "lane2"}
     * when a Lane 2 group, window or rescue took it. Whether it landed before the
     * frame's first Lane 3 main draw is read from the frame record itself.
     */
    public static void noteDeferredClearConsumed(long frameId, String consumer) {
        FrameRec rec = rec(frameId);
        if ("lane3".equals(consumer)) {
            clearConsumedLane3++;
        } else {
            clearConsumedLane2++;
        }
        rec.clearConsumer = consumer;
        if (rec.mainDraws == 0) {
            rec.clearBeforeFirstMain = true;
            clearConsumedBeforeFirstMain++;
        }
    }

    /** Notes that {@code frameId}'s command buffer reached the submit queue. */
    public static void noteFrameSubmitted(long frameId) {
        rec(frameId).submitted = true;
        if (frameId > lastSubmittedFrame) {
            lastSubmittedFrame = frameId;
        }
    }

    /**
     * Notes the present that consumed {@code frameId}, serving
     * {@code presentedImage}: the S5 pairing of the image the frame's main draws
     * recorded into against the image the present actually served.
     */
    public static void notePresent(long frameId, long presentedImage) {
        FrameRec rec = rec(frameId);
        rec.presented = true;
        rec.presentedImage = presentedImage;
        if (rec.recordImage != 0L && presentedImage != 0L && rec.recordImage != presentedImage) {
            presentImageMismatch++;
        }
    }

    /** Notes that the GUI bracket's opener opened {@code frameId}'s recording. */
    public static void noteOpenerOpened(long frameId) {
        rec(frameId).openerOpened = true;
    }

    private static String round2(float value) {
        return Float.toString(Math.round(value * 100.0f) / 100.0f);
    }

    /** The one-line readout the {@code FACET_VERIFY} summary carries. */
    public static String summary() {
        long framesWithMain = closedFramesWithMain;
        long submitted = closedSubmitted;
        long presented = closedPresented;
        long opener = closedOpener;
        long openerSubmitted = closedOpenerSubmitted;
        long openerNotSubmitted = 0;
        long clearUnconsumed = closedClearUnconsumedFrames;
        for (FrameRec rec : FRAMES.values()) {
            if (rec.mainDraws > 0) {
                framesWithMain++;
                if (rec.submitted) {
                    submitted++;
                }
                if (rec.presented) {
                    presented++;
                }
                if (rec.clearDeferredHere && rec.clearConsumer == null) {
                    clearUnconsumed++;
                }
            }
            if (rec.openerOpened) {
                opener++;
                if (rec.submitted) {
                    openerSubmitted++;
                } else if (rec.frameId < lastSubmittedFrame) {
                    openerNotSubmitted++;
                }
            }
        }
        StringBuilder out = new StringBuilder(320);
        out.append("lane3Arm[draws=").append(draws)
                .append(" depthTestDraws=").append(depthTestDraws)
                .append(" ndcKnown=").append(ndcKnownDraws)
                .append(" ndcUnknown=").append(ndcUnknownDraws)
                .append(" ndcOutside=").append(ndcOutsideDraws)
                .append(" framesWithMain=").append(framesWithMain)
                .append(" framesSubmitted=").append(submitted)
                .append(" framesPresented=").append(presented)
                .append(" clearDeferred=").append(clearDeferred)
                .append(" clearLane3=").append(clearConsumedLane3)
                .append(" clearLane2=").append(clearConsumedLane2)
                .append(" clearBeforeFirstMain=").append(clearConsumedBeforeFirstMain)
                .append(" clearUnconsumedFrames=").append(clearUnconsumed)
                .append(" openerFrames=").append(opener)
                .append(" openerSubmitted=").append(openerSubmitted)
                .append(" openerNotSubmitted=").append(openerNotSubmitted)
                .append(" presentImageMismatch=").append(presentImageMismatch);
        FrameRec last = lastFrameWithMain;
        if (last != null) {
            out.append(" lastFrame{id=").append(last.frameId)
                    .append(" draws=").append(last.mainDraws)
                    .append(" depthTest=").append(last.depthTest ? 1 : 0)
                    .append(" depthFunc=").append(last.depthFunc)
                    .append(" cull=").append(last.cullMode)
                    .append(" frontFace=").append(last.frontFace)
                    .append(" colorMask=").append(last.colorWriteMask)
                    .append(" blend=").append(last.blendEnabled ? 1 : 0)
                    .append(" ndcGlsm=").append(last.ndcAny
                            ? "[" + round2(last.ndcMinX) + "," + round2(last.ndcMinY) + ".."
                                    + round2(last.ndcMaxX) + "," + round2(last.ndcMaxY) + "]"
                            : "unknown")
                    .append(" clearDeferred=").append(last.clearDeferredHere ? 1 : 0)
                    .append(" clearConsumer=")
                    .append(last.clearConsumer == null ? "none" : last.clearConsumer)
                    .append(" clearBeforeFirstMain=").append(last.clearBeforeFirstMain ? 1 : 0)
                    .append(" opener=").append(last.openerOpened ? 1 : 0)
                    .append(" submitted=").append(last.submitted ? 1 : 0)
                    .append(" presented=").append(last.presented ? 1 : 0)
                    .append("}");
        }
        out.append("]");
        return out.toString();
    }

    /** Test-only reset: the census is process-wide, so a test starts clean. */
    static void resetForTest() {
        FRAMES.clear();
        draws = 0;
        ndcKnownDraws = 0;
        ndcUnknownDraws = 0;
        ndcOutsideDraws = 0;
        depthTestDraws = 0;
        clearDeferred = 0;
        clearConsumedLane3 = 0;
        clearConsumedLane2 = 0;
        clearConsumedBeforeFirstMain = 0;
        presentImageMismatch = 0;
        lastSubmittedFrame = Long.MIN_VALUE;
        closedFramesWithMain = 0;
        closedSubmitted = 0;
        closedPresented = 0;
        closedOpener = 0;
        closedOpenerSubmitted = 0;
        closedClearUnconsumedFrames = 0;
        lastFrameWithMain = null;
    }
}
