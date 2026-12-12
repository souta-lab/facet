package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.vulkan.GlsmNameLedger;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The GL-less hint's generation-side ledger registration (seam census C-2). The
 * hint's glIs* answers consult the name ledger alone, but the names this surface
 * itself handed out never entered it - the array generators only reserved from
 * the shared counter - so a texture or buffer a mod generated through raw LWJGL
 * answered its own glIsTexture / glIsBuffer false, and the typed ledger's kind
 * axis (a7acbaecc) was void on this surface. These tests pin the fix: the
 * kind-aware array form registers each name with its kind, the generic delete
 * routes retire what was registered, and the deliberately unregistered forms
 * (the plain array form, and the single-name generator the display-list path
 * uses) stay unregistered.
 * Structural pin per AGENTS.md: the program-family registration seats cannot
 * execute without the program machine, so that one assertion stays
 * source-form; everything else here executes generation/ledger seats directly.
 */
class FacetGllessHintGenLedgerTest {

    @Test
    void kindAwareArrayGenerationRegistersEachNameWithItsKind() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        IntBuffer out = MemoryUtil.memAllocInt(3);
        List<Integer> names = new ArrayList<>();
        try {
            long address = MemoryUtil.memAddress(out);
            FacetGllessHint.glGenNames(3, address, FacetGllessHint.KIND_TEXTURE);
            for (int i = 0; i < 3; i++) {
                int name = MemoryUtil.memGetInt(address + (long) i * 4L);
                names.add(name);
                assertTrue(name != 0, "a generated name is never 0");
                assertEquals(GlsmNameLedger.NameKind.TEXTURE, ledger.kindOf(name),
                        "the name enters the ledger tagged as a texture");
                assertTrue(FacetGllessHint.glIsObjectOfKind(FacetGllessHint.KIND_TEXTURE, name),
                        "the surface's own glIsTexture answers true for its own name");
                assertFalse(FacetGllessHint.glIsObjectOfKind(FacetGllessHint.KIND_BUFFER, name),
                        "a texture name does not answer another kind true");
                assertTrue(FacetGllessHint.glIsObject(name),
                        "the flat existence answer is true as well");
            }
            assertEquals(3, names.stream().distinct().count(), "the names are distinct");
        } finally {
            names.forEach(ledger::removeName);
            MemoryUtil.memFree(out);
        }
    }

    @Test
    void genericDeleteRoutesRetireWhatGenerationRegistered() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        IntBuffer out = MemoryUtil.memAllocInt(2);
        List<Integer> names = new ArrayList<>();
        try {
            long address = MemoryUtil.memAddress(out);
            FacetGllessHint.glGenNames(2, address, FacetGllessHint.KIND_BUFFER);
            for (int i = 0; i < 2; i++) {
                names.add(MemoryUtil.memGetInt(address + (long) i * 4L));
            }
            FacetGllessHint.glDeleteObjects("glDeleteBuffers", 2, address);
            for (int name : names) {
                assertFalse(ledger.isLive(name),
                        "the array delete retires the name on this surface too");
                assertFalse(FacetGllessHint.glIsObjectOfKind(FacetGllessHint.KIND_BUFFER, name),
                        "a retired name answers false again");
            }
            FacetGllessHint.glGenNames(1, address, FacetGllessHint.KIND_QUERY);
            int single = MemoryUtil.memGetInt(address);
            try {
                assertTrue(ledger.isLive(single), "the query name starts out registered");
                FacetGllessHint.glDeleteObject("glDeleteQueries", single);
                assertFalse(ledger.isLive(single), "the scalar delete retires the name");
            } finally {
                ledger.removeName(single);
            }
        } finally {
            names.forEach(ledger::removeName);
            MemoryUtil.memFree(out);
        }
    }

    @Test
    void unregisteredFormsStayUnregistered() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        IntBuffer out = MemoryUtil.memAllocInt(1);
        try {
            long address = MemoryUtil.memAddress(out);
            FacetGllessHint.glGenNames(1, address);
            int plain = MemoryUtil.memGetInt(address);
            assertFalse(ledger.isLive(plain),
                    "the plain array form (unclassified generators) registers nothing");
            int single = FacetGllessHint.glGenName();
            assertFalse(ledger.isLive(single),
                    "the single-name generator stays out of the ledger: the display-list"
                            + " path calls it, and list names live in the GLSM allocator's space");
        } finally {
            MemoryUtil.memFree(out);
        }
    }

    @Test
    void everyKindConstantRoundTripsThroughGeneration() {
        int[] kinds = {FacetGllessHint.KIND_TEXTURE, FacetGllessHint.KIND_BUFFER,
                FacetGllessHint.KIND_FRAMEBUFFER, FacetGllessHint.KIND_RENDERBUFFER,
                FacetGllessHint.KIND_VERTEX_ARRAY, FacetGllessHint.KIND_SHADER,
                FacetGllessHint.KIND_PROGRAM, FacetGllessHint.KIND_QUERY,
                FacetGllessHint.KIND_SAMPLER, FacetGllessHint.KIND_PROGRAM_PIPELINE,
                FacetGllessHint.KIND_TRANSFORM_FEEDBACK};
        assertEquals(kinds.length, java.util.Arrays.stream(kinds).distinct().count(),
                "kind constants are distinct");
        GlsmNameLedger ledger = GlsmNameLedger.current();
        IntBuffer out = MemoryUtil.memAllocInt(1);
        List<Integer> names = new ArrayList<>();
        try {
            long address = MemoryUtil.memAddress(out);
            for (int kind : kinds) {
                FacetGllessHint.glGenNames(1, address, kind);
                int name = MemoryUtil.memGetInt(address);
                names.add(name);
                assertEquals(GlsmNameLedger.NameKind.values()[kind], ledger.kindOf(name),
                        "kind constant " + kind + " tags the ledger with its enum kind");
                assertTrue(FacetGllessHint.glIsObjectOfKind(kind, name));
            }
            assertEquals(kinds.length, names.stream().distinct().count(),
                    "names across kinds are distinct");
        } finally {
            names.forEach(ledger::removeName);
            MemoryUtil.memFree(out);
        }
    }

    @Test
    void zeroAndNegativeCountsAndNullBuffersAreNoOps() {
        IntBuffer out = MemoryUtil.memAllocInt(1);
        try {
            long address = MemoryUtil.memAddress(out);
            MemoryUtil.memPutInt(address, 0x5eed);
            FacetGllessHint.glGenNames(0, address, FacetGllessHint.KIND_TEXTURE);
            FacetGllessHint.glGenNames(-3, address, FacetGllessHint.KIND_TEXTURE);
            FacetGllessHint.glGenNames(0, address);
            assertEquals(0x5eed, MemoryUtil.memGetInt(address),
                    "non-positive counts write nothing");
            // Null output buffer must not throw for either form.
            FacetGllessHint.glGenNames(2, 0L, FacetGllessHint.KIND_TEXTURE);
            FacetGllessHint.glGenNames(2, 0L);
        } finally {
            MemoryUtil.memFree(out);
        }
    }

    @Test
    void deletingUnknownAndZeroNamesIsHarmlessAndZeroNeverAnswersLive() {
        assertFalse(FacetGllessHint.glIsObject(0));
        assertFalse(FacetGllessHint.glIsObjectOfKind(FacetGllessHint.KIND_TEXTURE, 0));
        FacetGllessHint.glDeleteObject("glDeleteTextures", 0);
        assertFalse(FacetGllessHint.glIsObject(0));
        // Double-delete of a real name: the second retirement is a no-op.
        GlsmNameLedger ledger = GlsmNameLedger.current();
        IntBuffer out = MemoryUtil.memAllocInt(1);
        try {
            long address = MemoryUtil.memAddress(out);
            FacetGllessHint.glGenNames(1, address, FacetGllessHint.KIND_TEXTURE);
            int name = MemoryUtil.memGetInt(address);
            FacetGllessHint.glDeleteObject("glDeleteTextures", name);
            FacetGllessHint.glDeleteObject("glDeleteTextures", name);
            assertFalse(ledger.isLive(name));
        } finally {
            MemoryUtil.memFree(out);
        }
    }

    /**
     * The program family's seats are pinned by source form, as the registry's
     * texture seat is in GenSeatFormContractTest: creating a shader or program
     * through this surface draws the name from the program machine's own counter,
     * which is not a ledger seat, so the hint owes the registration itself - and
     * its delete route owes the retirement, because the program machine's delete
     * never touches the ledger.
     */
    @Test
    void programFamilySeatsRegisterAndRetire() throws IOException {
        String hint = read("forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java");
        String createShader = window(hint, "public static int glCreateShader(int type)", 900);
        assertTrue(createShader.contains("GlsmNameLedger.current().addName(shader,"),
                "glCreateShader registers the name it hands out");
        assertTrue(createShader.contains("GlsmNameLedger.NameKind.SHADER"),
                "glCreateShader tags the name as a shader");
        String createProgram = window(hint, "public static int glCreateProgram()", 900);
        assertTrue(createProgram.contains("GlsmNameLedger.current().addName(program,"),
                "glCreateProgram registers the name it hands out");
        assertTrue(createProgram.contains("GlsmNameLedger.NameKind.PROGRAM"),
                "glCreateProgram tags the name as a program");
        String deleteProgram = window(hint, "public static void glDeleteProgram(int program)", 700);
        assertTrue(deleteProgram.contains("GlsmNameLedger.current().removeName(program)"),
                "glDeleteProgram retires the name it registered");
    }

    @Test
    void outOfRangeKindFallsBackToUntaggedExistence() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        IntBuffer out = MemoryUtil.memAllocInt(1);
        int name = 0;
        try {
            long address = MemoryUtil.memAddress(out);
            FacetGllessHint.glGenNames(1, address, 999);
            name = MemoryUtil.memGetInt(address);
            assertTrue(ledger.isLive(name), "the name is still registered");
            assertEquals(GlsmNameLedger.NameKind.UNKNOWN, ledger.kindOf(name),
                    "an out-of-range kind leaves the name untagged");
            assertTrue(FacetGllessHint.glIsObjectOfKind(FacetGllessHint.KIND_TEXTURE, name),
                    "an untagged name keeps the flat answer");
        } finally {
            if (name != 0) {
                ledger.removeName(name);
            }
            MemoryUtil.memFree(out);
        }
    }

    // ------------------------------------------------------- helpers

    private static String window(String text, String anchor, int length) {
        int at = text.indexOf(anchor);
        assertTrue(at >= 0, "anchor not found: " + anchor);
        return text.substring(at, Math.min(text.length(), at + length));
    }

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
}
