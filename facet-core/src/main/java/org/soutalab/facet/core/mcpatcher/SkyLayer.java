package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure value type and parser for a Custom Sky layer (issue #429 §7 / D5).
 *
 * <p>Supports two distinct grammar profiles without conflating their semantics:
 * <ul>
 *   <li>{@link Profile#MCPATCHER} — MCPatcher Better Skies: cosine 3-point fade,
 *       optional {@code fade=false}, {@code hh:mm[:ss]} time spelling,
 *       numeric {@code <src> <dst>} blend forms,
 *       and no weather/biome/height/day/transition conditions.</li>
 *   <li>{@link Profile#OPTIFINE_G5} — OptiFine 1.12.2 HD U G5 Custom Sky:
 *       piecewise-linear fade, mandatory {@code startFadeIn}/{@code endFadeIn}/{@code endFadeOut},
 *       {@code startFadeOut} derivation and overlap clamp, 24000-tick total check,
 *       {@code hh:mm} time spelling (6:00 = tick 0), weather/biomes/heights/days/transition,
 *       and 9 named blend modes (unknown falls back to {@code add}).</li>
 * </ul>
 * </p>
 */
public final class SkyLayer {

    public static final int TICKS_PER_DAY = 24000;
    public static final int SECONDS_PER_DAY = 86400;
    public static final int DEFAULT_DAYS_LOOP = 8;
    public static final float DEFAULT_TRANSITION_SECONDS = 1.0f;
    public static final int MAX_LIST_ENTRIES = 256;

    /**
     * Every key either profile's grammar reads. A key outside this set is
     * warned about by name instead of silently dropped: a typo'd condition
     * key ({@code biome=} for {@code biomes=}) would otherwise widen the
     * layer to every biome with no diagnostic. Known-but-profile-
     * inapplicable keys (e.g. {@code fade=} in a G5 layer) warn the same
     * way (#2784): semantics stay unhonoured under that profile.
     */
    private static final Set<String> KNOWN_KEYS = Set.of(
            "source", "blend", "rotate", "speed", "axis",
            "startFadeIn", "endFadeIn", "startFadeOut", "endFadeOut", "fade",
            "weather", "biomes", "heights", "days", "daysLoop", "transition");

    /** Effective default rotation axis corresponding to input {@code 0 0 1} -> {@code [1, 0, 0]}. */
    public static final Axis DEFAULT_AXIS = new Axis(1.0f, 0.0f, 0.0f);

    public enum Profile {
        MCPATCHER,
        OPTIFINE_G5
    }

    public enum Weather {
        CLEAR,
        RAIN,
        THUNDER
    }

    public enum BlendMode {
        ALPHA(false),
        ADD(false),
        SUBTRACT(false),
        MULTIPLY(false),
        DODGE(false),
        BURN(false),
        SCREEN(false),
        OVERLAY(false),
        REPLACE(false),
        /** Named alias honoured in both profiles (#2746 ruling). */
        COLOR(false),
        /** Named alias honoured in both profiles (no blending, #2746). */
        NONE(false),
        /** MCPatcher-only custom numeric {@code <src> <dst>} blend factors. */
        CUSTOM(true);

        private final boolean mcpatcherOnly;

        BlendMode(boolean mcpatcherOnly) {
            this.mcpatcherOnly = mcpatcherOnly;
        }

        public boolean isMcpatcherOnly() {
            return mcpatcherOnly;
        }
    }

    /** OpenGL source factors for {@code glBlendFunc}: GL_ZERO/GL_ONE through GL_ONE_MINUS_CONSTANT_ALPHA. */
    private static final Set<Integer> MCPATCHER_SOURCE_FACTORS = Set.of(
            0, 1, 768, 769, 770, 771, 772, 773, 774, 775, 776,
            32769, 32770, 32771, 32772);

    /**
     * OpenGL destination factors for {@code glBlendFunc}: unlike source factors, this
     * contract excludes GL_DST_COLOR, GL_ONE_MINUS_DST_COLOR and GL_SRC_ALPHA_SATURATE.
     */
    private static final Set<Integer> MCPATCHER_DESTINATION_FACTORS = Set.of(
            0, 1, 768, 769, 770, 771, 772, 773, 32769, 32770, 32771, 32772);

    /**
     * Parsed blend specification. For non-{@link BlendMode#CUSTOM} modes,
     * {@code srcFactor} and {@code dstFactor} are {@code -1}.
     */
    public record Blend(BlendMode mode, int srcFactor, int dstFactor) {
        public static Blend of(BlendMode mode) {
            return new Blend(Objects.requireNonNull(mode, "mode"), -1, -1);
        }

        public static Blend custom(int srcFactor, int dstFactor) {
            return new Blend(BlendMode.CUSTOM, srcFactor, dstFactor);
        }

        /**
         * Parses a {@code blend} property value under the given profile.
         *
         * @return parsed blend, or {@code null} when rejected (MCPatcher unknown blend).
         */
        public static Blend parse(String raw, Profile profile, List<String> warnings) {
            if (raw == null || raw.isBlank()) {
                return of(BlendMode.ADD);
            }
            String trimmed = raw.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            switch (lower) {
                case "alpha" -> { return of(BlendMode.ALPHA); }
                case "add" -> { return of(BlendMode.ADD); }
                case "subtract" -> { return of(BlendMode.SUBTRACT); }
                case "multiply" -> { return of(BlendMode.MULTIPLY); }
                case "dodge" -> { return of(BlendMode.DODGE); }
                case "burn" -> { return of(BlendMode.BURN); }
                case "screen" -> { return of(BlendMode.SCREEN); }
                case "overlay" -> { return of(BlendMode.OVERLAY); }
                case "replace" -> { return of(BlendMode.REPLACE); }
                // color/none are honoured in both profiles (#2746 ruling):
                // the consumer already implements both, and a pack shipping
                // MCPatcher-era names under optifine/ paths authored that
                // render. custom stays gated - it is a different mechanism,
                // not an alias.
                case "color" -> { return of(BlendMode.COLOR); }
                case "none" -> { return of(BlendMode.NONE); }
                default -> {
                    String[] parts = trimmed.split("\\s+");
                    if (parts.length == 2) {
                        try {
                            int src = Integer.parseInt(parts[0]);
                            int dst = Integer.parseInt(parts[1]);
                            if (MCPATCHER_SOURCE_FACTORS.contains(src)
                                    && MCPATCHER_DESTINATION_FACTORS.contains(dst)) {
                                if (profile == Profile.MCPATCHER) {
                                    return custom(src, dst);
                                }
                                // The numeric form follows the named mode it
                                // duplicates (#2746 ruling). A pair that
                                // duplicates no named mode stays gated and
                                // is named in the warning.
                                BlendMode duplicate = namedDuplicate(src, dst);
                                if (duplicate != null) {
                                    return of(duplicate);
                                }
                                warnings.add("blend=" + src + " " + dst
                                        + " is a MCPatcher-only custom blend;"
                                        + " falling back to add in OPTIFINE_G5");
                                return of(BlendMode.ADD);
                            }
                        } catch (NumberFormatException ignored) {
                            // fall through to invalid
                        }
                    }
                    if (profile == Profile.MCPATCHER) {
                        return null;
                    }
                    warnings.add("unknown blend '" + trimmed + "'; falling back to add");
                    return of(BlendMode.ADD);
                }
            }
        }

        /**
         * The named mode a numeric {@code <src> <dst>} pair duplicates, by
         * the consumer's factor mapping, or {@code null} when it duplicates
         * none. Only pairs inside the MCPatcher factor sets can reach here:
         * subtract (775 0), multiply (774 771) and color/overlay (774 768)
         * name source factors outside that set, so no valid numeric form
         * duplicates them and they stay gated as unknown in G5. The
         * 1 0 pair duplicates replace/none (blending disabled).
         */
        private static BlendMode namedDuplicate(int src, int dst) {
            if (src == 770 && dst == 771) {
                return BlendMode.ALPHA;
            }
            if (src == 770 && dst == 1) {
                return BlendMode.ADD;
            }
            if (src == 1 && dst == 1) {
                return BlendMode.DODGE;
            }
            if (src == 0 && dst == 769) {
                return BlendMode.BURN;
            }
            if (src == 1 && dst == 769) {
                return BlendMode.SCREEN;
            }
            if (src == 1 && dst == 0) {
                return BlendMode.REPLACE;
            }
            return null;
        }
    }

    /** Effective rotation axis after input {@code (x, y, z) -> (z, y, -x)} reordering. */
    public record Axis(float x, float y, float z) {
    }

    /** Inclusive integer range {@code [min, max]}. */
    public record IntRange(int min, int max) {
        public IntRange {
            if (min > max) {
                int tmp = min;
                min = max;
                max = tmp;
            }
        }

        public boolean contains(int value) {
            return value >= min && value <= max;
        }
    }

    /** Result of parsing a single sky layer properties file. */
    public record ParseResult(SkyLayer layer, String rejectionReason, List<String> warnings) {
        public boolean isValid() {
            return layer != null;
        }

        static ParseResult valid(SkyLayer layer, List<String> warnings) {
            return new ParseResult(layer, null, List.copyOf(warnings));
        }

        static ParseResult rejected(String reason, List<String> warnings) {
            return new ParseResult(null, reason, List.copyOf(warnings));
        }
    }

    private final Profile profile;
    private final String propertiesPath;
    private final String source;
    private final int startFadeInTicks;
    private final int endFadeInTicks;
    private final int startFadeOutTicks;
    private final int endFadeOutTicks;
    private final Blend blend;
    private final boolean rotate;
    private final float speed;
    private final Axis axis;
    private final Set<Weather> weather;
    private final Set<String> biomes;
    private final List<IntRange> heights;
    private final List<IntRange> days;
    private final int daysLoop;
    private final float transitionSeconds;
    private final boolean fade;
    // Precomputed MCPatcher cosine fade coefficients: f(x) = cosA*cos(x) + cosB*sin(x) + cosC.
    private final double cosA;
    private final double cosB;
    private final double cosC;

    private SkyLayer(
            Profile profile,
            String propertiesPath,
            String source,
            int startFadeInTicks,
            int endFadeInTicks,
            int startFadeOutTicks,
            int endFadeOutTicks,
            Blend blend,
            boolean rotate,
            float speed,
            Axis axis,
            Set<Weather> weather,
            Set<String> biomes,
            List<IntRange> heights,
            List<IntRange> days,
            int daysLoop,
            float transitionSeconds,
            boolean fade,
            double cosA,
            double cosB,
            double cosC) {
        this.profile = profile;
        this.propertiesPath = propertiesPath;
        this.source = source;
        this.startFadeInTicks = startFadeInTicks;
        this.endFadeInTicks = endFadeInTicks;
        this.startFadeOutTicks = startFadeOutTicks;
        this.endFadeOutTicks = endFadeOutTicks;
        this.blend = blend;
        this.rotate = rotate;
        this.speed = speed;
        this.axis = axis;
        this.weather = weather;
        this.biomes = biomes;
        this.heights = heights;
        this.days = days;
        this.daysLoop = daysLoop;
        this.transitionSeconds = transitionSeconds;
        this.fade = fade;
        this.cosA = cosA;
        this.cosB = cosB;
        this.cosC = cosC;
    }

    public Profile profile() { return profile; }
    public String propertiesPath() { return propertiesPath; }
    public String source() { return source; }
    public int startFadeInTicks() { return startFadeInTicks; }
    public int endFadeInTicks() { return endFadeInTicks; }
    public int startFadeOutTicks() { return startFadeOutTicks; }
    public int endFadeOutTicks() { return endFadeOutTicks; }
    public Blend blend() { return blend; }
    public boolean rotate() { return rotate; }
    public float speed() { return speed; }
    public Axis axis() { return axis; }
    public Set<Weather> weather() { return weather; }
    public Set<String> biomes() { return biomes; }
    public List<IntRange> heights() { return heights; }
    public List<IntRange> days() { return days; }
    public int daysLoop() { return daysLoop; }
    public float transitionSeconds() { return transitionSeconds; }
    public boolean fade() { return fade; }
    public double cosA() { return cosA; }
    public double cosB() { return cosB; }
    public double cosC() { return cosC; }

    /**
     * Parses a {@link SkyLayer} from {@link McPatcherProperties} under the specified {@link Profile}.
     *
     * @param props          parsed key-value properties
     * @param propertiesPath pack-relative path of the {@code .properties} file
     *                       (e.g. {@code assets/minecraft/optifine/sky/world0/sky1.properties})
     * @param profile        grammar profile ({@link Profile#MCPATCHER} or {@link Profile#OPTIFINE_G5})
     */
    public static ParseResult parse(McPatcherProperties props, String propertiesPath, Profile profile) {
        Objects.requireNonNull(props, "props");
        Objects.requireNonNull(propertiesPath, "propertiesPath");
        Objects.requireNonNull(profile, "profile");

        List<String> warnings = new ArrayList<>();
        for (String key : props.asMap().keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                warnings.add("unknown key '" + key + "' ignored");
            } else if (profileInapplicable(key, profile)) {
                warnings.add("key '" + key + "' is inapplicable under " + profile + "; ignored");
            }
        }

        String source = resolveSource(props.get("source"), propertiesPath);
        if (source == null || source.isBlank()) {
            return ParseResult.rejected("missing or unsafe source path", warnings);
        }

        Blend blend = Blend.parse(props.get("blend"), profile, warnings);
        if (blend == null) {
            return ParseResult.rejected("invalid blend '" + props.get("blend") + "'", warnings);
        }

        boolean rotate = parseBoolean(props.get("rotate"), "rotate", warnings);
        float speed = parseFloat(props.get("speed"), 1.0f, "speed", warnings);
        // Non-finite speed is garbled in both profiles (Float.parseFloat accepts
        // NaN/Infinity forms; a NaN rotation would be silent). Negative speed
        // stays MCPatcher-legal (reverse rotation) and G5-invalid.
        if (!Float.isFinite(speed) || (profile == Profile.OPTIFINE_G5 && speed < 0.0f)) {
            return ParseResult.rejected("invalid speed: " + speed, warnings);
        }

        Axis axis = parseAxis(props.get("axis"), warnings);

        if (profile == Profile.OPTIFINE_G5) {
            return parseOptifineG5(props, propertiesPath, source, blend, rotate, speed, axis, warnings);
        } else {
            return parseMcpatcher(props, propertiesPath, source, blend, rotate, speed, axis, warnings);
        }
    }

    /**
     * Known keys the given profile's grammar never reads (#2784): G5 condition
     * keys and the derived {@code startFadeOut} in MCPatcher layers, and
     * {@code fade} in G5 layers. Each warns once per layer by name.
     */
    private static boolean profileInapplicable(String key, Profile profile) {
        if (profile == Profile.OPTIFINE_G5) {
            return key.equals("fade");
        }
        return switch (key) {
            case "weather", "biomes", "heights", "days", "daysLoop", "transition", "startFadeOut" -> true;
            default -> false;
        };
    }

    private static ParseResult parseOptifineG5(
            McPatcherProperties props,
            String propertiesPath,
            String source,
            Blend blend,
            boolean rotate,
            float speed,
            Axis axis,
            List<String> warnings) {
        int s0 = parseG5TimeTicks(props.get("startFadeIn"));
        int s1 = parseG5TimeTicks(props.get("endFadeIn"));
        int e1 = parseG5TimeTicks(props.get("endFadeOut"));
        if (s0 < 0 || s1 < 0 || e1 < 0) {
            return ParseResult.rejected("missing or invalid required fade times (startFadeIn/endFadeIn/endFadeOut)",
                    warnings);
        }

        int e0;
        String rawStartFadeOut = props.get("startFadeOut");
        if (rawStartFadeOut != null && !rawStartFadeOut.isBlank()) {
            e0 = parseG5TimeTicks(rawStartFadeOut);
            if (e0 < 0) {
                return ParseResult.rejected("invalid startFadeOut: " + rawStartFadeOut, warnings);
            }
        } else {
            e0 = SkyEvaluator.normalizeTicks(e1 - (s1 - s0));
            if (SkyEvaluator.timeBetween(e0, s0, s1)) {
                e0 = s1;
            }
        }

        int segIn = SkyEvaluator.normalizeTicks(s1 - s0);
        int segPlateau = SkyEvaluator.normalizeTicks(e0 - s1);
        int segOut = SkyEvaluator.normalizeTicks(e1 - e0);
        int segNight = SkyEvaluator.normalizeTicks(s0 - e1);
        int total = segIn + segPlateau + segOut + segNight;
        if (total != TICKS_PER_DAY) {
            return ParseResult.rejected("fade segments do not sum to 24000 ticks (got " + total + ")", warnings);
        }

        Set<Weather> weather = parseWeather(props, warnings);
        if (weather == null) {
            return ParseResult.rejected("weather has no valid token", warnings);
        }
        Set<String> biomes = parseBiomes(props, warnings);
        if (biomes == null) {
            return ParseResult.rejected("biomes has no valid biome or is truncated", warnings);
        }
        List<IntRange> heights = parseRangeList(props, "heights", warnings);
        if (heights == null) {
            return ParseResult.rejected("heights has no valid range or is truncated", warnings);
        }
        List<IntRange> days = parseRangeList(props, "days", warnings);
        if (days == null) {
            return ParseResult.rejected("days has no valid range or is truncated", warnings);
        }

        int daysLoop = DEFAULT_DAYS_LOOP;
        String rawDaysLoop = props.get("daysLoop");
        if (rawDaysLoop != null && !rawDaysLoop.isBlank()) {
            try {
                daysLoop = Integer.parseInt(rawDaysLoop.trim());
            } catch (NumberFormatException e) {
                return ParseResult.rejected("invalid daysLoop: " + rawDaysLoop, warnings);
            }
        }
        if (daysLoop <= 0) {
            return ParseResult.rejected("daysLoop must be > 0 (got " + daysLoop + ")", warnings);
        }

        float transition = parseFloat(props.get("transition"), DEFAULT_TRANSITION_SECONDS, "transition", warnings);
        if (Float.isNaN(transition) || Float.isInfinite(transition) || transition < 0.0f) {
            warnings.add("invalid transition '" + props.get("transition")
                    + "'; using default " + DEFAULT_TRANSITION_SECONDS);
            transition = DEFAULT_TRANSITION_SECONDS;
        }

        SkyLayer layer = new SkyLayer(
                Profile.OPTIFINE_G5,
                propertiesPath,
                source,
                s0, s1, e0, e1,
                blend,
                rotate,
                speed,
                axis,
                weather,
                biomes,
                heights,
                days,
                daysLoop,
                transition,
                true,
                0.0, 0.0, 0.0);
        return ParseResult.valid(layer, warnings);
    }

    private static ParseResult parseMcpatcher(
            McPatcherProperties props,
            String propertiesPath,
            String source,
            Blend blend,
            boolean rotate,
            float speed,
            Axis axis,
            List<String> warnings) {
        boolean fade = parseBoolean(props.get("fade"), "fade", warnings);
        int s0Ticks = -1;
        int s1Ticks = -1;
        int e0Ticks = -1;
        int e1Ticks = -1;
        double cosA = 0.0;
        double cosB = 0.0;
        double cosC = 0.0;

        if (fade) {
            int s0Sec = parseMcpatcherTimeSeconds(props.get("startFadeIn"));
            int s1Sec = parseMcpatcherTimeSeconds(props.get("endFadeIn"));
            int e1Sec = parseMcpatcherTimeSeconds(props.get("endFadeOut"));
            if (s0Sec < 0 || s1Sec < 0 || e1Sec < 0) {
                return ParseResult.rejected(
                        "missing or invalid fade times with fade=true (startFadeIn/endFadeIn/endFadeOut)", warnings);
            }
            // MCPatcher fixes ordering by adding 1 day until s0 < s1 < e1.
            while (s1Sec <= s0Sec) {
                s1Sec += SECONDS_PER_DAY;
            }
            while (e1Sec <= s1Sec) {
                e1Sec += SECONDS_PER_DAY;
            }
            // MCPatcher always derives startFadeOut = s0 + e1 - s1 (ignores startFadeOut property).
            int e0Sec = s0Sec + e1Sec - s1Sec;

            double r0 = secondsToAngleRadians(s0Sec);
            double r1 = secondsToAngleRadians(s1Sec);
            double r2 = secondsToAngleRadians(e1Sec);

            double c0 = Math.cos(r0);
            double sn0 = Math.sin(r0);
            double c1 = Math.cos(r1);
            double sn1 = Math.sin(r1);
            double c2 = Math.cos(r2);
            double sn2 = Math.sin(r2);

            // Solve a*cos(x) + b*sin(x) + c = {0 at r0, 1 at r1, 0 at r2}.
            double det = c0 * (sn1 - sn2) - sn0 * (c1 - c2) + (c1 * sn2 - sn1 * c2);
            if (Math.abs(det) < 1e-9) {
                return ParseResult.rejected("degenerate cosine fade times (singular matrix)", warnings);
            }
            cosA = (sn2 - sn0) / det;
            cosB = (c0 - c2) / det;
            cosC = (sn0 * c2 - c0 * sn2) / det;

            s0Ticks = secondsToTicks(s0Sec);
            s1Ticks = secondsToTicks(s1Sec);
            e0Ticks = secondsToTicks(e0Sec);
            e1Ticks = secondsToTicks(e1Sec);
        }

        SkyLayer layer = new SkyLayer(
                Profile.MCPATCHER,
                propertiesPath,
                source,
                s0Ticks, s1Ticks, e0Ticks, e1Ticks,
                blend,
                rotate,
                speed,
                axis,
                Collections.unmodifiableSet(EnumSet.of(Weather.CLEAR)),
                Set.of(),
                List.of(),
                List.of(),
                DEFAULT_DAYS_LOOP,
                0.0f,
                fade,
                cosA, cosB, cosC);
        return ParseResult.valid(layer, warnings);
    }

    /**
     * Parses OptiFine G5 {@code hh:mm} into ticks with 6:00 as tick 0.
     *
     * @return ticks in {@code [0, 23999]}, or {@code -1} if invalid.
     */
    public static int parseG5TimeTicks(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        String[] parts = raw.trim().split(":");
        if (parts.length != 2) {
            return -1;
        }
        int hh;
        int mm;
        try {
            hh = Integer.parseInt(parts[0].trim());
            mm = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return -1;
        }
        if (hh < 0 || hh > 23 || mm < 0 || mm > 59) {
            return -1;
        }
        int shiftedHour = hh - 6;
        if (shiftedHour < 0) {
            shiftedHour += 24;
        }
        return shiftedHour * 1000 + (int) Math.floor((mm / 60.0) * 1000.0);
    }

    /**
     * Parses MCPatcher {@code hh:mm[:ss]} into seconds from 00:00:00.
     *
     * @return seconds in {@code [0, 86399]}, or {@code -1} if invalid.
     */
    public static int parseMcpatcherTimeSeconds(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        String[] parts = raw.trim().split(":");
        if (parts.length < 2 || parts.length > 3) {
            return -1;
        }
        int hh;
        int mm;
        int ss = 0;
        try {
            hh = Integer.parseInt(parts[0].trim());
            mm = Integer.parseInt(parts[1].trim());
            if (parts.length == 3) {
                ss = Integer.parseInt(parts[2].trim());
            }
        } catch (NumberFormatException e) {
            return -1;
        }
        if (hh < 0 || hh > 23 || mm < 0 || mm > 59 || ss < 0 || ss > 59) {
            return -1;
        }
        return hh * 3600 + mm * 60 + ss;
    }

    private static double secondsToAngleRadians(int seconds) {
        return 2.0 * Math.PI * (seconds / (double) SECONDS_PER_DAY - 0.25);
    }

    private static int secondsToTicks(int seconds) {
        int shifted = Math.floorMod(seconds - 6 * 3600, SECONDS_PER_DAY);
        return (int) Math.floor((shifted / (double) SECONDS_PER_DAY) * TICKS_PER_DAY);
    }

    /**
     * Normalizes a biome name for comparison: lowercased, with whitespace,
     * underscores and hyphens removed and any {@code namespace:} prefix
     * dropped, so the documented registry-id spelling ({@code extreme_hills},
     * {@code minecraft:plains}) matches the camera biome's display name
     * ({@code Extreme Hills}, {@code Plains}) the same way
     * {@code MobRuleList.normalizeBiome} canonicalizes Random Entities
     * biomes. {@code nether}/{@code the_nether} alias to {@code hell}.
     */
    public static String normalizeBiomeName(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!Character.isWhitespace(c) && c != '_' && c != '-') {
                sb.append(Character.toLowerCase(c));
            }
        }
        String normalized = sb.toString();
        int colon = normalized.indexOf(':');
        if (colon >= 0) {
            normalized = normalized.substring(colon + 1);
        }
        if (normalized.isEmpty()) {
            return null;
        }
        return "nether".equals(normalized) || "thenether".equals(normalized) ? "hell" : normalized;
    }

    /**
     * Resolves {@code source} against the properties file path, rejecting path traversal ({@code ..}).
     */
    static String resolveSource(String rawSource, String propertiesPath) {
        String normalizedProps = propertiesPath.replace('\\', '/');
        String dir = normalizedProps.contains("/")
                ? normalizedProps.substring(0, normalizedProps.lastIndexOf('/'))
                : "";
        String namespace = extractNamespace(normalizedProps);
        String root = extractRoot(normalizedProps);

        String resolved;
        if (rawSource == null || rawSource.isBlank()) {
            if (normalizedProps.endsWith(".properties")) {
                resolved = normalizedProps.substring(0, normalizedProps.length() - ".properties".length()) + ".png";
            } else {
                return null;
            }
        } else {
            String s = rawSource.trim().replace('\\', '/');
            if (s.startsWith("./")) {
                resolved = dir.isEmpty() ? s.substring(2) : dir + "/" + s.substring(2);
            } else if (s.startsWith("~/")) {
                resolved = "assets/" + namespace + "/" + root + "/" + s.substring(2);
            } else if (s.startsWith("assets/")) {
                resolved = s;
            } else if (s.indexOf(':') >= 0) {
                int colon = s.indexOf(':');
                String ns = s.substring(0, colon);
                String rest = s.substring(colon + 1);
                if (rest.startsWith("/")) {
                    rest = rest.substring(1);
                }
                resolved = "assets/" + ns + "/" + rest;
            } else if (s.startsWith("/")) {
                resolved = "assets/" + namespace + "/" + s.substring(1);
            } else if (s.indexOf('/') < 0) {
                resolved = dir.isEmpty() ? s : dir + "/" + s;
            } else {
                resolved = "assets/" + namespace + "/" + s;
            }
        }

        // Reject any path traversal outside the pack.
        for (String seg : resolved.split("/")) {
            if ("..".equals(seg)) {
                return null;
            }
        }
        return resolved;
    }

    private static String extractNamespace(String path) {
        String[] seg = path.split("/");
        return (seg.length >= 2 && "assets".equals(seg[0])) ? seg[1] : "minecraft";
    }

    private static String extractRoot(String path) {
        String[] seg = path.split("/");
        if (seg.length >= 3 && "assets".equals(seg[0])
                && ("mcpatcher".equals(seg[2]) || "optifine".equals(seg[2]))) {
            return seg[2];
        }
        return "mcpatcher";
    }

    private static Axis parseAxis(String raw, List<String> warnings) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_AXIS;
        }
        String[] parts = raw.trim().split("\\s+");
        if (parts.length != 3) {
            warnings.add("invalid axis '" + raw + "'; using default");
            return DEFAULT_AXIS;
        }
        try {
            float x = Float.parseFloat(parts[0]);
            float y = Float.parseFloat(parts[1]);
            float z = Float.parseFloat(parts[2]);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                warnings.add("axis components are not finite numbers: '" + raw + "'; using default");
                return DEFAULT_AXIS;
            }
            // Any non-zero vector names an axis: "2 0 0" is the x axis, and a tiny vector such as
            // "0.001 0 0" still names a direction the rotate call normalises, not a malformed value
            // that is replaced by the default one. The magnitude is measured in double so that large
            // components cannot overflow it and small ones cannot underflow it.
            double lenSq = (double) x * x + (double) y * y + (double) z * z;
            if (lenSq == 0.0) {
                warnings.add("zero axis '" + raw + "'; using default");
                return DEFAULT_AXIS;
            }
            if (x < -1.0f || x > 1.0f || y < -1.0f || y > 1.0f || z < -1.0f || z > 1.0f) {
                // Outside the unit cube: scale to a unit vector. (A vector inside it is kept as
                // written; the rotate call normalises it either way.)
                double len = Math.sqrt(lenSq);
                x = (float) (x / len);
                y = (float) (y / len);
                z = (float) (z / len);
            }
            // Input (x, y, z) reorders to effective axis (z, y, -x).
            float ex = z;
            float ey = y;
            float ez = -x == 0.0f ? 0.0f : -x;
            return new Axis(ex, ey, ez);
        } catch (NumberFormatException e) {
            warnings.add("unparseable axis '" + raw + "'; using default");
            return DEFAULT_AXIS;
        }
    }

    /**
     * Parses {@code weather=}. An absent key defaults to clear-only. A key that is present but
     * yields no valid token returns null, mirroring {@code heights=}/{@code days=}: the empty set
     * would give the layer a weather weight of 0 in every weather, so it would silently never
     * draw, and the caller rejects the layer instead. An unknown token beside a valid one only
     * warns.
     */
    private static Set<Weather> parseWeather(McPatcherProperties props, List<String> warnings) {
        if (!props.contains("weather")) {
            return Collections.unmodifiableSet(EnumSet.of(Weather.CLEAR));
        }
        EnumSet<Weather> set = EnumSet.noneOf(Weather.class);
        for (String token : props.tokens("weather")) {
            switch (token.toLowerCase(Locale.ROOT)) {
                case "clear" -> set.add(Weather.CLEAR);
                case "rain" -> set.add(Weather.RAIN);
                case "thunder" -> set.add(Weather.THUNDER);
                default -> warnings.add("unknown weather token '" + token + "' ignored");
            }
        }
        return set.isEmpty() ? null : Collections.unmodifiableSet(set);
    }

    /**
     * Parses {@code biomes=}. An absent key is an empty (unconstrained) set. A key that is present
     * but yields no valid biome, or that names more than {@link #MAX_LIST_ENTRIES} distinct valid
     * biomes, returns null, mirroring {@code heights=}/{@code days=}: an empty set would silently
     * widen the layer to every biome and a truncated one would silently drop the tail the pack
     * asked for, so the caller rejects the layer instead. An unparseable token beside a valid one
     * only warns, by name; duplicates past the cap lose nothing and do not reject.
     */
    private static Set<String> parseBiomes(McPatcherProperties props, List<String> warnings) {
        if (!props.contains("biomes")) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String token : props.tokens("biomes")) {
            String norm = normalizeBiomeName(token);
            if (norm == null) {
                warnings.add("invalid biomes token '" + token + "' ignored");
            } else if (!out.contains(norm)) {
                if (out.size() >= MAX_LIST_ENTRIES) {
                    warnings.add("biomes list truncated at " + MAX_LIST_ENTRIES);
                    return null;
                }
                out.add(norm);
            }
        }
        return out.isEmpty() ? null : Collections.unmodifiableSet(out);
    }

    /**
     * Parses a {@code heights=}/{@code days=} list. An absent key is an empty (unconstrained) list. A
     * key that is present but yields no valid range, or that overflows {@link #MAX_LIST_ENTRIES}, returns
     * null: an empty list would silently widen the layer to every height or day, and a truncated one
     * would silently drop the tail the pack asked for, so the caller rejects the layer instead. A
     * {@code heights=} end may be parenthesised as the grammar writes a negative height
     * ({@code (-3)-64}), mirroring CTM; {@code days=} keeps the plain form.
     */
    private static List<IntRange> parseRangeList(McPatcherProperties props, String key, List<String> warnings) {
        if (!props.contains(key)) {
            return List.of();
        }
        List<String> tokens = props.tokens(key);
        boolean parenthesisedEnds = "heights".equals(key);
        List<IntRange> out = new ArrayList<>();
        for (String token : tokens) {
            if (out.size() >= MAX_LIST_ENTRIES) {
                warnings.add(key + " list truncated at " + MAX_LIST_ENTRIES);
                return null;
            }
            IntRange range = parseRange(token.trim(), parenthesisedEnds);
            if (range == null) {
                warnings.add("invalid " + key + " range token '" + token + "' ignored");
            } else {
                out.add(range);
            }
        }
        return out.isEmpty() ? null : List.copyOf(out);
    }

    private static IntRange parseRange(String token, boolean parenthesisedEnds) {
        // A parenthesised end is one number, sign included: (-3)-64, (-3)-(-1).
        int dash;
        if (parenthesisedEnds && token.startsWith("(")) {
            int close = token.indexOf(')');
            if (close < 0) {
                return null;
            }
            if (close == token.length() - 1) {
                Integer single = parseRangeEnd(token, true);
                return single == null ? null : new IntRange(single, single);
            }
            if (token.charAt(close + 1) != '-') {
                return null;
            }
            dash = close + 1;
        } else {
            // Find the separator after index 0 so "-10-20" keeps its sign.
            dash = token.indexOf('-', 1);
            if (dash < 0) {
                Integer single = parseRangeEnd(token, parenthesisedEnds);
                return single == null ? null : new IntRange(single, single);
            }
        }
        Integer min = parseRangeEnd(token.substring(0, dash), parenthesisedEnds);
        Integer max = parseRangeEnd(token.substring(dash + 1), parenthesisedEnds);
        return min == null || max == null ? null : new IntRange(min, max);
    }

    private static Integer parseRangeEnd(String text, boolean parenthesised) {
        String t = text.trim();
        if (parenthesised && t.startsWith("(") && t.endsWith(")") && t.length() > 2) {
            t = t.substring(1, t.length() - 1);
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Parses a {@code rotate=}/{@code fade=} boolean. The grammar is
     * {@code true}/{@code 1}/{@code on}/{@code yes} and
     * {@code false}/{@code 0}/{@code off}/{@code no} (case-insensitive):
     * the word forms {@code McPatcherProperties.getBoolean} already
     * accepted, plus the numeric forms it silently read as the fallback,
     * so {@code rotate=0} turned rotation on. An absent or blank key is
     * the silent default {@code true}, as with {@code axis=}/
     * {@code speed=}/{@code transition=}; a present garbled value warns
     * once per layer naming key and value and uses that default,
     * mirroring {@code axis=}/{@code transition=} instead of applying
     * as {@code true} unnamed.
     */
    private static boolean parseBoolean(String raw, String key, List<String> warnings) {
        if (raw == null || raw.isBlank()) {
            return true;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "on", "yes" -> true;
            case "false", "0", "off", "no" -> false;
            default -> {
                warnings.add("invalid " + key + " '" + raw.trim() + "'; using default true");
                yield true;
            }
        };
    }

    private static float parseFloat(String raw, float fallback, String key, List<String> warnings) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Float.parseFloat(raw.trim());
        } catch (NumberFormatException e) {
            warnings.add("invalid float for " + key + ": '" + raw + "'; using default " + fallback);
            return fallback;
        }
    }
}
