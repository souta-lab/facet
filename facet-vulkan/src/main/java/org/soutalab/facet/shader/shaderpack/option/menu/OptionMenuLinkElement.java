package org.soutalab.facet.shader.shaderpack.option.menu;

import java.util.Objects;

public class OptionMenuLinkElement extends OptionMenuElement {
	public final String targetScreenId;

	public OptionMenuLinkElement(String targetScreenId) {
		this.targetScreenId = Objects.requireNonNull(targetScreenId, "targetScreenId");
	}
}
