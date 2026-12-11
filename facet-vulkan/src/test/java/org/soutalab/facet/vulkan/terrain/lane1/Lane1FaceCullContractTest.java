package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The BH17-C3 contract: a Lane 1 terrain pipeline's cull mode is a pure function of
 * its {@link TerrainStageProgram} record - the record is the single source of truth
 * for pipeline state, per the record's own contract ("the HAL only builds pipelines
 * from it; it decides nothing").
 * <p>
 * The defect this pins out: {@code buildPrograms} declared {@code faceCullEnabled=false}
 * for all six programs while {@code pipelineFor} never read the record and hardcoded
 * {@code general ? CULL_MODE_NONE : CULL_MODE_BACK_BIT}, so the three axis records lied
 * about the pipelines built from them. The hardcoded behaviour was the design intent -
 * the axis vertex stage mirrors corner U by word0 bit 20 (negativeFacing), so every
 * packed quad winds CCW from its outward side (the winding half is evaluated by
 * {@link Lane1FrontFaceContractTest}), which is what back-face culling relies on; the
 * general stream carries arbitrary model geometry and stays double-sided. The fix
 * therefore corrected the axis records to {@code true} and wired the consumer to the
 * record, leaving the built pipelines bit-identical. The buildPrograms declaration and the
 * pipelineFor consumer seat are device-bound (building a pipeline needs a VkDevice), so those
 * two pins remain structural per AGENTS.md; the mapping and record round-trip below execute. Item 28 (leg727/leg743) later
 * showed the general TRANSLUCENT record must cull as well: vanilla does not draw the
 * single-sided liquid top surface from underwater, and the double-sided record
 * rendered it at ~2.1x vanilla's blue.
 * <p>
 * The pins: (a) the mapping itself, evaluated over real records of every pass kind;
 * (b) the record values {@code buildPrograms} declares per family, so an accidental
 * flip is a test failure instead of a silent behaviour change; (c) the consumer seat,
 * so the hardcoded ternary cannot return.
 */
class Lane1FaceCullContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";

    private static TerrainStageProgram program(TerrainPassKind kind, boolean faceCullEnabled) {
        int[] words = {SpirvModuleBundle.SPIRV_MAGIC};
        return new TerrainStageProgram(kind,
                SpirvModuleBundle.of(words, words),
                AttachmentFormatKey.of(new int[]{VK10.VK_FORMAT_R8G8B8A8_UNORM}, 0, 0),
                BlendStateSpec.uniform(AttachmentBlendSpec.opaque(), 1),
                0.0f, true, faceCullEnabled,
                DescriptorBindingPlan.empty());
    }

    private static String read(String repoRelative) throws IOException {
        // Windows checkouts hand back CRLF; the pins below are written against LF.
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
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

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    void cullModeIsTheRecordMappingForEveryPassKind() {
        for (TerrainPassKind kind : TerrainPassKind.values()) {
            assertEquals(VK10.VK_CULL_MODE_BACK_BIT,
                    Lane1TerrainFrontend.cullModeFor(program(kind, true)),
                    kind + ": a record declaring face culling builds a back-face-culling pipeline");
            assertEquals(VK10.VK_CULL_MODE_NONE,
                    Lane1TerrainFrontend.cullModeFor(program(kind, false)),
                    kind + ": a record declaring no culling builds a double-sided pipeline");
        }
    }

    @Test
    void buildProgramsDeclaresThePinnedRecordValuePerFamily() throws IOException {
        String frontend = read(FRONTEND);
        assertEquals(2, occurrences(frontend,
                        "alphaCutoff(kind), !translucent, true, plan);"),
                "both constructions declare faceCullEnabled=true for every kind:"
                        + " the axis winding guarantee is what back-face culling relies on, and the"
                        + " general stream matches vanilla GL_CULL_FACE in every pass - TRANSLUCENT"
                        + " included, so the single-sided liquid top surface is not drawn from"
                        + " underwater (item 28, leg727/leg743)");
        int axis = frontend.indexOf("axisPrograms[kind] = new TerrainStageProgram");
        int general = frontend.indexOf("generalPrograms[kind] = new TerrainStageProgram");
        assertTrue(axis >= 0 && general > axis,
                "both family constructions are present, axis first");
        assertTrue(frontend.substring(axis, general)
                        .contains("alphaCutoff(kind), !translucent, true, plan);"),
                "the unconditional culling declaration belongs to the axis construction");
        assertTrue(frontend.substring(general,
                        frontend.indexOf(");", general) + 2)
                        .contains("alphaCutoff(kind), !translucent, true, plan);"),
                "the unconditional culling declaration belongs to the general construction too");
    }

    @Test
    void pipelineForDerivesTheCullModeFromTheRecordAlone() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains(".cullMode(cullModeFor(program))"),
                "the rasterizer's cull mode is the record mapping, nothing else");
        assertFalse(frontend.contains(".cullMode(general ?"),
                "the pre-fix hardcode (family flag decides, record unread) must not return");
        assertFalse(frontend.contains(
                        "VK_CULL_MODE_NONE : VK10.VK_CULL_MODE_BACK_BIT"),
                "no hardcoded cull ternary survives anywhere in the frontend");
    }

    @Test
    void theRecordCarriesTheDeclaredCullFlagVerbatimForEveryPassKind() {
        for (TerrainPassKind kind : TerrainPassKind.values()) {
            assertTrue(program(kind, true).faceCullEnabled(),
                    kind + ": the record answers the culling declaration it was built with");
            assertFalse(program(kind, false).faceCullEnabled(),
                    kind + ": the record answers the double-sided declaration it was built with");
            assertEquals(kind, program(kind, true).passKind(),
                    kind + ": the cull flag does not disturb the pass kind it rides with");
        }
    }

    @Test
    void theTwoCullModesAreDistinctPipelineValues() {
        assertTrue(VK10.VK_CULL_MODE_BACK_BIT != VK10.VK_CULL_MODE_NONE,
                "back-face culling and double-sided are different rasterizer states");
        assertEquals(VK10.VK_CULL_MODE_BACK_BIT,
                Lane1TerrainFrontend.cullModeFor(program(TerrainPassKind.MAIN_TRANSLUCENT, true)),
                "the translucent record culls too - the liquid top surface case (item 28)");
    }
}
