package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Custom Colors hex colours are {@code RRGGBB} / {@code #RRGGBB}
 * only. A leading sign is garbled input, not a colour: before this
 * seat {@code Integer.parseInt(t, 16)} accepted {@code -12345} /
 * {@code +12345} as signed values, so the key counted as honoured
 * and never reached {@link CustomColors#unsupportedKeys()}.
 */
class CustomColorsSignedHexContractTest {

    @Test
    void signedChannelColourIsGarbledNotHonoured() {
        CustomColors colors = CustomColors.parse(
                McPatcherProperties.parse("grass=-12345\n"));
        assertEquals(0xABCDEF,
                colors.resolve(CustomColors.Channel.GRASS, "plains", 0.5, 0.5, 0xABCDEF),
                "signed grass colour must fall back, not resolve negative");
        assertEquals(List.of("grass"), colors.unsupportedKeys());
    }

    @Test
    void signedLilypadAndBiomeColoursAreGarbled() {
        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                "lilypad=+12345\nwater.swamp=-00FF00\n"));
        assertNull(colors.lilypad());
        assertTrue(colors.unsupportedKeys().containsAll(List.of("lilypad", "water.swamp")),
                colors.unsupportedKeys().toString());
    }

    @Test
    void validHexNeighboursStillParse() {
        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                "grass=00FF00\nfoliage=#A1B2C3\nlilypad=445566\n"));
        assertEquals(0x00FF00,
                colors.resolve(CustomColors.Channel.GRASS, "plains", 0.5, 0.5, 0xABCDEF));
        assertEquals(0xA1B2C3,
                colors.resolve(CustomColors.Channel.FOLIAGE, "plains", 0.5, 0.5, 0xABCDEF));
        assertEquals(0x445566, colors.lilypad());
        assertEquals(List.of(), colors.unsupportedKeys());
    }
}
