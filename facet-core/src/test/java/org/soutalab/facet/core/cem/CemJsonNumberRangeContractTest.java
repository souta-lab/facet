package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.mcpatcher.PackResourceSource;

/**
 * {@link CemJson.Num} stores a double; float fields (scale, translate, rotate, offset,
 * box/sprite coordinates, sizeAdd, face uv) narrowed it through a cast that turned a
 * finite double past {@link Float#MAX_VALUE} (e.g. {@code 1e39}) into {@code Infinity},
 * and int fields (textureSize, textureOffset) saturated out-of-range values, both
 * silently. Non-finite and out-of-range numbers are now refused at load with the field
 * named, the rest of the pack keeps loading, and ordinary and boundary values still load.
 * A zero or negative {@code textureSize} dimension was likewise stored as declared;
 * it is now refused the same way, while negative {@code textureOffset} stays legal.
 */
class CemJsonNumberRangeContractTest {

    private static final float EPS = 1e-5f;

    private static String model(String partBody) {
        return "{\"models\":[{\"part\":\"head\",\"id\":\"h\"," + partBody + "}]}";
    }

    private static CemParseException refused(String jem) {
        return assertThrows(CemParseException.class, () -> CemModelParser.parse("test", jem));
    }

    @Test
    void scaleOverflowingToFloatInfinityIsRefused() {
        CemParseException e = refused(model("\"scale\":1e39"));
        assertTrue(e.getMessage().contains("'scale'"), e.getMessage());
    }

    @Test
    void translateOverflowingToFloatInfinityIsRefused() {
        CemParseException e = refused(model("\"translate\":[0,1e39,0]"));
        assertTrue(e.getMessage().contains("'translate'"), e.getMessage());
    }

    @Test
    void boxCoordinateOverflowIsRefused() {
        CemParseException e = refused(model(
                "\"boxes\":[{\"coordinates\":[0,0,0,1,1,-3.5e38]}]"));
        assertTrue(e.getMessage().contains("'coordinates'"), e.getMessage());
    }

    @Test
    void textureSizeOutOfIntRangeIsRefused() {
        CemParseException e = refused("{\"textureSize\":[1e20,64]}");
        assertTrue(e.getMessage().contains("'textureSize'"), e.getMessage());
        CemParseException e2 = refused(model("\"textureSize\":[64,-3e10]"));
        assertTrue(e2.getMessage().contains("'textureSize'"), e2.getMessage());
    }

    @Test
    void zeroOrNegativeRootTextureSizeIsRefused() {
        for (String jem : new String[] {
                "{\"textureSize\":[0,64]}",
                "{\"textureSize\":[64,0]}",
                "{\"textureSize\":[-64,32]}",
                "{\"textureSize\":[64,-1]}",
                "{\"textureSize\":[0,0]}",
                // Fractional below 1 truncates to a stored 0 dimension.
                "{\"textureSize\":[0.9,64]}",
                "{\"textureSize\":[64,-0.9]}"}) {
            CemParseException e = refused(jem);
            assertTrue(e.getMessage().contains("'textureSize'"), jem + ": " + e.getMessage());
            assertTrue(e.getMessage().contains("positive"), jem + ": " + e.getMessage());
        }
    }

    @Test
    void zeroOrNegativePartAndSubmodelTextureSizeIsRefused() {
        CemParseException e = refused(model("\"textureSize\":[0,32]"));
        assertTrue(e.getMessage().contains("'textureSize'"), e.getMessage());
        CemParseException e2 = refused(model(
                "\"textureSize\":[64,32],\"submodels\":[{\"id\":\"s\",\"textureSize\":[64,-32]}]"));
        assertTrue(e2.getMessage().contains("'textureSize'"), e2.getMessage());
    }

    @Test
    void positiveTextureSizeAndDefaultsStillLoad() {
        CemProgram p = CemModelParser.parse("test",
                "{\"textureSize\":[1,1],\"models\":[{\"part\":\"head\",\"id\":\"h\","
                        + "\"submodels\":[{\"id\":\"s\"}]}]}");
        assertEquals(1, p.textureWidth());
        assertEquals(1, p.textureHeight());
        CemPart part = p.models().get(0).customPart();
        assertEquals(1, part.textureWidth());
        assertEquals(1, part.submodels().get(0).textureHeight());

        CemProgram absent = CemModelParser.parse("test",
                "{\"models\":[{\"part\":\"head\",\"id\":\"h\"}]}");
        assertEquals(64, absent.textureWidth());
        assertEquals(32, absent.textureHeight());
    }

    @Test
    void textureOffsetOutOfIntRangeIsRefused() {
        CemParseException e = refused(model(
                "\"boxes\":[{\"coordinates\":[0,0,0,1,1,1],\"textureOffset\":[0,1e20]}]"));
        assertTrue(e.getMessage().contains("'textureOffset'"), e.getMessage());
    }

    @Test
    void intLimitsAndFiniteFloatLimitStillLoad() {
        // 2147483647 sits exactly on the accepted int range for textureSize (whose
        // dimensions must also be positive), -2147483648 / 2147483647 are legal
        // textureOffset values, and 3.4e38 narrows to a finite float, so all of
        // these must keep loading.
        CemProgram p = CemModelParser.parse("test",
                "{\"textureSize\":[2147483647,2147483647],\"models\":[{"
                        + "\"part\":\"head\",\"id\":\"h\",\"scale\":3.4e38,"
                        + "\"boxes\":[{\"coordinates\":[0,0,0,1,1,1],"
                        + "\"textureOffset\":[-2147483648,2147483647]}]}]}");
        assertEquals(2147483647, p.textureWidth());
        assertEquals(2147483647, p.textureHeight());
        CemPart part = p.models().get(0).customPart();
        assertTrue(part.scale() > 3.3e38f && Float.isFinite(part.scale()),
                "scale=" + part.scale());
        CemBox box = part.boxes().get(0);
        assertEquals(-2147483648, box.textureOffsetU());
        assertEquals(2147483647, box.textureOffsetV());
    }

    @Test
    void ordinaryFiniteValuesStillLoad() {
        CemProgram p = CemModelParser.parse("test", model(
                "\"scale\":2.5,\"translate\":[1,-2,0.25],\"rotate\":[90,0,-45],"
                        + "\"offset\":[0.5,0.5,0.5],"
                        + "\"boxes\":[{\"coordinates\":[1,2,3,4,5,6],\"sizeAdd\":0.5,"
                        + "\"textureOffset\":[8,16]}]"));
        CemPart part = p.models().get(0).customPart();
        assertEquals(2.5f, part.scale(), EPS);
        assertEquals(1.0f, part.translateX(), EPS);
        assertEquals(-2.0f, part.translateY(), EPS);
        assertEquals((float) Math.toRadians(90), part.rotateX(), EPS);
        CemBox box = part.boxes().get(0);
        assertEquals(4.0f, box.width(), EPS);
        assertEquals(0.5f, box.sizeAdd(), EPS);
        assertEquals(8, box.textureOffsetU());
        assertEquals(16, box.textureOffsetV());
    }

    @Test
    void overflowingModelIsSkippedWhileTheRestOfThePackLoads() {
        String good = "{ \"models\": [ { \"part\": \"head\", \"id\": \"h\" } ] }";
        String bad = model("\"scale\":1e39");
        PackResourceSource pack = PackResourceSource.ofMap(Map.of(
                "assets/minecraft/optifine/cem/good.jem", good.getBytes(StandardCharsets.UTF_8),
                "assets/minecraft/optifine/cem/bad.jem", bad.getBytes(StandardCharsets.UTF_8)));
        CemPackScanner.Result res = CemPackScanner.scan(pack);
        assertEquals(Set.of("good"), res.programs().keySet());
        assertEquals(1, res.skipped().size());
        assertTrue(res.skipped().get(0).path().endsWith("bad.jem"));
        assertTrue(res.skipped().get(0).reason().contains("'scale'"),
                res.skipped().get(0).reason());
    }

    @Test
    void aGenuinelyMalformedModelStillRefusesAsBefore() {
        CemParseException e = refused("{\"models\":[7]}");
        assertTrue(e.getMessage().contains("must be a JSON object"), e.getMessage());
    }
}
