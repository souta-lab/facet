package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * A comment directive commented out with {@code //} in its usual
 * spelling ({@code // /* DRAWBUFFERS:12 *}{@code /}) must not win over
 * the live directive: the scan already intends to skip line comments,
 * and the bare {@code // DRAWBUFFERS:12} form is skipped. Directives
 * declared inside a {@code /* ... *}{@code /} block are the pack
 * convention and stay live.
 */
class CommentDirectiveParserLineCommentContractTest {

    private static Optional<String> drawbuffers(String source) {
        return CommentDirectiveParser
                .findDirective(source, CommentDirective.Type.DRAWBUFFERS)
                .map(CommentDirective::getDirective);
    }

    @Test
    void lineCommentedOutDirectiveDoesNotWin() {
        assertEquals(Optional.of("0"), drawbuffers("""
                /* DRAWBUFFERS:0 */
                // /* DRAWBUFFERS:12 */
                """), "the commented-out value must not override the live one");
        assertTrue(drawbuffers("// /* DRAWBUFFERS:12 */\n").isEmpty(),
                "a lone commented-out directive is not a directive");
        assertEquals(Optional.of("0"), drawbuffers(
                "/* DRAWBUFFERS:0 */\nvoid main() {} // /* DRAWBUFFERS:12 */\n"),
                "a trailing line comment after code is still a line comment");
        assertEquals(Optional.of("1024"), CommentDirectiveParser.findCommentValue("""
                /* SHADOWRES:1024 */
                // /* SHADOWRES:4096 */
                """, "SHADOWRES"), "the key-lookup scan shares the same rule");
    }

    @Test
    void liveDirectivesStillWin() {
        assertEquals(Optional.of("12"), drawbuffers("""
                /* DRAWBUFFERS:0 */
                /* DRAWBUFFERS:12 */
                """), "last live occurrence still wins");
        assertEquals(Optional.of("0"), drawbuffers(
                "/* DRAWBUFFERS:0 */ // trailing prose\n"));
        assertEquals(Optional.of("0"), drawbuffers("""
                // prose mentioning DRAWBUFFERS:12 without comment markers
                /* DRAWBUFFERS:0 */
                """), "a line comment on an earlier line does not disable the next");
        assertEquals(Optional.of("0"), drawbuffers(
                "/* // not a line comment */ /* DRAWBUFFERS:0 */\n"),
                "a // inside a block comment must not disable a later directive");
        assertEquals(Optional.of("0"), drawbuffers("""
                /* multi-line
                   // still inside the block
                */
                /* DRAWBUFFERS:0 */
                """));
        assertTrue(drawbuffers("// DRAWBUFFERS:12\n").isEmpty(),
                "the bare line-comment form stays skipped, as before");
    }

    @Test
    void crSeparatedLiveDirectiveIsNotSwallowed() {
        // Shader sources are read raw, so a CR-only file reaches this scan
        // with no '\n' at all: the line comment must still end at the CR,
        // the same terminator set ConstDirectiveParser uses.
        assertEquals(Optional.of("0"), drawbuffers(
                "// /* DRAWBUFFERS:12 */\r/* DRAWBUFFERS:0 */\r"),
                "a live directive after a CR is not commented out");
        assertEquals(Optional.of("12"), drawbuffers(
                "/* DRAWBUFFERS:0 */\r// prose\r/* DRAWBUFFERS:12 */\r"),
                "the last live occurrence still wins across CRs");
        assertEquals(Optional.of("0"), drawbuffers(
                "/* DRAWBUFFERS:0 */\r// /* DRAWBUFFERS:12 */\r"),
                "a commented-out directive stays out across CRs");
        assertTrue(drawbuffers("// /* DRAWBUFFERS:12 */\r").isEmpty(),
                "a lone commented-out directive is not a directive");
        assertEquals(Optional.of("0"), drawbuffers(
                "// /* DRAWBUFFERS:12 */\r\n/* DRAWBUFFERS:0 */\r\n"),
                "CRLF keeps working");
        assertEquals(Optional.of("1024"), CommentDirectiveParser.findCommentValue(
                "// /* SHADOWRES:4096 */\r/* SHADOWRES:1024 */\r", "SHADOWRES"),
                "the key-lookup scan shares the same rule");
    }
}
