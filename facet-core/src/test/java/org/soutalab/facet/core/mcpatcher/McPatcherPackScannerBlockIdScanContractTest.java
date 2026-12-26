package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code filenameNumericId} runs for every scanned properties path at
 * pack load. It used to copy the file name and the digit span out of
 * the path and stream the digits through {@code chars()} before
 * parsing, so every non-numeric rule file paid two copies and a stream
 * pipeline. The check is now an in-place span scan; the rulings are
 * unchanged: any ASCII case of {@code block<N>.properties} resolves,
 * leading zeros parse, overflow and every non-ASCII-digit or
 * Unicode-fold spelling stay unrecognised.
 */
class McPatcherPackScannerBlockIdScanContractTest {

    /** The pre-change implementation, kept as the oracle. */
    private static Integer oracle(String propertiesPath) {
        String file = propertiesPath.substring(propertiesPath.lastIndexOf('/') + 1);
        if (file.length() >= "block".length()
                && asciiEqualsIgnoreCase(file.substring(0, "block".length()), "block")
                && hasPropertiesExtension(file)) {
            String digits = file.substring("block".length(),
                    file.length() - ".properties".length());
            if (!digits.isEmpty() && digits.chars().allMatch(c -> c >= '0' && c <= '9')) {
                try {
                    return Integer.parseInt(digits);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static boolean hasPropertiesExtension(String fileName) {
        return fileName.length() >= ".properties".length()
                && asciiEqualsIgnoreCase(
                        fileName.substring(fileName.length() - ".properties".length()),
                        ".properties");
    }

    private static boolean asciiEqualsIgnoreCase(String segment, String known) {
        if (segment.length() != known.length()) {
            return false;
        }
        for (int i = 0; i < known.length(); i++) {
            char a = segment.charAt(i);
            char b = known.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a = (char) (a + ('a' - 'A'));
            }
            if (b >= 'A' && b <= 'Z') {
                b = (char) (b + ('a' - 'A'));
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    @Test
    void fixedPathsKeepTheirRulings() {
        String[] cases = {
                "", "block20.properties", "BLOCK20.properties", "Block0.properties",
                "assets/minecraft/mcpatcher/ctm/glass/block20.properties",
                "block.properties", "block00020.properties",
                "block00000000000000000000020.properties",
                "block2147483647.properties", "block2147483648.properties",
                "block99999999999999999999.properties",
                "block00000000002147483648.properties",
                "block+20.properties", "block-20.properties", "block 20.properties",
                "block20 .properties", "block2a.properties", "blocks20.properties",
                "block_20.properties", "block20.PROPERTIES", "block20.Properties",
                "block20.propertie", "block20.propertiesx", "block20.properties/",
                "block20.properties/x", "x/block20.properties",
                "bloc\u212a20.properties", "block\u0662\u0660.properties",
                "block20.propert\u0131es", "block20.propertie\u017f",
                "rule.properties", ".properties", "block20", "/",
                "a/block7.properties", "block7.properties/block8.properties",
        };
        for (String path : cases) {
            assertEquals(oracle(path), McPatcherPackScanner.filenameNumericId(path),
                    "path: '" + path + "'");
        }
    }

    @Test
    void randomizedPathsMatchTheOracle() {
        String alphabet = "blockBLOCK0123456789/.propertiesPROPERTIES_+- \u212a\u0660";
        Random random = new Random(0x340L);
        for (int trial = 0; trial < 400; trial++) {
            int length = random.nextInt(32);
            StringBuilder path = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                path.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            // Half the trials get a plausible tail so the digit scan
            // itself, not just the prefix/extension refusal, is compared.
            if (trial % 2 == 0) {
                path.append(random.nextInt(100000)).append(".properties");
            }
            String spelling = path.toString();
            assertEquals(oracle(spelling),
                    McPatcherPackScanner.filenameNumericId(spelling),
                    "path: '" + spelling + "'");
        }
    }
}
