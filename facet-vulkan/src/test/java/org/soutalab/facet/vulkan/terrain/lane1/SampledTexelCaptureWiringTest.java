package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.ShaderStage;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.util.EnumSet;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the R-125 sampling instrument (Parts A-C): the one switch gates
 * all three parts, the production fragment stages and the production binding plan carry
 * no capture machinery (the default-OFF identity), the capture variants write the
 * pre-registered triple (cell, returned texel, computed LOD) through binding 10 before
 * the alpha discard, and the frontend / store / census seats the spec names are the
 * ones wired. The device-bound halves cannot run in a unit test, so - like the other
 * R-125 wiring tests - these pins are by source shape (structural: the code shape
 * itself is the contract for the device-bound seats, per AGENTS.md), with the pure
 * halves covered by {@link SampledTexelCaptureTest} and
 * {@link PresentedGeneralSlabStoreTest} and the binding-plan / geometry / SPIR-V
 * decoration seats executed directly below.
 */
class SampledTexelCaptureWiringTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainSectionStore.java";
    private static final String CENSUS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SectionQuadCensus.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    @Test
    void theSwitchIsTheRegisteredProperty() {
        assertEquals("facet.debug.sampledTexelCapture", SampledTexelCapture.PROPERTY);
        assertEquals(10, SampledTexelCapture.CAPTURE_BINDING);
    }

    @Test
    void productionFragmentStagesCarryNoCaptureMachinery() {
        assertFalse(Lane1Shaders.TERRAIN_FRAGMENT.contains("sampledTexelEntries"),
                "the production axis fragment is the uninstrumented stage");
        assertFalse(Lane1Shaders.GENERAL_FRAGMENT.contains("sampledTexelEntries"),
                "the production general fragment is the uninstrumented stage");
        assertFalse(Lane1Shaders.TERRAIN_FRAGMENT.contains("binding = 10"));
        assertFalse(Lane1Shaders.GENERAL_FRAGMENT.contains("binding = 10"));
    }

    @Test
    void captureVariantsWriteTheRegisteredTripleBeforeTheDiscard() {
        for (String variant : new String[]{
                Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE, Lane1Shaders.GENERAL_FRAGMENT_CAPTURE}) {
            assertTrue(variant.contains("binding = 10"), "the capture buffer binding");
            assertTrue(variant.contains("packUnorm4x8(texel)"),
                    "the returned texel is recorded");
            assertTrue(variant.contains("textureQueryLod(atlas,"),
                    "the computed LOD is recorded");
            int fetch = Math.max(variant.indexOf("texture(atlas,"),
                    variant.indexOf("textureGrad(atlas,"));
            int capture = variant.indexOf("sampledTexelEntries[px.y * 2048 + px.x]");
            int discard = variant.indexOf("if (texel.a < fog.alphaCutoff) discard;");
            assertTrue(fetch >= 0 && capture > fetch,
                    "the capture write sits after the atlas fetch it reports on");
            assertTrue(discard > capture,
                    "the capture write sits before the alpha discard, so discarded fragments still report");
        }
        // The axis variant records the delivered cell input; the general variant
        // reverse-derives its cell from the composed UV, as the spec prescribes.
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains(
                "vec2 cell = floor(fragCellUv * fog.atlasCells + 0.5);"));
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains("1u);"),
                "the axis stream marker");
        assertTrue(Lane1Shaders.GENERAL_FRAGMENT_CAPTURE.contains(
                "vec2 cell = floor(fragAtlasUv * fog.atlasCells);"));
        assertTrue(Lane1Shaders.GENERAL_FRAGMENT_CAPTURE.contains("2u);"),
                "the general stream marker");
    }

    @Test
    void captureAddsOnlyTheBufferAndWriteToProductionShading() {
        assertEquals(Lane1Shaders.TERRAIN_FRAGMENT,
                withoutCaptureWrites(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE));
        assertEquals(Lane1Shaders.GENERAL_FRAGMENT,
                withoutCaptureWrites(Lane1Shaders.GENERAL_FRAGMENT_CAPTURE));
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains("textureQueryLod(atlas, uv)"));
        assertTrue(Lane1Shaders.GENERAL_FRAGMENT_CAPTURE.contains("textureQueryLod(atlas, fragAtlasUv)"));
    }

    private static String withoutCaptureWrites(String source) {
        return source.replaceFirst("(?s)layout\\(std430,.*?};\\n", "")
                .replaceFirst("(?s)    \\{\\n        ivec2 px =.*?\\n    }\\n", "");
    }

    @Test
    void captureVariantsSampleWithTheProductionCoordinates() {
        // The axis variant must declare the same face-local UV input the production
        // stage declares (location 5, written by the shared AXIS_VERTEX) and compose
        // the atlas UV with the production expression, so the recorded texel and LOD
        // are the ones production sampling would have produced. The original form
        // never declared fragLocalUv and read fragColor.ba (tint blue + constant
        // alpha) as the local UV, shifting every recorded sample.
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains(
                "layout(location = 5) in vec2 fragLocalUv;"),
                "the axis capture variant declares the face-local UV input");
        String productionUv =
                "uv = fragCellUv + fract(fragLocalUv) * fog.invAtlasCells;";
        String productionFetch =
                "textureGrad(atlas, uv, dFdx(fragLocalUv) * fog.invAtlasCells, dFdy(fragLocalUv) * fog.invAtlasCells)";
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT.contains(productionUv),
                "the production axis UV expression (pin baseline)");
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT.contains(productionFetch),
                "the production axis fetch takes explicit gradients of the unwrapped local UV");
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains(productionUv),
                "the axis capture variant composes the UV exactly as production does");
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains(productionFetch),
                "the axis capture variant fetches with the production gradients");
        assertFalse(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains("fragColor.ba"),
                "no input's colour channels are substituted for the local UV");
        // The recorded LOD is queried at the same coordinate the fetch used, in both
        // variants: the composed uv on the axis stream, fragAtlasUv on the general one.
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE.contains("textureQueryLod(atlas, uv)"),
                "the axis LOD is queried at the fetched coordinate");
        assertTrue(Lane1Shaders.GENERAL_FRAGMENT_CAPTURE.contains("texture(atlas, fragAtlasUv)"),
                "the general variant fetches at its declared composed UV");
        assertTrue(Lane1Shaders.GENERAL_FRAGMENT_CAPTURE.contains(
                "textureQueryLod(atlas, fragAtlasUv)"),
                "the general LOD is queried at the fetched coordinate");
    }

    @Test
    void captureVariantsCompileToSpirV() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        for (String variant : new String[]{
                Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE, Lane1Shaders.GENERAL_FRAGMENT_CAPTURE}) {
            byte[] words = ModShaderCompiler.compile(variant, false);
            assertTrue(words != null && words.length > 4, "the capture variant compiles");
            int magic = java.nio.ByteBuffer.wrap(words)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0);
            assertEquals(0x07230203, magic, "the compiled module carries the SPIR-V magic word");
        }
    }

    @Test
    void frontendSwapsProgramsSetsAndLayoutOnlyWhenArmed() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains("this.sampleCaptureArmed = SampledTexelCapture.armed();"),
                "the frontend arms from the instrument's own gate");
        assertTrue(frontend.contains("? Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE : Lane1Shaders.TERRAIN_FRAGMENT"),
                "the axis fragment source is chosen by the gate");
        assertTrue(frontend.contains("? Lane1Shaders.GENERAL_FRAGMENT_CAPTURE : Lane1Shaders.GENERAL_FRAGMENT"),
                "the general fragment source is chosen by the gate");
        assertTrue(frontend.contains("captureFamilyArmed() ? captureBindingPlan(sampleCaptureArmed, vertexCaptureArmed, fragmentCaptureArmed) : bindingPlan()"),
                "the binding plan gains binding 10 only when armed");
        assertTrue(frontend.contains("captureFamilyArmed() ? capturePipelineLayout : pipelineLayout"),
                "pipelines are built against the capture layout only when armed");
        assertTrue(frontend.contains("? captureSets[slot][kindOrdinal][general ? 1 : 0]"),
                "armed draws bind the capture set family");
        // Part A: the per-frame zero-fill ahead of the frame's first pass.
        assertTrue(frontend.contains("VK10.vkCmdFillBuffer(commandBuffer, sampleCaptureBuffer.buffer()"),
                "the capture buffer is zero-filled per frame while armed");
        // Part A's drain and Part C's trigger ride the census' print seat.
        int refresh = frontend.indexOf("public void refreshPresentedSlabReadings()");
        int drain = frontend.indexOf("dumpSampledTexelCapture();", refresh);
        int general = frontend.indexOf("capturePresentedGeneralSlab", refresh);
        assertTrue(drain > refresh, "the capture drain is called from the print seat");
        assertTrue(general > refresh, "the general presented re-read is called from the print seat");
    }

    @Test
    void partBReadsTheStagedBufferBackInTheSink() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains("readBackStagedRun(segment, base, count, packed, index,"),
                "the sink reads each staged run back before issuing it");
        assertTrue(frontend.contains("FACET_INDIRECT_READBACK_SUMMARY"),
                "each sink call ends with the readback summary while armed");
        assertTrue(frontend.contains("SampledTexelCapture.stagedMatches(staged, i * words,"),
                "the readback is compared against the packed command's transform");
    }

    @Test
    void partCSeatsAreWired() throws IOException {
        String store = read(STORE);
        assertTrue(store.contains("public synchronized boolean capturePresentedGeneralSlab("),
                "the store exposes the general presented re-read");
        assertTrue(store.contains("SectionQuadCensus.noteSlabGeneration("),
                "uploads note the generation their residency was established under");
        String census = read(CENSUS);
        assertTrue(census.contains("notePresentedGeneralSlab"), "the census records the general re-read");
        assertTrue(census.contains("\"presentedGeneral\""), "the summary prints the general re-read");
        assertTrue(census.contains("gens=[slab="), "the summary prints the generation correspondence");
        assertTrue(census.contains("store=[refusedAxis="), "the summary tail carries the store state");
    }

    @Test
    void productionBindingPlanExcludesCaptureBindingAndCapturePlanAddsOnlyIt() {
        DescriptorBindingPlan production = Lane1TerrainFrontend.bindingPlan();
        assertTrue(production.find(SampledTexelCapture.CAPTURE_BINDING).isEmpty(),
                "the default-OFF plan carries no capture binding");
        DescriptorBindingPlan capture = Lane1TerrainFrontend.captureBindingPlan();
        assertEquals(production.bindings().size() + 1, capture.bindings().size(),
                "arming adds exactly one binding");
        assertEquals(production.bindings(),
                capture.bindings().subList(0, production.bindings().size()),
                "every production binding is unchanged and in order");
        DescriptorBindingPlan.Binding added = capture.find(SampledTexelCapture.CAPTURE_BINDING)
                .orElseThrow();
        assertEquals(DescriptorBindingPlan.Kind.STORAGE_BUFFER, added.kind());
        assertEquals(EnumSet.of(ShaderStage.FRAGMENT), added.stages(),
                "only the fragment stage writes the capture buffer");
        assertEquals(1, added.descriptorCount());
        // Binding numbers in each plan are unique, so no seat aliases another.
        assertEquals(production.bindings().size(),
                production.bindings().stream().mapToInt(DescriptorBindingPlan.Binding::binding)
                        .distinct().count());
        assertEquals(capture.bindings().size(),
                capture.bindings().stream().mapToInt(DescriptorBindingPlan.Binding::binding)
                        .distinct().count());
    }

    @Test
    void captureGeometryIsOneUvec4PerPixelOfTheWindow() {
        assertEquals(2048, SampledTexelCapture.STRIDE);
        assertEquals(2048, SampledTexelCapture.ROWS);
        assertEquals(16, SampledTexelCapture.ENTRY_BYTES);
        assertEquals((long) SampledTexelCapture.STRIDE * SampledTexelCapture.ROWS
                * SampledTexelCapture.ENTRY_BYTES, SampledTexelCapture.BUFFER_BYTES);
        assertEquals(1, SampledTexelCapture.STREAM_AXIS);
        assertEquals(2, SampledTexelCapture.STREAM_GENERAL);
        assertEquals("axis", SampledTexelCapture.streamName(SampledTexelCapture.STREAM_AXIS));
        assertEquals("general", SampledTexelCapture.streamName(SampledTexelCapture.STREAM_GENERAL));
        assertEquals("stream0", SampledTexelCapture.streamName(0),
                "the unwritten marker names no stream");
    }

    @Test
    void compiledCaptureVariantsDecorateBinding10AndProductionDoesNot() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        for (String variant : new String[]{
                Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE, Lane1Shaders.GENERAL_FRAGMENT_CAPTURE}) {
            assertTrue(decoratesBinding(ModShaderCompiler.compile(variant, false),
                    SampledTexelCapture.CAPTURE_BINDING),
                    "the compiled capture variant decorates binding 10");
        }
        for (String production : new String[]{
                Lane1Shaders.TERRAIN_FRAGMENT, Lane1Shaders.GENERAL_FRAGMENT}) {
            assertFalse(decoratesBinding(ModShaderCompiler.compile(production, false),
                    SampledTexelCapture.CAPTURE_BINDING),
                    "the compiled production stage has no binding 10");
        }
    }

    /** Whether the SPIR-V carries an OpDecorate ... Binding <binding> decoration. */
    private static boolean decoratesBinding(byte[] spirv, int binding) {
        java.nio.IntBuffer words = java.nio.ByteBuffer.wrap(spirv)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        for (int i = 5; i < words.remaining(); ) {
            int word = words.get(i);
            int opcode = word & 0xFFFF;
            int length = word >>> 16;
            if (length == 0) {
                break;
            }
            // OpDecorate = 71, Decoration Binding = 33: words are target, decoration, value.
            if (opcode == 71 && length >= 4 && words.get(i + 2) == 33
                    && words.get(i + 3) == binding) {
                return true;
            }
            i += length;
        }
        return false;
    }
}
