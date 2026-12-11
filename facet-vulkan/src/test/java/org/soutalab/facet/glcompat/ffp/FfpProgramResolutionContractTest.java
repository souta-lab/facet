package org.soutalab.facet.glcompat.ffp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/**
 * The program-resolution contract of {@link ShaderManager#preDraw} (glprobe (b)): the FFP
 * program is issued to the runtime store at variant commits only, but the store's current
 * program is also written by game-side glUseProgram - a custom program bind, or the
 * glUseProgram(0) after one. A same-variant draw that trusted the commit therefore
 * resolved a foreign (or zero) program in the draw assembler and dropped at its head
 * gate, silently. This contract pins the two repairs in source form: on the active path,
 * a mismatch between the store and the committed FFP program re-issues ours (and only a
 * mismatch does - an unchanged variant over an intact store issues nothing, so the
 * per-draw issue count does not grow); and a game-bound custom program routes the draw
 * to the compat uniform manager before any variant commit, the check the !active branch
 * always had. What this does not prove: that a real device then rasterises the draw -
 * that is the confirmation leg's evidence, read through the drop census this fix adds.
 * The variant-identity rule is pure and executed directly below; the remaining
 * source pins are structural (device-bound seats), documented here per AGENTS.md.
 */
final class FfpProgramResolutionContractTest {

    private static final String SHADER_MANAGER_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/ShaderManager.java";

    @Test
    void activePathReissuesOnlyOnStoreMismatch() throws IOException {
        String body = preDrawBody();
        assertTrue(body.contains(
                        "} else if (currentProgram != null && EXECUTOR.currentProgram() != currentProgram.getProgramId()) {"),
                "the unchanged-variant branch re-issues only when the store names another program");
        assertEquals(1, countOccurrences(body, "EXECUTOR.useProgram("),
                "preDraw issues the program at exactly one seat - the mismatch repair; "
                        + "the variant commit itself lives in commitVariant, outside preDraw");
    }

    @Test
    void activePathChecksTheCustomProgramBeforeCommittingTheVariant() throws IOException {
        String body = preDrawBody();
        int check = body.indexOf("boundProgramId != currentProgram.getProgramId()");
        assertTrue(check >= 0, "the active path compares the tracked active program with the FFP program");
        assertTrue(body.contains("CompatUniformManager.onUseProgram(boundProgramId)"),
                "a foreign active program routes the draw to the compat uniform manager, "
                        + "the !active branch's shape");
        int commit = body.indexOf("commitVariant(vkPacked, fkLen)");
        assertTrue(commit > check,
                "the custom-program check precedes the variant commit, so no FFP variant "
                        + "is committed over a custom program's own draw");
    }

    @Test
    void updateVariantKeepsTheReissueElseItModels() throws IOException {
        String source = shaderManagerSource();
        String body = methodBody(source, "private void updateVariant(boolean hasColor",
                "static boolean isCurrentVariant(");
        assertTrue(body.contains("} else {")
                        && body.contains("EXECUTOR.useProgram(currentProgram.getProgramId());"),
                "updateVariant's else re-issue is the shape the preDraw repair mirrors; "
                        + "it must not be removed as a duplicate");
    }


    @Test
    void variantIdentityNeedsBothKeysAndTheFragmentLength() {
        long[] fragment = {11L, 22L, 33L};
        assertTrue(ShaderManager.isCurrentVariant(7L, fragment, 2, 7L,
                new long[] {11L, 22L, 99L}, 2),
                "words past the declared fragment length do not participate");
        assertFalse(ShaderManager.isCurrentVariant(7L, fragment, 3, 8L, fragment, 3),
                "a different vertex key is a different variant");
        assertFalse(ShaderManager.isCurrentVariant(7L, fragment, 3, 7L,
                new long[] {11L, 23L, 33L}, 3),
                "a different fragment word inside the length is a different variant");
        assertFalse(ShaderManager.isCurrentVariant(7L, fragment, 3, 7L, fragment, 2),
                "a shorter candidate length is a different variant");
        assertFalse(ShaderManager.isCurrentVariant(7L, fragment, 2, 7L, fragment, 3),
                "a longer candidate length is a different variant");
        assertTrue(ShaderManager.isCurrentVariant(0L, fragment, 0, 0L,
                new long[] {99L}, 0),
                "zero-length fragment keys match on the vertex key alone");
    }

    // -- helpers ----------------------------------------------------------------

    private static String preDrawBody() throws IOException {
        return methodBody(shaderManagerSource(), "public void preDraw(boolean hasColor",
                "private static void notifyDrawObserver");
    }

    private static String shaderManagerSource() throws IOException {
        return Files.readString(findRepoFile(SHADER_MANAGER_SOURCE));
    }

    /** The slice of {@code source} from the method's declaration to the next member's. */
    private static String methodBody(String source, String declaration, String nextMember) {
        int start = source.indexOf(declaration);
        assertTrue(start >= 0, "declaration present: " + declaration);
        int end = source.indexOf(nextMember, start);
        assertTrue(end > start, "next member present after " + declaration + ": " + nextMember);
        return source.substring(start, end);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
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
