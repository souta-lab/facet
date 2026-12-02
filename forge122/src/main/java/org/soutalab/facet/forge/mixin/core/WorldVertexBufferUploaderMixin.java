package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.WorldVertexBufferUploader;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.FacetBackends;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Offers every finished immediate-mode batch to Vulkan before OpenGL draws it.
 * <p>
 * {@code WorldVertexBufferUploader.func_181679_a} is the single draw entry of Minecraft's immediate path:
 * {@code Tessellator.func_78381_a()} ends here, and so does every renderer built on {@code BufferBuilder} - entities,
 * tile entities, items and the hand, particles, the GUI, the sky, clouds and weather. Capturing it is what makes the
 * Forge API swap possible without changing a single mod.
 * <p>
 * The batch is only *offered*: when the backend takes it the original body is cancelled, and when it refuses the
 * original body runs and OpenGL draws exactly as before. Nothing public is changed.
 * <p>
 * Private members are reached through the {@link BufferBuilderAccessor} mixin rather than reflection, and the vertex
 * count through the public {@code getVertexCount()}. The first revision reflected per batch
 * ({@code getDeclaredField}/{@code setAccessible}, {@code Class.forName}/{@code getMethod}/{@code invoke}), which
 * measured 29252 ns per offered batch; the accessor removes the lookup at compile time and the refmap remaps it like
 * any other mixin reference.
 */
@Mixin(WorldVertexBufferUploader.class)
public abstract class WorldVertexBufferUploaderMixin {
    /** Layout ids, decided by comparing element lists rather than class names or strides. */
    private static int facet$compositeDumps;

    private static int facet$nullFormatDumps;
    private static int facet$compositeRefusals;
    private static int facet$positionTexRefusals;
    private static int facet$positionRefusals;
    private static int facet$compositeLayoutRefusals;
    /** Bounded prints for the layouts whose refusal used to have to be derived from a number: 10 and the unmapped case. */
    private static int facet$positionNormalRefusals;
    private static int facet$unmappedRefusals;
    /** How many batches the compacted layout has been taken from, bounded like the other first-arrival reports. */
    private static int facet$compactedBatches;
    private static int facet$compactedDumps;
    /** Bounded K6 diversion lines (S3-a): the first few one-copy diversions print their class and reasons. */
    private static int facet$k6Dumps;
    /** Refusals by "format reason": the family-specific prints did not cover every format. */
    private static final java.util.LinkedHashMap<String, Integer> facet$refusalsByFormat =
            new java.util.LinkedHashMap<String, Integer>();
    /** Uploads seen per mapped format id, before any accept/refuse decision. */
    private static final int[] facet$arrivalsByFormat =
            new int[org.soutalab.facet.vulkan.VulkanImmediateFormats.COUNT];
    /**
     * Source vertices seen per mapped format id, accumulated beside {@link #facet$arrivalsByFormat} from the
     * buffer's own vertex count - that is, before any repack (a 32-byte particle layout is compacted to 28 bytes
     * on its way to the backend, so counting after the repack would understate the particle family by that ratio)
     * and before the accept/refuse decision. Batch counts cannot stand in for this: a layer batch that keeps even
     * one particle still arrives, so {@code arrivalsByFormat[5]} does not move when particles are culled - the
     * vertex count is the number that has to fall by exactly four per culled batched particle.
     */
    private static final long[] facet$verticesByFormat =
            new long[org.soutalab.facet.vulkan.VulkanImmediateFormats.COUNT];
    private static int facet$arrivalTotal;
    /** The distinct shapes arriving with no mapped id, counted by element signature. */
    private static final java.util.Map<String, Integer> facet$unmappedShapes =
            new java.util.LinkedHashMap<String, Integer>();

    /** How many distinct unmapped layouts are described once each, with the standard format carrying the same list. */
    private static final int SIGNATURE_REPORTS = 8;
    private static int facet$signatureReports;

    /**
     * {@return the element list written the way {@code VertexFormatElement.toString()} writes it}.
     * <p>
     * One element is {@code count,usage,type}, elements separated by a space - the text a reader of the log already knows
     * from the format dumps, and the text {@link org.soutalab.facet.vulkan.VulkanImmediateFormats#layout} is keyed on. The
     * mapping used to compare element objects one at a time in a chain of branches, which is the shape that could not tell
     * the 24-byte normal layout from the 28-byte one: the list was the same and the width was never asked about.
     */
    private static String facet$signature(VertexFormat format) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < format.getElementCount(); i++) {
            if (i > 0) {
                text.append(' ');
            }
            text.append(format.getElement(i));
        }
        return text.toString();
    }

    /**
     * {@return the id of the layout, or 0 when no known layout has this element list and width}.
     * <p>
     * The width is passed with the list because two of vanilla's own formats differ in nothing else: {@code
     * POSITION_TEX_COLOR_NORMAL} is 28 bytes and {@code POSITION_TEX_NORMAL} is 24, and the second used to be answered with
     * the first's id and then refused by the backend for carrying the wrong stride.
     */
    private static int facet$mappedId(VertexFormat format) {
        return org.soutalab.facet.vulkan.VulkanImmediateFormats.layout(facet$signature(format), format.getSize(),
                format.getElementCount());
    }

    /** Describes a format the same way the dump does, so an unmatched shape can be put beside a known one. */
    private static String facet$describe(VertexFormat format) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < format.getElementCount(); i++) {
            text.append(format.getElement(i)).append(' ');
        }
        return text.toString().trim() + " size=" + format.getSize() + " count=" + format.getElementCount()
                + " indices=" + facet$indices(format);
    }

    /** The element indices, which the element list's text does not show and which a full comparison includes. */
    private static String facet$indices(VertexFormat format) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < format.getElementCount(); i++) {
            text.append(format.getElement(i).getIndex()).append(',');
        }
        return text.length() == 0 ? "-" : text.substring(0, text.length() - 1);
    }

    private static String facet$stack() {
        StackTraceElement[] trace = new Throwable().getStackTrace();
        StringBuilder text = new StringBuilder();
        for (int i = 1; i < Math.min(trace.length, 14); i++) {
            text.append(trace[i].getClassName()).append('.').append(trace[i].getMethodName())
                    .append(':').append(trace[i].getLineNumber()).append(" <- ");
        }
        return text.toString();
    }

    /**
     * Finished immediate batches that carried no vertices, counted by layout and by the screen that submitted them.
     * <p>
     * The immediate path is only offered batches that have vertices, so an empty one is invisible: it produces no
     * group (the backend is never called), no refusal (nothing was refused) and no counter (nothing counted it), and
     * the only trace it leaves is a region of the picture that is not there. Measured need: the creative inventory's
     * grid draws nine item groups a frame while forty-five slots hold a stack, and the two candidate causes - the
     * model returned no quads for the stack, or {@code RenderItem} was never reached for that slot - both look like
     * "the item is not in the picture". A format-4 empty batch submitted while {@code GuiContainerCreative} is open
     * is the first of those; its absence is the second.
     * <p>
     * Bounded to a first arrival and the powers of ten, so a per-frame empty batch cannot spend the log budget.
     */
    private static final java.util.Map<String, Integer> facet$emptyUploads =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, Integer>());

    private static void facet$noteEmptyUpload(int formatId, int mode) {
        String screen;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            screen = mc == null || mc.currentScreen == null ? "none"
                    : mc.currentScreen.getClass().getSimpleName();
        } catch (RuntimeException | LinkageError error) {
            screen = "unknown";
        }
        String key = "fmt=" + formatId + " screen=" + screen + " mode=" + mode;
        int count;
        synchronized (facet$emptyUploads) {
            Integer had = facet$emptyUploads.get(key);
            count = had == null ? 1 : had.intValue() + 1;
            facet$emptyUploads.put(key, Integer.valueOf(count));
        }
        if (count == 1 || count == 10 || count == 100 || count == 1000 || count == 10000) {
            System.out.println("[Facet] FACET_EMPTY_UPLOAD " + key + " count=" + count
                    + " (a finished batch with no vertices: it is never offered to the backend, so it leaves no"
                    + " group and no refusal - this line is the only place it can be seen)"
                    + " callers=[" + facet$drawCallers() + "]");
        }
    }

    private static final Map<VertexFormat, Integer> facet$formatIds =
            Collections.synchronizedMap(new WeakHashMap<VertexFormat, Integer>());
    private static final Map<VertexFormat, int[]> facet$particleRepackCache =
            Collections.synchronizedMap(new WeakHashMap<VertexFormat, int[]>());
    private static final int[] facet$NO_REPACK = new int[0];
    private static ByteBuffer facet$compactScratch;
    private static VertexFormat facet$lastFormat;
    private static int facet$lastFormatId;

    private static int[] facet$cachedParticleRepack(VertexFormat format, int stride) {
        int[] cached = facet$particleRepackCache.get(format);
        if (cached != null) {
            return cached == facet$NO_REPACK ? null : cached;
        }
        int[] computed = org.soutalab.facet.vulkan.VulkanImmediateFormats.particleRepack(
                facet$signature(format), stride);
        facet$particleRepackCache.put(format, computed == null ? facet$NO_REPACK : computed);
        return computed;
    }

    // cancellable = true is what makes info.cancel() mean anything: with it false - the default - cancel() throws, and
    // this injector's broad catch swallowed that exception, so the original GL draw ran for every batch the backend had
    // already accepted. The Vulkan path and the GL path drew the same geometry, the images matched, and nothing in the
    // comparisons could tell the difference. Counts of "accepted" batches were counts of intent, not of replacement.
    /** How often the vanilla upload body ran to completion, which is the independent GL count. */
    private static int facet$glUploads;
    /** How often this injector was entered at all, whatever it then decided. */
    private static int facet$offers;
    /** How often the backend returned true, i.e. claimed the batch. */
    private static int facet$acceptedByBackend;
    /**
     * The swallowed-failure print budget, so a recurring one is visible without flooding the log. Print
     * budget only since DP-01: the count itself lives in {@code OfferFunnelCensus} and never stops.
     */
    private static int facet$swallowed;

    /**
     * Counts the vanilla body finishing.
     * <p>
     * The audit's instrument: with the head injector cancelling accepted batches, this runs only for batches that went to
     * GL. Reading it beside the offer count says whether replacement actually happens, which no image comparison could -
     * the earlier comparisons had GL drawing everything because the cancellation was never effective.
     */
    @Inject(method = "func_181679_a", at = @At("RETURN"), require = 0)
    private void facet$countGlUpload(BufferBuilder buffer, CallbackInfo info) {
        facet$glUploads++;
        if (org.soutalab.facet.vulkan.PeriodicLog.enabled() && facet$offers % 500 == 0 && facet$offers > 0) {
            System.out.println("facet uploads: offers=" + facet$offers + " glUploads=" + facet$glUploads);
        }
    }

    @Inject(method = "func_181679_a", at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$offerBatch(BufferBuilder buffer, CallbackInfo info) {
        FacetBackend backend = FacetBackends.current();
        if (backend == null || buffer == null) {
            if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteHookExit(
                        org.soutalab.facet.vulkan.UpstreamArrivalCensus.EXIT_NULL);
            }
            return;
        }
        // A display list being compiled does not draw: GL_COMPILE stores the commands and glCallList replays them.
        // The geometry of a Tessellator draw inside a list is recorded by the stub (COMPILED_ARRAYS) only when the
        // GL body runs, so offering the batch here would draw it once at compile time and leave the list empty.
        // Measured shape: a mod's sky dome compiled into a list after the backend came up never appeared, while the
        // same list replayed every frame with nothing captured (ATM3/Nomifactory, defect 10/11). The origin census
        // still runs, because it is the only place a list's call site is named.
        int facet$compilingList = facet$listIndex();
        if (facet$compilingList > 0) {
            if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteHookExit(
                        org.soutalab.facet.vulkan.UpstreamArrivalCensus.EXIT_COMPILING);
            }
            facet$noteCompileOrigin(facet$compilingList);
            return;
        }
        if (facet$compilingList != 0) {
            // The register did not answer at all. That is an identity that could not be established, so it is
            // counted as unknown and kept out of the per-list census; filing it under 0 would name a list that no
            // replay can ever reach, which is what every model quad did while the stub answered 0 for everything.
            org.soutalab.facet.vulkan.VulkanDisplayListCensus.originUnknown(facet$compilingList,
                    "list-index-query-failed");
        }
        facet$offers++;
        if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
            org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteHookEntry();
        }
        if (facet$offers % 1000 == 0 && org.soutalab.facet.vulkan.VulkanDiagnostics.enabled()) {
            // The decision, from the side that makes it: offers, how many the backend accepted, and how often the
            // vanilla body still completed. The audit asked for exactly this pair, because the image comparisons could
            // never distinguish replacement from GL drawing everything.
            // Gated with the rest of the repeating diagnostics: measured in the user's own shape, this line and the
            // arrival table below were 1,299 of 2,152 log lines in 120 s, which is the largest remaining log-volume
            // source. A validation run or -Dfacet.vulkan.diagnostics=true keeps them.
            System.out.println("facet offer decisions: offers=" + facet$offers + " accepted="
                    + facet$acceptedByBackend + " glBodyCompleted=" + facet$glUploads);
            System.out.println("[Facet] FACET_REFUSALS_BY_FORMAT " + facet$refusalsByFormat);
        }
        boolean accepted = false;
        int facet$decidedFormat = -1;
        try {
            VertexFormat format = facet$vertexFormat(buffer);
            int stride = format == null ? 0 : format.getSize();
            int vertices = buffer.getVertexCount();
            if (vertices <= 0) {
                // A finished batch with no vertices returns below without ever reaching the backend, so it leaves no
                // group, no refusal and no counter anywhere: "the model returned no quads" and "this renderer never
                // drew" are the same silence. Naming the layout and the screen is what tells those apart, and that is
                // the difference between fixing a model and fixing a draw. See facet$noteEmptyUpload.
                facet$noteEmptyUpload(facet$formatId(format), facet$drawMode(buffer));
            }
            ByteBuffer data = facet$byteBuffer(buffer);
            if (data == null || vertices <= 0) {
                if (data == null) {
                    // DP-01: a finished batch with no readable buffer dies here, before the backend can
                    // accept or refuse it - counted unconditionally in the funnel census, because the
                    // backend's refusal account only sees batches that reach it.
                    org.soutalab.facet.vulkan.OfferFunnelCensus.noteNoData();
                }
                if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                    org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteHookExit(vertices <= 0
                            ? org.soutalab.facet.vulkan.UpstreamArrivalCensus.EXIT_EMPTY
                            : org.soutalab.facet.vulkan.UpstreamArrivalCensus.EXIT_NO_DATA);
                }
                return;
            }
            long address = org.lwjgl.system.MemoryUtil.memAddress(data);
            if (address == 0L) {
                // DP-01: same funnel death as the null buffer, one step later - counted, not silent.
                org.soutalab.facet.vulkan.OfferFunnelCensus.noteNoAddress();
                if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                    org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteHookExit(
                            org.soutalab.facet.vulkan.UpstreamArrivalCensus.EXIT_NO_DATA);
                }
                return;
            }
            int formatId = facet$formatId(format);
            facet$decidedFormat = formatId;
            // What arrives, not what is accepted. A counter nobody was watching moved when the mapping was fixed - format 1 went
            // to zero while format 6 started being taken - and the way to tell "these batches no longer arrive" from "these
            // batches arrive and are declined" is to count them here, before any decision is made.
            if (formatId >= 0 && formatId < facet$arrivalsByFormat.length) {
                facet$arrivalsByFormat[formatId]++;
                if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                    org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteArrival(formatId);
                }
                // Source vertices, counted here - after the empty-batch and no-data returns above, so a finished
                // batch with no vertices is never counted - and from `vertices`, the count the buffer itself
                // carries before the repack below rewrites the layout.
                facet$verticesByFormat[formatId] += vertices;
                facet$arrivalTotal++;
                if (formatId == 0) {
                    // The largest category still going to OpenGL, identified rather than counted: the shapes that reach the
                    // mapping and are not recognised, by their element signature. Format 0 means "no id", so the only way to
                    // name what it is made of is to describe each arrival.
                    String key = facet$describeUnmapped(format);
                    Integer seen = facet$unmappedShapes.get(key);
                    facet$unmappedShapes.put(key, Integer.valueOf(seen == null ? 1 : seen.intValue() + 1));
                }
                if (facet$arrivalTotal % 500 == 0
                        && org.soutalab.facet.vulkan.VulkanDiagnostics.enabled()) {
                    StringBuilder table = new StringBuilder();
                    for (int i = 0; i < facet$arrivalsByFormat.length; i++) {
                        table.append(i).append(':').append(facet$arrivalsByFormat[i]).append(' ');
                    }
                    StringBuilder vertexTable = new StringBuilder();
                    for (int i = 0; i < facet$verticesByFormat.length; i++) {
                        vertexTable.append(i).append(':').append(facet$verticesByFormat[i]).append(' ');
                    }
                    System.out.println("[Facet] FACET_ARRIVALS total=" + facet$arrivalTotal
                            + " byFormat=[" + table.toString().trim() + "]"
                            + " verticesByFormat=[" + vertexTable.toString().trim() + "]");
                    for (java.util.Map.Entry<String, Integer> shape : facet$unmappedShapes.entrySet()) {
                        System.out.println("[Facet] FACET_UNMAPPED count=" + shape.getValue()
                                + " shape=[" + shape.getKey() + "]");
                    }
                }
            }
            if (formatId == 0 && facet$nullFormatDumps < 2) {
                // Two different things land on id 0 and this branch used to assume only one of them. A *null* format -
                // something uploading vertices with no VertexFormat at all - has neither a stride nor a pipeline, and
                // the dump below used to dereference it: format.getElementCount() threw, the broad catch at the end of
                // this method swallowed the offer, and the batch never reached the backend at all. That is worse than a
                // refusal, because a refusal is counted and named while this was neither. A non-null format answered 0
                // is simply one the layout table does not know, and the element dump is what names it.
                facet$nullFormatDumps++;
                if (format == null) {
                    System.out.println("[Facet] FACET_NULLFORMAT stride=" + stride + " vertices=" + vertices
                            + " elements=[none: the BufferBuilder carries no VertexFormat at all] formatSize=0"
                            + " elementCount=0 (id 0 means no layout; a null format cannot be mapped, and the offer"
                            + " continues so the backend's own refusal counts and names it)"
                            + " stack=" + facet$stack());
                } else {
                    StringBuilder elements = new StringBuilder();
                    for (int i = 0; i < format.getElementCount(); i++) {
                        elements.append(format.getElement(i)).append(' ');
                    }
                    // Both sides, in the same shape. Six rules were tried against this shape without success, and the reason may
                    // simply be that nobody has seen the two formats side by side: the dump printed the unmatched format's
                    // elements and never a known one to compare them with.
                    System.out.println("[Facet] FACET_NULLFORMAT stride=" + stride + " vertices=" + vertices
                            + " elements=[" + elements.toString().trim() + "] formatSize=" + format.getSize()
                            + " elementCount=" + format.getElementCount()
                            + " referencePositionTex=[" + facet$describe(DefaultVertexFormats.POSITION_TEX) + "]"
                            + " referenceBlock=[" + facet$describe(DefaultVertexFormats.BLOCK) + "]"
                            + " stack=" + facet$stack());
                }
            }
            // A batched layout whose trailing normal and padding no shader reads arrives at 32 bytes but is drawn by the
            // 28-byte PARTICLE pipeline. Compacting here is what keeps the stride and the pipeline in agreement: the
            // alternative - a second stride for one id - is the confusion that answered the 24-byte normal format with the
            // 28-byte id and had the backend refuse every one of its arrivals.
            int submitStride = stride;
            long submitAddress = address;
            // The same holds for the 31-byte Fancy Block Particles layout and for a particle layout that carries its
            // light map before its colour: both are rebuilt into PARTICLE's order and width (particleRepack).
            // Vanilla's own particle format is PARTICLE already; only a mod's format pays for the cached lookup.
            int[] facet$repack = formatId == org.soutalab.facet.vulkan.VulkanImmediateFormats.PARTICLE
                    && format != DefaultVertexFormats.PARTICLE_POSITION_TEX_COLOR_LMAP
                    ? facet$cachedParticleRepack(format, stride)
                    : null;
            if (facet$repack != null) {
                int compactedStride = 28;
                int compactedBytes = Math.multiplyExact(vertices, compactedStride);
                if (facet$compactScratch == null || facet$compactScratch.capacity() < compactedBytes) {
                    if (facet$compactScratch != null) {
                        org.lwjgl.system.MemoryUtil.memFree(facet$compactScratch);
                    }
                    facet$compactScratch = org.lwjgl.system.MemoryUtil.memAlloc(
                            Math.max(compactedBytes, 16 * 1024));
                }
                long to = org.lwjgl.system.MemoryUtil.memAddress(facet$compactScratch);
                for (int i = 0; i < vertices; i++) {
                    long from = address + (long) i * stride;
                    long into = to + (long) i * compactedStride;
                    for (int s = 0; s < facet$repack.length; s += 2) {
                        org.lwjgl.system.MemoryUtil.memCopy(from + facet$repack[s], into, facet$repack[s + 1]);
                        into += facet$repack[s + 1];
                    }
                }
                submitStride = compactedStride;
                submitAddress = to;
                facet$compactedBatches++;
                if (facet$compactedDumps < 2) {
                    // The evidence that this path ran at all: the layout is rare (three arrivals in the measured
                    // Supersymmetry session), so without this line a silent no-op and a working compaction look
                    // the same in a log.
                    facet$compactedDumps++;
                    System.out.println("[Facet] FACET_COMPACTED_BATCH format="
                            + org.soutalab.facet.vulkan.VulkanImmediateFormats.nameOf(formatId)
                            + " from=" + stride + " to=" + compactedStride + " vertices=" + vertices
                            + " callers=[" + facet$drawCallers() + "]");
                }
            }
            // K6 (S3-a): the zero-copy read above is only sound while the accessor's view is
            // the buffer the vertices were actually written into. A mod that breaks
            // BufferBuilder by reflection (a swapped or shadowed backing buffer, a reset
            // field) invalidates that view without changing any signature, so the shape is
            // probed once per class and per offer, and a broken shape diverts this batch
            // through the same one-copy scratch the repack uses. A batch the repack already
            // copied is a copy by construction and skips the probe.
            if (facet$repack == null) {
                boolean facet$shadow = org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe
                        .hasShadowStorage(buffer.getClass(), BufferBuilder.class);
                int facet$probeReasons = org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe
                        .inspectReasons(facet$shadow, data, vertices, stride,
                                format != null, facet$drawMode(buffer));
                org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.CopyPath facet$copyPath =
                        org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.decide(
                                facet$shadow, data, vertices, stride,
                                format != null, facet$drawMode(buffer));
                if (facet$copyPath
                        == org.soutalab.facet.vulkan.lane2.BufferBuilderIntegrityProbe.CopyPath.ONE_COPY_SIMD) {
                    int copyBytes = Math.multiplyExact(vertices, stride);
                    if (facet$compactScratch == null || facet$compactScratch.capacity() < copyBytes) {
                        if (facet$compactScratch != null) {
                            org.lwjgl.system.MemoryUtil.memFree(facet$compactScratch);
                        }
                        facet$compactScratch = org.lwjgl.system.MemoryUtil.memAlloc(
                                Math.max(copyBytes, 16 * 1024));
                    }
                    long facet$copyTo = org.lwjgl.system.MemoryUtil.memAddress(facet$compactScratch);
                    org.lwjgl.system.MemoryUtil.memCopy(address, facet$copyTo, copyBytes);
                    submitAddress = facet$copyTo;
                    if (facet$k6Dumps < 4) {
                        facet$k6Dumps++;
                        System.out.println("[Facet] FACET_K6 path=ONE_COPY_SIMD class="
                                + buffer.getClass().getName() + " reasons=" + facet$probeReasons
                                + " vertices=" + vertices + " stride=" + stride);
                    }
                }
            }
            int mode = facet$drawMode(buffer);
            // The call that decides everything. It was lost when a dead branch was cleaned out of this method, and
            // with it went the only path by which the backend could ever accept a batch: accepted stayed false, the
            // backend was never called, GL drew every batch, and the counters reported zeros while the images matched.
            // Timed only when the backend's own batch timings are on (diagnostics or -Dfacet.vulkan.batchTimings):
            // this path runs per uploaded batch - 1.35e8 in one measured session - and two clock reads per batch is a
            // cost the default run pays for numbers its report does not use. The count below stays unconditional.
            boolean batchTimed = org.soutalab.facet.vulkan.Lane2ImmediateRecorder.BATCH_TIMINGS;
            long batchCallStarted = batchTimed ? System.nanoTime() : 0L;
            long batchCallCpuStarted = batchTimed
                    ? org.soutalab.facet.vulkan.Lane2ImmediateRecorder.threadCpuNanos() : -1L;
            try {
                facet$noteProbedTextureSite();
                facet$noteProbedFormatSite(formatId);
                if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                    org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteSubmit();
                }
                accepted = backend.submitImmediateBatch(format, submitStride, formatId, submitAddress, vertices, mode);
                if (!accepted) {
                    // Why a batch was not taken, by format. The refusals were recorded in the backend, but only some families
                    // printed them, so a format could arrive hundreds of times, be accepted for a handful and be refused for the
                    // rest with no line saying why - measured as format 1 arriving 826 times and being accepted 26.
                    String reason = backend.lastRefusal();
                    if (reason == null || reason.isEmpty()) reason = "no reason recorded";
                    if (reason.length() > 70) reason = reason.substring(0, 70);
                    String key = facet$decidedFormat + " " + reason;
                    Integer had = facet$refusalsByFormat.get(key);
                    if (had != null) {
                        facet$refusalsByFormat.put(key, Integer.valueOf(had.intValue() + 1));
                    } else if (facet$refusalsByFormat.size() < 24) {
                        facet$refusalsByFormat.put(key, Integer.valueOf(1));
                    } else {
                        Integer other = facet$refusalsByFormat.get("other");
                        facet$refusalsByFormat.put("other", Integer.valueOf(other == null ? 1 : other.intValue() + 1));
                    }
                }
            } finally {
                org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallCount++;
                if (batchTimed) {
                    long batchCallTook = System.nanoTime() - batchCallStarted;
                    long batchCallCpuEnded = org.soutalab.facet.vulkan.Lane2ImmediateRecorder.threadCpuNanos();
                    if (batchCallCpuStarted >= 0 && batchCallCpuEnded >= 0) {
                        org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallCpuNanos += batchCallCpuEnded - batchCallCpuStarted;
                    }
                    org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallNanos += batchCallTook;
                    if (batchCallTook > org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallWorstNanos) {
                        org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallWorstNanos = batchCallTook;
                    }
                    if (org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallOpeningCount < 200) {
                        org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallOpeningCount++;
                        org.soutalab.facet.vulkan.Lane2ImmediateRecorder.batchCallOpeningNanos += batchCallTook;
                    }
                }
            }
            if (!accepted && formatId == 9 && facet$compositeLayoutRefusals < 3) {
                // The composite's own layout: mapped, in the mask, in range, with the right stride - so what refuses it is
                // further down again, and the backend will say what.
                facet$compositeLayoutRefusals++;
                System.out.println("[Facet] FACET_COMPOSITE_LAYOUT_REFUSED reason=" + backend.lastRefusal()
                        + " stride=" + stride + " vertices=" + vertices);
            }
            if (!accepted && formatId == 7 && facet$positionRefusals < 3) {
                // Position-only is mapped and in the acceptance mask, so a refusal is a guard further down. The same
                // instrument that named the previous two guards answers this one.
                facet$positionRefusals++;
                System.out.println("[Facet] FACET_POSITION_REFUSED reason=" + backend.lastRefusal()
                        + " stride=" + stride + " vertices=" + vertices);
            }
            if (!accepted && formatId == org.soutalab.facet.vulkan.VulkanImmediateFormats.POSITION_NORMAL
                    && facet$positionNormalRefusals < 3) {
                // The white box Render.renderOffsetAABB draws for a renderer-less entity. It is mapped and in the acceptance
                // mask now, so a refusal here is the backend's own reason rather than the mapping: without this line the
                // failure mode is the one this format had for its whole life - the box simply is not in the picture and the
                // census says "id 0" or a stride, never "POSITION_NORMAL".
                facet$positionNormalRefusals++;
                System.out.println("[Facet] FACET_POSITION_NORMAL_REFUSED format="
                        + org.soutalab.facet.vulkan.VulkanImmediateFormats.nameOf(formatId)
                        + " reason=" + backend.lastRefusal() + " stride=" + stride + " vertices=" + vertices);
            }
            if (!accepted && formatId == 0 && facet$unmappedRefusals < 3) {
                // The only refusal that has to be read with the format's own name, because there is no id to look up: the
                // backend refuses id 0 from the start of submitImmediateBatch, before any pipeline is chosen. The name is the
                // element list and the width, which is what a reader would otherwise re-derive by hand from the arrival
                // census - and "id 0" is what POSITION_NORMAL reported while it had no branch.
                facet$unmappedRefusals++;
                System.out.println("[Facet] FACET_UNMAPPED_REFUSED format="
                        + org.soutalab.facet.vulkan.VulkanImmediateFormats.nameOf(0) + " reason=" + backend.lastRefusal()
                        + " layout=[" + facet$describeUnmapped(format) + "] vertices=" + vertices
                        + " callers=[" + facet$drawCallers() + "]");
            }
            if (!accepted && formatId == 6 && facet$positionTexRefusals < 3) {
                // The sky, the clouds and the water surface are mapped now, so a refusal here is a guard downstream of the
                // mapping. Printing the backend's own reason is what identified the composite's, and it is the same question.
                facet$positionTexRefusals++;
                System.out.println("[Facet] FACET_POSITIONTEX_REFUSED reason=" + backend.lastRefusal()
                        + " stride=" + stride + " vertices=" + vertices);
            }
            if (!accepted && formatId == 2 && facet$compositeRefusals < 3) {
                // The composite batch is the one the present path keys on, and three rounds of reasoning about which guard
                // stops it have produced one wrong answer already. Printing the backend's own reason replaces the reasoning.
                facet$compositeRefusals++;
                System.out.println("[Facet] FACET_COMPOSITE_REFUSED reason=" + backend.lastRefusal()
                        + " stride=" + stride + " vertices=" + vertices);
            }
            if (formatId == 2 && facet$compositeDumps < 1) {
                // Unconditional: this runs for every offered batch, before the backend's acceptance mask decides
                // anything, which is where a dump that must survive a mask has to live. It answers who draws the
                // full-screen composite quad, which decides where that quad belongs.
                facet$compositeDumps++;
                StringBuilder elements = new StringBuilder();
                for (VertexFormatElement element : format.getElements()) {
                    elements.append(element.getSize()).append('b').append(element.getUsage()).append(' ');
                }
                System.out.println("facet composite batch: elements=[" + elements.toString().trim() + "] vertices="
                        + vertices + " mode=" + mode + " stride=" + stride + " v0=(pos "
                        + org.lwjgl.system.MemoryUtil.memGetFloat(address) + ","
                        + org.lwjgl.system.MemoryUtil.memGetFloat(address + 4) + " uv "
                        + org.lwjgl.system.MemoryUtil.memGetFloat(address + 12) + ","
                        + org.lwjgl.system.MemoryUtil.memGetFloat(address + 16) + " col 0x"
                        + Integer.toHexString(org.lwjgl.system.MemoryUtil.memGetInt(address + 20)) + ")");
                StackTraceElement[] stack = new Throwable().getStackTrace();
                StringBuilder trace = new StringBuilder();
                for (int i = 1; i < Math.min(stack.length, 14); i++) {
                    trace.append(stack[i].getClassName()).append('.').append(stack[i].getMethodName()).append(':')
                            .append(stack[i].getLineNumber()).append(" <- ");
                }
                System.out.println("facet composite caller: " + trace);
            }
        } catch (Throwable error) {
            // Never let the offer break the draw: the original body stays in charge when anything goes wrong. But say
            // what happened, once per distinct kind of failure - this catch hid the reason acceptance was zero for
            // several rounds while the counters said "refused" and nothing said why.
            if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteHookExit(
                        org.soutalab.facet.vulkan.UpstreamArrivalCensus.EXIT_SWALLOWED);
            }
            // DP-01: the count itself is unconditional now - the print budget below used to stop the
            // counting with it, so the fourth swallowed failure onwards left no trace anywhere.
            org.soutalab.facet.vulkan.OfferFunnelCensus.noteSwallowed();
            if (facet$swallowed < 3) {
                facet$swallowed++;
                StackTraceElement[] trace = error.getStackTrace();
                String where = trace.length > 0 ? trace[0].toString() : "?";
                System.out.println("facet offer threw: " + error + " at " + where);
            }
            return;
        }
        if (accepted) {
            facet$acceptedByBackend++;
            if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED) {
                org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteAccepted();
            }
            // The original body resets the builder after uploading. Cancelling skips that, so it is done here; without
            // it Minecraft would re-upload the same vertices on the next draw.
            try {
                buffer.reset();
            } finally {
                info.cancel();
            }
        }
    }

    /**
     * Identifies the layout by comparing its element list and its width with vanilla's own formats.
     * <p>
     * Class identity would fail for formats a mod builds itself, and a stride alone is ambiguous - 28 bytes is BLOCK, the
     * particle layout and {@code POSITION_TEX_COLOR_NORMAL}, which differ in element order and in element count. The
     * element instances are shared, so comparing their text and their count is exact, and the result is cached per format
     * instance because this runs for every batch.
     * <p>
     * The mapping is the table in {@link org.soutalab.facet.vulkan.VulkanImmediateFormats#layout}, which lists every
     * format {@code DefaultVertexFormats} declares with the id it has and the width it has it at. The widths there are the
     * runtime ones - vanilla's {@code VertexFormat.addElement} pads nothing, so the normal layouts are 16 and 24 bytes
     * rather than the multiples of four a stride table would guess. Two facts about that table are worth having here,
     * because both were live defects:
     * <ul>
     * <li>{@code POSITION_NORMAL} - the white box {@code Render.renderOffsetAABB} draws for an entity whose renderer is
     * missing - had no branch at all and fell to 0. It is 16 bytes (position 12, normal 3, padding 1), which is why no
     * stride-shaped rule could have found it either.</li>
     * <li>{@code POSITION_TEX_NORMAL} (24 bytes: position, texture, normal, padding) has the same element list as {@code
     * POSITION_TEX_COLOR_NORMAL} (28 bytes: position, texture, colour, normal, padding) minus its colour - so the 24-byte
     * format was answered with id 8 and refused for carrying 24 bytes where 28 were expected. The game uses it in four
     * places: the fishing line, both fireballs, the dragon fireball and the painting.</li>
     * </ul>
     */
    private static int facet$formatId(VertexFormat format) {
        if (format == null) {
            return 0;
        }
        if (format == facet$lastFormat) {
            return facet$lastFormatId;
        }
        if (format == DefaultVertexFormats.POSITION_TEX_COLOR) {
            facet$lastFormat = format;
            return facet$lastFormatId = 2;
        }
        if (format == DefaultVertexFormats.POSITION_COLOR) {
            facet$lastFormat = format;
            return facet$lastFormatId = 1;
        }
        if (format == DefaultVertexFormats.ITEM) {
            facet$lastFormat = format;
            return facet$lastFormatId = 4;
        }
        if (format == DefaultVertexFormats.PARTICLE_POSITION_TEX_COLOR_LMAP) {
            facet$lastFormat = format;
            return facet$lastFormatId = 5;
        }
        if (format == DefaultVertexFormats.POSITION_TEX) {
            facet$lastFormat = format;
            return facet$lastFormatId = 6;
        }
        if (format == DefaultVertexFormats.BLOCK) {
            facet$lastFormat = format;
            return facet$lastFormatId = 3;
        }
        if (format == DefaultVertexFormats.POSITION) {
            facet$lastFormat = format;
            return facet$lastFormatId = 7;
        }
        if (format == DefaultVertexFormats.POSITION_TEX_COLOR_NORMAL) {
            facet$lastFormat = format;
            return facet$lastFormatId = 8;
        }
        if (format == DefaultVertexFormats.POSITION_TEX_NORMAL) {
            facet$lastFormat = format;
            return facet$lastFormatId = 9;
        }
        if (format == DefaultVertexFormats.POSITION_NORMAL) {
            facet$lastFormat = format;
            return facet$lastFormatId = 10;
        }
        if (format == DefaultVertexFormats.OLDMODEL_POSITION_TEX_NORMAL) {
            facet$lastFormat = format;
            return facet$lastFormatId = 11;
        }
        if (format == DefaultVertexFormats.POSITION_TEX_LMAP_COLOR) {
            facet$lastFormat = format;
            return facet$lastFormatId = 12;
        }
        Integer cached = facet$formatIds.get(format);
        if (cached != null) {
            int id = cached.intValue();
            facet$lastFormat = format;
            facet$lastFormatId = id;
            return id;
        }
        int id = facet$mappedId(format);
        if (id == 0) {
            facet$reportSignatureMismatch(format);
        }
        if (id != 0) {
            facet$formatIds.put(format, Integer.valueOf(id));
            facet$lastFormat = format;
            facet$lastFormatId = id;
        }
        return id;
    }

    /**
     * {@return the first game or mod frames above the tessellator}, as {@code Class#method} up the stack: an unmapped
     * format has no name to look up, so the refusal line names who drew it (E2E-E: a 44-byte position-plus-four-UV
     * quad refused hundreds of times a session with no other clue to its owner). Only the first few refusals pay it.
     */
    private static String facet$drawCallers() {
        return StackWalker.getInstance().walk(frames -> frames
                .map(StackWalker.StackFrame::toStackTraceElement)
                .filter(frame -> {
                    String name = frame.getClassName();
                    return !name.startsWith("org.soutalab") && !name.startsWith("org.taumc")
                            && !name.startsWith("java.") && !name.startsWith("org.lwjgl")
                            && !name.contains("Tessellator") && !name.contains("WorldVertexBufferUploader")
                            && !name.contains("BufferBuilder");
                })
                .limit(4)
                .map(frame -> frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1)
                        + "#" + frame.getMethodName())
                .collect(java.util.stream.Collectors.joining(" <- ")));
    }

    /**
     * {@return the text an unmapped format is filed under}, which is the element list and the width.
     * <p>
     * The width is in the key because it is part of what a layout is: two entries whose lists differ only in element order
     * would otherwise share a line, and the 24/28-byte pair is exactly that case.
     */
    private static String facet$describeUnmapped(VertexFormat format) {
        if (format == null) {
            return "null format";
        }
        return facet$signature(format) + " | size=" + format.getSize() + " count=" + format.getElementCount();
    }

    /**
     * Prints the once-per-process warning that a format carrying a vanilla element list was not mapped.
     * <p>
     * Bounded to {@link #SIGNATURE_REPORTS} lines: the arrival census already counts every unmapped shape, so what this adds
     * is the comparison against the standard formats - which one has this element list, and at what width - and that is the
     * same answer for every batch of a shape.
     */
    private static void facet$reportSignatureMismatch(VertexFormat format) {
        if (facet$signatureReports >= SIGNATURE_REPORTS) {
            return;
        }
        VertexFormat[] known = {
                DefaultVertexFormats.POSITION_COLOR, DefaultVertexFormats.POSITION_TEX_COLOR,
                DefaultVertexFormats.BLOCK, DefaultVertexFormats.ITEM,
                DefaultVertexFormats.PARTICLE_POSITION_TEX_COLOR_LMAP, DefaultVertexFormats.POSITION_TEX,
                DefaultVertexFormats.POSITION, DefaultVertexFormats.POSITION_TEX_COLOR_NORMAL,
                DefaultVertexFormats.POSITION_TEX_NORMAL, DefaultVertexFormats.POSITION_NORMAL,
                DefaultVertexFormats.OLDMODEL_POSITION_TEX_NORMAL, DefaultVertexFormats.POSITION_TEX_LMAP_COLOR,
        };
        String signature = facet$signature(format);
        StringBuilder sameList = new StringBuilder();
        for (VertexFormat candidate : known) {
            if (facet$sameElements(format, candidate)) {
                if (sameList.length() > 0) {
                    sameList.append(", ");
                }
                sameList.append(org.soutalab.facet.vulkan.VulkanImmediateFormats.nameOf(
                                facet$mappedId(candidate)))
                        .append(" at ").append(candidate.getSize()).append(" bytes");
            }
        }
        facet$signatureReports++;
        System.out.println("[Facet] FACET_UNMAPPED_LAYOUT arrivals=" + facet$signatureReports
                + " width=" + format.getSize() + " elements=[" + signature + "]"
                + " sameElementList=[" + (sameList.length() == 0 ? "none of the standard formats" : sameList) + "]"
                + " => " + org.soutalab.facet.vulkan.VulkanImmediateFormats.describeUnknown(signature,
                        format.getSize(), format.getElementCount()));
    }

    private static boolean facet$sameElements(VertexFormat left, VertexFormat right) {
        List<VertexFormatElement> a = left.getElements();
        List<VertexFormatElement> b = right.getElements();
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            VertexFormatElement expected = a.get(i);
            VertexFormatElement actual = b.get(i);
            // By content, not by identity. This compared `left != right`, and the game builds equal element instances rather
            // than reusing the constants, so **no** format the game constructs inline ever matched a standard one - which is
            // why the sky, the clouds, the water surface and the final composite all arrived as format 0, and why six
            // candidate mapping rules appeared not to work: the element comparison in front of them was wrong.
            if (expected.getType() != actual.getType() || expected.getUsage() != actual.getUsage()
                    || expected.getIndex() != actual.getIndex()
                    || expected.getElementCount() != actual.getElementCount()) {
                return false;
            }
        }
        return true;
    }

    private static VertexFormat facet$vertexFormat(BufferBuilder buffer) {
        try {
            return ((BufferBuilderAccessor) buffer).facet$vertexFormat();
        } catch (RuntimeException | LinkageError error) {
            return null;
        }
    }

    private static ByteBuffer facet$byteBuffer(BufferBuilder buffer) {
        try {
            return ((BufferBuilderAccessor) buffer).facet$byteBuffer();
        } catch (RuntimeException | LinkageError error) {
            return null;
        }
    }

    private static int facet$drawMode(BufferBuilder buffer) {
        try {
            return ((BufferBuilderAccessor) buffer).facet$drawMode();
        } catch (RuntimeException | LinkageError error) {
            return -1;
        }
    }

    /** The shared register this lane reads its fixed-function state from (interface 3, clause 1). */
    private static org.soutalab.facet.core.state.LightStateRegister facet$register() {
        return org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current().register();
    }

    /**
     * {@return the display list being compiled into, 0 when none is, and {@link Integer#MIN_VALUE} when the
     * register could not be read at all}.
     * <p>
     * The distinction matters: 0 is a real answer ("nothing is being compiled", which is true for every
     * immediate batch) while a failed read is an identity that could not be established. The old catch
     * collapsed both into 0, so a broken read looked exactly like the ordinary no-list case. The register
     * is the only source (G2-07, NEON ruling 2026-11-28): the display-list open/close owners publish the
     * compiling id there, and there is no GL query fallback - in the GL-less world there is no GL to ask.
     * In normal operation the value is always {@code >= 0}.
     */
    private static int facet$listIndex() {
        try {
            return facet$register().compilingListId();
        } catch (RuntimeException | LinkageError error) {
            return Integer.MIN_VALUE;
        }
    }

    /**
     * Names the game-side call site of batches that sample one texture, behind {@code -Dfacet.probe.texture=<glid>}.
     *
     * <p>Written for the videoSettings scene's background: the frame there is vanilla {@code GuiVideoSettings} over the
     * OPTIONS_BACKGROUND texture, and a poison A/B proved the background quad really samples that texture (GL 37,
     * flat-magenta arm turned the pixels from (16.7,12.4,8.2) to (32,0,32)). What the frame cannot say is which caller
     * drew it: {@code GuiScreen.drawWorldBackground}'s no-world branch and {@code GuiDownloadTerrain.drawScreen} both
     * reach {@code drawBackground(0)}, and the two need different fixes. This prints the caller's own frames, bounded.
     */
    private static final int facet$PROBE_TEXTURE =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.probe.texture", -1).intValue();
    /**
     * The same caller record for one layout: {@code -Dfacet.probe.format=<id>}.
     *
     * <p>Written for the user's correction about the Sodium-style screen: the option description's translucent
     * backdrop is missing (their words: "the slightly grey transparent background under the text"), and vanilla's
     * {@code Gui.drawRect} - which that backdrop goes through - uses {@code DefaultVertexFormats.POSITION}, whose
     * colour travels in the current-colour state rather than in the vertices. So the question is not whether the
     * format arrives (the census shows format 7 accepted thousands of times) but whether the caller that draws the
     * backdrop is among them at all.
     */
    private static final int facet$PROBE_FORMAT =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.probe.format", -1).intValue();
    private static final java.util.Set<String> facet$probeFormatSites =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    /** One line per distinct caller (screen + site), so a per-frame quad cannot fill the budget by itself. */
    private static final java.util.Set<String> facet$probeTextureSites =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    private static final int facet$PROBE_TEXTURE_LIMIT =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.probe.textureLines", 8).intValue();

    /** {@return the caller record for one format, or null when that format is not the probed one}. */
    private static void facet$noteProbedFormatSite(int formatId) {
        if (facet$PROBE_FORMAT < 0 || formatId != facet$PROBE_FORMAT
                || facet$probeFormatSites.size() >= facet$PROBE_TEXTURE_LIMIT) {
            return;
        }
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            String screen = mc == null || mc.currentScreen == null ? "none"
                    : mc.currentScreen.getClass().getSimpleName();
            String site = facet$probeSite();
            if (!facet$probeFormatSites.add(screen + "|" + site)) {
                return;
            }
            System.out.println("[Facet] FACET_FORMAT_SITE fmt=" + formatId + " #"
                    + facet$probeFormatSites.size() + " world=" + (mc != null && mc.world != null) + " screen="
                    + screen + " site=[" + site + "]");
        } catch (RuntimeException | LinkageError error) {
            facet$probeFormatSites.add("error");
        }
    }

    private static void facet$noteProbedTextureSite() {
        if (facet$PROBE_TEXTURE < 0 || facet$probeTextureSites.size() >= facet$PROBE_TEXTURE_LIMIT) {
            return;
        }
        try {
            int texture = facet$register().boundTextureId();
            if (texture != facet$PROBE_TEXTURE) {
                return;
            }
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            String screen = mc == null || mc.currentScreen == null ? "none"
                    : mc.currentScreen.getClass().getSimpleName();
            String site = facet$probeSite();
            if (!facet$probeTextureSites.add(screen + "|" + site)) {
                return;
            }
            System.out.println("[Facet] FACET_TEXTURE_SITE texture=" + texture + " #" + facet$probeTextureSites.size()
                    + " tick=" + (mc == null || mc.world == null ? -1L : mc.world.getTotalWorldTime())
                    + " world=" + (mc != null && mc.world != null)
                    + " screen=" + screen
                    + " loadingScreen=" + (mc == null || mc.loadingScreen == null ? "null"
                            : mc.loadingScreen.getClass().getSimpleName())
                    + " site=[" + site + "]");
        } catch (RuntimeException | LinkageError error) {
            facet$probeTextureSites.add("error");
        }
    }

    /** {@return the first game frames above this mixin, so a caller can be read without a debugger}. */
    private static String facet$probeSite() {
        StackTraceElement[] trace = new Throwable().getStackTrace();
        StringBuilder text = new StringBuilder();
        for (int i = 1; i < Math.min(trace.length, 16); i++) {
            String name = trace[i].getClassName();
            if (name.startsWith("org.soutalab.facet.forge.mixin") || name.startsWith("org.spongepowered")) {
                continue;
            }
            if (text.length() > 0) {
                text.append(" <- ");
            }
            text.append(name).append('.').append(trace[i].getMethodName()).append(':').append(trace[i].getLineNumber());
            if (text.length() > 420) {
                break;
            }
        }
        return text.length() == 0 ? "none" : text.toString();
    }

    /**
     * Names the call site that is compiling a display list, and the texture it is being compiled under.
     * <p>
     * The id alone cannot decide whether a list may be cancelled - a mod that allocates a list first shifts every id -
     * but the call site can: a list compiled from {@code RenderGlobal.renderSky} is the sky, while a list compiled from
     * {@code ModelRenderer} is a model part. This runs for every batch that arrives inside {@code glNewList}, which is
     * the moment the geometry is compiled; the stack walk is bounded to eight frames and the census keeps only the
     * first origin per list.
     */
    private static void facet$noteCompileOrigin(int listIndex) {
        try {
            StackTraceElement[] facet$stack = new Throwable().getStackTrace();
            String facet$origin = "unknown";
            // Eight frames: the first three name the machinery (uploader, Tessellator, TexturedQuad) and the next
            // three the model pipeline (ModelBox, compileDisplayList, ModelRenderer.render). The two after that name
            // the content - ItemRenderer for the hand, RenderPlayer for a player model part - which is what the
            // cancellation rule needs to tell apart, since the hand is drawn natively and the player model is not.
            int facet$taken = 0;
            for (StackTraceElement facet$frame : facet$stack) {
                String facet$name = facet$frame.getClassName();
                // The injected handler lives inside Minecraft's own class, so a package test is not enough: its name carries
                // the mixin's marker and has to be skipped explicitly (everything reported the handler before this).
                if (facet$name.startsWith("org.soutalab.facet")
                        || facet$name.startsWith("org.spongepowered") || facet$name.contains("$celeritas$")
                        || facet$name.contains("$facet$")
                        // The mixin's marker is in the METHOD name, not the class: the injected handler lives inside
                        // Minecraft's own WorldVertexBufferUploader and reports as a frame of that class, which is
                        // why every origin came back as the handler itself.
                        || facet$frame.getMethodName().contains("$celeritas$")
                        || facet$frame.getMethodName().contains("$facet$")) {
                    continue;
                }
                // Three frames, not one: the immediate caller is the uploader and its caller the Tessellator, so a
                // single frame named the machinery rather than the content. The chain is what identifies the list.
                if (facet$taken == 0) {
                    facet$origin = facet$name + '.' + facet$frame.getMethodName();
                } else {
                    facet$origin = facet$origin + " <- " + facet$name + '.' + facet$frame.getMethodName();
                }
                facet$taken++;
                if (facet$taken >= 8) {
                    break;
                }
            }
            org.soutalab.facet.vulkan.VulkanDisplayListCensus.originIfAbsent(listIndex, facet$origin);
            facet$noteCompileTexture(listIndex);
        } catch (RuntimeException | LinkageError ignored) {
            // A census must never stop the game's rendering.
        }
    }

    /**
     * Records the texture the list is being compiled under, once per list.
     * <p>
     * The same GL state the quad capture reads per quad, taken from the uploader side: the shared register
     * answers both from the single {@code glBindTexture} record the state mirror keeps, so this is the
     * compile-time half of the texture identity the replay-time read in the {@code callList} hook pairs
     * with. Read once per list - a batch arriving inside {@code glNewList} is the moment the geometry is
     * compiled, and the texture does not change between the batches of one part.
     */
    private static void facet$noteCompileTexture(int listIndex) {
        try {
            if (org.soutalab.facet.vulkan.VulkanDisplayListCensus.compileTextureKnown(listIndex)) {
                return;
            }
            // The active unit rides the register's state key; compose the GL enum the census's
            // replay half also speaks (G2-07, NEON ruling 2026-11-28).
            int unit = org.lwjgl.opengl.GL13.GL_TEXTURE0 + facet$register().key().activeTextureUnit();
            // The register is the single source for the bound texture in the GL-less world;
            // 0 is the legitimate "nothing bound" value and is recorded as-is.
            int texture = facet$register().boundTextureId();
            org.soutalab.facet.vulkan.VulkanDisplayListCensus.compileTexture(listIndex, texture, unit);
        } catch (RuntimeException | LinkageError error) {
            // Record the failure rather than leaving the list to be retried on every batch, and rather than reporting a
            // name of 0: the census prints it as "unknown".
            org.soutalab.facet.vulkan.VulkanDisplayListCensus.compileTexture(listIndex, Integer.MIN_VALUE,
                    Integer.MIN_VALUE);
        }
    }
}
