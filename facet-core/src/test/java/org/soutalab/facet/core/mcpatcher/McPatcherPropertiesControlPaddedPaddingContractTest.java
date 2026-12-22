package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Properties padding is ASCII whitespace only: a control pad
 * (FS/GS/SOH) before a key, after {@code =}, or before a comment
 * marker is not padding, so the entry does not land as the canonical
 * spelling, like an em-space pad already does not.
 */
class McPatcherPropertiesControlPaddedPaddingContractTest {

    @Test
    void controlPaddedKeyAndValueDoNotLand() {
        assertNull(McPatcherProperties.parse("\u001cmethod=ctm\n").get("method"));
        assertEquals("\u001cctm",
                McPatcherProperties.parse("method=\u001cctm\n").get("method"));
        assertEquals("\u2003ctm",
                McPatcherProperties.parse("method=\u2003ctm\n").get("method"));
    }

    @Test
    void controlPaddedTokensIntAndBooleanDoNotLand() {
        assertEquals(List.of("\u001d0-3"),
                McPatcherProperties.parse("tiles=\u001d0-3\n").tokens("tiles"));
        assertEquals(-9,
                McPatcherProperties.parse("weight=\u00015\n").getInt("weight", -9));
        assertFalse(McPatcherProperties.parse("linked=\u001ctrue\n")
                .getBoolean("linked", false));
    }

    @Test
    void canonicalPaddingCommentAndEscapesUnchanged() {
        var props = McPatcherProperties.parse(
                "# method=ctm\n  method\t=\u000Bctm\f\ntiles = 0-3\n"
                        + "weight=5\nlinked=true\n");
        assertEquals("ctm", props.get("method"));
        assertEquals(List.of("0-3"), props.tokens("tiles"));
        assertEquals(5, props.getInt("weight", -9));
        assertTrue(props.getBoolean("linked", false));
        assertEquals("ctm ",
                McPatcherProperties.parse("method=ctm\\ \n").get("method"));
        assertEquals("ctm",
                McPatcherProperties.parse("\uFEFFmethod=ctm\n").get("method"));
        assertEquals("ctm",
                McPatcherProperties.parse("method=ct\\\n  m\n").get("method"));
        // A control before '#' is not a comment marker pad.
        assertEquals("fixed", McPatcherProperties
                .parse("\u001c# method=ctm\nmethod=fixed\n").get("method"));
    }
}
