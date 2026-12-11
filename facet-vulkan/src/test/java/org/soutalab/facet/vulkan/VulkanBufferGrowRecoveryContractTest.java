package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit #431: {@code VulkanBuffer.ensureCapacity}'s copy-failure recovery opened with an
 * unguarded {@code check(vkQueueWaitIdle(...))}. When the wait itself failed - device lost
 * is the realistic case, and the copy failure that leads here is often the same loss - the
 * check threw out of the catch, so the replacement buffer was never destroyed, its slab
 * range never released, the handle/allocation/size rollback never ran, and the original
 * error was masked by the wait's.
 * <p>
 * The pinned shape: the drain is guarded and its failure is suppressed onto the original
 * error; the destroy and the slab release run unconditionally after it (their own failure
 * is suppressed too); the rollback sits in a finally; and the original error is always the
 * one rethrown. The path needs a device to run, so it is pinned as a source contract over
 * the catch, the same shape as the other lifetime contract tests.
 *
 * <p>Execution half: the state the rollback restores is driven directly - a
 * growth request that fits is a no-op leaving handle and size untouched, a
 * deleted buffer refuses growth and writes before touching the device, range
 * refusals name the size, and constructor validation fires before any native
 * call. The recovery catch itself stays a source pin per AGENTS.md: it only
 * runs on a device-lost copy failure.
 */
class VulkanBufferGrowRecoveryContractTest {

    @Test
    void theDrainIsGuardedAndItsFailureIsSuppressed() throws IOException {
        String recovery = recoveryRegion();
        int guard = recovery.indexOf("try {");
        int drain = recovery.indexOf(
                "check(vkQueueWaitIdle(this.context.queue()), \"vkQueueWaitIdle(buffer growth)\");");
        assertTrue(drain >= 0, "the recovery still drains the queue before destroying");
        assertTrue(guard >= 0 && guard < drain,
                "the drain sits inside a guard: its failure cannot escape the catch");
        assertTrue(recovery.contains("error.addSuppressed(waitFailure)"),
                "a failed drain is suppressed onto the original error, never thrown in its place");
    }

    @Test
    void theCleanupRunsAfterTheGuardedDrain() throws IOException {
        String recovery = recoveryRegion();
        int suppressed = recovery.indexOf("error.addSuppressed(waitFailure)");
        int destroy = recovery.indexOf("vkDestroyBuffer(this.context.device(), this.handle, null);");
        assertTrue(destroy > suppressed,
                "the replacement buffer is destroyed after the guarded drain, not gated on it");
        int release = recovery.indexOf("this.allocation.owner().release(this.allocation,");
        assertTrue(release > destroy,
                "the replacement's slab range is released with the destroy");
        assertTrue(recovery.contains("error.addSuppressed(cleanupFailure)"),
                "a cleanup failure is suppressed too: it cannot mask the original error either");
    }

    @Test
    void theRollbackIsInAFinallyAndTheOriginalErrorIsRethrown() throws IOException {
        String recovery = recoveryRegion();
        int finallyBlock = recovery.indexOf("} finally {");
        int handle = recovery.indexOf("this.handle = oldHandle;");
        int allocation = recovery.indexOf("this.allocation = oldAllocation;");
        int size = recovery.indexOf("this.size = oldSize;");
        assertTrue(finallyBlock >= 0 && handle > finallyBlock && allocation > finallyBlock
                        && size > finallyBlock,
                "handle, allocation and size roll back to the old objects in a finally: "
                        + "no cleanup outcome can leave the object pointing at the undefined buffer");
        int rethrow = recovery.indexOf("throw error;", size);
        assertTrue(rethrow > size,
                "the original error is rethrown after the rollback, unmasked");
    }

    /**
     * The recovery region: from the comment that opens the copy-failure catch to the end of
     * {@code ensureCapacity}. The earlier create-failure catch in the same method rolls back
     * too, so the region is anchored on this catch's own comment to scope the pins to it.
     */
    private static String recoveryRegion() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBuffer.java"));
        int start = source.indexOf("The contents were not copied");
        assertTrue(start >= 0, "the copy-failure recovery is present");
        int end = source.indexOf("facet$retireSlabBuffer(oldHandle", start);
        assertTrue(end > start, "ensureCapacity's success tail follows the recovery");
        return source.substring(start, end);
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

    @Test
    void growthThatFitsIsANoOpLeavingHandleAndSizeUntouched() throws Exception {
        VulkanBuffer buffer = TestInstances.allocate(VulkanBuffer.class);
        setField(buffer, "handle", 4242L);
        setField(buffer, "size", 1024L);
        buffer.ensureCapacity(1024L);
        buffer.ensureCapacity(512L);
        buffer.ensureCapacity(0L);
        assertEquals(4242L, buffer.buffer(),
                "a fitting request never replaces the handle the rollback would restore");
        assertEquals(1024L, buffer.size(), "and never shrinks the recorded size");
    }

    @Test
    void deletedBufferRefusesGrowthAndWritesBeforeTheDevice() throws Exception {
        VulkanBuffer buffer = TestInstances.allocate(VulkanBuffer.class);
        setField(buffer, "handle", 0L);
        setField(buffer, "size", 1024L);
        IllegalStateException growth = assertThrows(IllegalStateException.class,
                () -> buffer.ensureCapacity(4096L),
                "growth of a deleted buffer is refused, not resurrected");
        assertTrue(growth.getMessage().contains("deleted"), growth.getMessage());
        assertThrows(IllegalStateException.class, () -> buffer.write(0L, 0L, 4L),
                "writes to a deleted buffer are refused the same way");
        assertEquals(1024L, buffer.size(),
                "refusals leave the recorded size exactly as the rollback left it");
    }

    @Test
    void rangeRefusalsNameTheBufferSize() throws Exception {
        VulkanBuffer buffer = TestInstances.allocate(VulkanBuffer.class);
        setField(buffer, "handle", 4242L);
        setField(buffer, "size", 256L);
        assertThrows(IllegalArgumentException.class, () -> buffer.write(-4L, 0L, 4L));
        assertThrows(IllegalArgumentException.class, () -> buffer.write(0L, 0L, -4L));
        IllegalArgumentException overrun = assertThrows(IllegalArgumentException.class,
                () -> buffer.write(252L, 0L, 8L),
                "a write past the end is refused before any upload is queued");
        assertTrue(overrun.getMessage().contains("256"),
                "the refusal names the buffer size: " + overrun.getMessage());
        buffer.write(256L, 0L, 0L);
        buffer.write(0L, 0L, 0L);
    }

    @Test
    void constructorValidationFiresBeforeAnyNativeCall() {
        assertThrows(IllegalArgumentException.class,
                () -> new VulkanBuffer(null, 1024L, 0),
                "a null context is refused by name, not by a native crash");
        VulkanContext context = null;
        try {
            context = TestInstances.allocate(VulkanContext.class);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        VulkanContext allocated = context;
        assertThrows(IllegalArgumentException.class,
                () -> new VulkanBuffer(allocated, 0L, 0),
                "a zero size is refused before creation");
        assertThrows(IllegalArgumentException.class,
                () -> new VulkanBuffer(allocated, -16L, 0),
                "a negative size is refused before creation");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
