package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.shader.transform.FacetTerrainFetch;
import org.soutalab.facet.vulkan.terrain.lane1.Lane1Shaders;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The atlas cell basis invariant, pinned loudly - in the per-axis form ruled
 * canonical at the BH14 landing (lanechat #21759), replacing BH14-2's original
 * width-basis pin. Each packed cell component is produced and consumed on its
 * OWN axis' basis end to end: the driver seeds {@link AtlasSpriteIndex} with
 * the real atlas width and height, {@code cellFor} scales U by the width and
 * V by the height, the built-in shaders divide by the per-axis
 * {@code fog.atlasCells} (fed from the texture's width and height), and the
 * pack fetch header builds its {@code cells} divisor per axis from
 * {@code atlasSize} - whose feeder reads the atlas allocation's real level-0
 * width and height. The trap this pins against is the one-sided basis move:
 * changing any single seat (producer, feeder, or either consumer) to a
 * different basis breaks V or U on every non-square atlas - the normal case,
 * since the stitcher rounds each dimension to a power of two independently -
 * while looking like a fix. Any basis change must move every seat together,
 * and this test is where it fails first.
 * <p>
 * Structural pins per AGENTS.md: three seats are game/device-bound and stay
 * source-form, labelled as such below - the driver's atlas-size seeding (needs
 * the live texture map), the frontend's per-pass cell assignment and fog
 * reciprocal writes (need a Vulkan device pass), and the pack feeder's
 * atlas-height read (needs the live capture store). Every other seat executes:
 * the producer arithmetic, the generated built-in shaders, and the generated
 * pack fetch header are driven directly and judged by their outputs; the fog
 * tuple packing resolves from the frontend's bytecode, because loading that
 * class initialises its LWJGL Vulkan seats, which are not on this module's
 * test classpath.
 */
class AtlasPerAxisBasisPinTest {

    private static final String DRIVER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java";
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String FRAME_STATE_FEEDER =
            "forge122/src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java";

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static TextureAtlasSprite sprite(float minU, float minV) {
        return new TextureAtlasSprite("minecraft:blocks/basis") {
            @Override
            public float getMinU() {
                return minU;
            }

            @Override
            public float getMinV() {
                return minV;
            }
        };
    }

    /** Structural pin (game-bound seat): the seeding call inside the live atlas build. */
    @Test
    void theDriverSeedsTheRealWidthAndHeight() throws Exception {
        String driver = source(DRIVER);
        assertTrue(driver.contains("spriteIndex.setAtlasSize(width, height);"),
                "the producer no longer seeds the real width and height: if this is "
                        + "a deliberate basis move, every consumer must move with it");
        assertFalse(driver.contains("setAtlasSize(atlasPx, atlasPx)"),
                "the producer is back to seeding one value in both size slots "
                        + "(the BH14-2 width basis, ruled superseded)");
    }

    /**
     * Structural pin (device-bound seat): the per-pass assignment of the cell
     * counts and the fog reciprocal writes inside the Vulkan record pass. The
     * tuple packing those values ride in executes below.
     */
    @Test
    void theFrontendDerivesCellsAndReciprocalsPerAxis() throws Exception {
        String frontend = source(FRONTEND);
        assertTrue(frontend.contains("this.atlasCellsU = atlasWidth / 16.0f;"),
                "atlasCellsU is no longer derived from the atlas width");
        assertTrue(frontend.contains("this.atlasCellsV = atlasHeight / 16.0f;"),
                "atlasCellsV is no longer derived from the atlas height");
        // The consumer's spelling moved to a factored reciprocal with the
        // explicit-gradient fetch (NEON-SEAT-BUNDLE S6): 1.0 / vec2 is
        // component-wise in GLSL, so each component is still divided by its
        // OWN axis of fog.atlasCells - the invariant this pin exists for.
        assertTrue(frontend.contains("1.0f / Math.max(atlasCellsU, 1.0f)")
                        && frontend.contains("1.0f / Math.max(atlasCellsV, 1.0f)"),
                "the frontend no longer derives per-axis reciprocals for atlasCellsU and atlasCellsV");
    }

    /** The generated built-in shaders, executed: each component reads its own axis. */
    @Test
    void theBuiltInConsumerDividesEachComponentByItsOwnAxis() {
        assertTrue(Lane1Shaders.AXIS_VERTEX.contains(
                        "fragCellUv = vec2(cellU, cellV) * fog.invAtlasCells;"),
                "the built-in vertex stage no longer reads the per-axis fog.invAtlasCells");
        assertTrue(Lane1Shaders.TERRAIN_FRAGMENT.contains(
                        "fragCellUv + fract(fragLocalUv) * fog.invAtlasCells"),
                "the built-in fragment no longer composes the UV with per-axis fog.invAtlasCells");
        for (String shader : new String[] {Lane1Shaders.AXIS_VERTEX,
                Lane1Shaders.GENERAL_VERTEX, Lane1Shaders.TERRAIN_FRAGMENT}) {
            assertFalse(shader.contains("atlasCellsAcross"),
                    "a built-in shader references a single across-cells value again "
                            + "(the BH14-2 width basis, ruled superseded)");
        }
    }

    /**
     * The fog tuple packing, resolved from bytecode: U and V cells occupy
     * distinct slots. The frontend class itself is never loaded - its static
     * initialiser reaches LWJGL Vulkan types ({@code VkWriteDescriptorSet}
     * and kin) that this module's test classpath does not carry - so the
     * class file is parsed as a resource and the packing method's stores are
     * read directly: each {@code out[index] = Float.floatToRawIntBits(param)}
     * store maps the tuple index to the parameter slot it reads. Parameter
     * slots of {@code fillFogTupleBits} run out=0, r=1, g=2, b=3, a=4,
     * fogShape=5, fogStart=6, fogEnd=7, fogDensity=8, fogMode=9, cellsU=10,
     * cellsV=11, so cellsU must land in tuple slot 9 and cellsV in slot 10 -
     * distinct slots, neither a copy of the other. The exact descriptors pin
     * the parameter order that gives those slots their meaning.
     */
    @Test
    void theFogTupleCarriesEachAxisInItsOwnSlot() throws Exception {
        ClassModel frontend;
        try (InputStream in = AtlasPerAxisBasisPinTest.class.getClassLoader()
                .getResourceAsStream("org/soutalab/facet/vulkan/terrain/lane1/"
                        + "Lane1TerrainFrontend.class")) {
            assertNotNull(in, "compiled frontend class on the test classpath");
            frontend = ClassFile.of().parse(in.readAllBytes());
        }
        MethodModel fill = null;
        boolean tupleEntry = false;
        for (MethodModel method : frontend.methods()) {
            String name = method.methodName().stringValue();
            String descriptor = method.methodType().stringValue();
            if (name.equals("fogTupleBits") && descriptor.equals("(FFFFIFFFIFF)[I")) {
                tupleEntry = true;
            }
            if (name.equals("fillFogTupleBits")
                    && descriptor.equals("([IFFFFIFFFIFF)[I")) {
                fill = method;
            }
        }
        assertTrue(tupleEntry,
                "fogTupleBits(r, g, b, a, fogShape, fogStart, fogEnd, fogDensity, "
                        + "fogMode, cellsU, cellsV) keeps its parameter order");
        assertNotNull(fill, "fillFogTupleBits keeps its parameter order");

        List<Instruction> instructions = new ArrayList<>();
        fill.code().orElseThrow().forEach(element -> {
            if (element instanceof Instruction instruction) {
                instructions.add(instruction);
            }
        });
        Map<Integer, Integer> slotByTupleIndex = new HashMap<>();
        for (int i = 0; i + 3 < instructions.size(); i++) {
            if (instructions.get(i) instanceof ConstantInstruction constant
                    && constant.constantValue() instanceof Integer index
                    && instructions.get(i + 1) instanceof LoadInstruction load
                    && instructions.get(i + 2) instanceof InvokeInstruction invoke
                    && invoke.name().stringValue().equals("floatToRawIntBits")
                    && invoke.owner().asInternalName().equals("java/lang/Float")
                    && instructions.get(i + 3) instanceof ArrayStoreInstruction) {
                slotByTupleIndex.put(index, load.slot());
            }
        }
        assertEquals(Map.of(0, 1, 1, 2, 2, 3, 3, 4, 5, 6, 6, 7, 7, 8, 9, 10, 10, 11),
                slotByTupleIndex,
                "every float parameter rides its own fog slot, cellsU (slot 10) "
                        + "in tuple slot 9 and cellsV (slot 11) in tuple slot 10, "
                        + "not a copy of U");
    }

    /** The generated pack fetch header, executed in both its full and pruned forms. */
    @Test
    void thePackConsumerDividesEachComponentByItsOwnAxis() {
        String axisHeader = FacetTerrainFetch.headerGlsl(false, false);
        assertPerAxisCellsDivisor(axisHeader, "full axis header");
        String pruned = FacetTerrainFetch.headerGlsl(false, false,
                new FacetTerrainFetch.FetchUsage(false, true, false, false, false));
        assertPerAxisCellsDivisor(pruned, "pruned axis header");
    }

    private static void assertPerAxisCellsDivisor(String header, String form) {
        assertTrue(header.contains("float(max(atlasSize.x / 16, 1))"),
                form + ": the U divisor is no longer the atlas width in cells");
        assertTrue(header.contains("float(max(atlasSize.y / 16, 1))"),
                form + ": the V divisor is no longer the atlas height in cells: "
                        + "V must divide on its own axis' basis");
        assertFalse(header.contains("float cellsAcross"),
                form + ": back to a single scalar cellsAcross divisor "
                        + "(the BH14-2 width basis, ruled superseded)");
    }

    /** Structural pin (game-bound seat): the feeder's read of the live capture store. */
    @Test
    void thePackAtlasSizeFeederReadsTheRealAtlasHeight() throws Exception {
        String feeder = source(FRAME_STATE_FEEDER);
        assertTrue(feeder.contains("state.atlasHeight = VulkanTextureRegistry.captureStore()"),
                "the pack atlasSize feeder no longer reads the atlas allocation "
                        + "for the height");
        assertTrue(feeder.contains("GL11.GL_TEXTURE_HEIGHT"),
                "the pack atlasSize height no longer comes from the allocation's "
                        + "recorded level-0 GL_TEXTURE_HEIGHT - atlasSize.y must be "
                        + "the real atlas height for the per-axis consumer to hold");
    }

    /**
     * The arithmetic half, on NON-square atlases (the discriminating shape: on a
     * square atlas both bases agree and nothing is pinned). Seeded the way the
     * driver seeds it - real width and height - the packed cell divided by each
     * axis' own cells returns the sprite's own UV origin exactly. Values stay
     * inside the packed form's cell grid so this pins the basis alone, not the
     * BH14-1 escape (which has its own pins).
     */
    @Test
    void thePerAxisBasisCancelsOutAtTheConsumer() {
        assertCancellation(4096, 2048, 0.25f, 0.5f);
        assertCancellation(8192, 1024, 0.125f, 0.25f);
    }

    private static void assertCancellation(int widthPx, int heightPx, float minU, float minV) {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(widthPx, heightPx);
        int packed = index.cellFor(sprite(minU, minV));
        assertEquals(minU, PackedAxisQuad.cellU(packed) / (widthPx / 16.0f), 0.0f,
                "U does not round-trip at " + widthPx + "x" + heightPx);
        assertEquals(minV, PackedAxisQuad.cellV(packed) / (heightPx / 16.0f), 0.0f,
                "V does not round-trip at " + widthPx + "x" + heightPx
                        + ": the producer/consumer per-axis basis no longer cancels");
    }

    /**
     * Each packed component answers to its own axis alone: reseeding the width
     * moves cellU and leaves cellV standing, and reseeding the height does the
     * converse - the producer half of the one-sided-basis trap.
     */
    @Test
    void eachPackedComponentAnswersToItsOwnAxisAlone() {
        TextureAtlasSprite sprite = sprite(0.25f, 0.5f);
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(4096, 2048);
        int packed = index.cellFor(sprite);
        index.setAtlasSize(8192, 2048);
        int wider = index.cellFor(sprite);
        assertEquals(2 * PackedAxisQuad.cellU(packed), PackedAxisQuad.cellU(wider),
                "doubling the width doubles cellU");
        assertEquals(PackedAxisQuad.cellV(packed), PackedAxisQuad.cellV(wider),
                "doubling the width leaves cellV standing");
        index.setAtlasSize(8192, 4096);
        int taller = index.cellFor(sprite);
        assertEquals(PackedAxisQuad.cellU(wider), PackedAxisQuad.cellU(taller),
                "doubling the height leaves cellU standing");
        assertEquals(2 * PackedAxisQuad.cellV(wider), PackedAxisQuad.cellV(taller),
                "doubling the height doubles cellV");
    }
}
