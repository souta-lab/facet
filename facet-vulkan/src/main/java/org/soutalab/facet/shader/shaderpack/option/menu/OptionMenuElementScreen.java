package org.soutalab.facet.shader.shaderpack.option.menu;

import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public class OptionMenuElementScreen {
	// Built during construction (including the container's unused-options dump
	// into a "*" screen, which inserts through the backing list below), then
	// read for the pack menu's whole life: the public table is an unmodifiable
	// view, so a holder cannot clear or reorder a built screen's rows.
	private final List<OptionMenuElement> mutableElements = new ArrayList<>();
	public final List<OptionMenuElement> elements = Collections.unmodifiableList(mutableElements);

	private final Optional<Integer> columnCount;

	public OptionMenuElementScreen(OptionMenuContainer container, ShaderProperties shaderProperties, ShaderPackOptions shaderPackOptions, List<String> elementStrings, Optional<Integer> columnCount) {
		this.columnCount = Objects.requireNonNull(columnCount, "columnCount");

		for (String elementString : elementStrings) {
			if ("*".equals(elementString)) {
				container.queueForUnusedOptionDump(this.mutableElements.size(), this.mutableElements);

				continue;
			}

			try {
				OptionMenuElement element = OptionMenuElement.create(elementString, container, shaderProperties, shaderPackOptions);

				if (element != null) {
					this.mutableElements.add(element);

					if (element instanceof OptionMenuOptionElement) {
						container.notifyOptionAdded(elementString, (OptionMenuOptionElement) element);
					}
				}
			} catch (IllegalArgumentException error) {
				ShaderLogger.LOGGER.warn(error.getMessage());

				this.mutableElements.add(OptionMenuElement.EMPTY);
			}
		}
	}

	public int getColumnCount() {
		return columnCount.orElse(elements.size() > 18 ? 3 : 2);
	}
}
