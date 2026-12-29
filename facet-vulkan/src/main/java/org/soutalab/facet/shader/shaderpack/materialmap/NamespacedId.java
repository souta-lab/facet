package org.soutalab.facet.shader.shaderpack.materialmap;

import java.util.Objects;

/**
 * A pack-declared identifier, normalised the way the registry names it:
 * registry ids are lowercase and an empty namespace means {@code minecraft}
 * (the {@code ResourceLocation} spelling), so {@code Minecraft:Stone},
 * {@code STONE} and {@code :stone} are all the one id {@code minecraft:stone}.
 * Storing the pack spelling verbatim made those entries dead keys in the
 * block/item/entity/render-type maps, and {@code Minecraft:zombie} also
 * missed the entity-flattening augmentation's exact namespace check.
 */
public class NamespacedId {
	private final String namespace;
	private final String name;

	public NamespacedId(String combined) {
		// The common pack spelling already names the default namespace
		// exactly (or leaves it empty), and both normalise to the
		// "minecraft" constant: take it directly instead of substringing
		// the namespace out and rescanning it for uppercase on every id
		// parsed at pack load. Any other namespace spelling (mixed case
		// included) takes the general path below unchanged.
		if (combined.startsWith("minecraft:")) {
			namespace = "minecraft";
			name = normalise(combined.substring("minecraft:".length()));
			return;
		}
		if (combined.startsWith(":")) {
			namespace = "minecraft";
			name = normalise(combined.substring(1));
			return;
		}

		int colonIdx = combined.indexOf(':');

		if (colonIdx == -1) {
			namespace = "minecraft";
			name = normalise(combined);
		} else {
			namespace = normaliseNamespace(combined.substring(0, colonIdx));
			name = normalise(combined.substring(colonIdx + 1));
		}
	}

	public NamespacedId(String namespace, String name) {
		this.namespace = normaliseNamespace(Objects.requireNonNull(namespace));
		this.name = normalise(Objects.requireNonNull(name));
	}

	private static String normaliseNamespace(String namespace) {
		String normalised = normalise(namespace);
		return normalised.isEmpty() ? "minecraft" : normalised;
	}

	// ASCII-only lowercasing: String.toLowerCase also folds Unicode
	// case, so a Kelvin-sign spelling (minecraft:boo\u212A) landed as
	// the plain registry id instead of staying a differing name like
	// other Unicode spellings.
	private static String normalise(String part) {
		StringBuilder out = null;
		for (int i = 0; i < part.length(); i++) {
			char c = part.charAt(i);
			if (c >= 'A' && c <= 'Z') {
				if (out == null) {
					out = new StringBuilder(part);
				}
				out.setCharAt(i, (char) (c + ('a' - 'A')));
			}
		}
		return out == null ? part : out.toString();
	}

	public String getNamespace() {
		return namespace;
	}

	public String getName() {
		return name;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}

		if (o == null || getClass() != o.getClass()) {
			return false;
		}

		NamespacedId that = (NamespacedId) o;

		return namespace.equals(that.namespace) && name.equals(that.name);
	}

	@Override
	public int hashCode() {
		// Bit-identical to Objects.hash(namespace, name) (31 * (31 + ns) + name)
		// without the per-call Object[] the varargs form allocates: this hash
		// runs on every material-map lookup, several times per frame.
		return 31 * (31 + namespace.hashCode()) + name.hashCode();
	}

	@Override
	public String toString() {
		return "NamespacedId{" +
				"namespace='" + namespace + '\'' +
				", name='" + name + '\'' +
				'}';
	}
}
