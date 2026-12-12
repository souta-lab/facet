package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The activation-failure resource discipline of bug-hunt 6 (BH6-1 / BH6-2),
 * pinned without a device.
 * <p>
 * BH6-1: an image whose creation was split into "create, then register with
 * the owner only once every step succeeded" orphaned its {@code VkImage} when
 * a later step (the view creation) failed - the only handle was a local, and
 * no {@code close()} could ever reap it. The fixed shape registers the image
 * with its owner the moment the {@code VkImage} exists, so the ordinary
 * close path reaps it whatever fails afterwards; {@link PackGpuBuffer}
 * likewise destroys its buffer and allocation when the bind or the map
 * fails, since a throwing constructor hands out no object to close.
 * <p>
 * BH6-2: {@link PackFrameExecutor}'s constructor built its components
 * straight into the fields with no rollback, and the runtime's
 * {@code retireExecutor()} is a no-op while its executor field is
 * unassigned, so a half-built executor's components stayed resident per
 * failed activation attempt. The fixed shape builds into locals, closes
 * them in reverse order on failure, and only then assigns the fields; a
 * failure after assignment (program registration) rolls back through the
 * ordinary {@code close()}.
 * <p>
 * Execution split: the rollback helper
 * {@code closePartlyBuilt} is a pure function of its parts, so it is executed
 * below. The rest are structural exceptions: every other seat here calls
 * Vulkan creation functions on a live {@code VkDevice} (image/view creation,
 * bind, map, and the executor's component constructors), and the failure
 * each pin guards against is a failure <em>of those calls</em> - there is no
 * device-free path that reaches the seat, let alone one that can make the
 * call fail on demand.
 */
class BugHunt6FixContractTest {

    private static final String PACK = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/";

    @Test
    void packTexturesRegistersEveryImageBeforeItsViewCreation() throws IOException {
        String source = source("PackTextures.java");
        assertEquals(2, occurrences(source, "ownedImages.add(owned);"),
                "exactly the two creation sites register an owned image (P1-3 removed centerDepth)");
        assertRegistersBeforeView(source, "private TextureImage createStoragePlaceholder(");
        assertRegistersBeforeView(source, "TextureImage uploadRgba(TextureType type");
    }

    private static void assertRegistersBeforeView(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "cannot find " + signature);
        int image = source.indexOf("owned.image = handle.get(0);", start);
        int registered = source.indexOf("ownedImages.add(owned);", start);
        int view = source.indexOf("vkCreateImageView(device, viewInfo", start);
        assertTrue(image >= 0 && registered > image,
                signature + " registers the image with the owner as soon as it exists");
        assertTrue(view > registered,
                signature + " registers before the view creation that used to orphan the image");
    }

    @Test
    void customImagesRegisterIntoTheReapingListBeforeViewCreation() throws IOException {
        String source = source("PackCustomImages.java");
        assertFalse(source.contains("created.add(createImage(spec))"),
                "the deferred form - register only on full success - is gone");
        assertTrue(source.contains("createImage(spec, created);"),
                "resize hands createImage the list its failure path reaps");
        int start = source.indexOf("private Owned createImage(");
        assertTrue(start >= 0, "createImage is declared");
        int image = source.indexOf("owned.image = handle.get(0);", start);
        int registered = source.indexOf("created.add(owned);", start);
        int view = source.indexOf("vkCreateImageView(device, viewInfo", start);
        assertTrue(image >= 0 && registered > image,
                "the image joins the reaping list as soon as it exists");
        assertTrue(view > registered,
                "registration precedes the view creation that used to orphan the image");
    }

    @Test
    void gpuBufferDestroysBufferAndMemoryWhenBindOrMapFails() throws IOException {
        String source = source("PackGpuBuffer.java");
        int bind = source.indexOf("result = vkBindBufferMemory(device, buffer, memory, 0L);");
        assertTrue(bind >= 0, "the bind result is captured, not discarded");
        String bindFailure = source.substring(bind, source.indexOf("vkBindBufferMemory failed", bind));
        assertTrue(bindFailure.contains("vkDestroyBuffer(device, buffer, null);")
                        && bindFailure.contains("vkFreeMemory(device, memory, null);"),
                "a failed bind destroys the buffer and frees the allocation before throwing");
        int map = source.indexOf("int mapResult = vkMapMemory(");
        assertTrue(map >= 0, "the map call exists");
        String mapFailure = source.substring(map, source.indexOf("vkMapMemory failed", map));
        assertTrue(mapFailure.contains("vkDestroyBuffer(device, buffer, null);")
                        && mapFailure.contains("vkFreeMemory(device, memory, null);"),
                "a failed map destroys the buffer and frees the allocation before throwing");
    }

    @Test
    void executorConstructorRollsBackPartlyBuiltComponents() throws IOException {
        String source = source("PackFrameExecutor.java");
        int start = source.indexOf("public PackFrameExecutor(");
        int helper = source.indexOf("private static void closePartlyBuilt(");
        assertTrue(start >= 0 && helper > start, "the constructor and its rollback helper exist");
        String constructor = source.substring(start, helper);
        assertTrue(constructor.contains("builtUniforms = new PackUniformBuffer("),
                "components are built into locals first");
        int rollback = constructor.indexOf("closePartlyBuilt(failure, builtCenterDepthSampler");
        assertTrue(rollback >= 0, "a build failure closes the parts in reverse order");
        int assigned = constructor.indexOf("this.uniforms = builtUniforms;");
        assertTrue(assigned > rollback,
                "the fields are assigned only after the guarded build has succeeded");
        assertTrue(constructor.contains("getCustomTextureDataMap().forEach(builtTextures::loadCustomTextures);")
                        && constructor.contains("builtTextures.loadNoise("),
                "the texture loads run inside the guarded build, on the local");
        String registration = constructor.substring(assigned);
        assertTrue(registration.contains("registerPrograms();")
                        && registration.contains("close();"),
                "a registration failure after assignment rolls back through close()");
        String helperBody = source.substring(helper, Math.min(source.length(), helper + 700));
        assertTrue(helperBody.contains("if (part != null)")
                        && helperBody.contains("failure.addSuppressed(closeFailure);"),
                "the rollback skips unbuilt parts and never masks the original failure");
    }

    @Test
    void partlyBuiltRollbackClosesInOrderSkipsNullsAndSuppresses() throws Exception {
        // The helper's own contract, executed: parts close in the order given
        // (the constructor passes them in reverse construction order), unbuilt
        // (null) parts are skipped, and a close failure is suppressed onto the
        // original failure instead of masking it.
        java.lang.reflect.Method rollback = PackFrameExecutor.class.getDeclaredMethod(
                "closePartlyBuilt", Throwable.class, AutoCloseable[].class);
        rollback.setAccessible(true);
        java.util.List<String> closed = new java.util.ArrayList<>();
        RuntimeException failure = new RuntimeException("build failed");
        AutoCloseable first = () -> closed.add("first");
        AutoCloseable failing = () -> {
            closed.add("failing");
            throw new Exception("close failed");
        };
        rollback.invoke(null, failure, (Object) new AutoCloseable[] {first, null, failing});
        assertEquals(java.util.List.of("first", "failing"), closed,
                "every non-null part closes, in the order given");
        assertEquals(1, failure.getSuppressed().length,
                "the close failure is suppressed onto the original failure");
        assertEquals("close failed", failure.getSuppressed()[0].getMessage(),
                "the suppressed failure is the close failure, not a replacement");
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    private static String source(String fileName) throws IOException {
        return Files.readString(findRepoFile(PACK + fileName));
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
    void partlyBuiltRollbackWithNoPartsOrOnlyNullsLeavesFailureUntouched() throws Exception {
        RuntimeException failure = new RuntimeException("build failed");
        invokeRollback(failure);
        invokeRollback(failure, new AutoCloseable[10]);
        assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    void partlyBuiltRollbackContinuesPastEveryCloseFailureAndSuppressesInOrder() throws Exception {
        List<String> closed = new ArrayList<>();
        Exception checkedFailure = new Exception("checked close failed");
        RuntimeException uncheckedFailure = new RuntimeException("unchecked close failed");
        AutoCloseable checked = () -> { closed.add("checked"); throw checkedFailure; };
        AutoCloseable middle = () -> closed.add("middle");
        AutoCloseable unchecked = () -> { closed.add("unchecked"); throw uncheckedFailure; };
        AutoCloseable last = () -> closed.add("last");
        RuntimeException failure = new RuntimeException("build failed");
        invokeRollback(failure, checked, null, middle, unchecked, last);
        assertEquals(List.of("checked", "middle", "unchecked", "last"), closed);
        assertEquals(2, failure.getSuppressed().length);
        assertSame(checkedFailure, failure.getSuppressed()[0]);
        assertSame(uncheckedFailure, failure.getSuppressed()[1]);
    }

    @Test
    void partlyBuiltRollbackPreservesPreExistingSuppressedFailures() throws Exception {
        RuntimeException failure = new RuntimeException("build failed");
        Exception prior = new Exception("already suppressed");
        failure.addSuppressed(prior);
        Exception closeFailure = new Exception("close failed");
        AutoCloseable failing = () -> { throw closeFailure; };
        invokeRollback(failure, failing);
        assertEquals(2, failure.getSuppressed().length);
        assertSame(prior, failure.getSuppressed()[0]);
        assertSame(closeFailure, failure.getSuppressed()[1]);
    }

    @Test
    void partlyBuiltRollbackCollectsCloseFailuresOntoAnErrorOriginal() throws Exception {
        Error failure = new Error("build failed");
        Exception closeFailure = new Exception("close failed");
        AutoCloseable failing = () -> { throw closeFailure; };
        invokeRollback(failure, failing);
        assertEquals(1, failure.getSuppressed().length);
        assertSame(closeFailure, failure.getSuppressed()[0]);
    }

    @Test
    void partlyBuiltRollbackErrorFromClosePropagatesAndSkipsLaterParts() {
        // Characterization: the helper catches Exception only, so an Error from
        // a part's close() escapes and later parts stay unclosed. If the catch
        // is widened, this test flips.
        List<String> closed = new ArrayList<>();
        Error closeError = new Error("close blew up");
        AutoCloseable first = () -> closed.add("first");
        AutoCloseable erroring = () -> { closed.add("erroring"); throw closeError; };
        AutoCloseable later = () -> closed.add("later");
        RuntimeException failure = new RuntimeException("build failed");
        InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                () -> invokeRollback(failure, first, erroring, later));
        assertSame(closeError, thrown.getCause());
        assertEquals(List.of("first", "erroring"), closed);
        assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    void partlyBuiltRollbackSelfSuppressionIsRefusedAndSkipsLaterParts() {
        List<String> closed = new ArrayList<>();
        RuntimeException failure = new RuntimeException("build failed");
        AutoCloseable self = () -> { closed.add("self"); throw failure; };
        AutoCloseable later = () -> closed.add("later");
        InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                () -> invokeRollback(failure, self, later));
        assertTrue(thrown.getCause() instanceof IllegalArgumentException);
        assertEquals(List.of("self"), closed);
        assertEquals(0, failure.getSuppressed().length);
    }

    private static void invokeRollback(Throwable failure, AutoCloseable... parts) throws Exception {
        Method rollback = PackFrameExecutor.class.getDeclaredMethod(
                "closePartlyBuilt", Throwable.class, AutoCloseable[].class);
        rollback.setAccessible(true);
        rollback.invoke(null, failure, (Object) parts);
    }
}
