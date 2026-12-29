package org.soutalab.facet.impl.render.entity;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-type entity draw-distance rules with a vertical condition (issue #429 section 13).
 * <p>
 * Vanilla gives every entity a range from its bounding box ({@code isInRangeToRenderDist}), with one global
 * multiplier for the player's view distance. What a player actually wants is per-family control: mobs close,
 * item frames far, dropped items near, and - the part vanilla has no notion of - a vertical limit, so a
 * stacked mob farm 40 blocks below does not keep drawing. This table is that control, and it can only ever
 * <em>drop</em> an entity the vanilla test would have drawn: it never widens a range, because widening would
 * change what the game draws for a user who only asked to draw less.
 * <p>
 * <b>Decisions, not distances.</b> {@link #allows} answers {@code null} when the vanilla test should decide -
 * no rule applies to this entity type, or the rule's limits are unset. Only an entity a rule rejects gets
 * {@link Boolean#FALSE}. That shape matters: the vanilla item-range shrink ({@code EntityItemRangeMixin}) and
 * any mod's own {@code isInRangeToRenderDist} override keep working for every entity this table does not
 * explicitly name. A rule is looked up by entity type key - the registry name the game uses
 * ({@code minecraft:zombie}) - and falls back to the class's simple name for entities a mod registers without
 * a name, so both forms are usable from the config file.
 * <p>
 * Distances are in blocks and compared squared, the same unit the vanilla test receives.
 */
public final class FacetRenderDistanceTable {

    /** One entity family's rule. A negative limit is "unset": that axis does not cull. */
    public record Rule(double maxDistanceBlocks, double maxYDifferenceBlocks) {

        public boolean hasDistanceLimit() {
            return maxDistanceBlocks >= 0.0;
        }

        public boolean hasYLimit() {
            return maxYDifferenceBlocks >= 0.0;
        }
    }

    /** Element toggle: {@code false} stops entity drawing altogether (the settings screen's "entities"). */
    private boolean entitiesEnabled = true;
    /** The default rule for every entity without an entry; both limits unset means "vanilla decides". */
    private Rule defaultRule = new Rule(-1.0, -1.0);
    // Linked, not hashed: rules() promises the configured order, and the producer
    // (FacetRenderSettings) builds its map in config order for exactly that.
    private final Map<String, Rule> rules = new LinkedHashMap<>();
    /**
     * Whether any per-type rule carries a limit, settled in {@link #configure} so
     * {@link #isCullingAnything()} stays a field read on the per-entity path. A rule
     * whose limits both sanitise to unset still belongs in {@link #rules}: it exempts
     * its type from the default rule in {@link #allows}. But it cannot cull, so its
     * mere presence must not answer {@code isCullingAnything} true - that is the gate
     * the range mixin checks before doing its per-entity work, the same reason
     * {@link #sanitize} folds a non-finite limit to unset.
     */
    private boolean anyPerTypeRuleCulls;

    private long evaluated;
    private long droppedByDistance;
    private long droppedByY;
    private long passedToVanilla;

    /**
     * Replaces the table. A null map clears the per-type rules. Changing the table resets nothing else: the
     * counters are cumulative for a leg, and a diagnostics reader can call {@link #resetCounters()}.
     */
    public void configure(boolean entitiesEnabled, double defaultMaxDistanceBlocks,
            double defaultMaxYDifferenceBlocks, Map<String, Rule> perType) {
        this.entitiesEnabled = entitiesEnabled;
        this.defaultRule = new Rule(sanitize(defaultMaxDistanceBlocks), sanitize(defaultMaxYDifferenceBlocks));
        this.rules.clear();
        this.anyPerTypeRuleCulls = false;
        if (perType != null) {
            for (Map.Entry<String, Rule> entry : perType.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isEmpty() || entry.getValue() == null) {
                    continue;
                }
                Rule rule = new Rule(sanitize(entry.getValue().maxDistanceBlocks()),
                        sanitize(entry.getValue().maxYDifferenceBlocks()));
                this.rules.put(entry.getKey(), rule);
                if (rule.hasDistanceLimit() || rule.hasYLimit()) {
                    this.anyPerTypeRuleCulls = true;
                }
            }
        }
    }

    private static double sanitize(double blocks) {
        // Non-finite means unset, NaN and +Infinity alike: an infinite limit
        // never rejects (no finite distance exceeds it) yet hasDistanceLimit
        // answered true, so isCullingAnything stayed true and the range mixin
        // did its per-entity work for a table that could not cull. A config
        // value like 1e999 parses to +Infinity, so this is reachable by hand.
        return Double.isFinite(blocks) ? Math.max(-1.0, blocks) : -1.0;
    }

    /**
     * Decides one entity's visibility against this table.
     *
     * @param typeKey    the entity type key (registry name preferred, class simple name as fallback)
     * @param distanceSq squared distance from the viewer to the entity, in blocks
     * @param dyAbs      absolute vertical distance from the viewer to the entity, in blocks
     * @return {@link Boolean#FALSE} when this table rejects the entity, {@code null} when the vanilla range test
     *         must decide
     */
    public Boolean allows(String typeKey, double distanceSq, double dyAbs) {
        evaluated++;
        if (!entitiesEnabled) {
            droppedByDistance++;
            return Boolean.FALSE;
        }
        Rule rule = typeKey == null ? null : rules.get(typeKey);
        boolean explicit = rule != null;
        if (rule == null) {
            rule = defaultRule;
        }
        if (!rule.hasDistanceLimit() && !rule.hasYLimit()) {
            passedToVanilla++;
            return null;
        }
        if (rule.hasDistanceLimit() && distanceSq > rule.maxDistanceBlocks() * rule.maxDistanceBlocks()) {
            droppedByDistance++;
            return Boolean.FALSE;
        }
        if (rule.hasYLimit() && dyAbs > rule.maxYDifferenceBlocks()) {
            droppedByY++;
            return Boolean.FALSE;
        }
        // The entity survives this table: the vanilla test still runs, so a range this table does not name can
        // never be widened by having asked here.
        if (!explicit) {
            passedToVanilla++;
        }
        return null;
    }

    public boolean entitiesEnabled() {
        return entitiesEnabled;
    }

    public Rule defaultRule() {
        return defaultRule;
    }

    public Rule ruleFor(String typeKey) {
        return typeKey == null ? null : rules.get(typeKey);
    }

    /** {@return the number of per-type rules configured}. */
    public int ruleCount() {
        return rules.size();
    }

    public void resetCounters() {
        evaluated = 0;
        droppedByDistance = 0;
        droppedByY = 0;
        passedToVanilla = 0;
    }

    public boolean isCullingAnything() {
        return !entitiesEnabled || anyPerTypeRuleCulls || defaultRule.hasDistanceLimit() || defaultRule.hasYLimit();
    }

    /** {@return one line for diagnostics: what the table is doing and how much it dropped}. */
    public String summary() {
        return "entityDistanceTable rules=" + rules.size()
                + " default=" + describe(defaultRule)
                + " entitiesEnabled=" + entitiesEnabled
                + " evaluated=" + evaluated
                + " droppedByDistance=" + droppedByDistance
                + " droppedByY=" + droppedByY
                + " toVanilla=" + passedToVanilla;
    }

    private static String describe(Rule rule) {
        return (rule.hasDistanceLimit() ? String.valueOf(rule.maxDistanceBlocks()) : "-")
                + "/" + (rule.hasYLimit() ? String.valueOf(rule.maxYDifferenceBlocks()) : "-");
    }

    /** {@return a copy of the configured rules, keyed by type key, ordered as configured}. */
    public Map<String, Rule> rules() {
        return new LinkedHashMap<>(rules);
    }
}
