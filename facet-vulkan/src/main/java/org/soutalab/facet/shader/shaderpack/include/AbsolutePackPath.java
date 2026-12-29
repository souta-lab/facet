package org.soutalab.facet.shader.shaderpack.include;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

// TODO: Write tests for this
public class AbsolutePackPath {
	private final String path;

	private AbsolutePackPath(String absolute) {
		this.path = absolute;
	}

	public static AbsolutePackPath fromAbsolutePath(String absolutePath) {
		return new AbsolutePackPath(normalizeAbsolutePath(absolutePath));
	}

	public Optional<AbsolutePackPath> parent() {
		if (path.equals("/")) {
			return Optional.empty();
		}

		int lastSlash = path.lastIndexOf('/');
		if (lastSlash <= 0) {
			return Optional.of(new AbsolutePackPath("/"));
		}

		return Optional.of(new AbsolutePackPath(path.substring(0, lastSlash)));
	}

	public AbsolutePackPath resolve(String path) {
		// Windows-authored packs spell includes with backslashes
		// ("..\lib\common.glsl"); fold them onto '/' so both spellings
		// are one path and ".." segments normalise (and clamp at the
		// pack root) instead of staying a literal segment that only
		// the host filesystem would interpret.
		path = path.replace('\\', '/');

		if (path.startsWith("/")) {
			return fromAbsolutePath(path);
		}

		String merged;

		if (!this.path.endsWith("/") && !path.startsWith("/")) {
			merged = this.path + "/" + path;
		} else {
			merged = this.path + path;
		}

		return fromAbsolutePath(merged);
	}

	public Path resolved(Path root) {
		if (path.equals("/")) {
			return root;
		}

		return root.resolve(path.substring(1));
	}

	private static String normalizeAbsolutePath(String path) {
		path = path.replace('\\', '/');

		if (!path.startsWith("/")) {
			throw new IllegalArgumentException("Not an absolute path: " + path);
		}

		// Scan the segments in place: the split this replaces compiled
		// Pattern.quote("/") and allocated the segment array plus every
		// segment string on each normalisation. Empty and "." segments
		// drop, ".." pops the last kept segment (clamped at the root),
		// and kept segments append from their bounds, so the result is
		// the split's exactly.
		StringBuilder normalized = new StringBuilder();
		int start = 0;
		while (start <= path.length()) {
			int slash = path.indexOf('/', start);
			int end = slash < 0 ? path.length() : slash;
			int length = end - start;
			if (length == 2 && path.charAt(start) == '.'
					&& path.charAt(start + 1) == '.') {
				int lastSlash = normalized.lastIndexOf("/");
				if (lastSlash >= 0) {
					normalized.setLength(lastSlash);
				}
			} else if (length > 0
					&& !(length == 1 && path.charAt(start) == '.')) {
				normalized.append('/');
				normalized.append(path, start, end);
			}
			if (slash < 0) {
				break;
			}
			start = slash + 1;
		}

		return normalized.isEmpty() ? "/" : normalized.toString();
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) return true;
		if (o == null || getClass() != o.getClass()) return false;
		AbsolutePackPath that = (AbsolutePackPath) o;
		return Objects.equals(path, that.path);
	}

	@Override
	public int hashCode() {
		return Objects.hash(path);
	}

	@Override
	public String toString() {
		return "AbsolutePackPath {" + getPathString() + "}";
	}

	public String getPathString() {
		return path;
	}
}
