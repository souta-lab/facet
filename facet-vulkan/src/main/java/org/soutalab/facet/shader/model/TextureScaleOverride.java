package org.soutalab.facet.shader.model;

import java.util.Objects;

public class TextureScaleOverride {
	// Frozen at construction: the size fields were public and mutable,
	// so any holder could rewrite a validated size after the fact -
	// an absolute size to zero/negative (returned verbatim by
	// getX/getY, failing only at allocation) or a relative scale to
	// NaN/negative (silently clamped to a 1px buffer) - desyncing
	// the entry from the directive it was parsed from. Readers keep
	// the same field access; only the rewrite is refused. The
	// unused half of each pair stays 0, as before.
	public final float relativeX, relativeY;
	public final int sizeX, sizeY;
	public final boolean isXRelative, isYRelative;

	public TextureScaleOverride(String xValue, String yValue) {
		Objects.requireNonNull(xValue, "xValue");
		Objects.requireNonNull(yValue, "yValue");
		if (xValue.contains(".")) {
			this.relativeX = parseRelative(xValue);
			this.sizeX = 0;
			this.isXRelative = true;
			requirePositive(this.relativeX > 0.0f && Float.isFinite(this.relativeX), xValue);
		} else {
			this.relativeX = 0.0f;
			this.sizeX = parseAbsolute(xValue);
			this.isXRelative = false;
			requirePositive(this.sizeX > 0, xValue);
		}

		if (yValue.contains(".")) {
			this.relativeY = parseRelative(yValue);
			this.sizeY = 0;
			this.isYRelative = true;
			requirePositive(this.relativeY > 0.0f && Float.isFinite(this.relativeY), yValue);
		} else {
			this.relativeY = 0.0f;
			this.sizeY = parseAbsolute(yValue);
			this.isYRelative = false;
			requirePositive(this.sizeY > 0, yValue);
		}
	}

	/**
	 * {@link Float#parseFloat} trims with {@code String.trim} itself, so a
	 * control-padded relative size (FS-GS-RS-US and every other control at
	 * or below space) landed as canonical even though the integer form
	 * ({@link Integer#parseInt}, no trim) and an em-space pad already
	 * refuse. Token whitespace is ASCII: refuse a value whose edges carry
	 * a non-ASCII-whitespace pad after the ASCII trim.
	 */
	private static float parseRelative(String value) {
		// Scan the ASCII-trimmed bounds in place instead of building
		// the trimmed substring copy for every padded spelling:
		// Float.parseFloat trims the ASCII pads itself (its trim
		// strips every character at or below space), and the bounds
		// scan below has already refused any non-ASCII pad at the
		// edges and any non-plain-decimal spelling inside them, so
		// it reads exactly the token the trimmed copy carried.
		int start = 0;
		int end = value.length();
		while (start < end && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}
		if (start < end
				&& (isPad(value.charAt(start))
						|| isPad(value.charAt(end - 1)))) {
			throw new NumberFormatException("padded relative size: " + value);
		}
		if (!isPlainDecimal(value, start, end)) {
			throw new NumberFormatException("not a plain relative size: " + value);
		}
		return Float.parseFloat(value);
	}

	/**
	 * The absolute form is plain digits: {@link Integer#parseInt} alone
	 * would also accept a leading {@code +}, landing {@code +512} as the
	 * canonical size even though the {@code size.buffer} grammar writes
	 * plain digits, like the tile-index and CIT list-index grammars
	 * beside it. A signed or padded spelling is garbled and refuses.
	 */
	private static int parseAbsolute(String value) {
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < '0' || c > '9') {
				throw new NumberFormatException("not a plain absolute size: " + value);
			}
		}
		return Integer.parseInt(value);
	}

	/**
	 * The relative form is a plain decimal: {@link Float#parseFloat}
	 * alone would also accept hex floats ({@code 0x1.0p1}), an
	 * {@code f}/{@code d} suffix ({@code 0.5f}) and a leading {@code +},
	 * landing each as the canonical relative size. Digits with one dot
	 * and an optional decimal exponent only; {@code .5} and {@code 5.}
	 * stay accepted, a sign does not (sizes are positive, refused
	 * below either way).
	 */
	private static boolean isPlainDecimal(String value, int start, int end) {
		int i = start;
		boolean digits = false;
		while (i < end && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
			i++;
			digits = true;
		}
		if (i >= end || value.charAt(i) != '.') {
			return false;
		}
		i++;
		while (i < end && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
			i++;
			digits = true;
		}
		if (!digits) {
			return false;
		}
		if (i < end && (value.charAt(i) == 'e' || value.charAt(i) == 'E')) {
			i++;
			if (i < end && (value.charAt(i) == '+' || value.charAt(i) == '-')) {
				i++;
			}
			boolean exponentDigits = false;
			while (i < end && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
				i++;
				exponentDigits = true;
			}
			if (!exponentDigits) {
				return false;
			}
		}
		return i == end;
	}

	private static boolean isPad(char c) {
		return c <= ' ' || Character.isWhitespace(c);
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n'
				|| c == '\u000b' || c == '\f';
	}

	/** A zero, negative or non-finite size can only fail later at allocation, so refuse it here. */
	private static void requirePositive(boolean valid, String value) {
		if (!valid) {
			throw new IllegalArgumentException("Buffer size must be positive and finite: " + value);
		}
	}

	public int getX(int originalX) {
		if (isXRelative) {
			// A tiny relative size must not truncate to a zero-sized buffer.
			return Math.max(1, (int) (originalX * relativeX));
		} else {
			return sizeX;
		}
	}

	public int getY(int originalY) {
		if (isYRelative) {
			return Math.max(1, (int) (originalY * relativeY));
		} else {
			return sizeY;
		}
	}
}
