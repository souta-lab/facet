package org.soutalab.facet.shader.shaderpack.option.menu;

import java.util.Objects;

import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.Profile;
import org.soutalab.facet.shader.shaderpack.option.ProfileSet;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
import org.soutalab.facet.shader.shaderpack.option.values.PendingOptionValues;

public class OptionMenuProfileElement extends OptionMenuElement {
	public final ProfileSet profiles;
	public final OptionSet options;

	private final OptionValues packAppliedValues;

	public OptionMenuProfileElement(ProfileSet profiles, OptionSet options, OptionValues packAppliedValues) {
		// The menu factory only ever hands over the container's profile
		// set (already size-checked there) with the pack's option set
		// and applied values, and every method below dereferences all
		// three unconditionally. Refuse a null table here, naming it,
		// instead of freezing an element that dies unnamed on the
		// first profile row the screen draws.
		this.profiles = Objects.requireNonNull(profiles, "profiles");
		this.options = Objects.requireNonNull(options, "options");
		this.packAppliedValues = Objects.requireNonNull(packAppliedValues, "packAppliedValues");
	}

	/**
	 * @param pendingValues values currently pending application, owned by the
	 * runtime's pack-options flow (the Iris facade queue in the original design;
	 * wiring it up belongs to the pack runtime, not this option model)
	 * @return an {@link OptionValues} that also contains values currently
	 * pending application. A lazy view: the screen asks for it per element per
	 * frame, and a materialized copy costs O(option count) each time.
	 */
	public OptionValues getPendingOptionValues(java.util.Map<String, String> pendingValues) {
		return new PendingOptionValues(packAppliedValues, pendingValues);
	}

	/**
	 * Whether applying {@code pendingValues} would change any option this
	 * element's profile set constrains from the value the pack currently
	 * runs with: the profile row's "changed" marker, which used to be
	 * hardcoded off, so cycling the profile never showed as a change. An
	 * edit outside the set is that option row's change, not this row's, and
	 * cycling back to the applied profile clears the marker.
	 */
	public boolean isChanged(java.util.Map<String, String> pendingValues) {
		PendingOptionValues values = new PendingOptionValues(packAppliedValues, pendingValues);
		for (String name : profiles.constrainedOptionNames()) {
			if (values.isChanged(name)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Applies a profile to the pending values with replacement semantics
	 * scoped to this element's own profile set: every option any profile in
	 * the set constrains first returns to its default (its pending entry is
	 * dropped), then the chosen profile's own values are put in.
	 *
	 * <p>Merging the profile's values into whatever pending already held
	 * left the previous profile's values in place for every option the new
	 * profile does not constrain, so the screen showed the new profile's
	 * name while the pack compiled with the old profile's values (BH8-3).
	 * Resetting the whole option set instead went too far the other way:
	 * with two selectors (<profile> and <profile2>), cycling one wiped the
	 * other selector's values and every manual edit. The set's constrained
	 * union is the scope both fixes need. Values naming options outside the
	 * option set are dropped instead of being carried into the saved
	 * overrides, where they would outlive the pack they were written for.
	 */
	public void applyProfile(Profile profile, java.util.Map<String, String> pendingValues) {
		for (String name : profiles.constrainedOptionNames()) {
			pendingValues.remove(name);
		}

		profile.optionValues.forEach((name, value) -> {
			if (options.getBooleanOptions().containsKey(name)
					|| options.getStringOptions().containsKey(name)) {
				pendingValues.put(name, value);
			}
		});
	}

	/**
	 * Resets every option this element's profile set constrains to its pack
	 * default in the pending values (the profile row's shift-click), scoped
	 * exactly like {@link #applyProfile}: the other profile selector's
	 * values and manual edits outside the constrained union survive, and
	 * names outside the option set are not carried into the saved
	 * overrides.
	 *
	 * <p>The defaults are written explicitly rather than dropping the
	 * pending entries: the pending view falls back to the applied values,
	 * so a dropped entry would keep showing (and matching) the applied
	 * profile until Apply, and the reset would look like it did nothing.
	 */
	public void resetToDefaults(java.util.Map<String, String> pendingValues) {
		for (String name : profiles.constrainedOptionNames()) {
			if (options.getBooleanOptions().containsKey(name)) {
				pendingValues.put(name, Boolean.toString(
						options.getBooleanOptions().get(name).getOption().getDefaultValue()));
			} else if (options.getStringOptions().containsKey(name)) {
				pendingValues.put(name,
						options.getStringOptions().get(name).getOption().getDefaultValue());
			}
		}
	}
}
