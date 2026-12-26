package org.soutalab.facet.glcompat.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@code GlslVulkanPreprocess.Edit} is a public record with no compact
 * constructor. Every producer in {@code collectEdits} builds it from token
 * bounds with a named replacement, an insertion
 * ({@code stopIdx == startIdx - 1}) or an empty replacement for a deletion,
 * but a directly built edit froze anything unchecked: {@code applyEdits}
 * silently skips a negative start, a stop before the insertion point moves
 * its cursor backwards and duplicates source text, and a null replacement
 * is appended as the literal text {@code "null"} into the rewritten shader.
 * The entry now refuses those shapes by name where it freezes.
 */
class GlslVulkanPreprocessEditFrozenEntryContractTest {

    @Test
    void validReplaceInsertAndDeleteEditsStillApply() {
        assertEquals("aXYZd", GlslVulkanPreprocess.applyEdits(
                "abcd", List.of(new GlslVulkanPreprocess.Edit(1, 2, "XYZ"))));
        assertEquals("abXYZcd", GlslVulkanPreprocess.applyEdits(
                "abcd", List.of(new GlslVulkanPreprocess.Edit(2, 1, "XYZ"))));
        assertEquals("XYZabcd", GlslVulkanPreprocess.applyEdits(
                "abcd", List.of(new GlslVulkanPreprocess.Edit(0, -1, "XYZ"))));
        assertEquals("ad", GlslVulkanPreprocess.applyEdits(
                "abcd", List.of(new GlslVulkanPreprocess.Edit(1, 2, ""))));
    }

    @Test
    void nullReplacementIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new GlslVulkanPreprocess.Edit(1, 2, null));
        assertTrue(e.getMessage().contains("replacement"), e.getMessage());
    }

    @Test
    void negativeStartIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new GlslVulkanPreprocess.Edit(-1, 2, "XYZ"));
        assertTrue(e.getMessage().contains("startIdx"), e.getMessage());
    }

    @Test
    void stopBeforeInsertionPointIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new GlslVulkanPreprocess.Edit(5, 3, "XYZ"));
        assertTrue(e.getMessage().contains("stopIdx"), e.getMessage());
    }
}
