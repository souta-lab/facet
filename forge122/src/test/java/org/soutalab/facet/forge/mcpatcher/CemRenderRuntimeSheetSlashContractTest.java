package org.soutalab.facet.forge.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * {@link CemRenderRuntime#sheetSlash} must rule exactly as the old
 * remainder-cutting body did: the domain is the run between
 * {@code assets/} and the first later slash, the path is everything
 * after that slash, and an empty domain or empty path refuses.
 */
class CemRenderRuntimeSheetSlashContractTest {

    /** The old body's ruling, restated as an oracle: domain/path or null. */
    private static String[] oracle(String sheet) {
        if (sheet == null || !sheet.startsWith("assets/")) {
            return null;
        }
        String rest = sheet.substring("assets/".length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1) {
            return null;
        }
        return new String[] {rest.substring(0, slash), rest.substring(slash + 1)};
    }

    @Test
    void acceptedSheetsCutTheSameDomainAndPath() {
        String[] sheets = {
            "assets/minecraft/textures/entity/sheep/sheep.png",
            "assets/mymod/a.png",
            "assets/a/b",
            "assets/a/b/c/d.png",
            "assets/a//b.png",
            "assets//a/b.png",
            "assets/a/b/",
            "assets/\u00e9/\u7f8a.png",
        };
        for (String sheet : sheets) {
            int slash = CemRenderRuntime.sheetSlash(sheet);
            String[] expected = oracle(sheet);
            assertEquals(expected == null, slash < 0, sheet);
            if (expected != null) {
                assertEquals(expected[0], sheet.substring("assets/".length(), slash), sheet);
                assertEquals(expected[1], sheet.substring(slash + 1), sheet);
            }
        }
    }

    @Test
    void refusedSheetsStayRefused() {
        String[] sheets = {
            null,
            "",
            "assets",
            "assets/",
            "assets//",
            "assets/a",
            "assets/a/",
            "assets//b.png",
            "textures/entity/sheep.png",
            "Assets/minecraft/a.png",
            "xassets/minecraft/a.png",
            "/assets/minecraft/a.png",
        };
        for (String sheet : sheets) {
            assertEquals(-1, CemRenderRuntime.sheetSlash(sheet), String.valueOf(sheet));
            assertEquals(null, oracle(sheet), String.valueOf(sheet));
        }
    }
}
