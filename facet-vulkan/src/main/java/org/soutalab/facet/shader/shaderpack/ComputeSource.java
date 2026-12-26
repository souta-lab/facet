package org.soutalab.facet.shader.shaderpack;

import lombok.Getter;
import org.joml.Vector2f;
import org.joml.Vector3i;

import java.util.Objects;
import java.util.Optional;

public class ComputeSource {
	@Getter private final String name;
	private final String source;
	@Getter private final ProgramSet parent;
	@Getter private final IndirectPointer indirectPointer;
	@Getter private Vector3i workGroups;
	@Getter private Vector2f workGroupRelative;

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

	/**
	 * The directive parser only ever stores positive work-group counts
	 * and finite positive relative scales, refusing anything else
	 * log-and-drop; refuse the same shapes here, naming the field, so
	 * a direct set cannot freeze a dispatch shape the compiler would
	 * silently drop to the relative or cover form. The vector is
	 * copied in, so later mutation of the caller's vector cannot
	 * desync the stored shape. Unset (null) stays the no-directive
	 * spelling the fields start in; clearing through the setter is
	 * not a shape any caller uses.
	 */
	public void setWorkGroups(Vector3i workGroups) {
		Objects.requireNonNull(workGroups, "workGroups");
		if (workGroups.x <= 0 || workGroups.y <= 0 || workGroups.z <= 0) {
			throw new IllegalArgumentException("workGroups counts must be positive: "
					+ workGroups.x + ", " + workGroups.y + ", " + workGroups.z);
		}
		this.workGroups = new Vector3i(workGroups);
	}

	public void setWorkGroupRelative(Vector2f workGroupRelative) {
		Objects.requireNonNull(workGroupRelative, "workGroupRelative");
		if (!Float.isFinite(workGroupRelative.x) || !Float.isFinite(workGroupRelative.y)
				|| workGroupRelative.x <= 0.0f || workGroupRelative.y <= 0.0f) {
			throw new IllegalArgumentException("workGroupRelative scales must be finite and positive: "
					+ workGroupRelative.x + ", " + workGroupRelative.y);
		}
		this.workGroupRelative = new Vector2f(workGroupRelative);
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
