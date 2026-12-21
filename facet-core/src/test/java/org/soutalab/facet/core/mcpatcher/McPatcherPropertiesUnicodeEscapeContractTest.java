package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * A unicode escape is exactly four hex digits. A signed form
 * ({@code \\u+123}, {@code \\u-001}) is garbled, like any other non-hex
 * form, and stays literal instead of decoding through
 * {@link Integer#parseInt}'s sign handling to a character the pack
 * never wrote.
 */
class McPatcherPropertiesUnicodeEscapeContractTest {

    @Test
    void aSignedUnicodeEscapeStaysLiteral() {
        McPatcherProperties p = McPatcherProperties.parse("a=x\\u+123y\nb=x\\u-001y\n");

        assertEquals("xu+123y", p.get("a"));
        assertEquals("xu-001y", p.get("b"));
    }

    @Test
    void aSignedUnicodeEscapeInAKeyStaysLiteral() {
        McPatcherProperties p = McPatcherProperties.parse("k\\u+041=1\n");

        assertEquals("1", p.get("ku+041"));
        assertNull(p.get("kA"));
    }

    @Test
    void validAndNonHexUnicodeEscapesAreUnchanged() {
        McPatcherProperties p = McPatcherProperties.parse(
                "a=x\\u0041y\nb=x\\u00e9y\nc=x\\u00E9y\nd=x\\uZZZZy\n");

        assertEquals("xAy", p.get("a"));
        assertEquals("x\u00e9y", p.get("b"));
        assertEquals("x\u00e9y", p.get("c"));
        assertEquals("xuZZZZy", p.get("d"));
    }
}
