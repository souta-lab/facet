package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * {@link TileRef#expand} scans each {@code tiles=} token in place
 * instead of copying it through {@code asciiTrim} and the backslash
 * {@code replace}, then copying the prefixed forms out of
 * {@code resolveName}/{@code optifineRoot} with {@code substring}
 * only to concatenate them back. Trim bounds on the raw token,
 * backslash read as a separator where it sits, and the resolved
 * path built once from those bounds. The rulings are the pre-change
 * ones exactly - the copying form below is the oracle - including
 * ASCII-only pads and special-token case, backslash spellings of
 * every prefix, traversal refusal, and the case-insensitive
 * {@code .png} extension. Pack-load rule parsing, below per-PR
 * percentile resolution; no frame-time claim.
 */
class TileRefExpandInPlaceScanContractTest {

    private static final String DIR = "assets/minecraft/optifine/ctm/glass";
    private static final String ROOT = "assets/minecraft";

    @Test
    void pinnedFormsKeepTheirRulings() {
        assertEquals(List.of(), TileRef.expand(List.of("", "  ", "\t"), DIR, ROOT));
        assertEquals(List.of(TileRef.SKIP_REF, TileRef.DEFAULT_REF),
                TileRef.expand(List.of(" <SKIP> ", "\t<Default>\n"), DIR, ROOT));
        // A long-s spelling is a named tile, not the SKIP marker.
        assertEquals(DIR + "/\u017Fkip.png", onlyPath("\u017Fkip"));
        assertEquals(DIR + "/glass.png", onlyPath("  glass  "));
        assertEquals(DIR + "/glass.PNG", onlyPath("glass.PNG"));
        assertEquals(DIR + "/glass", onlyPath("./glass"));
        assertEquals(DIR + "/glass", onlyPath(".\\glass"));
        assertEquals(DIR + "/glass.png", onlyPath("././glass.png"));
        assertEquals(DIR + "/", onlyPath("./"));
        assertEquals(ROOT + "/optifine/ctm/glass.png", onlyPath("~/ctm/glass.png"));
        assertEquals(ROOT + "/optifine/ctm/glass.png", onlyPath("~\\ctm\\glass.png"));
        assertEquals(ROOT + "/textures/glass.png", onlyPath("/textures/glass.png"));
        assertEquals(ROOT + "/textures/glass.png", onlyPath("\\\\textures\\glass.png"));
        assertEquals(ROOT + "/textures/glass.png", onlyPath("textures\\glass.png"));
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("..\\glass.png"), DIR, ROOT));
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("./../glass.png"), DIR, ROOT));
        // A non-breaking-space pad does not trim; it is part of the name.
        assertEquals(DIR + "/\u00A0glass.png", onlyPath("\u00A0glass"));
        // The optifine root keeps the pack's spelling, and a directory
        // outside it falls back to the namespace root.
        assertEquals(ROOT + "/OptiFine/ctm/glass.png",
                TileRef.expand(List.of("~/ctm/glass.png"),
                        ROOT + "/OptiFine/ctm/glass", ROOT).get(0).path());
        assertEquals(ROOT + "/ctm/glass.png",
                TileRef.expand(List.of("~/ctm/glass.png"),
                        ROOT + "/other/ctm/glass", ROOT).get(0).path());
        assertEquals(ROOT + "/mcpatcher/ctm/glass.png",
                TileRef.expand(List.of("~/ctm/glass.png"),
                        ROOT + "/mcpatcher/ctm/glass", ROOT).get(0).path());
    }

    @Test
    void randomizedTokensMatchCopyingOracle() {
        String[] pieces = {"glass", "pane", ".png", ".PNG", ".", "/", "\\",
                "./", ".\\", "~/", "~\\", "..", "<skip>", "<SKIP>", "skip",
                "default", "null", " ", "\t", "\u00A0", "\u017Fkip", "1", "1-3",
                "-", "~", "ctm", "textures", "\u0001", "optifine"};
        String[] dirs = {DIR, ROOT + "/OptiFine/ctm", ROOT + "/mcpatcher",
                ROOT + "/other", ROOT, ROOT + "/", "elsewhere/optifine/ctm"};
        Random random = new Random(0x71E6L);
        for (int run = 0; run < 800; run++) {
            List<String> tokens = new ArrayList<>();
            int count = 1 + random.nextInt(3);
            for (int i = 0; i < count; i++) {
                StringBuilder token = new StringBuilder();
                int parts = 1 + random.nextInt(4);
                for (int j = 0; j < parts; j++) {
                    token.append(pieces[random.nextInt(pieces.length)]);
                }
                tokens.add(token.toString());
            }
            String dir = dirs[random.nextInt(dirs.length)];
            assertEquals(oracleExpand(tokens, dir, ROOT),
                    TileRef.expand(tokens, dir, ROOT),
                    tokens + " in " + dir);
        }
    }

    private static String onlyPath(String token) {
        return TileRef.expand(List.of(token), DIR, ROOT).get(0).path();
    }

    // ---- Pre-change copying form, as oracle. ----

    private static List<TileRef> oracleExpand(List<String> tokens,
            String propertiesDir, String assetsRoot) {
        List<TileRef> out = new ArrayList<>();
        for (String raw : tokens) {
            String t = TileRange.asciiTrim(raw).replace('\\', '/');
            if (t.isEmpty()) {
                continue;
            }
            if (asciiEqualsIgnoreCase("<skip>", t)
                    || asciiEqualsIgnoreCase("skip", t)
                    || asciiEqualsIgnoreCase("<null>", t)
                    || asciiEqualsIgnoreCase("null", t)) {
                out.add(TileRef.SKIP_REF);
                continue;
            }
            if (asciiEqualsIgnoreCase("<default>", t)
                    || asciiEqualsIgnoreCase("default", t)) {
                out.add(TileRef.DEFAULT_REF);
                continue;
            }
            int[] range = oracleNumericRange(t);
            if (range != null
                    && Math.abs((long) range[1] - (long) range[0]) > 65_536L) {
                out.add(TileRef.SKIP_REF);
                continue;
            }
            if (range != null) {
                int step = range[1] >= range[0] ? 1 : -1;
                for (int n = range[0]; ; n += step) {
                    out.add(TileRef.sprite(propertiesDir + "/" + n + ".png"));
                    if (n == range[1]) {
                        break;
                    }
                }
                continue;
            }
            String resolved = oracleResolveName(t, propertiesDir, assetsRoot);
            out.add(hasTraversalSegment(resolved)
                    ? TileRef.SKIP_REF : TileRef.sprite(resolved));
        }
        return List.copyOf(out);
    }

    private static int[] oracleNumericRange(String t) {
        int dash = t.indexOf('-', 1);
        try {
            if (dash > 0) {
                return new int[]{
                        TileRange.parseTileIndex(
                                TileRange.asciiTrim(t.substring(0, dash))),
                        TileRange.parseTileIndex(
                                TileRange.asciiTrim(t.substring(dash + 1)))};
            }
            int single = TileRange.parseTileIndex(t);
            return new int[]{single, single};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String oracleResolveName(String token,
            String propertiesDir, String assetsRoot) {
        if (token.startsWith("./")) {
            String rest = token;
            while (rest.startsWith("./")) {
                rest = rest.substring(2);
            }
            return propertiesDir + "/" + rest;
        }
        if (token.startsWith("~/")) {
            return oracleOptifineRoot(propertiesDir, assetsRoot)
                    + "/" + token.substring(2);
        }
        if (token.startsWith("/")) {
            int start = 0;
            while (start < token.length() && token.charAt(start) == '/') {
                start += 1;
            }
            return assetsRoot + "/" + token.substring(start);
        }
        if (token.contains("/")) {
            return assetsRoot + "/" + token;
        }
        boolean hasPngExtension = token.length() >= 4
                && token.regionMatches(true, token.length() - 4, ".png", 0, 4);
        return propertiesDir + "/" + (hasPngExtension ? token : token + ".png");
    }

    private static String oracleOptifineRoot(String propertiesDir,
            String assetsRoot) {
        String prefix = assetsRoot + "/";
        if (propertiesDir.startsWith(prefix)) {
            String rest = propertiesDir.substring(prefix.length());
            int slash = rest.indexOf('/');
            String segment = slash >= 0 ? rest.substring(0, slash) : rest;
            if (asciiEqualsIgnoreCase("optifine", segment)
                    || asciiEqualsIgnoreCase("mcpatcher", segment)) {
                return prefix + segment;
            }
        }
        return assetsRoot;
    }

    private static boolean hasTraversalSegment(String path) {
        int start = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i == path.length() || path.charAt(i) == '/'
                    || path.charAt(i) == '\\') {
                if (i - start == 2 && path.charAt(start) == '.'
                        && path.charAt(start + 1) == '.') {
                    return true;
                }
                start = i + 1;
            }
        }
        return false;
    }

    private static boolean asciiEqualsIgnoreCase(String expected, String value) {
        if (expected.length() != value.length()) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            char a = expected.charAt(i);
            char b = value.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a += 'a' - 'A';
            }
            if (b >= 'A' && b <= 'Z') {
                b += 'a' - 'A';
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }
}
