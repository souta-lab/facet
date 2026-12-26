package org.soutalab.facet.core.mcpatcher;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The result of scanning one pack (MP-11): every CTM and CIT rule found
 * under {@code assets/<namespace>/(mcpatcher|optifine)/}, in
 * alphabetical properties-path order — the order the grammar says
 * competing rules are processed in.
 */
public record McPatcherPackIndex(
        List<ScannedCtmRule> ctmRules,
        List<CitRule> citRules,
        List<String> scannedProperties,
        CustomColors customColors,
        Map<String, String> emissiveTextures) {

    public McPatcherPackIndex {
        // Freeze every table at construction, like the sibling scanner
        // results (SkyPackScanner.Result, CemPackScanner.Result): the
        // pack scanner already hands over frozen tables, but the record
        // retained whatever a direct caller passed, so mutating the
        // producer's rule lists or emissive map after install moved the
        // held index (and its accessors handed those same mutable
        // tables back out). Copies keep the producer's order - the
        // alphabetical properties-path rule order and the emissive
        // pairs' sorted order included; Map.copyOf would scramble the
        // latter, so the map copy is a LinkedHashMap under an
        // unmodifiable wrapper. customColors stays the caller's object:
        // it is installed into after parsing (fixed-name palettes), so
        // freezing it here would break that seat.
        // A null table itself died unnamed inside List.copyOf /
        // entrySet below; name it here, where the index is built.
        // customColors stays nullable: the three-argument constructor
        // passes null for a pack with no Custom Colors.
        Objects.requireNonNull(ctmRules, "ctmRules");
        Objects.requireNonNull(citRules, "citRules");
        Objects.requireNonNull(scannedProperties, "scannedProperties");
        Objects.requireNonNull(emissiveTextures, "emissiveTextures");
        ctmRules = List.copyOf(ctmRules);
        citRules = List.copyOf(citRules);
        scannedProperties = List.copyOf(scannedProperties);
        // The three lists refuse a null element at construction
        // (List.copyOf), but the LinkedHashMap copy retained a null
        // emissive base or sheet path: the pair froze into the index
        // and died unnamed where the atlas stitches and binds it
        // (location(key)/location(value)). The scanner's pairs() can
        // never produce one - it pairs listed paths only - so refuse
        // the pair here, where the table is built, keeping order.
        Map<String, String> emissive = new LinkedHashMap<>();
        for (Map.Entry<String, String> pair : emissiveTextures.entrySet()) {
            emissive.put(
                    Objects.requireNonNull(pair.getKey(), "emissiveTextures base path"),
                    Objects.requireNonNull(pair.getValue(), "emissiveTextures sheet path"));
        }
        emissiveTextures = Collections.unmodifiableMap(emissive);
    }

    public McPatcherPackIndex(List<ScannedCtmRule> ctmRules, List<CitRule> citRules,
                              List<String> scannedProperties, CustomColors customColors) {
        this(ctmRules, citRules, scannedProperties, customColors, Map.of());
    }

    public McPatcherPackIndex(List<ScannedCtmRule> ctmRules, List<CitRule> citRules,
                              List<String> scannedProperties) {
        this(ctmRules, citRules, scannedProperties, null, Map.of());
    }

    public boolean isEmpty() {
        return ctmRules.isEmpty() && citRules.isEmpty()
                && (customColors == null || customColors.isEmpty())
                && emissiveTextures.isEmpty();
    }
}
