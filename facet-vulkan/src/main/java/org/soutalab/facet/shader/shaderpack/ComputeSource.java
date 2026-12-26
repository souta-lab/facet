package org.soutalab.facet.shader.shaderpack;

import lombok.Getter;
import lombok.Setter;
import org.joml.Vector2f;
import org.joml.Vector3i;

import java.util.Objects;
import java.util.Optional;

public class ComputeSource {
	@Getter private final String name;
	private final String source;
	@Getter private final ProgramSet parent;
	@Getter private final IndirectPointer indirectPointer;
	@Getter @Setter private Vector3i workGroups;
	@Getter @Setter private Vector2f workGroupRelative;

	public ComputeSource(String name, String source, ProgramSet parent) {
		this(name, source, parent, null);
	}

	public ComputeSource(String name, String source, ProgramSet parent, ShaderProperties properties) {
		this.name = Objects.requireNonNull(name, "name");
		this.source = source;
		this.parent = parent;
		this.indirectPointer = properties != null ? lookupIndirectPointer(properties, parent, name) : null;
	}

	/**
	 * The {@code indirect.<pass>} pointer for this compute program: the
	 * dimension-qualified key ({@code world0/composite}) wins over the bare
	 * program name, the same spelling rule the per-program directives in
	 * ProgramDirectives follow.
	 */
	private static IndirectPointer lookupIndirectPointer(ShaderProperties properties, ProgramSet parent, String name) {
		String folder = parent != null ? parent.getFolderName() : null;
		if (folder != null && !folder.isEmpty()) {
			IndirectPointer qualified = properties.getIndirectPointers().get(folder + "/" + name);
			if (qualified != null) {
				return qualified;
			}
		}
		return properties.getIndirectPointers().get(name);
	}

    public Optional<String> getSource() {
		return Optional.ofNullable(source);
	}

    public boolean isValid() {
		return source != null;
	}

    public Optional<ComputeSource> requireValid() {
		if (this.isValid()) {
			return Optional.of(this);
		} else {
			return Optional.empty();
		}
	}
}
