/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackVertexRepack;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToIntFunction;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_UINT;

/**
 * The window submission dump: step 2 of the R-358 discrimination
 * (LEG-HAND-VERTEXDUMP-2026-12-02 section 4). Step 1 cleared the captured
 * payload - the model view, projection, raw vertices and texture
 * resolution of every HAND / MODEL input are bit-identical on both GPUs
 * and recompute to a sound clip - yet the presentation still splits
 * (nothing drawn on UHD 630, band-separated geometry on RX 6400), so the
 * seat is inside the window's conversion of that payload into a real
 * draw. This instrument observes that conversion at its seat,
 * {@link PackLane2Windows}' draw path just after the uniform patch, and
 * prints the submitted facts beside the payload they came from, keyed by
 * the same input id step 1 printed:
 *
 * <ul>
 *   <li>the uniform slice's actual values, read back from the draw's own
 *       slice after the patch - the {@code iris_*} matrices, their
 *       inverses, the normal matrix, {@code renderStage} and
 *       {@code currentRenderedItemId}. A field the program never declared
 *       has no offset and the patch's writer skipped it in silence; the
 *       readback prints {@code absent} for it, so "never written" is a
 *       readable fact, not a gap. Beside the readback, {@code mvEq} /
 *       {@code projEq} compare the slice's matrices against the
 *       payload's, bit for bit: in the main windows the patch copies the
 *       payload's matrices, so an inequality there is the conversion
 *       itself changing the values; in the shadow window the model view
 *       is recomposed into the shadow viewpoint and the projection is
 *       the shadow camera's, so inequality is the design there;</li>
 *   <li>the vertex conversion's result: the repack's vertex count,
 *       stride, filled-attribute mask, unknown-attribute and
 *       dropped-tail counts, and the attribute table with each
 *       attribute's Vulkan format and packed offset, derived with the
 *       pipeline factory's own format mapping - the layout the pipeline
 *       was baked with, beside the stream the repack produced;</li>
 *   <li>the bind state: the staged vertex buffer and offset, the
 *       pipeline and layout handles, the descriptor set the draw
 *       received (0 when the window pool refused it - the draw is then
 *       consumed as a staging skip, and the dump still prints, so a
 *       refused draw's patched values stay readable), the draw texture
 *       the payload resolved to, and the target extent;</li>
 *   <li>the baked pipeline state, read through the executor's accessor
 *       from the same spec and target the pipeline was composed from:
 *       depth test / write, face culling, the depth comparison and the
 *       topology.</li>
 * </ul>
 *
 * <p>Draws that never reach the uniform patch - no program, an
 * unsupported vertex ABI, a staging refusal before the patch - are not
 * observed: the capture ledger already counts those outcomes by reason,
 * and the log check (LOGCHECK-HAND-LEDGER-2026-12-02) established the
 * hand/model inputs are drawn on both GPUs, so the conversion after the
 * patch is the seat under discrimination.
 *
 * <p>Armed by {@code -Dfacet.debug.handWindowDump=true} (default off).
 * While disarmed the windows hold no dump at all - {@link #create}
 * returns null - so the draw path pays one null check per draw and
 * nothing else. While armed, output is bounded two ways: a frame window
 * ({@code -Dfacet.debug.handWindowDumpFrame}, the first session frame
 * id, default 0; {@code -Dfacet.debug.handWindowDumpFrames}, the window
 * length, default 4) and a per-kind budget per frame
 * ({@code -Dfacet.debug.handWindowDumpMaxPerKind}, default 16; the
 * windows are rebuilt per frame beside their capture session, so the
 * budget is per frame by construction). Only HAND and MODEL inputs are
 * observed - the same population step 1 cleared.
 *
 * <p>Output: one {@code FACET_HAND_WINDOW_DUMP} line per observed draw,
 * preceded once per JVM by an {@code armed} line carrying the resolved
 * configuration, so a leg can prove from the log that the instrument
 * was on.
 */
final class HandWindowDump {

    /** The parsed instrument configuration. */
    record Config(long firstFrame, long frameCount, int maxPerKind) {

        /** Whether a session frame id falls inside the dump window. */
        boolean inWindow(long frameId) {
            return frameId >= firstFrame && frameId - firstFrame < frameCount;
        }
    }

    /**
     * The submission facts of one window draw that reached the uniform
     * patch, assembled by the draw path at the observation point: the
     * input's identity (the correlation key, shared with step 1's dump),
     * its payload, the repack result and the program's attribute table,
     * the staged vertices, the draw's uniform slice with the executor's
     * field-offset lookup (the readback's seat), the bind handles, the
     * descriptor set the draw received (0 when refused), whether a draw
     * texture was bound, the target extent, and the baked pipeline state
     * (null when the executor has no spec for the program).
     */
    record Submission(
            long frameId,
            long inputId,
            Lane2CaptureLedger.InputKind kind,
            String programName,
            boolean shadow,
            Lane2CaptureSession.Payload payload,
            PackVertexRepack.Result repacked,
            List<PackVertexRepack.Attribute> attributes,
            long stagedBuffer,
            long stagedOffset,
            MemorySegment uboSegment,
            ToIntFunction<String> uniformOffsets,
            long pipeline,
            long layout,
            long descriptorSet,
            boolean textureBound,
            int targetWidth,
            int targetHeight,
            PackFrameExecutor.WindowBakedState baked) {
    }

    /**
     * One attribute's pipeline-side conversion fact: its location, the
     * reflected name (empty in production - shaderc strips
     * {@code OpName}), its scalar class and component count, the Vulkan
     * format the pipeline factory's mapping assigns it, and its packed
     * byte offset in the vertex stream.
     */
    record AttributeFact(int location, String name, PackVertexRepack.Scalar scalar,
                         int components, int format, int offsetBytes) {
    }

    private static final AtomicBoolean ARMED_PRINTED = new AtomicBoolean();

    private final Config config;
    private int handSeen;
    private int modelSeen;

    /**
     * Builds the dump when armed, or returns null when the gate is off -
     * the windows' disarmed state is the absence of the dump, so no
     * per-draw cost exists beyond the draw path's null check.
     */
    static HandWindowDump create() {
        if (!DebugProps.bool("facet.debug.handWindowDump")) {
            return null;
        }
        Config config = parseConfig(
                Integer.getInteger("facet.debug.handWindowDumpFrame", 0),
                Integer.getInteger("facet.debug.handWindowDumpFrames", 4),
                Integer.getInteger("facet.debug.handWindowDumpMaxPerKind", 16));
        if (ARMED_PRINTED.compareAndSet(false, true)) {
            System.out.println("FACET_HAND_WINDOW_DUMP armed frameWindow=["
                    + config.firstFrame() + "," + (config.firstFrame() + config.frameCount())
                    + ") maxPerKind=" + config.maxPerKind());
            System.out.flush();
        }
        return new HandWindowDump(config);
    }

    HandWindowDump(Config config) {
        this.config = config;
    }

    /** The pure configuration parse: negative counts clamp to zero, a zero window dumps nothing. */
    static Config parseConfig(long firstFrame, long frameCount, int maxPerKind) {
        return new Config(firstFrame,
                Math.max(0L, frameCount),
                Math.max(0, maxPerKind));
    }

    /**
     * Observes one window draw that reached the uniform patch. Only HAND
     * and MODEL inputs inside the frame window and inside their kind's
     * per-frame budget produce a line; everything else returns at once.
     */
    void observe(Submission submission) {
        Lane2CaptureLedger.InputKind kind = submission.kind();
        if (kind != Lane2CaptureLedger.InputKind.HAND
                && kind != Lane2CaptureLedger.InputKind.MODEL) {
            return;
        }
        if (!config.inWindow(submission.frameId())) {
            return;
        }
        if (kind == Lane2CaptureLedger.InputKind.HAND) {
            if (++handSeen > config.maxPerKind()) {
                return;
            }
        } else if (++modelSeen > config.maxPerKind()) {
            return;
        }
        System.out.println(describe(submission));
        System.out.flush();
    }

    /**
     * The seat label of a draw, spelled exactly as step 1's vertex dump
     * spelled it (the two dumps correlate by input id and seat): a MODEL
     * input is the player model; a HAND input carrying a rendered item id
     * is the held item; any other HAND input is the plain hand.
     */
    static String seatOf(Lane2CaptureLedger.InputKind kind, int renderedItemId) {
        if (kind == Lane2CaptureLedger.InputKind.MODEL) {
            return "model";
        }
        return renderedItemId != -1 ? "item" : "plain";
    }

    /** The one dump line of an observed draw, in full. */
    static String describe(Submission submission) {
        Lane2CaptureSession.Payload payload = submission.payload();
        StringBuilder line = new StringBuilder(1024);
        line.append("FACET_HAND_WINDOW_DUMP frame=").append(submission.frameId())
                .append(" id=").append(submission.inputId())
                .append(" kind=").append(submission.kind())
                .append(" seat=").append(seatOf(
                        submission.kind(), payload.renderedItemId()))
                .append(" prog=").append(submission.programName())
                .append(" shadow=").append(submission.shadow());
        MemorySegment slice = submission.uboSegment();
        ToIntFunction<String> offsets = submission.uniformOffsets();
        float[] uboModelView = readMatrix(slice, offsets, "iris_ModelViewMatrix");
        float[] uboProjection = readMatrix(slice, offsets, "iris_ProjectionMatrix");
        float[] uboModelViewInverse =
                readMatrix(slice, offsets, "iris_ModelViewMatrixInverse");
        float[] uboProjectionInverse =
                readMatrix(slice, offsets, "iris_ProjectionMatrixInverse");
        float[] uboNormal = readNormalMatrix(slice, offsets, "iris_NormalMatrix");
        Integer uboStage = readInt(slice, offsets, "renderStage");
        Integer uboItem = readInt(slice, offsets, "currentRenderedItemId");
        line.append(" ubo={mv=").append(matrixText(uboModelView))
                .append(" mvInv=").append(matrixText(uboModelViewInverse))
                .append(" proj=").append(matrixText(uboProjection))
                .append(" projInv=").append(matrixText(uboProjectionInverse))
                .append(" normal=").append(normalText(uboNormal))
                .append(" stage=").append(uboStage == null ? "absent" : uboStage.toString())
                .append(" item=").append(uboItem == null ? "absent" : uboItem.toString())
                .append('}');
        line.append(" mvEq=").append(equalityText(uboModelView, payload.modelView()))
                .append(" projEq=").append(equalityText(uboProjection, payload.projection()));
        PackVertexRepack.Result repacked = submission.repacked();
        line.append(" repack={verts=").append(repacked.vertexCount())
                .append(" stride=").append(repacked.strideBytes())
                .append(" filled=0x").append(Long.toHexString(repacked.filledMask()))
                .append(" unknown=").append(repacked.unknownAttributes())
                .append(" droppedTail=").append(repacked.droppedTailVertices())
                .append('}');
        List<AttributeFact> facts = attributeFacts(submission.attributes());
        line.append(" attrs=[");
        for (int i = 0; i < facts.size(); i++) {
            AttributeFact fact = facts.get(i);
            if (i > 0) {
                line.append(';');
            }
            line.append("loc").append(fact.location())
                    .append(':').append(fact.name().isEmpty() ? "-" : fact.name())
                    .append(':').append(fact.scalar())
                    .append('x').append(fact.components())
                    .append(":fmt").append(fact.format())
                    .append(":off").append(fact.offsetBytes());
        }
        line.append("] pipeStride=").append(pipelineStride(facts));
        line.append(" staged={buf=").append(submission.stagedBuffer())
                .append(" off=").append(submission.stagedOffset())
                .append('}');
        line.append(" bind={pipe=0x").append(Long.toHexString(submission.pipeline()))
                .append(" layout=0x").append(Long.toHexString(submission.layout()))
                .append(" set=0x").append(Long.toHexString(submission.descriptorSet()))
                .append(" texView=").append(payload.textureView())
                .append(" texSampler=").append(payload.textureSampler())
                .append(" texBound=").append(submission.textureBound())
                .append(" target=").append(submission.targetWidth())
                .append('x').append(submission.targetHeight())
                .append('}');
        PackFrameExecutor.WindowBakedState baked = submission.baked();
        if (baked == null) {
            line.append(" baked=absent");
        } else {
            line.append(" baked={depthTest=").append(baked.depthTest())
                    .append(" depthWrite=").append(baked.depthWrite())
                    .append(" cullBack=").append(baked.cullBack())
                    .append(" compare=").append(baked.depthCompareOp())
                    .append(" topology=").append(baked.topology())
                    .append(" depthFormat=").append(baked.depthFormat())
                    .append('}');
        }
        return line.toString();
    }

    /**
     * Reads one mat4 field of the draw's uniform slice back through the
     * executor's field-offset lookup; null when the field is undeclared
     * in the block (offset &lt; 0 - the patch's writer skipped it in
     * silence, which the readback keeps distinguishable from a written
     * value) or when there is no slice to read.
     */
    static float[] readMatrix(MemorySegment slice, ToIntFunction<String> offsets,
                              String fieldName) {
        if (slice == null || offsets == null) {
            return null;
        }
        int offset = offsets.applyAsInt(fieldName);
        if (offset < 0) {
            return null;
        }
        float[] out = new float[16];
        for (int i = 0; i < 16; i++) {
            out[i] = slice.get(ValueLayout.JAVA_FLOAT, offset + (long) i * Float.BYTES);
        }
        return out;
    }

    /**
     * Reads one mat3 field of the slice back: three vec3 columns in
     * std140 layout, each column at a 16-byte stride - the layout the
     * patch's own mat3 writer produces. Null under the same conditions
     * as {@link #readMatrix}.
     */
    static float[] readNormalMatrix(MemorySegment slice, ToIntFunction<String> offsets,
                                    String fieldName) {
        if (slice == null || offsets == null) {
            return null;
        }
        int offset = offsets.applyAsInt(fieldName);
        if (offset < 0) {
            return null;
        }
        float[] out = new float[9];
        for (int col = 0; col < 3; col++) {
            for (int row = 0; row < 3; row++) {
                out[col * 3 + row] = slice.get(ValueLayout.JAVA_FLOAT,
                        offset + (long) col * 16 + (long) row * Float.BYTES);
            }
        }
        return out;
    }

    /** Reads one int field of the slice back; null when undeclared, as {@link #readMatrix}. */
    static Integer readInt(MemorySegment slice, ToIntFunction<String> offsets,
                           String fieldName) {
        if (slice == null || offsets == null) {
            return null;
        }
        int offset = offsets.applyAsInt(fieldName);
        if (offset < 0) {
            return null;
        }
        return slice.get(ValueLayout.JAVA_INT, offset);
    }

    /**
     * The Vulkan vertex format of one repack attribute, by the pipeline
     * factory's own mapping ({@code PackPipelineFactory.vertexFormat}):
     * the component count clamps to 1..4 and the scalar class selects
     * the family - float to SFLOAT, unsigned int to UINT, signed int to
     * SINT. The repack's scalar classes are the reflected kinds the
     * factory maps, so the two tables state one conversion.
     */
    static int vertexFormat(PackVertexRepack.Scalar scalar, int components) {
        int width = Math.max(1, Math.min(components, 4));
        return switch (scalar) {
            case FLOAT -> switch (width) {
                case 1 -> VK_FORMAT_R32_SFLOAT;
                case 2 -> VK_FORMAT_R32G32_SFLOAT;
                case 3 -> VK_FORMAT_R32G32B32_SFLOAT;
                default -> VK_FORMAT_R32G32B32A32_SFLOAT;
            };
            case UINT -> switch (width) {
                case 1 -> VK_FORMAT_R32_UINT;
                case 2 -> VK_FORMAT_R32G32_UINT;
                case 3 -> VK_FORMAT_R32G32B32_UINT;
                default -> VK_FORMAT_R32G32B32A32_UINT;
            };
            case SINT -> switch (width) {
                case 1 -> VK_FORMAT_R32_SINT;
                case 2 -> VK_FORMAT_R32G32_SINT;
                case 3 -> VK_FORMAT_R32G32B32_SINT;
                default -> VK_FORMAT_R32G32B32A32_SINT;
            };
        };
    }

    /** The byte size of one vertex format, by the pipeline factory's own size table. */
    static int formatSize(int format) {
        return switch (format) {
            case VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32_SINT, VK_FORMAT_R32_UINT -> 4;
            case VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R32G32_SINT, VK_FORMAT_R32G32_UINT -> 8;
            case VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R32G32B32_SINT,
                    VK_FORMAT_R32G32B32_UINT -> 12;
            default -> 16;
        };
    }

    /**
     * The attribute table of one draw, in the order the executor's list
     * carries it (location order - the pipeline packing order), with
     * each attribute's format by {@link #vertexFormat} and its packed
     * offset: the running sum of the formats before it, the factory's
     * own packing.
     */
    static List<AttributeFact> attributeFacts(List<PackVertexRepack.Attribute> attributes) {
        List<AttributeFact> facts = new ArrayList<>(attributes.size());
        int offset = 0;
        for (PackVertexRepack.Attribute attribute : attributes) {
            int format = vertexFormat(attribute.scalar(), attribute.components());
            facts.add(new AttributeFact(attribute.location(),
                    attribute.name() == null ? "" : attribute.name(),
                    attribute.scalar(), attribute.components(), format, offset));
            offset += formatSize(format);
        }
        return List.copyOf(facts);
    }

    /** The vertex stride the attribute table packs to: the sum of its formats' sizes. */
    static int pipelineStride(List<AttributeFact> facts) {
        int stride = 0;
        for (AttributeFact fact : facts) {
            stride += formatSize(fact.format());
        }
        return stride;
    }

    /**
     * Whether two matrices are bit-identical (raw-bit comparison: a
     * readback that differs only in a zero's sign or a NaN's payload is
     * a difference, the same standard step 1's cross-GPU comparison
     * used). Null on either side is not equality - an absent readback
     * states no value to compare.
     */
    static boolean matricesEqual(float[] readback, float[] payload) {
        if (readback == null || payload == null
                || readback.length < 16 || payload.length < 16) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            if (Float.floatToRawIntBits(readback[i]) != Float.floatToRawIntBits(payload[i])) {
                return false;
            }
        }
        return true;
    }

    /** The equality fact of one matrix pair: {@code -} when the readback is absent. */
    private static String equalityText(float[] readback, float[] payload) {
        return readback == null ? "-" : Boolean.toString(matricesEqual(readback, payload));
    }

    /** One matrix as sixteen fixed-point values, or {@code absent} when it was never written. */
    private static String matrixText(float[] matrix) {
        if (matrix == null) {
            return "absent";
        }
        StringBuilder out = new StringBuilder(160);
        out.append('[');
        for (int i = 0; i < 16; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(f6(matrix[i]));
        }
        return out.append(']').toString();
    }

    /** One normal matrix as nine fixed-point values, or {@code absent} when never written. */
    private static String normalText(float[] normal) {
        if (normal == null) {
            return "absent";
        }
        StringBuilder out = new StringBuilder(96);
        out.append('[');
        for (int i = 0; i < 9; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(f6(normal[i]));
        }
        return out.append(']').toString();
    }

    private static String f6(float value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }
}
