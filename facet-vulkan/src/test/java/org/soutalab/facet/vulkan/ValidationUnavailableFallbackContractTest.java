package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The validation-unavailable fallback (rewrite-regression audit pre-0.2 item S1).
 *
 * <p>Validation is a diagnostic, not a requirement: a machine without the validation layer,
 * without the debug-utils extension, or on an LWJGL binding older than 3.4.3 must still start,
 * with the reason named. The pre-fix behaviour surfaced the missing layer as a reflective
 * {@code InvocationTargetException} during instance creation and the game did not start at all
 * (the AMD tester's crash the bridge's own comment cites). Two halves are pinned here. The
 * bridge half is behavioural: {@link ValidationBridge#unavailableReason()} itself must never
 * throw - whatever the loader does, the answer is {@code null} or a reason - and a binding
 * without the callback type is by itself a reason, and a failed {@code enable} surfaces as a
 * named {@link IllegalStateException}, never the reflective wrapper. The context half cannot
 * run without a GPU, so it remains a documented structural pin (AGENTS.md) for the
 * loader-bound seat: the reason is
 * consulted before {@code enable} is attempted, and both failure paths announce
 * {@code FACET_VALIDATION_UNAVAILABLE} and continue with validation off.
 */
class ValidationUnavailableFallbackContractTest {

    @Test
    void unavailableReasonNeverThrowsAndIsNullOrAReason() {
        String reason = assertDoesNotThrow(ValidationBridge::unavailableReason,
                "asking why validation is unavailable must not itself be able to fail startup");
        assertTrue(reason == null || !reason.isBlank(),
                "the answer is null (validation can run) or a named reason, never an empty string");
    }

    @Test
    void aBindingWithoutTheCallbackTypeIsItselfAReason() {
        if (!ValidationBridge.available()) {
            String reason = ValidationBridge.unavailableReason();
            assertNotNull(reason,
                    "without VkDebugUtilsMessengerCallbackEXTI the reason must be reported, not null");
            assertFalse(reason.isBlank(), "the reported reason names what is missing");
        }
    }

    @Test
    void aFailedEnableSurfacesAsANamedIllegalStateNotTheReflectiveWrapper() {
        // Issue #451 conversion: the enable failure shape, executed. Whatever this machine
        // offers (no layer, no extension, or a null create info), the bridge must surface
        // one named IllegalStateException the context seat can catch and fall back from -
        // never an InvocationTargetException hiding the reason (the AMD tester's crash).
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> ValidationBridge.enable(null, stack, null),
                    "enable without a usable create info must fail by name");
            assertFalse(failure.getMessage() == null || failure.getMessage().isBlank(),
                    "the failure names its reason");
            assertEquals(IllegalStateException.class, failure.getClass(),
                    "the reflective wrapper never reaches the caller");
        }
    }

    @Test
    void theContextConsultsTheReasonBeforeEnablingAndFallsBackOnBothPaths() throws IOException {
        String source = Files.readString(sourcePath(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java"));
        int reasonAt = source.indexOf("ValidationBridge.unavailableReason()");
        int enableAt = source.indexOf("ValidationBridge.enable(");
        assertTrue(reasonAt >= 0, "instance creation consults the unavailable reason");
        assertTrue(enableAt > reasonAt,
                "the reason is consulted before enable is attempted, so a missing layer never reaches it");
        assertEquals(2, countOccurrences(source, "FACET_VALIDATION_UNAVAILABLE"),
                "both failure paths (reason given, enable failed) announce the fallback");
        assertEquals(2, countOccurrences(source, "(continuing without validation)"),
                "both failure paths continue without validation instead of failing instance creation");
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    private static Path sourcePath(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException(
                "cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
