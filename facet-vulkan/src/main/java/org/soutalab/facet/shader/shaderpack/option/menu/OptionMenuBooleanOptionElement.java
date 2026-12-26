package org.soutalab.facet.shader.shaderpack.option.menu;

import java.util.Objects;

import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.option.BooleanOption;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;

public class OptionMenuBooleanOptionElement extends OptionMenuOptionElement {
	public final BooleanOption option;

	public OptionMenuBooleanOptionElement(String elementString, OptionMenuContainer container, ShaderProperties shaderProperties, OptionValues values, BooleanOption option) {
		super(elementString, container, shaderProperties, values);
		// The screen dereferences option unconditionally when it draws
		// or clicks the row, and the menu factory only builds this
		// element from a merged option whose own option is already
		// refused null: a null here would freeze unchecked and die
		// unnamed at draw time, so refuse it by name where it freezes.
		this.option = Objects.requireNonNull(option, "option");
	}
}
