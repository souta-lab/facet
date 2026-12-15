package org.soutalab.facet.vulkan.terrain.lane1;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.soutalab.facet.shader.transform.FacetTerrainFetch;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.soutalab.facet.vulkan.terrain.lane1.FrustumExtractor.DepthConvention.OPENGL_NEG_ONE_TO_ONE;
import static org.soutalab.facet.vulkan.terrain.lane1.FrustumExtractor.DepthConvention.VULKAN_ZERO_TO_ONE;

class TerrainCullStageContractTest {

    @Test
    void computeCullEmitsPackedDrawsForOpaqueLayers() {
        String shader = Lane1Shaders.CULL_COMPUTE;
        assertTrue(shader.contains("layout(local_size_x = 64) in;"));
        assertTrue(shader.contains("vec4 planes[6];"));
        assertTrue(shader.contains("ivec3 cameraSection; // byte 96"));
        assertTrue(shader.contains("uint sectionCount;   // byte 108"));
        assertTrue(shader.contains("vec3 cameraFrac;     // byte 112"));
        assertTrue(shader.contains("uint regionStride;   // byte 124"));
        assertTrue(shader.contains("uint counts[13];"));
        // comp-c1-rings + C4: CUTOUT distance rings (axis 2/8/9/11, general 3/10/12)
        // extend the main cull's region layout past the SOLID ring block, with
        // distant (>= 96 blocks) regions 11/12 rendered via the SOLID programs.
        assertTrue(shader.contains("uint cutoutAxisRegion = dist2 < CUTOUT_RING_AXIS_MID_DIST2 ? 2u"));
        assertTrue(shader.contains("region == 8u ? 15u * pc.regionStride"));
        assertTrue(shader.contains("region == 10u ? 21u * pc.regionStride"));
        assertTrue(shader.contains("region == 11u ? 22u * pc.regionStride"));
        assertTrue(shader.contains("region == 12u ? 25u * pc.regionStride"));
        assertTrue(Lane1Shaders.SHADOW_CULL_COMPUTE.contains("uint counts[8];"));
        assertTrue(shader.contains("binding = 3) uniform sampler2D hiZ;"));
        assertFalse(shader.contains("texture(hiZ"));
        assertTrue(shader.contains("binding = 4) readonly buffer Ranges"));
        assertTrue(shader.contains("if (quadCount == 0u) return;"));
        assertTrue(shader.contains("uint index = atomicAdd(counts[region], 1u);"));
        assertTrue(shader.contains("if (!frustumVisible(mn, mx)) return;"));
        assertTrue(shader.contains("atomicAdd(counts[6], 1u);"));
        assertTrue(shader.contains("layer < 2u"));
        assertTrue(Lane1Shaders.SHADOW_CULL_COMPUTE.contains("layer < 2u"));
        assertTrue(shader.contains("slot * 12u + layer * 4u"));
        // A-9 (q-facet-v040-0153) + q-facet-v040-0193: neither axis layer goes
        // out as one whole-range command any more; both emit per-face runs
        // through emitAxisRuns under the camera-side keep mask, fed by the
        // FaceCounts buffer (faceBase = layer * 6 selects the layer's counts).
        assertTrue(shader.contains("binding = 7) readonly buffer FaceCounts"));
        assertTrue(shader.contains("uint quads = faceCounts[slot * 12u + faceBase + face];"));
        assertTrue(shader.contains(
                "emitAxisRuns(axisRegion, slot, axisBase, faceKeepMask(mn), layer * 6u,"));
        assertFalse(shader.contains("emitCommand(layer * 2u, axisCount, axisBase, slot);"));
        assertTrue(shader.contains("emitCommand(genRegion, ranges[range + 3u],"));
        assertTrue(shader.contains("(uint(d.generalOffset) / 84u) + ranges[range + 2u], slot);"));
    }

    @Test
    void mainAndShadowCullWriteTheVulkanIndexedIndirectLayout() {
        assertEquals(20, VkDrawIndexedIndirectCommand.SIZEOF);
        assertEquals(0, VkDrawIndexedIndirectCommand.INDEXCOUNT);
        assertEquals(4, VkDrawIndexedIndirectCommand.INSTANCECOUNT);
        assertEquals(8, VkDrawIndexedIndirectCommand.FIRSTINDEX);
        assertEquals(12, VkDrawIndexedIndirectCommand.VERTEXOFFSET);
        assertEquals(16, VkDrawIndexedIndirectCommand.FIRSTINSTANCE);
        // Both culls' axis regions carry up to three runs per section (SOLID
        // since A-9, q-facet-v040-0153; CUTOUT since q-facet-v040-0193), so the
        // region bases are the shared 0, 3, 4, 7 stride layout instead of the
        // plain region slot.
        for (String cullShader : List.of(Lane1Shaders.CULL_COMPUTE, Lane1Shaders.SHADOW_CULL_COMPUTE)) {
            assertTrue(cullShader.contains("region == 1u ? 3u * pc.regionStride"));
            assertTrue(cullShader.contains("region == 2u ? 4u * pc.regionStride"));
            assertTrue(cullShader.contains("7u * pc.regionStride"));
            assertTrue(cullShader.contains("(regionBase + index) * 5u"));
        }
        for (String shader : List.of(Lane1Shaders.CULL_COMPUTE, Lane1Shaders.SHADOW_CULL_COMPUTE)) {
            assertTrue(shader.contains("commands[base + 0u] = quadCount * 6u;"));
            assertTrue(shader.contains("commands[base + 1u] = 1u;"));
            assertTrue(shader.contains("commands[base + 2u] = 0u;"));
            assertTrue(shader.contains("commands[base + 3u] = firstQuad * 4u;"));
            assertTrue(shader.contains("commands[base + 4u] = slot;"));
        }
    }

    @Test
    void indexedDrawPreservesBothStreamsTriangleOrderAtNonzeroSlabOffset() {
        int firstQuad = 100_003;
        for (boolean general : new boolean[]{false, true}) {
            String builtIn = general ? Lane1Shaders.GENERAL_VERTEX : Lane1Shaders.AXIS_VERTEX;
            String pack = FacetTerrainFetch.headerGlsl(general);
            String cornerDecode = general ? "int corner = gl_VertexIndex & 3;"
                    : "uint cornerIndex = uint(gl_VertexIndex) & 3u;";
            for (String vertex : List.of(builtIn, pack)) {
                assertTrue(vertex.contains("uint(gl_VertexIndex) / 4u") || vertex.contains("uint(gl_VertexIndex) >> 2u"));
                assertFalse(vertex.contains("uint(gl_VertexIndex) / 6u"));
                assertTrue(vertex.contains(cornerDecode));
            }
            IntBuffer indices = IntBuffer.allocate(12);
            Lane1QuadIndices.fill(indices, 2, general);
            indices.flip();
            int[] expectedCorners = general ? new int[]{0, 1, 2, 0, 2, 3}
                    : new int[]{0, 1, 2, 2, 1, 3};
            for (int quad = firstQuad; quad < firstQuad + 2; quad++) {
                for (int corner : expectedCorners) {
                    int vertexIndex = indices.get() + firstQuad * 4;
                    assertEquals(quad, vertexIndex / 4);
                    assertEquals(corner, vertexIndex & 3);
                }
            }
        }
    }

    private static final CameraPose ZERO = pose(0, 0, 0);
    private static final float FOV = radians(70);
    private static final float ASPECT = 16.0f / 9.0f;

    private record Fixture(String name, CameraPose feet, float roll, float distance, boolean front) {
        Matrix4f modelView() {
            // EntityRenderer.orientCamera and Forge CameraSetup matrix order, using the
            // same feet-relative fixture as the retired frustum_camera_offset_check.py.
            Matrix4f view = new Matrix4f();
            if (front) {
                view.rotateY(radians(180)).rotateX(radians(-180));
            }
            view.translate(0, 0, distance == 0.0f ? 0.05f : -distance);
            if (front) {
                view.rotateX(radians(180));
            }
            return view.rotateZ(radians(roll))
                    .rotateX(radians(feet.pitchDegrees()))
                    .rotateY(radians(feet.yawDegrees() + 180))
                    .translate(0, -1.62f, 0);
        }
    }

    @Test
    void clipReferenceCpuAndGpuAgreeForCameraPoses() {
        List<Fixture> fixtures = List.of(
                new Fixture("level", new CameraPose(0.5, 12.125, 0.5, 0, 0), 0, 0, false),
                new Fixture("pitch yaw roll", new CameraPose(127.125, 63.75, -255.5, -43, 74), 7, 0, false),
                new Fixture("third person back", new CameraPose(0.5, 15.125, 0.5, 37, 23), 0, 4, false),
                new Fixture("third person front", new CameraPose(-128.25, 64.5, 127.875, -117, -21), 0, 4, true),
                new Fixture("world border", new CameraPose(29_999_900.125, 253.75, -29_999_900.375,
                        141, 31), -3, 4, false));
        for (Fixture fixture : fixtures) {
            FrustumExtractor.View view = extract(fixture.feet(), projection(0.05f), fixture.modelView());
            CameraSection camera = CameraSection.of(view.origin());
            // Compute the oracle transform independently of the extractor to catch transform drift.
            float[] clip = flat(projection(0.05f).mul(fixture.modelView()));
            assertArrayEquals(clip, view.viewProj(), 1.0e-6f);
            assertEquals(fixture.feet(), view.origin());
            int visible = 0;
            int rejected = 0;
            for (int x = camera.x() - 10; x <= camera.x() + 10; x++) {
                for (int y = camera.y() - 4; y <= camera.y() + 4; y++) {
                    for (int z = camera.z() - 10; z <= camera.z() + 10; z++) {
                        SectionDesc section = section(x, y, z);
                        boolean reference = clipVisible(clip, fixture.feet(),
                                x * 16.0, y * 16.0, z * 16.0,
                                x * 16.0 + 16, y * 16.0 + 16, z * 16.0 + 16);
                        assertEquals(reference, TerrainCullStage.sectionVisible(view.planes(), view.origin(), section),
                                () -> fixture.name() + " CPU " + section);
                        assertEquals(reference, gpuVisible(view.planes(), camera, section),
                                () -> fixture.name() + " GPU equation " + section);
                        if (reference) {
                            visible++;
                        } else {
                            rejected++;
                        }
                    }
                }
            }
            assertTrue(visible > 100 && rejected > 100, fixture.name() + " counts " + visible + "/" + rejected);
        }
    }

    @Test
    void productionFormZeroedModelViewAgreesWithTheClipReference() {
        // T-4: the production pairing, as the backend performs it - the
        // model-view translation is zeroed (mvZero) and the view is posed at
        // the derived eye (feet + the matrix's own offset). Extracted that
        // way, the cull classifies every section exactly like the clip
        // reference over the raw stack, for all five fixtures including the
        // world border. The pre-existing agreement test above poses the view
        // at the feet with the raw matrix; this one pins the form production
        // actually ships, whose failure mode (pose and matrix in different
        // frames) is the CS-1/CS-2 defect shape.
        List<Fixture> fixtures = List.of(
                new Fixture("level", new CameraPose(0.5, 12.125, 0.5, 0, 0), 0, 0, false),
                new Fixture("pitch yaw roll", new CameraPose(127.125, 63.75, -255.5, -43, 74), 7, 0, false),
                new Fixture("third person back", new CameraPose(0.5, 15.125, 0.5, 37, 23), 0, 4, false),
                new Fixture("third person front", new CameraPose(-128.25, 64.5, 127.875, -117, -21), 0, 4, true),
                new Fixture("world border", new CameraPose(29_999_900.125, 253.75, -29_999_900.375,
                        141, 31), -3, 4, false));
        for (Fixture fixture : fixtures) {
            Matrix4f raw = fixture.modelView();
            Vector3f offset = new Matrix4f(raw).invert().transformPosition(new Vector3f());
            CameraPose eye = pose(fixture.feet().x() + offset.x,
                    fixture.feet().y() + offset.y, fixture.feet().z() + offset.z);
            Matrix4f mvZero = new Matrix4f(raw).m30(0.0f).m31(0.0f).m32(0.0f);
            FrustumExtractor.View view = extract(eye, projection(0.05f), mvZero);
            CameraSection camera = CameraSection.of(view.origin());
            float[] clip = flat(projection(0.05f).mul(raw));
            int visible = 0;
            int rejected = 0;
            for (int x = camera.x() - 10; x <= camera.x() + 10; x++) {
                for (int y = camera.y() - 4; y <= camera.y() + 4; y++) {
                    for (int z = camera.z() - 10; z <= camera.z() + 10; z++) {
                        SectionDesc section = section(x, y, z);
                        boolean reference = clipVisible(clip, fixture.feet(),
                                x * 16.0, y * 16.0, z * 16.0,
                                x * 16.0 + 16, y * 16.0 + 16, z * 16.0 + 16);
                        assertEquals(reference, TerrainCullStage.sectionVisible(view.planes(), view.origin(), section),
                                () -> fixture.name() + " CPU " + section);
                        assertEquals(reference, gpuVisible(view.planes(), camera, section),
                                () -> fixture.name() + " GPU equation " + section);
                        if (reference) {
                            visible++;
                        } else {
                            rejected++;
                        }
                    }
                }
            }
            assertTrue(visible > 100 && rejected > 100, fixture.name() + " counts " + visible + "/" + rejected);
        }
    }

    @Test
    void translucentSortOrdersByDistanceFromANonOriginEye() {
        // T-4 (the CS-2 sixth seat's pin): the translucent sort origin is
        // the pose the draw is handed - here an eye derived as feet + the
        // model view's own offset at a non-origin world position - and the
        // sections emit far-to-near measured from that origin, not from the
        // world origin or the feet.
        Fixture fixture = new Fixture("sort", new CameraPose(100.5, 64.0, -200.5, 30, -20), 0, 0, false);
        Vector3f offset = new Matrix4f(fixture.modelView()).invert().transformPosition(new Vector3f());
        CameraPose eye = pose(fixture.feet().x() + offset.x,
                fixture.feet().y() + offset.y, fixture.feet().z() + offset.z);

        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        // Upload order is (6,4,-13), (8,4,-13), (10,4,-13); the slot each section
        // lands in is the store's own business (flat order before PR-4, region-block
        // order since logical regions became the default in final-form Step 1), so
        // the expectation reads the slots back instead of assuming the numbering.
        for (int sx : new int[]{6, 8, 10}) {
            store.upload(sx, 4, -13, new SectionGeometry(
                    List.of(), List.of(),
                    List.of(PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0,
                            15, 15, 255, 0, 0, 0, 0)),
                    List.of(), List.of(), List.of(), new short[0]), 1L);
        }
        TerrainWorld world = new TerrainWorld(store);
        RecordingDraws drawn = new RecordingDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        stage.prepareMainView(eye, allInsideFrustum(), 1L);
        stage.recordTerrainPass(new FakeCommandStream(), TerrainPassKind.MAIN_TRANSLUCENT,
                sortProgram(), new ActiveRenderTargets(List.of(), null, 64, 64));
        assertEquals(List.of(slotOf(store, 10, 4, -13), slotOf(store, 8, 4, -13),
                        slotOf(store, 6, 4, -13)), drawn.slots(),
                "farthest section from the eye first, nearest last");
    }

    /** The persistent slot a section occupies, read back from the store's slot table. */
    private static int slotOf(TerrainSectionStore store, int sx, int sy, int sz) {
        TerrainSectionStore.SlotView view = store.slotView();
        for (int slot = 0; slot < view.descs.length; slot++) {
            org.soutalab.facet.core.geometry.SectionDesc desc = view.descs[slot];
            if (desc != null && desc.sectionX() == sx && desc.sectionY() == sy
                    && desc.sectionZ() == sz) {
                return slot;
            }
        }
        throw new AssertionError("no slot for section (" + sx + ", " + sy + ", " + sz + ")");
    }

    /** A frustum that contains everything: every plane is (0,0,0,1). */
    private static FrustumPlanes allInsideFrustum() {
        float[] coefficients = new float[FrustumPlanes.FLOAT_COUNT];
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            coefficients[plane * 4 + 3] = 1f;
        }
        return FrustumPlanes.of(coefficients);
    }

    private static TerrainStageProgram sortProgram() {
        return new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203}),
                AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty());
    }

    private static final class FakeCommandStream implements VulkanCommandStream {
        @Override
        public long nativeCommandBuffer() {
            return 42L;
        }

        @Override
        public void beginRendering(ActiveRenderTargets targets) {
        }

        @Override
        public void endRendering() {
        }

        @Override
        public void bindTerrainProgram(TerrainStageProgram program) {
        }

        @Override
        public int frameSlot() {
            return 0;
        }

        @Override
        public long frameId() {
            return 0L;
        }
    }

    private static final class RecordingDraws implements TerrainDrawStage.DrawSink {
        int[] copy = new int[0];
        int count;

        @Override
        public void draw(VulkanCommandStream stream, TerrainPassKind kind, int[] packed,
                         int offset, int commandCount) {
            this.copy = Arrays.copyOfRange(packed, offset * 4, (offset + commandCount) * 4);
            this.count = commandCount;
        }

        /** The section slots of the emitted commands, in emission order. */
        List<Integer> slots() {
            List<Integer> slots = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                slots.add(copy[i * 4 + 2]);
            }
            return slots;
        }
    }

    @Test
    void shadowDistanceGateMeasuresSectionCentresWithAnInclusiveBoundary() {
        // Issue #442: the gate reads the section centre's distance from the
        // view origin; a centre exactly at the gate distance is kept.
        CameraPose origin = pose(0, 0, 0);
        assertTrue(TerrainCullStage.sectionWithinDistance(origin, section(0, 0, 0), 14.0));
        assertFalse(TerrainCullStage.sectionWithinDistance(origin, section(0, 0, 0), 13.0));
        assertFalse(TerrainCullStage.sectionWithinDistance(origin, section(10, 0, 0), 100.0));

        CameraPose onAxis = pose(0, 8, 8);
        assertTrue(TerrainCullStage.sectionWithinDistance(onAxis, section(1, 0, 0), 24.0));
        assertFalse(TerrainCullStage.sectionWithinDistance(onAxis, section(1, 0, 0), 23.9));
    }

    @Test
    void usingTheOpticalOriginTwiceLosesAndAddsHundredsOfBoxes() {
        CameraPose feet = new CameraPose(40.125, 70.25, -60.375, 180, 0);
        Matrix4f modelView = new Fixture("level", feet, 0, 0, false).modelView();
        Vector3f offset = new Matrix4f(modelView).invert().transformPosition(new Vector3f());
        CameraPose optical = pose(feet.x() + offset.x, feet.y() + offset.y, feet.z() + offset.z);
        FrustumExtractor.View wrong = extract(optical, projection(0.05f), modelView);
        float[] clip = flat(projection(0.05f).mul(modelView));
        int falseNegatives = 0;
        int falsePositives = 0;
        // Sample strips lying between the correct and double-shifted top and bottom
        // boundaries. Their separation is the 1.62-block eye-height offset.
        for (int depth = 8; depth < 40; depth++) {
            double halfHeight = depth * Math.tan(FOV / 2);
            for (int column = -8; column <= 8; column++) {
                double x = feet.x() + column * 0.25;
                double z = feet.z() + 0.05 - depth;
                double bottom = feet.y() + 1.62 - halfHeight + 0.81;
                double top = feet.y() + 1.62 + halfHeight + 0.81;
                if (clipBox(clip, feet, x, bottom, z) && !planeBox(wrong, x, bottom, z)) {
                    falseNegatives++;
                }
                if (!clipBox(clip, feet, x, top, z) && planeBox(wrong, x, top, z)) {
                    falsePositives++;
                }
            }
        }
        assertTrue(falseNegatives > 100 && falsePositives > 100,
                "double offset generated " + falseNegatives + " false negatives and "
                        + falsePositives + " false positives");
    }

    @Test
    void invalidMatricesFailOpenAndTheNextValidFrameRecovers() {
        CameraPose origin = pose(29_999_900.125, 70.25, -29_999_900.375);
        TerrainWorld world = new TerrainWorld(null);
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), (cmd, kind, packed, offset, count) -> {});
        List<SectionDesc> sections = List.of(section(0, 0, 0), section(1_874_993, 4, -1_874_993),
                section(-1_874_993, 4, 1_874_993));
        float[] identity = flat(new Matrix4f());
        List<float[]> invalid = List.of(new float[16], flat(new Matrix4f().scale(1, 0, 1)),
                flat(new Matrix4f().m00(Float.NaN)), flat(new Matrix4f().m31(Float.POSITIVE_INFINITY)),
                flat(new Matrix4f().m32(Float.NEGATIVE_INFINITY)));
        long frameId = 1L;
        for (float[] matrix : invalid) {
            for (FrustumExtractor.View view : List.of(
                    FrustumExtractor.extract(origin, matrix, identity, VULKAN_ZERO_TO_ONE),
                    FrustumExtractor.extract(origin, identity, matrix, VULKAN_ZERO_TO_ONE))) {
                stage.prepareMainView(view.origin(), view.planes(), frameId++);
                assertSame(FrustumPlanes.permissive(), world.mainFrustum());
                for (SectionDesc section : sections) {
                    assertTrue(TerrainCullStage.sectionVisible(world.mainFrustum(), world.mainPose(), section));
                    assertTrue(gpuVisible(world.mainFrustum(), CameraSection.of(origin), section));
                }
            }
        }

        FrustumExtractor.View valid = FrustumExtractor.extract(origin, identity, identity, VULKAN_ZERO_TO_ONE);
        stage.prepareMainView(valid.origin(), valid.planes(), frameId);
        assertNotSame(FrustumPlanes.permissive(), world.mainFrustum());
        assertFalse(TerrainCullStage.sectionVisible(world.mainFrustum(), world.mainPose(), sections.get(0)));
        assertTrue(TerrainCullStage.sectionVisible(world.mainFrustum(), world.mainPose(),
                section(1_874_993, 4, -1_874_994)));
    }

    @Test
    void inputsAndLaterFramesCannotMutateAPublishedSnapshot() {
        float[] projection = flat(projection(0.05f));
        float[] modelView = flat(new Matrix4f().translate(0, -1.62f, 0.05f));
        FrustumExtractor.View first = FrustumExtractor.extract(ZERO, projection, modelView, VULKAN_ZERO_TO_ONE);
        TerrainWorld world = new TerrainWorld(null);
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), (cmd, kind, packed, offset, count) -> {});
        stage.prepareMainView(first.origin(), first.planes(), 1L);
        FrustumPlanes snapshot = world.mainFrustum();
        float[] beforePlanes = snapshot.coefficients();
        float[] beforeTransform = first.viewProj();

        Arrays.fill(projection, 0);
        Arrays.fill(modelView, 0);
        Arrays.fill(first.viewProj(), 0);
        Arrays.fill(snapshot.coefficients(), 0);
        FrustumExtractor.View next = extract(pose(10, 20, 30), new Matrix4f(), new Matrix4f());
        stage.prepareMainView(next.origin(), next.planes(), 2L);

        assertSame(next.planes(), world.mainFrustum());
        assertArrayEquals(beforePlanes, snapshot.coefficients());
        assertArrayEquals(beforeTransform, first.viewProj());
        assertEquals(ZERO, first.origin());
    }

    @Test
    void integerSectionDeltaPreservesSubBlockDecisionsAtBothWorldBorders() {
        for (int sign : new int[]{-1, 1}) {
            int shift = sign * 29_999_904; // section-aligned
            double localX = -4.0 * sign + 0.25;
            CameraPose near = pose(localX, 0, 0);
            CameraPose far = pose(shift + localX, 0, 0);
            float[] coeffs = new float[FrustumPlanes.FLOAT_COUNT];
            coeffs[0] = 1.0f;
            coeffs[3] = (float) (localX - 0.125);
            FrustumPlanes planes = FrustumPlanes.of(coeffs);
            for (int sectionX : new int[]{-1, 0}) {
                SectionDesc local = section(sectionX, 0, 0);
                SectionDesc translated = section(sectionX + shift / 16, 0, 0);
                boolean visible = sectionX == 0;
                assertEquals(visible, TerrainCullStage.sectionVisible(planes, near, local));
                assertEquals(visible, TerrainCullStage.sectionVisible(planes, far, translated));
                assertEquals(visible, gpuVisible(planes, CameraSection.of(near), local));
                assertEquals(visible, gpuVisible(planes, CameraSection.of(far), translated));
            }
            float oldMax = (float) (shift / 16 - 1) * 16.0f - (float) far.x() + 16.0f;
            assertTrue(oldMax + coeffs[3] >= 0, "world-float subtraction must lose the rejecting margin");
        }
    }

    @Test
    void vulkanNearPlaneUsesRowTwoAndRejectsBoxesBeforeNear() {
        Matrix4f projection = projection(1.0f);
        CameraPose origin = pose(0, 0, 0.75);
        FrustumExtractor.View vk = extract(origin, projection, new Matrix4f());
        FrustumExtractor.View wrongRule = FrustumExtractor.extract(origin, flat(projection),
                flat(new Matrix4f()), OPENGL_NEG_ONE_TO_ONE);
        SectionDesc beforeNear = section(0, 0, 0);
        SectionDesc beyondNear = section(0, 0, -1);
        assertFalse(TerrainCullStage.sectionVisible(vk.planes(), origin, beforeNear));
        assertFalse(gpuVisible(vk.planes(), CameraSection.of(origin), beforeNear));
        assertTrue(TerrainCullStage.sectionVisible(wrongRule.planes(), origin, beforeNear));
        assertTrue(TerrainCullStage.sectionVisible(vk.planes(), origin, beyondNear));
        assertFalse(planeBox(vk, 0, 0, origin.z() - 0.9));
        assertTrue(planeBox(vk, 0, 0, origin.z() - 1.1));

        FrustumExtractor.View gl = FrustumExtractor.extract(origin,
                flat(new Matrix4f().perspective(FOV, ASPECT, 1, 256)), flat(new Matrix4f()), OPENGL_NEG_ONE_TO_ONE);
        assertFalse(TerrainCullStage.sectionVisible(gl.planes(), origin, beforeNear));
        assertTrue(TerrainCullStage.sectionVisible(gl.planes(), origin, beyondNear));
    }

    @Test
    void visibleSectionsKeepTheSectionCrossedIntoFromACulledOne() {
        int sx = -1_874_994;
        CameraPose origin = pose(sx * 16.0, 0, 0);
        FrustumExtractor.View view = extract(origin, projection(1.0f), new Matrix4f());
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1024),
                new HostSlabSpace(1024), new HostSlabSpace(1024));
        SectionGeometry empty = new SectionGeometry(List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]);
        store.upload(sx, 0, 0, empty, 1L);
        store.upload(sx, 0, -1, empty, 1L);
        TerrainCullStage stage = new TerrainCullStage(new TerrainWorld(store));
        List<SectionDesc> visible = stage.visibleSections(view.planes(), view.origin());
        assertEquals(1, visible.size());
        assertEquals(-1, visible.getFirst().sectionZ());

    }

    private static CameraPose pose(double x, double y, double z) {
        return new CameraPose(x, y, z, 0, 0);
    }

    private static float radians(float degrees) {
        return (float) Math.toRadians(degrees);
    }

    private static Matrix4f projection(float near) {
        return new Matrix4f().perspective(FOV, ASPECT, near, 256, true);
    }

    private static float[] flat(Matrix4f matrix) {
        return matrix.get(new float[16]);
    }

    private static FrustumExtractor.View extract(CameraPose origin, Matrix4f projection, Matrix4f view) {
        return FrustumExtractor.extract(origin, flat(projection), flat(view), VULKAN_ZERO_TO_ONE);
    }

    private static SectionDesc section(int x, int y, int z) {
        return new SectionDesc(x, y, z, 0, 0, 0, 0, 0, 0, SectionDesc.NO_AUXILIARY,
                SectionDesc.NO_MID_TEXCOORD);
    }

    // Oracle: transform all corners, then reject only if every corner fails the same
    // homogeneous clip inequality. This is the conservative section cull contract.
    private static boolean clipVisible(float[] m, CameraPose origin, double minX, double minY, double minZ,
                                       double maxX, double maxY, double maxZ) {
        int commonOutcode = 0b111111;
        for (int corner = 0; corner < 8; corner++) {
            double x = ((corner & 1) == 0 ? minX : maxX) - origin.x();
            double y = ((corner & 2) == 0 ? minY : maxY) - origin.y();
            double z = ((corner & 4) == 0 ? minZ : maxZ) - origin.z();
            double cx = m[0] * x + m[4] * y + m[8] * z + m[12];
            double cy = m[1] * x + m[5] * y + m[9] * z + m[13];
            double cz = m[2] * x + m[6] * y + m[10] * z + m[14];
            double cw = m[3] * x + m[7] * y + m[11] * z + m[15];
            int outcode = (cx < -cw ? 1 : 0) | (cx > cw ? 2 : 0)
                    | (cy < -cw ? 4 : 0) | (cy > cw ? 8 : 0)
                    | (cz < 0 ? 16 : 0) | (cz > cw ? 32 : 0);
            commonOutcode &= outcode;
        }
        return commonOutcode == 0;
    }

    private static boolean clipBox(float[] clip, CameraPose origin, double x, double y, double z) {
        double r = 0.05;
        return clipVisible(clip, origin, x - r, y - r, z - r, x + r, y + r, z + r);
    }

    private static boolean planeBox(FrustumExtractor.View view, double x, double y, double z) {
        double r = 0.05;
        CameraPose origin = view.origin();
        FrustumPlanes planes = view.planes();
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            double px = x - origin.x() + Math.copySign(r, planes.coefficient(plane, 0));
            double py = y - origin.y() + Math.copySign(r, planes.coefficient(plane, 1));
            double pz = z - origin.z() + Math.copySign(r, planes.coefficient(plane, 2));
            if (planes.signedDistance(plane, px, py, pz) < 0.0f) {
                return false;
            }
        }
        return true;
    }

    // Lane1Shaders.CULL_COMPUTE: subtract integer sections, then evaluate each
    // plane at its positive vertex using float arithmetic.
    private static boolean gpuVisible(FrustumPlanes planes, CameraSection camera, SectionDesc section) {
        float x = (section.sectionX() - camera.x()) * 16.0f - camera.fracX();
        float y = (section.sectionY() - camera.y()) * 16.0f - camera.fracY();
        float z = (section.sectionZ() - camera.z()) * 16.0f - camera.fracZ();
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            float a = planes.coefficient(plane, 0);
            float b = planes.coefficient(plane, 1);
            float c = planes.coefficient(plane, 2);
            float px = a >= 0 ? x + 16.0f : x;
            float py = b >= 0 ? y + 16.0f : y;
            float pz = c >= 0 ? z + 16.0f : z;
            if (a * px + b * py + c * pz + planes.coefficient(plane, 3) < 0.0f) {
                return false;
            }
        }
        return true;
    }
}
