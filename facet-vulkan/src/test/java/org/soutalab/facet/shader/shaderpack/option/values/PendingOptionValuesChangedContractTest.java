package org.soutalab.facet.shader.shaderpack.option.values;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.option.BooleanOption;
import org.soutalab.facet.shader.shaderpack.option.OptionLocation;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.OptionType;
import org.soutalab.facet.shader.shaderpack.option.Profile;
import org.soutalab.facet.shader.shaderpack.option.ProfileSet;
import org.soutalab.facet.shader.shaderpack.option.StringOption;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuProfileElement;

/**
 * The pack config screen's "changed" marker, its Apply enablement and the
 * overrides written on Apply all read the pending map against the applied
 * values, not against mere presence in the map: pending is seeded with the
 * saved overrides, so presence alone marked every saved option changed on a
 * fresh open and right after Apply, kept an option blue after toggling it
 * back, left the profile row never changed, enabled Apply with zero edits
 * (a full recompile), and re-saved default-equal overrides forever. The
 * pending view already normalises entries exactly as the compiler's merge
 * does, so the diff is a plain value comparison per option. Unknown keys
 * are never a diff and are kept when pruning: an option can be temporarily
 * absent from the parsed set, and deleting its saved entry would lose the
 * user's setting irreversibly.
 */
class PendingOptionValuesChangedContractTest {

    private static OptionSet optionSet() {
        OptionLocation location =
                new OptionLocation(AbsolutePackPath.fromAbsolutePath("/pending-changed-test"), 0);
        OptionSet.Builder builder = OptionSet.builder();
        builder.addBooleanOption(location,
                new BooleanOption(OptionType.DEFINE, "SHADOWS", null, true));
        builder.addBooleanOption(location,
                new BooleanOption(OptionType.DEFINE, "BLOOM", null, false));
        builder.addStringOption(location,
                StringOption.create(OptionType.DEFINE, "QUALITY", "[LOW HIGH]", "LOW"));
        builder.addStringOption(location,
                StringOption.create(OptionType.DEFINE, "MODE", "[A B]", "A"));
        return builder.build();
    }

    private static PendingOptionValues view(OptionSet options,
                                            Map<String, String> appliedOverrides,
                                            Map<String, String> pending) {
        return new PendingOptionValues(
                new MutableOptionValues(options, appliedOverrides), pending);
    }

    @Test
    void savedOverridesSeededIntoPendingAreNotChanged() {
        OptionSet options = optionSet();
        Map<String, String> saved = Map.of("SHADOWS", "false", "QUALITY", "HIGH");
        PendingOptionValues values = view(options, saved, new LinkedHashMap<>(saved));

        assertFalse(values.isChanged("SHADOWS"), "saved boolean override");
        assertFalse(values.isChanged("QUALITY"), "saved string override");
        assertFalse(values.hasChanges(), "fresh open / right after Apply is clean");
    }

    @Test
    void anEditThatDiffersFromAppliedIsChanged() {
        OptionSet options = optionSet();
        PendingOptionValues values = view(options, Map.of(),
                Map.of("BLOOM", "true", "MODE", "B"));

        assertTrue(values.isChanged("BLOOM"));
        assertTrue(values.isChanged("MODE"));
        assertFalse(values.isChanged("SHADOWS"), "untouched option");
        assertTrue(values.hasChanges());
    }

    @Test
    void togglingBackToTheAppliedValueIsNotChanged() {
        OptionSet options = optionSet();
        Map<String, String> applied = Map.of("SHADOWS", "false", "QUALITY", "HIGH");
        // Any boolean spelling of the applied value counts, not just the
        // canonical one the screen writes.
        for (String spelling : new String[] {"false", "FALSE", "0", " false "}) {
            PendingOptionValues values = view(options, applied,
                    Map.of("SHADOWS", spelling, "QUALITY", "HIGH"));
            assertFalse(values.isChanged("SHADOWS"), "spelling " + spelling);
            assertFalse(values.isChanged("QUALITY"));
            assertFalse(values.hasChanges(), "spelling " + spelling);
        }
    }

    @Test
    void togglingBackToTheDefaultDiffersFromAnAppliedOverride() {
        OptionSet options = optionSet();
        Map<String, String> applied = Map.of("SHADOWS", "false", "QUALITY", "HIGH");
        PendingOptionValues values = view(options, applied,
                Map.of("SHADOWS", "true", "QUALITY", "LOW"));

        assertTrue(values.isChanged("SHADOWS"), "default differs from applied override");
        assertTrue(values.isChanged("QUALITY"), "default differs from applied override");
        assertTrue(values.hasChanges(), "applying would change the pack");
    }

    @Test
    void unknownAndNullPendingEntriesAreNotChanges() {
        OptionSet options = optionSet();
        Map<String, String> pending = new HashMap<>();
        pending.put("REMOVED_BY_PACK_UPDATE", "x");
        pending.put("BLOOM", null);
        PendingOptionValues values = view(options, Map.of(), pending);

        assertFalse(values.isChanged("REMOVED_BY_PACK_UPDATE"));
        assertFalse(values.isChanged("BLOOM"), "null entry keeps the applied value");
        assertFalse(values.hasChanges(), "the compiler ignores both entries");
    }

    @Test
    void anUnreadableBooleanResetsToTheDefault() {
        OptionSet options = optionSet();
        assertTrue(view(options, Map.of("SHADOWS", "false"), Map.of("SHADOWS", "bogus"))
                .isChanged("SHADOWS"), "applying resets the applied override");
        assertFalse(view(options, Map.of(), Map.of("SHADOWS", "bogus"))
                .isChanged("SHADOWS"), "already at the default it resets to");
    }

    @Test
    void pruningDropsDefaultEqualAndNullButKeepsUnknownKeys() {
        OptionSet options = optionSet();
        Map<String, String> pending = new LinkedHashMap<>();
        pending.put("SHADOWS", "true");        // the default
        pending.put("BLOOM", "true");          // a real override
        pending.put("QUALITY", "LOW");         // the default
        pending.put("MODE", "B");              // a real override
        pending.put("REMOVED_BY_PACK_UPDATE", "x"); // unknown: kept, see class doc
        pending.put("GHOST", null);            // null: dropped, compile drops it too
        PendingOptionValues values = view(options, Map.of(), pending);

        assertEquals(Map.of("BLOOM", "true", "MODE", "B", "REMOVED_BY_PACK_UPDATE", "x"),
                values.prunedOverrides());
    }

    @Test
    void pruningRecognisesEveryDefaultSpelling() {
        OptionSet options = optionSet();
        for (String spelling : new String[] {"false", "FALSE", "0", " false ", "bogus"}) {
            PendingOptionValues values = view(options, Map.of(), Map.of("BLOOM", spelling));
            assertEquals(Map.of(), values.prunedOverrides(),
                    "BLOOM=" + spelling + " compiles as its default");
        }
    }

    @Test
    void profileRowIsChangedWhenAConstrainedOptionDiffersFromApplied() {
        OptionSet options = optionSet();
        LinkedHashMap<String, Profile> profiles = new LinkedHashMap<>();
        profiles.put("High", new Profile.Builder("High")
                .option("SHADOWS", "true").option("QUALITY", "HIGH").build());
        profiles.put("Low", new Profile.Builder("Low")
                .option("SHADOWS", "false").option("QUALITY", "LOW").build());
        OptionValues applied = new MutableOptionValues(options,
                Map.of("SHADOWS", "false", "QUALITY", "LOW"));
        OptionMenuProfileElement element = new OptionMenuProfileElement(
                new ProfileSet(profiles), options, applied);

        assertFalse(element.isChanged(Map.of("SHADOWS", "false", "QUALITY", "LOW")),
                "pending still at the applied profile");
        assertTrue(element.isChanged(Map.of("SHADOWS", "true", "QUALITY", "HIGH")),
                "cycled to the other profile");
        assertFalse(element.isChanged(Map.of("BLOOM", "true")),
                "an edit outside the profile set is not the profile row's change");
    }
}
