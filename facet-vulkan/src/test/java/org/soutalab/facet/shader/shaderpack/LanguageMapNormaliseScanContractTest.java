package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Perf seat under #1822: {@code normaliseLanguage} chained an ASCII trim
 * copy, an ASCII-lowercase rebuild and a hyphen {@code replace} rebuild
 * on every translation lookup and every {@code .lang} file at load. The
 * single-pass scan must rule exactly as that chain did — ASCII
 * whitespace trimmed, ASCII letters folded, {@code -} read as
 * {@code _}, everything else (Kelvin sign, controls, em spaces) left
 * differing — and hand an already canonical code back untouched.
 */
class LanguageMapNormaliseScanContractTest {

	/** The pre-change chain, kept as the oracle. */
	private static String oracle(String language) {
		return asciiLowerCase(asciiTrim(language)).replace('-', '_');
	}

	private static String asciiLowerCase(String value) {
		StringBuilder lowered = null;
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				if (lowered == null) {
					lowered = new StringBuilder(value);
				}
				lowered.setCharAt(i, (char) (c + ('a' - 'A')));
			}
		}
		return lowered == null ? value : lowered.toString();
	}

	private static String asciiTrim(String value) {
		int start = 0;
		int end = value.length();
		while (start < end && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}
		return value.substring(start, end);
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
	}

	@Test
	void pinnedSpellingsMatchTheChain() {
		String[] pinned = {
				"en_us", "EN_US", "en-us", "EN-us", " en_us ", "\tEN-US\r\n", "", "   ",
				"-", "--", "a-b-c", "u\u212A_ua", "UK_UA", "\u0001en_us\u0001",
				"\u2003en_us\u2003", "en us", "eN-Us-x", "123-ABC", "z", "Z", "_-_-",
		};
		for (String language : pinned) {
			assertEquals(oracle(language), LanguageMap.normaliseLanguage(language), language);
		}
		assertEquals("en_us", LanguageMap.normaliseLanguage(" EN-us "));
		assertEquals("u\u212A_ua", LanguageMap.normaliseLanguage("U\u212A-UA"));
		String canonical = "en_us";
		assertSame(canonical, LanguageMap.normaliseLanguage(canonical));
	}

	@Test
	void randomizedSpellingsMatchTheChain() {
		char[] alphabet = "abzABZ09-_ \t\r\n\u000B\f\u0001\u2003\u212A.".toCharArray();
		Random random = new Random(343);
		for (int trial = 0; trial < 400; trial++) {
			int length = random.nextInt(14);
			StringBuilder language = new StringBuilder(length);
			for (int i = 0; i < length; i++) {
				language.append(alphabet[random.nextInt(alphabet.length)]);
			}
			String input = language.toString();
			assertEquals(oracle(input), LanguageMap.normaliseLanguage(input), input);
		}
	}
}
