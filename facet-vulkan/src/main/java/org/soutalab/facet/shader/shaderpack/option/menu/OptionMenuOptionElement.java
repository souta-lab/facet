package org.soutalab.facet.shader.shaderpack.option.menu;

import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
import org.soutalab.facet.shader.shaderpack.option.values.PendingOptionValues;

public abstract class OptionMenuOptionElement extends OptionMenuElement {
	public final boolean slider;
	public final OptionMenuContainer container;
	public final String optionId;

	private final OptionValues packAppliedValues;

	public OptionMenuOptionElement(String elementString, OptionMenuContainer container, ShaderProperties shaderProperties, OptionValues packAppliedValues) {
		this.slider = shaderProperties.isSliderOption(elementString);
		this.container = container;
		this.optionId = elementString;
		this.packAppliedValues = packAppliedValues;
	}

	/**
	 * @return the {@link OptionValues} currently in use by the shader pack
	 */
	public OptionValues getAppliedOptionValues() {
		return packAppliedValues;
	}

	/**
	 * @param pendingValues values currently pending application, owned by the
	 * runtime's pack-options flow (the Iris facade queue in the original design;
	 * wiring it up belongs to the pack runtime, not this option model)
	 * @return an {@link OptionValues} that also contains values currently
	 * pending application. A lazy view: the screen asks for it per element per
	 * frame, and a materialized copy costs O(option count) each time.
	 */
	public PendingOptionValues getPendingOptionValues(java.util.Map<String, String> pendingValues) {
		return new PendingOptionValues(getAppliedOptionValues(), pendingValues);
	}
}
