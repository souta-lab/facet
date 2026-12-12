package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.DirectGlDispatcher;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;

/**
 * glprobe seat C, second trace: why the seat-C wiring (MatrixEntryWiringTest) passed
 * its contract tests yet the reproof legs still read both FFP tracked stacks identity
 * on all 64 dump lines.
 * <p>
 * The real run's camera traffic never reaches the capture entry's dispatch. It lands,
 * by two different routes, on two different Lane 2 stores: GlStateManager calls are
 * dual-written by the mixin to the mirror household (the register's model-view stack,
 * the mirror's own projection stack) and to the backend funnel; raw GL11 calls and
 * gluPerspective are written by the hint's routes and the projection mixin to the
 * funnel only - the mirror-owned {@link Lane2ImmediateState}, the store Lane 2's own
 * draws upload. The FFP upload reads the converter's tracked stacks, which only an
 * excursion's entry sync seeds. That bridge was missing in three places:
 * {@code DirectGlDispatcher.attachRegister} had no production caller at all (the
 * dispatcher's contract names the frame owner as the attacher, and only tests ever
 * called it - which is why the wiring tests could not see its absence), so the entry
 * sync never ran; the exchange carried only the model-view, and read even that from
 * the register's stack, the half of the truth the raw routes never write; and the
 * hint's singular {@code glCallList} reached DisplayListManager without opening an
 * excursion, unlike the batched route.
 * <p>
 * These tests drive the traffic in the real run's shape - the camera is written the
 * way production writes it, never through the stub dispatch - and pin the repaired
 * bridge: the excursion seeds both tracked stacks from the complete store, the
 * unattached negative case reproduces the legs' identity result, an excursion's
 * matrix outcome is written back to every Lane 2 store, and the production
 * attach/wrap seats are pinned in source form where a CPU-only JVM cannot drive them.
 * <p>
 * Issue #451 conversion: the bridge behaviour above is executed against the
 * production dispatcher and stores; the two source pins that remain are
 * structural seats (backend construction needs a live Vulkan context and the
 * raw call-list route lives in the forge122 hint), so their code shape is the
 * contract, per AGENTS.md.
 */
final class RegisterExchangeMatrixContractTest {

    private static final int GL_MODELVIEW = 0x1700;
    private static final int GL_PROJECTION = 0x1701;
    private static final float EPS = 1.0e-5f;

    private static final Matrix4f CAMERA_PROJECTION =
            new Matrix4f().frustum(-0.5f, 0.5f, -0.375f, 0.375f, 0.05f, 2048.0f);
    private static final Matrix4f CAMERA_VIEW =
            new Matrix4f().translate(1.0f, 2.0f, 3.0f).rotateY((float) Math.toRadians(90.0));

    @BeforeEach
    void attachAndReset() {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        Lane2StateMirror.current().reset();
        resetImmediateStacks();
        resetTrackedStacks();
        // The attachment the backend's constructor now performs at renderer start;
        // the wiring tests have always done it by hand.
        DirectGlDispatcher.attachRegister(Lane2StateMirror.current().register());
    }

    @AfterEach
    void detachAndReset() {
        DirectGlDispatcher.attachRegister(null);
        Lane2StateMirror.current().reset();
        resetImmediateStacks();
        resetTrackedStacks();
    }

    private static void resetTrackedStacks() {
        GLSMMatrices.glMatrixMode(GL_PROJECTION);
        GLSMMatrices.glLoadIdentity();
        GLSMMatrices.glMatrixMode(GL_MODELVIEW);
        GLSMMatrices.glLoadIdentity();
    }

    private static void resetImmediateStacks() {
        Lane2ImmediateState immediate = Lane2StateMirror.current().immediate();
        float[] identity = new float[16];
        new Matrix4f().get(identity);
        immediate.copyMatricesFrom(identity, identity);
    }

    /**
     * The camera setup in the shape the real run issues it. The GlStateManager half
     * (matrix modes, loadIdentity, the orientCamera transforms) is dual-written to
     * the mirror and the funnel; the perspective itself - gluPerspective - and any
     * raw GL11 transform reach the funnel's immediate state only, so the mirror's
     * own projection stack keeps the identity its loadIdentity left, exactly as in
     * the legs.
     */
    private static void writeCameraTheProductionWay() {
        Lane2StateMirror mirror = Lane2StateMirror.current();
        Lane2ImmediateState immediate = mirror.immediate();
        float[] projection = new float[16];
        CAMERA_PROJECTION.get(projection);
        float[] view = new float[16];
        CAMERA_VIEW.get(view);

        mirror.setMatrixMode(GL_PROJECTION);
        mirror.loadIdentity();
        immediate.loadIdentity();
        // gluPerspective: the funnel is its only destination.
        immediate.multiplyMatrix(projection);

        mirror.setMatrixMode(GL_MODELVIEW);
        mirror.loadIdentity();
        mirror.multMatrix(view);
        immediate.loadIdentity();
        immediate.multiplyMatrix(view);
    }

    private static void assertMatrixEquals(Matrix4f expected, Matrix4f actual, String what) {
        float[] e = new float[16];
        float[] a = new float[16];
        expected.get(e);
        actual.get(a);
        for (int i = 0; i < 16; i++) {
            assertEquals(e[i], a[i], EPS, what + " element " + i);
        }
    }

    private static void assertMatrixEquals(Matrix4f expected, float[] actual, String what) {
        float[] e = new float[16];
        expected.get(e);
        for (int i = 0; i < 16; i++) {
            assertEquals(e[i], actual[i], EPS, what + " element " + i);
        }
    }

    private static void assertTrackedIdentity(String what) {
        assertMatrixEquals(new Matrix4f(), GLStateManager.getModelViewMatrix(), what + " model-view");
        assertMatrixEquals(new Matrix4f(), GLStateManager.getProjectionMatrix(), what + " projection");
    }

    // ------------------------------------------------------------ the bridge

    @Test
    void productionShapedCameraReachesTheTrackedStacksAcrossAnExcursion() {
        writeCameraTheProductionWay();
        // The trap a register-side seed falls into, pinned as the production shape:
        // the mirror's own projection stack never received the perspective.
        float[] mirrorProjection = new float[16];
        Lane2StateMirror.current().projectionMatrix(mirrorProjection);
        assertMatrixEquals(new Matrix4f(), mirrorProjection,
                "the mirror's own projection stack holds identity - the perspective went to the funnel only");
        // And before any excursion the tracked stacks are untouched either way:
        // the supply is the excursion's entry sync, not the camera writes.
        assertTrackedIdentity("before the excursion the tracked stacks are untouched:");

        int projGenBefore = GLSMMatrices.getProjGeneration();
        int mvGenBefore = GLSMMatrices.getMvGeneration();
        DirectGlDispatcher.enterLane3();
        try {
            assertMatrixEquals(CAMERA_VIEW, GLStateManager.getModelViewMatrix(),
                    "the entry sync seeds the tracked model-view with the camera view");
            assertMatrixEquals(CAMERA_PROJECTION, GLStateManager.getProjectionMatrix(),
                    "the entry sync seeds the tracked projection with the game's perspective");
        } finally {
            DirectGlDispatcher.exitLane3();
        }
        assertTrue(GLSMMatrices.getProjGeneration() > projGenBefore,
                "the projection generation advances with the seed, so the upload gate re-uploads");
        assertTrue(GLSMMatrices.getMvGeneration() > mvGenBefore,
                "the model-view generation advances with the seed");
    }

    @Test
    void withoutTheFrameOwnersAttachTheExcursionSeedsNothing() {
        // The negative case: the reproof legs' shape, reproduced at contract scale.
        // With no attachment the dispatcher still dispatches (its documented
        // contract), the exchange simply has no Lane 2 side - and the tracked
        // stacks keep the identity the dump read on all 64 lines.
        DirectGlDispatcher.attachRegister(null);
        writeCameraTheProductionWay();
        DirectGlDispatcher.enterLane3();
        try {
            assertTrackedIdentity("unattached, the excursion seeds nothing:");
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    @Test
    void excursionMatrixChangesAreWrittenBackToEveryLane2Store() {
        writeCameraTheProductionWay();
        Matrix4f inside = new Matrix4f().ortho(0.0f, 854.0f, 480.0f, 0.0f, 0.1f, 1000.0f);
        DirectGlDispatcher.enterLane3();
        try {
            // A converter-side projection change inside the excursion - the shape
            // of a replayed list's recorded projection ops.
            GLSMMatrices.glMatrixMode(GL_PROJECTION);
            GLSMMatrices.glLoadIdentity();
            GLSMMatrices.glOrtho(0.0, 854.0, 480.0, 0.0, 0.1, 1000.0);
            GLSMMatrices.glMatrixMode(GL_MODELVIEW);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
        float[] mirrorProjection = new float[16];
        Lane2StateMirror.current().projectionMatrix(mirrorProjection);
        assertMatrixEquals(inside, mirrorProjection,
                "the exit sync writes the tracked projection back to the mirror's own stack");
        Lane2ImmediateState immediate = Lane2StateMirror.current().immediate();
        assertMatrixEquals(inside, immediate.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION),
                "and to the funnel's immediate state, the store Lane 2's draws read");
        assertMatrixEquals(CAMERA_VIEW, immediate.matrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW),
                "and the model-view write-back leaves the camera view in place");
    }


    @Test
    void attachReplacesAndNullDetaches() {
        assertSame(Lane2StateMirror.current().register(), DirectGlDispatcher.register(),
                "the frame owner's attach publishes the mirror register");
        DirectGlDispatcher.attachRegister(null);
        assertNull(DirectGlDispatcher.register(), "attaching null detaches");
        DirectGlDispatcher.attachRegister(Lane2StateMirror.current().register());
        assertSame(Lane2StateMirror.current().register(), DirectGlDispatcher.register(),
                "re-attach after detach publishes the register again");
    }

    @Test
    void nestedExcursionSeedsOnceAndWritesBackOnlyAtTheOuterExit() {
        writeCameraTheProductionWay();
        assertFalse(DirectGlDispatcher.inLane3(), "outside any excursion");
        DirectGlDispatcher.enterLane3();
        try {
            assertTrue(DirectGlDispatcher.inLane3(), "inside the outer excursion");
            // Converter-side change, then a nested entry: the nested enter must
            // not reseed over it, and the nested exit must not write back early.
            GLSMMatrices.glMatrixMode(GL_PROJECTION);
            GLSMMatrices.glLoadIdentity();
            GLSMMatrices.glOrtho(0.0, 854.0, 480.0, 0.0, 0.1, 1000.0);
            GLSMMatrices.glMatrixMode(GL_MODELVIEW);
            DirectGlDispatcher.enterLane3();
            try {
                assertMatrixEquals(new Matrix4f().ortho(0.0f, 854.0f, 480.0f, 0.0f, 0.1f, 1000.0f),
                        GLStateManager.getProjectionMatrix(),
                        "the nested enter does not reseed the tracked projection");
            } finally {
                DirectGlDispatcher.exitLane3();
            }
            assertTrue(DirectGlDispatcher.inLane3(), "the nested exit leaves the outer excursion open");
            // Until the outer exit the mirror still holds the seeded camera
            // projection: the nested exit performs no write-back of its own.
            float[] mirrorProjection = new float[16];
            Lane2StateMirror.current().projectionMatrix(mirrorProjection);
            assertMatrixEquals(CAMERA_PROJECTION, mirrorProjection,
                    "the nested exit writes nothing back yet");
        } finally {
            DirectGlDispatcher.exitLane3();
        }
        assertFalse(DirectGlDispatcher.inLane3(), "the outer exit closes the excursion");
        float[] mirrorProjection = new float[16];
        Lane2StateMirror.current().projectionMatrix(mirrorProjection);
        assertMatrixEquals(new Matrix4f().ortho(0.0f, 854.0f, 480.0f, 0.0f, 0.1f, 1000.0f),
                mirrorProjection, "the outer exit writes the outcome back");
    }

    // ------------------------------------------------------------ production seats

    @Test
    void backendConstructionAttachesTheMirrorRegister() throws IOException {
        // Constructing a VulkanBackendAdapter needs a live Vulkan context, so the
        // seat is pinned in source form (the shape MatrixEntryWiringTest uses for
        // the frame-clock call site).
        String adapter = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java"));
        int attach = adapter.indexOf("DirectGlDispatcher.attachRegister(");
        assertTrue(attach >= 0, "the backend attaches the dispatcher's register");
        assertTrue(adapter.indexOf("Lane2StateMirror.current().register()", attach) > attach,
                "and what it attaches is the mirror's register");
        int detach = adapter.indexOf("facet$detachRegistration()");
        assertTrue(detach >= 0, "the registration detach exists");
        assertTrue(adapter.indexOf("attachRegister(null)", detach) > detach,
                "and retiring the registration detaches the register with it");
    }

    @Test
    void rawCallListRouteOpensAnExcursion() throws IOException {
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        int route = hint.indexOf("public static void glCallList(int list)");
        assertTrue(route >= 0, "the singular raw glCallList route exists");
        int enter = hint.indexOf("DirectGlDispatcher.enterLane3()", route);
        int replay = hint.indexOf("DisplayListManager.glCallList(list)", route);
        int exit = hint.indexOf("DirectGlDispatcher.exitLane3()", route);
        assertTrue(enter > route && replay > enter && exit > replay,
                "the replay runs inside an excursion, so its draws upload seeded matrices");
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
