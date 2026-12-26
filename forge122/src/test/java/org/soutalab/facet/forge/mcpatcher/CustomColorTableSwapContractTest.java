package org.soutalab.facet.forge.mcpatcher;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import net.minecraft.block.material.MapColor;
import net.minecraft.item.EnumDyeColor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.mcpatcher.CustomColors;
import org.soutalab.facet.core.mcpatcher.McPatcherProperties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the reload-time map/dye table swap (#2730,
 * Souta's option-1 ruling): exact restore on pack removal and on a
 * failed application, and capture-once originals that a leaked pack
 * colour can never replace. Executes the production swap against
 * the real vanilla tables; every test restores afterwards.
 *
 * <p>The shipped-name test reads the production class bytes because
 * the shape is the contract there, as in DualFormHookNamesTest: the
 * dev/test tables are MCP-named, so only the constant pool can prove
 * the resolver also tries the SRG names the shipped runtime carries.
 * The fake-table tests execute the resolver itself against SRG-only
 * and MCP-only field shapes.</p>
 */
class CustomColorTableSwapContractTest {

    @AfterEach
    void restoreVanilla() {
        assertEquals(List.of(), CustomColorTableSwap.restore());
    }

    @Test
    void applyWritesTablesAndRemovalRestoresExactly() {
        int vanillaGrass = MapColor.GRASS.colorValue;
        int vanillaRed = EnumDyeColor.RED.getColorValue();
        float[] vanillaComponents = EnumDyeColor.RED.getColorComponentValues().clone();

        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                "map.grass=112233\ndye.red=FF8000\n"));
        assertEquals(List.of(), CustomColorTableSwap.apply(colors));
        assertEquals(0x112233, MapColor.GRASS.colorValue);
        assertEquals(0xFF8000, EnumDyeColor.RED.getColorValue());
        assertArrayEquals(new float[] {1.0F, 0x80 / 255.0F, 0.0F},
                EnumDyeColor.RED.getColorComponentValues(), 0.0F);

        // Pack removal: applying no colours restores vanilla exactly.
        assertEquals(List.of(), CustomColorTableSwap.apply((CustomColors) null));
        assertEquals(vanillaGrass, MapColor.GRASS.colorValue);
        assertEquals(vanillaRed, EnumDyeColor.RED.getColorValue());
        assertArrayEquals(vanillaComponents,
                EnumDyeColor.RED.getColorComponentValues(), 0.0F);
    }

    @Test
    void failedApplicationRestoresVanillaAndNamesTheEntry() {
        int vanillaGrass = MapColor.GRASS.colorValue;
        assertEquals(List.of(), CustomColorTableSwap.apply(
                Map.of(MapColor.GRASS.colorIndex, 0x112233), Map.of()));
        assertEquals(0x112233, MapColor.GRASS.colorValue);

        // One unwritable entry fails the whole application: no
        // partial write, and the previous pack's colour is gone.
        List<String> failures = CustomColorTableSwap.apply(
                Map.of(MapColor.GRASS.colorIndex, 0x445566, 999, 0x778899),
                Map.of());
        assertEquals(1, failures.size());
        assertTrue(failures.get(0).contains("999"), failures.toString());
        assertEquals(vanillaGrass, MapColor.GRASS.colorValue);
    }

    @Test
    void originalsAreCapturedOnceNeverRecaptured() {
        int vanillaGrass = MapColor.GRASS.colorValue;
        assertEquals(List.of(), CustomColorTableSwap.apply(
                Map.of(MapColor.GRASS.colorIndex, 0x112233), Map.of()));
        assertEquals(List.of(), CustomColorTableSwap.apply(
                Map.of(MapColor.GRASS.colorIndex, 0x445566), Map.of()));
        assertEquals(0x445566, MapColor.GRASS.colorValue);
        assertEquals(List.of(), CustomColorTableSwap.restore());
        assertEquals(vanillaGrass, MapColor.GRASS.colorValue);
    }

    @Test
    void keysDroppedByTheNextPackRevert() {
        int vanillaGrass = MapColor.GRASS.colorValue;
        int vanillaSand = MapColor.SAND.colorValue;
        assertEquals(List.of(), CustomColorTableSwap.apply(Map.of(
                MapColor.GRASS.colorIndex, 0x112233,
                MapColor.SAND.colorIndex, 0x445566), Map.of()));
        assertEquals(List.of(), CustomColorTableSwap.apply(
                Map.of(MapColor.SAND.colorIndex, 0x778899), Map.of()));
        assertEquals(vanillaGrass, MapColor.GRASS.colorValue);
        assertEquals(0x778899, MapColor.SAND.colorValue);
        assertEquals(List.of(), CustomColorTableSwap.restore());
        assertEquals(vanillaSand, MapColor.SAND.colorValue);
    }

    /** Shipped-runtime shape: SRG field names only, no MCP names. */
    private static final class SrgTable {
        private final int field_76291_p = 0x112233;
        private final int field_193351_w = 0x445566;
        private final float[] field_193352_x = {1.0F, 0.0F, 0.0F};
    }

    /** Dev/test shape: MCP field names only, no SRG names. */
    private static final class McpTable {
        private final int colorValue = 0x112233;
        private final float[] colorComponentValues = {1.0F, 0.0F, 0.0F};
    }

    @Test
    void resolverFindsSrgOnlyFields() throws Exception {
        SrgTable table = new SrgTable();
        Field map = CustomColorTableSwap.findField(
                SrgTable.class, "field_76291_p", "colorValue");
        assertNotNull(map);
        assertEquals(0x112233, map.getInt(table));
        Field dye = CustomColorTableSwap.findField(
                SrgTable.class, "field_193351_w", "colorValue");
        assertNotNull(dye);
        assertEquals(0x445566, dye.getInt(table));
        Field components = CustomColorTableSwap.findField(
                SrgTable.class, "field_193352_x", "colorComponentValues");
        assertNotNull(components);
        assertArrayEquals(new float[] {1.0F, 0.0F, 0.0F},
                (float[]) components.get(table), 0.0F);
    }

    @Test
    void resolverFallsBackToMcpFieldsAndRefusesMissingOnes() {
        Field map = CustomColorTableSwap.findField(
                McpTable.class, "field_76291_p", "colorValue");
        assertNotNull(map);
        assertEquals("colorValue", map.getName());
        assertNull(CustomColorTableSwap.findField(
                McpTable.class, "field_193351_w", "noSuchField"));
    }

    @Test
    void resolverTriesTheShippedSrgNames() throws Exception {
        String bytes;
        try (InputStream in = CustomColorTableSwap.class.getResourceAsStream(
                "CustomColorTableSwap.class")) {
            assertNotNull(in);
            bytes = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
        // mcp_stable 39: MapColor.colorValue, EnumDyeColor.colorValue,
        // EnumDyeColor.colorComponentValues.
        for (String srgName : List.of(
                "field_76291_p", "field_193351_w", "field_193352_x")) {
            assertTrue(bytes.contains(srgName),
                    "resolver never tries shipped name " + srgName);
        }
    }
}
