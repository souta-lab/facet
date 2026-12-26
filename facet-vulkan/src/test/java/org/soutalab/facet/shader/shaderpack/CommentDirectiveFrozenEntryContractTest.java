package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * A null type or directive must be refused by name at construction:
 * a frozen null type fell through the consumer's DRAWBUFFERS /
 * RENDERTARGETS checks into a misleading "Unhandled comment directive
 * type!" and a null directive died unnamed inside the digit parsers,
 * while the empty directive ({@code /* DRAWBUFFERS: *}{@code /}) is
 * the legal spelling of the empty list and stays legal.
 */
class CommentDirectiveFrozenEntryContractTest {

    @Test
    void nullTypeRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new CommentDirective(null, "157", 3));
        assertEquals("type", e.getMessage());
    }

    @Test
    void nullDirectiveRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new CommentDirective(CommentDirective.Type.DRAWBUFFERS, null, 3));
        assertEquals("directive", e.getMessage());
    }

    @Test
    void emptyDirectiveStaysTheLegalEmptyList() {
        CommentDirective empty = new CommentDirective(
                CommentDirective.Type.DRAWBUFFERS, "", 0);
        assertEquals("", empty.getDirective());
        assertEquals(CommentDirective.Type.DRAWBUFFERS, empty.getType());
        assertEquals(0, empty.getLocation());
    }

    @Test
    void validEntryIsExact() {
        CommentDirective directive = new CommentDirective(
                CommentDirective.Type.RENDERTARGETS, "0,1,2", 42);
        assertEquals(CommentDirective.Type.RENDERTARGETS, directive.getType());
        assertEquals("0,1,2", directive.getDirective());
        assertEquals(42, directive.getLocation());
    }
}
