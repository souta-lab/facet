package org.soutalab.facet.shader.shaderpack.option.menu;

import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
import org.soutalab.facet.shader.shaderpack.option.values.PendingOptionValues;

import java.util.Objects;

public abstract class OptionMenuOptionElement extends OptionMenuElement {
	public final boolean slider;
	public final OptionMenuContainer container;
	public final String optionId;

	private final OptionValues packAppliedValues;

	public OptionMenuOptionElement(String elementString, OptionMenuContainer container, ShaderProperties shaderProperties, OptionValues packAppliedValues) {
		// The factory always supplies an option id, the pack properties
		// and the applied values; a null id or applied-values table froze
		// unchecked and only surfaced unnamed when the screen drew the
		// row, and a null properties table died unnamed on the slider
		// lookup below. Refuse each by name where the element freezes.
		// A null container stays legal: standalone elements are built
		// without one and nothing here dereferences it.
		Objects.requireNonNull(elementString, "elementString");
		Objects.requireNonNull(shaderProperties, "shaderProperties");
		Objects.requireNonNull(packAppliedValues, "packAppliedValues");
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
