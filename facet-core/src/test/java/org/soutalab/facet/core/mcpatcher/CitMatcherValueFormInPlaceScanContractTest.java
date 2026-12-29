package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CIT {@code nbt.*} value forms are dispatched on their bounds in the
 * original string instead of copied out from behind the {@code !}
 * negation and again from behind the {@code exists:}/{@code pattern:}/
 * {@code ipattern:}/{@code range:} prefix on every evaluation. The
 * rulings must stay exactly as the copying dispatch had them: ASCII
 * case-insensitive prefixes only (Unicode lookalikes stay plain
 * values), {@code exists:} bodies exactly true/false, refusal
 * messages naming the body as written, and plain values matching
 * exactly behind a negation.
 */
class CitMatcherValueFormInPlaceScanContractTest {

    @Test
    void existsBoundsKeepTheirRulings() {
        Map<String, Object> nbt = Map.of("n", 5);
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "exists:true"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "!EXISTS:FALSE"));
        assertFalse(CitMatcher.nbtConditionMatches(nbt, "n", "!exists:true"));
        assertTrue(CitMatcher.nbtConditionMatches(Map.of(), "n", "!exists:true"));
        assertFalse(CitMatcher.nbtConditionMatches(nbt, "n", "exists:yes"));
        assertEquals("invalid exists (yes)", CitMatcher.nbtValueRefusal("!exists:yes"));
        assertEquals("invalid exists ()", CitMatcher.nbtValueRefusal("exists:"));
        assertNull(CitMatcher.nbtValueRefusal("!Exists:False"));
        // A long-s prefix is a plain mistyped value, never the form.
        assertNull(CitMatcher.nbtValueRefusal("exiſts:yes"));
        assertTrue(CitMatcher.nbtConditionMatches(
                Map.of("n", "exiſts:true"), "n", "exiſts:true"));
    }

    @Test
    void patternAndRangeBoundsKeepTheirRulings() {
        Map<String, Object> nbt = Map.of("n", 5, "name", "Excalibur");
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "name", "pattern:Ex*bur"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "name", "!PATTERN:Dur*"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "name", "ipattern:ex*BUR"));
        assertFalse(CitMatcher.nbtConditionMatches(nbt, "name", "!ipattern:ex*bur"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "range:1-10 20-30"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "!range:(-9)-(-5)"));
        assertFalse(CitMatcher.nbtConditionMatches(nbt, "n", "range:6-"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "raw:pattern:?"));
        assertFalse(CitMatcher.nbtConditionMatches(nbt, "n", "!raw:ipattern:?"));
        assertEquals("invalid range (5-3)", CitMatcher.nbtValueRefusal("!range:5-3"));
        assertEquals("invalid range ()", CitMatcher.nbtValueRefusal("range:"));
        assertNull(CitMatcher.nbtValueRefusal("!Range:(-9)-(-5) 5-"));
    }

    @Test
    void plainAndRawBoundsKeepTheirRulings() {
        Map<String, Object> nbt = Map.of("n", 5, "name", "Excalibur");
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "name", "Excalibur"));
        assertFalse(CitMatcher.nbtConditionMatches(nbt, "name", "!Excalibur"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "name", "!Durandal"));
        assertTrue(CitMatcher.nbtConditionMatches(Map.of("n", ""), "n", ""));
        assertFalse(CitMatcher.nbtConditionMatches(Map.of("n", ""), "n", "!"));
        assertTrue(CitMatcher.nbtConditionMatches(Map.of("n", "x"), "n", "!"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "raw:5"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "!raw:5s"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "name", "regex:Ex.*bur"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "name", "!iregex:dur.*"));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "n", "raw:regex:[0-9]"));
    }

    @Test
    void refusalMessagesNameTheBodyAsWritten() {
        assertEquals("raw:range: values are not supported",
                CitMatcher.nbtValueRefusal("!raw:range:1-5"));
        assertEquals("raw:EXISTS: values are not supported",
                CitMatcher.nbtValueRefusal("raw:EXISTS:true"));
        assertEquals("invalid raw (pattern:)",
                CitMatcher.nbtValueRefusal("raw:pattern:"));
        assertEquals("invalid raw (ipattern:)",
                CitMatcher.nbtValueRefusal("!raw:ipattern:"));
        assertEquals("invalid raw (regex:)",
                CitMatcher.nbtValueRefusal("raw:regex:"));
        assertEquals("invalid raw ()", CitMatcher.nbtValueRefusal("raw:"));
        assertEquals("invalid raw ({n})", CitMatcher.nbtValueRefusal("!raw:{n}"));
        assertNull(CitMatcher.nbtValueRefusal("raw:pattern:*"));
        assertNull(CitMatcher.nbtValueRefusal("!raw:iregex:[0-9]+"));
        assertTrue(CitMatcher.nbtValueRefusal("regex:[").startsWith("invalid regex ("));
        assertTrue(CitMatcher.nbtValueRefusal("!raw:regex:[").startsWith("invalid regex ("));
        assertNull(CitMatcher.nbtValueRefusal(null));
        assertNull(CitMatcher.nbtValueRefusal("!"));
    }

    /**
     * Generated spellings against the pre-change copying dispatch as
     * oracle: cut the negation and prefix out with substring, then
     * apply the same exists/pattern/range/plain rulings.
     */
    @Test
    void generatedSpellingsMatchTheCopyingDispatch() {
        List<Map<String, Object>> nbts = List.of(
                Map.of("n", 5), Map.of("n", -7), Map.of("n", "Excalibur"),
                Map.of("n", ""), Map.of());
        String[] forms = {
            "exists:true", "EXISTS:FALSE", "Exists:True", "exists:yes", "exists:",
            "pattern:Ex*", "PATTERN:?xcalibur", "pattern:*", "pattern:",
            "range:1-10", "Range:(-9)-(-5) 0-100", "range:5-", "range:5-3",
            "range:", "range: 5 ", "Excalibur", "5", "-7", "", "exiſts:true",
            "pattern", "range", "exists", "!", "!!exists:true",
        };
        int checked = 0;
        for (String form : forms) {
            for (String expected : new String[]{form, "!" + form}) {
                assertEquals(copyingRefusal(expected),
                        CitMatcher.nbtValueRefusal(expected), expected);
                for (Map<String, Object> nbt : nbts) {
                    assertEquals(copyingMatches(nbt, expected),
                            CitMatcher.nbtConditionMatches(nbt, "n", expected),
                            expected + " vs " + nbt);
                    checked++;
                }
            }
        }
        assertEquals(250, checked);
    }

    private static boolean asciiPrefix(String s, String prefix) {
        if (s.length() < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            char a = s.charAt(i);
            char b = prefix.charAt(i);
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

    private static String copyingRefusal(String expected) {
        String want = expected.startsWith("!") ? expected.substring(1) : expected;
        if (asciiPrefix(want, "range:")
                && CitMatcher.parseRange(want.substring("range:".length())) == null) {
            return "invalid range (" + want.substring("range:".length()) + ")";
        }
        if (asciiPrefix(want, "exists:")) {
            String body = want.substring("exists:".length());
            if (!body.equalsIgnoreCase("true") && !body.equalsIgnoreCase("false")
                    || body.chars().anyMatch(c -> c > 127)) {
                return "invalid exists (" + body + ")";
            }
        }
        return null;
    }

    private static boolean copyingMatches(Map<String, Object> nbt, String expected) {
        if (copyingRefusal(expected) != null) {
            return false;
        }
        boolean negate = expected.startsWith("!");
        String want = negate ? expected.substring(1) : expected;
        Object value = nbt.get("n");
        if (asciiPrefix(want, "exists:")) {
            boolean wanted = want.substring("exists:".length()).equalsIgnoreCase("true");
            return negate != ((value != null) == wanted);
        }
        boolean any = false;
        if (value != null) {
            String actual = value instanceof Number number
                    ? Long.toString(number.longValue()) : String.valueOf(value);
            if (asciiPrefix(want, "pattern:")) {
                any = CitMatcher.globMatches(want.substring("pattern:".length()), actual);
            } else if (asciiPrefix(want, "range:")) {
                List<long[]> ranges = CitMatcher.parseRange(want.substring("range:".length()));
                any = value instanceof Number number && ranges != null
                        && ranges.stream().anyMatch(r ->
                                number.longValue() >= r[0] && number.longValue() <= r[1]);
            } else {
                any = actual.equals(want);
            }
        }
        return negate != any;
    }
}
