package org.soutalab.facet.vulkan;

/**
 * The font bridge of {@link Lane2ImmediateRecorder}: the glue between {@link FontBatch} and the
 * recorder's submission path - the coalesced font run's submission, its matrix/state boundary
 * flushes, and the refusal/retention/glyph censuses a leg reads. Extracted from the recorder
 * (monolith split Phase A1, pure extraction: no behaviour change); the recorder keeps one-line
 * delegations under the original signatures, and state the rest of the recorder shares
 * ({@code fontBatch}, {@code fontRunSubmitting}, the GL matrices) stays on the host.
 */
final class Lane2FontBridge {

    final Lane2ImmediateRecorder host;

    Lane2FontBridge(Lane2ImmediateRecorder host) {
        this.host = host;
    }

    /** Scratch for the font run's save of the two matrices: the save is method-local, so two arrays serve every flush. */
    final float[] fontRunProjectionScratch = new float[16];

    final float[] fontRunModelViewScratch = new float[16];

    /**
     * Font runs the sink refused, i.e. runs FontBatch now keeps in its retention queue and offers again.
     * <p>
     * This is the number that says whether the retention is exercised at all: the sink used to answer every run with
     * {@code true}, so the queue could only be entered by a thrown submission and the counter would have read zero on
     * every leg whichever way the picture went. It is reported with the font domain's other counters in the shutdown
     * summary ({@code FACET_FONT_GLYPH_SUMMARY}) and named once in the log.
     */
    long fontRunRefusals;

    /** How many refusal lines have printed; bounded so a refusal storm is one line, not a log of its own. */
    int fontRunRefusalLogs;

    /** Whether the font run census has printed; a leg may tear down more than one world. */
    boolean fontRunCensusPrinted;

    boolean fontCensusExitHookInstalled;

    /**
     * A matrix change is a boundary for the coalesced font run (task-59). The run's quads were appended while these
     * matrices were current, and the submission path captures the matrices at submit time - so a run held across a
     * matrix change would be drawn with the transform of whatever came last (the measured symptom with the batching
     * on: garbled menu button labels, a rotated splash and block-like copyright text). Flushing before the change is
     * applied keeps every quad with the matrices it was written for.
     */
    boolean facet$submitFontRun(FontBatch.Run run) {
        int savedTexture = this.host.immediateState.boundTextureName();
        boolean savedTexture2d = this.host.immediateState.texture2dEnabled();
        boolean savedAlphaTest = this.host.immediateState.alphaTestEnabled();
        float savedAlphaRef = this.host.immediateState.alphaFuncReference();
        System.arraycopy(this.host.glProjection, 0, this.fontRunProjectionScratch, 0, 16);
        System.arraycopy(this.host.glModelView, 0, this.fontRunModelViewScratch, 0, 16);
        float[] savedProjection = this.fontRunProjectionScratch;
        float[] savedModelView = this.fontRunModelViewScratch;
        int savedUnit = this.host.immediateState.activeTextureUnit();
        // The run's matrices are installed below and the mirror's "moved since the last capture" flag is cleared for
        // the submission, so the flag has to come back exactly as it was: the saved matrices are the ones the mirror
        // had, and if it had moved they are stale - leaving the flag clear would hand the next batch a stale matrix.
        boolean savedMatricesDirty = this.host.matricesDirty;
        // The font-run provenance flag (see the field): set for the submission below, whose
        // group closes stamp themselves from it, and restored with the rest of the state.
        boolean savedFontRunSubmitting = this.host.fontRunSubmitting;
        try {
            // The run's texture must land on unit 0 - the sampler the group's shader reads and the unit
            // boundTextureName() reports. bindTexture writes the ACTIVE unit, and a flush that happens while the
            // game had unit 1 selected (the light map unit OpenGlHelper binds) would leave unit 0 holding the last
            // page the game bound - measured as ja_jp text rendered from whatever page texture unit 0 still named:
            // カ drew page_00's «, 語 drew page_30's glyphs, while the run itself carried the right page.
            this.host.immediateState.activeTextureUnit(0);
            this.host.immediateState.texture2dEnabled(true);
            this.host.immediateState.bindTexture(run.texture);
            // The run's texture is also bound through the direct-GL route: submitImmediateBatch supersedes
            // boundTexture with the live glBindTexture whenever the latest bind came through that route, and a
            // state-model write alone is invisible to it. Without this the last page the game bound for the NEXT
            // glyph overrode the run's texture at flush - measured as ja_jp text drawn from the wrong page at the
            // right cell: カ rendered page_00's «, 漢 rendered page_5b's glyph.
            NativeTextureBindings.current().noteBoundTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, run.texture);
            this.host.immediateState.alphaTestEnabled(run.alphaTest);
            this.host.immediateState.alphaFuncReference(run.alphaRef);
            System.arraycopy(run.projection, 0, this.host.glProjection, 0, 16);
            System.arraycopy(run.modelView, 0, this.host.glModelView, 0, 16);
            // The run's matrices are the ones it was appended under, so the mirror's "moved since the last capture"
            // flag must not make the submission below re-capture the live ones over them. It could: a matrix operation
            // between the append and this flush sets the flag, and submitImmediateBatchBody captures on it - which
            // would draw the run with a transform it was never appended under.
            this.host.matricesDirty = false;
            // The sink's contract is that a refused run comes back as false so FontBatch can retain it and offer it
            // again at the next flush - {@link FontBatch.RunSink}'s own doc: "a refused run that is dropped is text
            // drawn by nobody". This returned true unconditionally, so the retention queue could only ever be entered
            // by a *thrown* submission, and submitImmediateBatch does not throw on a refusal - it returns false. The
            // queue was therefore unreachable through the shipped sink and every refused glyph run was lost in
            // silence. The calibrated world scene refuses no batch at all (refusedBeforeAppend=0), so this changes
            // nothing there; the scenes where a run can be refused are the ones with a custom program bound or a
            // target that is not ready, and there the text was drawn by nobody.
            this.host.fontRunSubmitting = true;
            boolean accepted = this.host.submitImmediateBatch(run.format, run.stride, run.formatId, run.address,
                    run.vertexCount, run.drawMode);
            if (!accepted) {
                this.fontRunRefusals++;
                if (this.fontRunRefusalLogs < 4) {
                    this.fontRunRefusalLogs++;
                    System.out.println("[Facet] FACET_FONT_RUN_REFUSED reason=" + this.host.immediateLastRefusal
                            + " target=0x" + Long.toHexString(run.targetIdentity)
                            + " vertices=" + run.vertexCount + " texture=" + run.texture
                            + " (retained and offered again at the next flush)");
                }
            }
            return accepted;
        } catch (RuntimeException | LinkageError error) {
            this.host.immediateLastRefusal = "the coalesced font run could not be submitted: " + error;
            this.fontRunRefusals++;
            return false;
        } finally {
            this.host.fontRunSubmitting = savedFontRunSubmitting;
            this.host.immediateState.activeTextureUnit(0);
            this.host.immediateState.texture2dEnabled(savedTexture2d);
            this.host.immediateState.bindTexture(savedTexture);
            // Restore through the same direct route so the GL-binding record matches the state model again.
            NativeTextureBindings.current().noteBoundTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, savedTexture);
            this.host.immediateState.activeTextureUnit(savedUnit);
            this.host.immediateState.alphaTestEnabled(savedAlphaTest);
            this.host.immediateState.alphaFuncReference(savedAlphaRef);
            System.arraycopy(savedProjection, 0, this.host.glProjection, 0, 16);
            System.arraycopy(savedModelView, 0, this.host.glModelView, 0, 16);
            this.host.matricesDirty = savedMatricesDirty;
        }
    }

    void facet$fontMatrixBoundary() {
        this.host.fontBatch.facet$fontMatrixBoundary();
    }




    /**
     * Sends the pending run out through the normal submission path, and counts how it went: an intervening submission,
     * a group/pass/frame boundary, or a state change. The run is marked inactive <em>before</em> the submission so the
     * submission's own entry flush cannot see it again.
     */
    void facet$flushPendingFontBatch(String how) {
        this.host.fontBatch.facet$flushPendingFontBatch(how);
    }

    public String facet$fontBatchSummary() {
        return this.host.fontBatch.facet$fontBatchSummary();
    }


    /**
     * The font run's refusal and retention census, for a leg to read.
     * <p>
     * {@link FontBatch#facet$fontRetentionSummary()} existed with no caller, so "the retention is implemented and
     * unexercised" could not be told apart from "the retention is unreachable" - and it was the second: the sink
     * answered every run with {@code true}. The two summaries are printed together with the glyph capture's own
     * shutdown summary, which is the one place that runs after the last glyph of every configuration.
     */
    public String facet$fontRetentionSummary() {
        return this.host.fontBatch.facet$fontRetentionSummary()
                + " fontRunRefusals=" + this.fontRunRefusals;
    }


    /** The font run's draw-state witness, for a leg to read; see {@link #facet$fontRetentionSummary()}. */
    public String facet$fontStateSummary() {
        return this.host.fontBatch.facet$fontStateSummary();
    }


    /**
     * Prints the font run's refusal, retention and draw-state census once.
     * <p>
     * The two summaries existed with no caller, so "the retention never had to fire" and "the retention cannot fire"
     * were the same absence - and it was the second: the sink answered every run with {@code true}. The glyph
     * capture's shutdown summary carries them too, but a shutdown hook's stdout is not in the log (measured on leg
     * r39a-gate: {@code FACET_FONT_GLYPH_SUMMARY} appears in no file of the run), so this is the copy a leg can
     * actually read. Printed once, because a leg may tear down more than one world.
     * <p>
     * Callers: the world teardown, the verification summary's non-snapshot path (the fixture's final request -
     * added after the Gate 0 font legs showed a fixture that exits with its world loaded reaches neither a
     * teardown nor a readable shutdown hook), and the exit hook below as the last net.
     */
    /** {@return the {@code FACET_FONT_RUN_CENSUS} line}. Split out of the printer for the exit hook below. */
    String facet$fontRunCensusLine() {
        return "[Facet] FACET_FONT_RUN_CENSUS " + facet$fontRetentionSummary()
                + " " + facet$fontStateSummary()
                + " " + this.host.fontBatch.facet$fontAggregationSummary();
    }


    /**
     * {@return the {@code FACET_FONT_WITNESS_CENSUS} line}. Which witness closed each run: the world frame starts
     * one run per string segment, and folding two segments needs the name of the value that differs between them;
     * the census is one increment per closed run.
     */
    String facet$fontWitnessCensusLine() {
        return "[Facet] FACET_FONT_WITNESS_CENSUS " + this.host.fontBatch.facet$fontWitnessSummary();
    }


    /**
     * {@return the {@code FACET_FONT_GLYPH_CENSUS} line, or {@code null} when no capture registered a summary}.
     * The glyph capture's own counters, at the same point and for the same reason as the other two: its
     * shutdown-hook line is not in the log, so without this a leg cannot say how many glyphs a frame drew or what
     * they cost.
     */
    String facet$fontGlyphCensusLine() {
        java.util.function.Supplier<String> capture = this.host.fontCaptureSummary;
        if (capture == null) {
            return null;
        }
        try {
            return "[Facet] FACET_FONT_GLYPH_CENSUS " + capture.get();
        } catch (RuntimeException | LinkageError error) {
            return "[Facet] FACET_FONT_GLYPH_CENSUS unavailable: " + Lane2ImmediateRecorder.describe(error);
        }
    }

    void facet$printFontRunCensus() {
        if (this.fontRunCensusPrinted) {
            return;
        }
        this.fontRunCensusPrinted = true;
        System.out.println(facet$fontRunCensusLine());
        System.out.println(facet$fontWitnessCensusLine());
        String glyph = facet$fontGlyphCensusLine();
        if (glyph != null) {
            System.out.println(glyph);
        }
    }


    /**
     * Prints the font census at process exit, through the descriptor the process was started with.
     * <p>
     * Registered once per backend. The teardown and the fixture's final summary are the other callers of these
     * lines, and a leg whose fixture quits by process exit never tears the world down - measured on the
     * ImmediatelyFast Gate 0
     * font legs, where the witness census (the instrument that names which run-key value closes the runs) was
     * unreadable in exactly the legs that measured the font scene. The mechanism and the reason are the window
     * split's: Forge routes {@code System.out} into Log4j and Log4j's own shutdown hook stops the appenders, so
     * the lines go to {@code FileDescriptor.out} directly. A backend that never started a font run prints nothing.
     */
    void facet$installFontCensusExitHook() {
        if (this.fontCensusExitHookInstalled) {
            return;
        }
        this.fontCensusExitHookInstalled = true;
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                if (this.fontRunCensusPrinted || this.host.fontBatch.fontRunsStarted() <= 0L) {
                    return;
                }
                this.fontRunCensusPrinted = true;
                String witness = facet$fontWitnessCensusLine();
                try {
                    java.io.PrintStream stream = new java.io.PrintStream(
                            new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                            java.nio.charset.StandardCharsets.UTF_8);
                    stream.println(facet$fontRunCensusLine());
                    stream.println(witness);
                    String glyph = facet$fontGlyphCensusLine();
                    if (glyph != null) {
                        stream.println(glyph);
                    }
                    stream.flush();
                } catch (RuntimeException | LinkageError error) {
                    System.out.println(witness);
                }
            }, "facet-font-census"));
        } catch (RuntimeException | LinkageError ignored) {
            // A JVM that refuses a hook (shutting down already) must not fail the frame path.
        }
    }

    boolean fontCensusExitHookInstalled;
}
