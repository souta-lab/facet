package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@code String.isBlank} reads Unicode whitespace and the FS-GS-RS-US
 * controls as blank, so a Custom Colors palette path or biome segment
 * that is only an escaped control/em-space pad read as absent: no
 * declared palette was stored (the fixed-name fallback silently won)
 * while the key was recorded unsupported, and a control biome segment
 * stored its colour while its key was recorded unsupported. Properties
 * whitespace is ASCII: blank means space/tab/CR/LF/VT/FF only, and a
 * control-only value is garbled like any other non-blank token.
 */
class CustomColorsControlBlankValuesContractTest {

    @Test
    void controlOnlyPaletteIsDeclaredNotAbsent() {
        CustomColors fs = CustomColors.parse(McPatcherProperties.parse(
                "grass.palette=\\u001c\n"));
        assertEquals("\u001c", fs.palettePath(CustomColors.Channel.GRASS),
                "FS-only palette path is a declared garbled path, not absent");
        assertEquals(List.of(), fs.unsupportedKeys());
        assertFalse(fs.isEmpty());

        CustomColors em = CustomColors.parse(McPatcherProperties.parse(
                "grass.palette=\\u2003\n"));
        assertEquals("\u2003", em.palettePath(CustomColors.Channel.GRASS),
                "em-space-only palette path is a declared garbled path, not absent");
        assertEquals(List.of(), em.unsupportedKeys());
    }

    @Test
    void controlBiomeSegmentIsHonouredLikeAnyGarbageName() {
        CustomColors fs = CustomColors.parse(McPatcherProperties.parse(
                "grass.\\u001c=FF0000\n"));
        assertEquals(List.of(), fs.unsupportedKeys(),
                "the stored control biome colour and its key agree");
        assertFalse(fs.isEmpty());

        CustomColors empty = CustomColors.parse(McPatcherProperties.parse(
                "grass.=FF0000\n"));
        assertEquals(List.of("grass."), empty.unsupportedKeys(),
                "a truly empty biome segment stays unsupported");
        assertTrue(empty.isEmpty());
    }

    @Test
    void controlOnlyFixedNamePaletteIsStored() {
        CustomColors colours = CustomColors.parse(McPatcherProperties.parse(""));
        colours.installFixedNamePalettes(Map.of(CustomColors.Channel.GRASS, "\u001c"));
        assertEquals("\u001c", colours.fixedNamePalettePath(CustomColors.Channel.GRASS));
        assertFalse(colours.isEmpty());
    }

    @Test
    void canonicalAndAsciiBlankFormsUnchanged() {
        CustomColors canonical = CustomColors.parse(McPatcherProperties.parse(
                "grass.palette=colormap/grass.png\ngrass.plains=FF0000\n"));
        assertEquals("colormap/grass.png", canonical.palettePath(CustomColors.Channel.GRASS));
        assertEquals(0xFF0000, canonical.resolve(
                CustomColors.Channel.GRASS, "minecraft:plains", 0.5, 0.5, 0x123456));
        assertEquals(List.of(), canonical.unsupportedKeys());

        CustomColors vt = CustomColors.parse(McPatcherProperties.parse(
                "grass.palette=\\u000bcolormap/grass.png\n"));
        assertEquals("colormap/grass.png", vt.palettePath(CustomColors.Channel.GRASS),
                "VT is ASCII whitespace and still strips");

        CustomColors blank = CustomColors.parse(McPatcherProperties.parse(
                "grass.palette=  \t\n"));
        assertNull(blank.palettePath(CustomColors.Channel.GRASS),
                "an ASCII-blank palette still declares nothing");
        assertEquals(List.of("grass.palette"), blank.unsupportedKeys());

        CustomColors traversal = CustomColors.parse(McPatcherProperties.parse(
                "grass.palette=../evil.png\n"));
        assertNull(traversal.palettePath(CustomColors.Channel.GRASS),
                "traversal palette paths stay refused");
        assertEquals(List.of("grass.palette"), traversal.unsupportedKeys());
    }
}
