package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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

    // The three whitespace field sites below (numeric blend pair,
    // token lists, axis triple) used to ASCII-trim-copy every value
    // and run the shared \s+ regex split over that copy, per value
    // in every layer on pack load. Scan the field bounds in place
    // instead, cutting each field out of the original value once.
    // isAsciiWhitespace is exactly the regex \s set (space, tab,
    // CR, LF, VT, FF), so the fields are the old trim-then-split
    // fields; a blank value yields no fields, which every caller
    // already rules out before calling. Package-private so the
    // contract test can pin the helper, matching the earlier CIT /
    // CTM token-list scan seats. The hh:mm[:ss] time spellings scan
    // their colon bounds in place the same way (parseG5TimeTicks
    // below).
    static String[] whitespaceFields(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return whitespaceFields(value, start, end);
    }

    static String[] whitespaceFields(String value, int start, int end) {
        int count = 0;
        boolean inField = false;
        for (int i = start; i < end; i++) {
            if (isAsciiWhitespace(value.charAt(i))) {
                inField = false;
            } else if (!inField) {
                count++;
                inField = true;
            }
        }
        String[] fields = new String[count];
        int index = 0;
        int i = start;
        while (i < end) {
            while (i < end && isAsciiWhitespace(value.charAt(i))) {
                i++;
            }
            if (i >= end) {
                break;
            }
            int fieldStart = i;
            while (i < end && !isAsciiWhitespace(value.charAt(i))) {
                i++;
            }
            fields[index++] = value.substring(fieldStart, i);
        }
        return fields;
    }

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
            if (raw == null || isAsciiBlank(raw)) {
                return of(BlendMode.ADD);
            }
            // Match the named modes in place on the ASCII-trimmed
            // bounds: the old form materialised the trimmed copy and
            // its Locale.ROOT lower-cased copy of every blend value
            // just to switch on it. ASCII-only matching keeps the
            // same rulings - the only non-ASCII character whose ROOT
            // lower-case is a plain ASCII letter is the Kelvin sign
            // (to k), and no blend name contains k, so long-s,
            // dotless-i and dotted-capital-I spellings still miss
            // like any other mistyped name. The trimmed string is
            // only built on the numeric/unknown path below, which
            // splits and names it.
            int start = 0;
            int end = raw.length();
            while (start < end && isAsciiWhitespace(raw.charAt(start))) {
                start++;
            }
            while (end > start && isAsciiWhitespace(raw.charAt(end - 1))) {
                end--;
            }
            BlendMode named = namedMode(raw, start, end);
            if (named != null) {
                return of(named);
            }
            String[] parts = whitespaceFields(raw, start, end);
            if (parts.length == 2) {
                try {
                    int src = parsePlainInt(parts[0]);
                    int dst = parsePlainInt(parts[1]);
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
            warnings.add("unknown blend '" + raw.substring(start, end)
                    + "'; falling back to add");
            return of(BlendMode.ADD);
        }

        /**
         * The named blend mode the trimmed bounds spell, in any ASCII
         * case, or {@code null} when they spell none. color/none are
         * honoured in both profiles (#2746 ruling): the consumer
         * already implements both, and a pack shipping MCPatcher-era
         * names under optifine/ paths authored that render. custom
         * stays gated - it is a different mechanism, not an alias.
         */
        private static BlendMode namedMode(String raw, int start, int end) {
            return switch (end - start) {
                case 3 -> regionMatchesAsciiIgnoreCase(raw, start, "add")
                        ? BlendMode.ADD : null;
                case 4 -> regionMatchesAsciiIgnoreCase(raw, start, "burn")
                        ? BlendMode.BURN
                        : regionMatchesAsciiIgnoreCase(raw, start, "none")
                                ? BlendMode.NONE : null;
                case 5 -> regionMatchesAsciiIgnoreCase(raw, start, "alpha")
                        ? BlendMode.ALPHA
                        : regionMatchesAsciiIgnoreCase(raw, start, "dodge")
                                ? BlendMode.DODGE
                                : regionMatchesAsciiIgnoreCase(raw, start, "color")
                                        ? BlendMode.COLOR : null;
                case 6 -> regionMatchesAsciiIgnoreCase(raw, start, "screen")
                        ? BlendMode.SCREEN : null;
                case 7 -> regionMatchesAsciiIgnoreCase(raw, start, "overlay")
                        ? BlendMode.OVERLAY
                        : regionMatchesAsciiIgnoreCase(raw, start, "replace")
                                ? BlendMode.REPLACE : null;
                case 8 -> regionMatchesAsciiIgnoreCase(raw, start, "subtract")
                        ? BlendMode.SUBTRACT
                        : regionMatchesAsciiIgnoreCase(raw, start, "multiply")
                                ? BlendMode.MULTIPLY : null;
                default -> null;
            };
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

        public ParseResult {
            // Layer and rejection reason are one fact, not two:
            // valid() carries a layer and no reason, rejected() a
            // reason and no layer, and the scanner branches on
            // isValid() (layer alone) before logging the reason into
            // its rejected table. A direct caller could freeze both,
            // so the reason was silently dropped, or neither, so a
            // null reason reached that table unnamed; a blank reason
            // named nothing either. Refuse the desynced pair here.
            if ((layer == null) == (rejectionReason == null)) {
                throw new IllegalArgumentException(
                        "SkyLayer.ParseResult must carry exactly one of layer or rejectionReason");
            }
            if (rejectionReason != null && rejectionReason.isBlank()) {
                throw new IllegalArgumentException(
                        "SkyLayer.ParseResult rejectionReason must not be blank");
            }
            // Freeze the warnings at construction: valid()/rejected()
            // already copied the parser's list, but the record is
            // public, so a direct caller retained its live list and
            // warnings() handed that same mutable table back out -
            // producer or holder writes after construction moved the
            // result (and its equality/hash) the caller logs from.
            // List.copyOf keeps the parser's warning order and
            // refuses a null list or warning here instead of
            // faulting the logging, as the sibling scanner results
            // (SkyPackScanner.Result, MobPackScanner.Result) do.
            warnings = List.copyOf(warnings);
        }

        public boolean isValid() {
            return layer != null;
        }

        static ParseResult valid(SkyLayer layer, List<String> warnings) {
            return new ParseResult(layer, null, warnings);
        }

        static ParseResult rejected(String reason, List<String> warnings) {
            return new ParseResult(null, reason, warnings);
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

    /** This layer with its source texture path replaced (scanner-resolved actual spelling). */
    SkyLayer withSource(String resolvedSource) {
        return new SkyLayer(profile, propertiesPath, resolvedSource,
                startFadeInTicks, endFadeInTicks, startFadeOutTicks, endFadeOutTicks,
                blend, rotate, speed, axis, weather, biomes, heights, days,
                daysLoop, transitionSeconds, fade, cosA, cosB, cosC);
    }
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
            String canonical = canonicalKey(key);
            if (canonical == null) {
                warnings.add("unknown key '" + key + "' ignored");
            } else if (profileInapplicable(canonical, profile)) {
                warnings.add("key '" + key + "' is inapplicable under " + profile + "; ignored");
            }
        }

        String source = resolveSource(value(props, "source"), propertiesPath);
        if (source == null || isAsciiBlank(source)) {
            return ParseResult.rejected("missing or unsafe source path", warnings);
        }

        Blend blend = Blend.parse(value(props, "blend"), profile, warnings);
        if (blend == null) {
            return ParseResult.rejected("invalid blend '" + value(props, "blend") + "'", warnings);
        }

        boolean rotate = parseBoolean(value(props, "rotate"), "rotate", warnings);
        float speed = parseFloat(value(props, "speed"), 1.0f, "speed", warnings);
        // Non-finite speed is garbled in both profiles (Float.parseFloat accepts
        // NaN/Infinity forms; a NaN rotation would be silent). Negative speed
        // stays MCPatcher-legal (reverse rotation) and G5-invalid.
        if (!Float.isFinite(speed) || (profile == Profile.OPTIFINE_G5 && speed < 0.0f)) {
            return ParseResult.rejected("invalid speed: " + speed, warnings);
        }

        Axis axis = parseAxis(value(props, "axis"), warnings);

        if (profile == Profile.OPTIFINE_G5) {
            return parseOptifineG5(props, propertiesPath, source, blend, rotate, speed, axis, warnings);
        } else {
            return parseMcpatcher(props, propertiesPath, source, blend, rotate, speed, axis, warnings);
        }
    }

    /**
     * Known Custom Sky keys are recognised in any case: a pack
     * writing {@code SOURCE=}, {@code BLEND=} or
     * {@code STARTFADEIN=} names the same keys the canonical
     * spellings do (the {@code blend}/{@code weather}/boolean
     * values already fold case), instead of reading as defaults
     * (or a G5 layer rejected for missing fade times) and warning
     * as unknown keys. The exact canonical spelling wins when
     * both ship, so adding the variant never changes a pack that
     * already worked. Only the key folds; values keep their case.
     * The scanner's celestial {@code source} read goes through
     * {@link #value} too.
     */
    static String value(McPatcherProperties props, String key) {
        if (props.contains(key)) {
            return props.get(key);
        }
        String found = null;
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (equalsAsciiIgnoreCase(e.getKey(), key) && !e.getValue().isEmpty()) {
                found = e.getValue().get(e.getValue().size() - 1);
            }
        }
        return found;
    }

    // Known keys are fixed ASCII words recognised in any ASCII
    // case. equalsIgnoreCase also folds Unicode case, so a long-s
    // or dotless-i spelling landed as the known key instead of
    // warning as an unknown key like any other mistyped key.
    // Match ASCII-only; the weather values below use it too.
    static boolean equalsAsciiIgnoreCase(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        for (int i = 0; i < a.length(); i++) {
            if (asciiLower(a.charAt(i)) != asciiLower(b.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    // The boolean spelling the ASCII-trimmed bounds of a value spell,
    // matched in place: the old boolean form materialised the trimmed
    // copy and its Locale.ROOT lower-cased copy of every value just to
    // switch on the fixed spellings. Bounds are scanned once and the
    // trimmed length dispatches to the only spellings of that length,
    // instead of re-trimming the value for every candidate word. No
    // spelling contains k, and the only non-ASCII ROOT fold to a
    // plain ASCII letter is Kelvin to k, so long-s, dotless-i and
    // dotted-capital-I spellings still miss like any other typo,
    // and control padding stays in the bounds and misses too.
    /** 1 for a true spelling, -1 for a false spelling, 0 otherwise. */
    private static int booleanSpelling(String raw) {
        int start = 0;
        int end = raw.length();
        while (start < end && isAsciiWhitespace(raw.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(raw.charAt(end - 1))) {
            end--;
        }
        return switch (end - start) {
            case 1 -> raw.charAt(start) == '1' ? 1 : raw.charAt(start) == '0' ? -1 : 0;
            case 2 -> regionMatchesAsciiIgnoreCase(raw, start, "on") ? 1
                    : regionMatchesAsciiIgnoreCase(raw, start, "no") ? -1 : 0;
            case 3 -> regionMatchesAsciiIgnoreCase(raw, start, "yes") ? 1
                    : regionMatchesAsciiIgnoreCase(raw, start, "off") ? -1 : 0;
            case 4 -> regionMatchesAsciiIgnoreCase(raw, start, "true") ? 1 : 0;
            case 5 -> regionMatchesAsciiIgnoreCase(raw, start, "false") ? -1 : 0;
            default -> 0;
        };
    }

    // Same ASCII-only rule for a fixed spelling inside a longer
    // path (the assets/ source prefix, the .properties suffix):
    // regionMatches(ignoreCase) would also fold a long-s or
    // dotless-i spelling into the known one.
    private static boolean regionMatchesAsciiIgnoreCase(
            String s, int offset, String fixed) {
        if (offset < 0 || offset + fixed.length() > s.length()) {
            return false;
        }
        for (int i = 0; i < fixed.length(); i++) {
            if (asciiLower(s.charAt(offset + i)) != asciiLower(fixed.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }

    private static boolean contains(McPatcherProperties props, String key) {
        for (String k : props.asMap().keySet()) {
            if (equalsAsciiIgnoreCase(k, key)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> tokens(McPatcherProperties props, String key) {
        String v = value(props, key);
        if (v == null || isAsciiBlank(v)) {
            return List.of();
        }
        return List.of(whitespaceFields(v));
    }

    /** The canonical spelling of a known key in any case, or {@code null} when unknown. */
    private static String canonicalKey(String key) {
        for (String known : KNOWN_KEYS) {
            if (equalsAsciiIgnoreCase(known, key)) {
                return known;
            }
        }
        return null;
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
        int s0 = parseG5TimeTicks(value(props, "startFadeIn"));
        int s1 = parseG5TimeTicks(value(props, "endFadeIn"));
        int e1 = parseG5TimeTicks(value(props, "endFadeOut"));
        if (s0 < 0 || s1 < 0 || e1 < 0) {
            return ParseResult.rejected("missing or invalid required fade times (startFadeIn/endFadeIn/endFadeOut)",
                    warnings);
        }

        int e0;
        String rawStartFadeOut = value(props, "startFadeOut");
        if (rawStartFadeOut != null && !isAsciiBlank(rawStartFadeOut)) {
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
        String rawDaysLoop = value(props, "daysLoop");
        if (rawDaysLoop != null && !isAsciiBlank(rawDaysLoop)) {
            try {
                daysLoop = parsePlainInt(asciiTrim(rawDaysLoop));
            } catch (NumberFormatException e) {
                return ParseResult.rejected("invalid daysLoop: " + rawDaysLoop, warnings);
            }
        }
        if (daysLoop <= 0) {
            return ParseResult.rejected("daysLoop must be > 0 (got " + daysLoop + ")", warnings);
        }
        // The day index the evaluator computes is in [0, daysLoop), so a
        // days= list no range of which intersects that interval (days=8-9
        // at the default loop of 8, days=-1) can never match: the layer
        // silently never drew, with no warning. That is the present-but-
        // no-valid form heights=/weather= already reject whole; a range
        // that partly overlaps the loop still narrows the layer.
        boolean anyDayInLoop = days.isEmpty();
        for (IntRange range : days) {
            if (range.max() >= 0 && range.min() < daysLoop) {
                anyDayInLoop = true;
                break;
            }
        }
        if (!anyDayInLoop) {
            return ParseResult.rejected(
                    "days has no day inside daysLoop=" + daysLoop, warnings);
        }

        float transition = parseFloat(value(props, "transition"), DEFAULT_TRANSITION_SECONDS, "transition", warnings);
        if (Float.isNaN(transition) || Float.isInfinite(transition) || transition < 0.0f) {
            warnings.add("invalid transition '" + value(props, "transition")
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
        boolean fade = parseBoolean(value(props, "fade"), "fade", warnings);
        int s0Ticks = -1;
        int s1Ticks = -1;
        int e0Ticks = -1;
        int e1Ticks = -1;
        double cosA = 0.0;
        double cosB = 0.0;
        double cosC = 0.0;

        if (fade) {
            int s0Sec = parseMcpatcherTimeSeconds(value(props, "startFadeIn"));
            int s1Sec = parseMcpatcherTimeSeconds(value(props, "endFadeIn"));
            int e1Sec = parseMcpatcherTimeSeconds(value(props, "endFadeOut"));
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
        if (raw == null) {
            return -1;
        }
        // Scan the colon bounds in place instead of trim-copying the
        // value, running the colon regex split into an array of field
        // substrings, then trim-copying each field again, for every
        // fade time in every sky layer on pack load; the fields are
        // only parsed, never kept. Exactly one colon inside the
        // ASCII-trimmed bounds is the old split's two-field ruling, so
        // the trailing-colon form "12:30:" stays invalid like its
        // neighbours "12:" and "12::30".
        int start = 0;
        int end = raw.length();
        while (start < end && isAsciiWhitespace(raw.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(raw.charAt(end - 1))) {
            end--;
        }
        int colon = indexOfColon(raw, start, end);
        if (colon < 0 || indexOfColon(raw, colon + 1, end) >= 0) {
            return -1;
        }
        int hh = parseTimeField(raw, start, colon);
        int mm = parseTimeField(raw, colon + 1, end);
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
        if (raw == null) {
            return -1;
        }
        // Colon bounds in place, as in parseG5TimeTicks: one or two
        // colons inside the ASCII-trimmed bounds is the old split's
        // two-or-three-field ruling, so "12:30:" and "12:30:45:" stay
        // invalid like "12:", "12::30" and "12:30:45:00".
        int start = 0;
        int end = raw.length();
        while (start < end && isAsciiWhitespace(raw.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(raw.charAt(end - 1))) {
            end--;
        }
        int colon = indexOfColon(raw, start, end);
        if (colon < 0) {
            return -1;
        }
        int secondColon = indexOfColon(raw, colon + 1, end);
        if (secondColon >= 0 && indexOfColon(raw, secondColon + 1, end) >= 0) {
            return -1;
        }
        int hh = parseTimeField(raw, start, colon);
        int mm = parseTimeField(raw, colon + 1, secondColon >= 0 ? secondColon : end);
        int ss = secondColon >= 0 ? parseTimeField(raw, secondColon + 1, end) : 0;
        if (hh < 0 || hh > 23 || mm < 0 || mm > 59 || ss < 0 || ss > 59) {
            return -1;
        }
        return hh * 3600 + mm * 60 + ss;
    }

    /**
     * One {@code hh}/{@code mm}/{@code ss} field: plain digits only.
     * {@link Integer#parseInt} would also accept a leading {@code +}
     * ({@code +12:30}, {@code 12:+30}) and signed zero ({@code -0:30})
     * as the plain form, even though the {@code hh:mm[:ss]} grammar
     * writes neither and negative/garbled fields already return
     * {@code -1} invalid, mirroring the sky range ends.
     *
     * @return the field value, or {@code -1} if not plain digits.
     */
    private static int indexOfColon(String raw, int from, int end) {
        int colon = raw.indexOf(':', from);
        return colon < end ? colon : -1;
    }

    private static int parseTimeField(String raw, int from, int to) {
        int start = from;
        int end = to;
        while (start < end && isAsciiWhitespace(raw.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(raw.charAt(end - 1))) {
            end--;
        }
        if (start == end) {
            return -1;
        }
        int value = 0;
        for (int i = start; i < end; i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            int digit = c - '0';
            // The old Integer.parseInt overflow ruling: a digit run
            // past Integer.MAX_VALUE is invalid, not wrapped.
            if (value > (Integer.MAX_VALUE - digit) / 10) {
                return -1;
            }
            value = value * 10 + digit;
        }
        return value;
    }

    // Plain-digit guards in this class run for every time field and range
    // end a sky layer declares on pack load. Each used to allocate a
    // chars() stream (plus its lambda) just to scan a short token; these
    // in-place scans accept exactly the same spellings: non-empty, every
    // char in '0'..'9' (fullwidth and other Unicode digits still miss),
    // and for signed zero every char '0'.
    // Package-private pure seat so the contract test judges the scan
    // directly against the old stream form.
    static boolean isAllZeroDigits(String text) {
        if (text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != '0') {
                return false;
            }
        }
        return true;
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
        // Already-normalized names (a plain lowercase registry id with
        // no namespace, separator or alias left to apply) are their own
        // canonical form; SkyFrameInputs runs this on the camera biome
        // every construction and pack load runs it per biomes= token,
        // so hand the immutable input back instead of building a
        // StringBuilder and a fresh copy of the same characters. Any
        // character the general path would drop, fold, reject or treat
        // as a namespace colon keeps that path below unchanged.
        if (!raw.isEmpty() && !"nether".equals(raw) && !"thenether".equals(raw)) {
            boolean alreadyNormalized = true;
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == ':' || c == '_' || c == '-'
                        || (c >= 'A' && c <= 'Z')
                        || (c <= ' ' && !isAsciiWhitespace(c))
                        || isAsciiWhitespace(c)
                        || (c > ' ' && Character.isWhitespace(c))) {
                    alreadyNormalized = false;
                    break;
                }
            }
            if (alreadyNormalized) {
                return raw;
            }
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            // Character.isWhitespace also drops Unicode spaces and
            // the FS-GS-RS-US controls anywhere in the name, so
            // extreme<em-space>hills canonicalised to extremehills.
            // Only ASCII whitespace drops; a control/Unicode pad
            // makes the token invalid, like other garbled tokens.
            if ((c <= ' ' && !isAsciiWhitespace(c))
                    || (c > ' ' && Character.isWhitespace(c))) {
                return null;
            }
            if (!isAsciiWhitespace(c) && c != '_' && c != '-') {
                // ASCII-only lowercasing: Character.toLowerCase also
                // folds the Kelvin sign (U+212A) to 'k', so a biomes=
                // token spelled with it matched the real biome instead
                // of staying a differing name.
                sb.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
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
        // The scanners accept ASSETS/OPTIFINE folder spellings and carry
        // the pack's actual spelling into the properties path, so the
        // constructed forms below must reuse that spelling: building
        // lowercase assets/minecraft/mcpatcher/... for a pack shipping
        // ASSETS/minecraft/OPTIFINE/... names a file the pack does not
        // have and the layer is rejected as source-not-found. One
        // in-place scan of the first three segments reads that spelling
        // instead of a split("/") per extract helper (three arrays plus
        // every segment string per resolve, on the CIT armor path too).
        // The bounds keep split's trailing-empty dropping: the
        // namespace counts only when a non-'/' character follows the
        // first slash, so "assets//" still defaults to minecraft the
        // way the split form did, while "assets//sky/..." still reads
        // the empty namespace.
        String assets = "assets";
        String namespace = "minecraft";
        String root = "mcpatcher";
        int firstSlash = normalizedProps.indexOf('/');
        int assetsEnd = firstSlash < 0 ? normalizedProps.length() : firstSlash;
        if (assetsEnd == "assets".length()
                && regionMatchesAsciiIgnoreCase(normalizedProps, 0, "assets")) {
            assets = normalizedProps.substring(0, assetsEnd);
            if (firstSlash >= 0) {
                int secondSlash = normalizedProps.indexOf('/', firstSlash + 1);
                int namespaceEnd = secondSlash < 0
                        ? normalizedProps.length() : secondSlash;
                if (hasNonSlash(normalizedProps, firstSlash + 1)) {
                    namespace = normalizedProps.substring(
                            firstSlash + 1, namespaceEnd);
                }
                if (secondSlash >= 0) {
                    int thirdSlash = normalizedProps.indexOf('/', secondSlash + 1);
                    int rootEnd = thirdSlash < 0
                            ? normalizedProps.length() : thirdSlash;
                    int rootLength = rootEnd - (secondSlash + 1);
                    if ((rootLength == "mcpatcher".length()
                                    && regionMatchesAsciiIgnoreCase(
                                            normalizedProps, secondSlash + 1, "mcpatcher"))
                            || (rootLength == "optifine".length()
                                    && regionMatchesAsciiIgnoreCase(
                                            normalizedProps, secondSlash + 1, "optifine"))) {
                        root = normalizedProps.substring(secondSlash + 1, rootEnd);
                    }
                }
            }
        }

        String resolved;
        if (rawSource == null || isAsciiBlank(rawSource)) {
            if (regionMatchesAsciiIgnoreCase(normalizedProps,
                    normalizedProps.length() - ".properties".length(),
                    ".properties")) {
                resolved = normalizedProps.substring(0, normalizedProps.length() - ".properties".length()) + ".png";
            } else {
                return null;
            }
        } else {
            String s = asciiTrim(rawSource).replace('\\', '/');
            if (s.startsWith("./")) {
                resolved = dir.isEmpty() ? s.substring(2) : dir + "/" + s.substring(2);
            } else if (s.startsWith("~/")) {
                resolved = assets + "/" + namespace + "/" + root + "/" + s.substring(2);
            } else if (regionMatchesAsciiIgnoreCase(s, 0, "assets/")) {
                // Full pack path in the author's spelling (ASSETS/... too).
                resolved = s;
            } else if (s.indexOf(':') >= 0) {
                int colon = s.indexOf(':');
                String ns = s.substring(0, colon);
                String rest = s.substring(colon + 1);
                if (rest.startsWith("/")) {
                    rest = rest.substring(1);
                }
                // Reuse the pack's assets spelling only for its own
                // namespace; another namespace's folder may ship in the
                // canonical lowercase spelling beside an ASSETS twin.
                resolved = (ns.equals(namespace) ? assets : "assets") + "/" + ns + "/" + rest;
            } else if (s.startsWith("/")) {
                resolved = assets + "/" + namespace + "/" + s.substring(1);
            } else if (s.indexOf('/') < 0) {
                resolved = dir.isEmpty() ? s : dir + "/" + s;
            } else {
                resolved = assets + "/" + namespace + "/" + s;
            }
        }

        // Reject any path traversal outside the pack, scanning the
        // segments in place instead of split("/") materialising every
        // segment string.
        int segStart = 0;
        while (true) {
            int slash = resolved.indexOf('/', segStart);
            int segEnd = slash < 0 ? resolved.length() : slash;
            if (segEnd - segStart == 2
                    && resolved.charAt(segStart) == '.'
                    && resolved.charAt(segStart + 1) == '.') {
                return null;
            }
            if (slash < 0) {
                break;
            }
            segStart = slash + 1;
        }
        return resolved;
    }

    /** Whether any character from {@code from} on is not {@code '/'}. */
    private static boolean hasNonSlash(String s, int from) {
        for (int i = from; i < s.length(); i++) {
            if (s.charAt(i) != '/') {
                return true;
            }
        }
        return false;
    }

    private static Axis parseAxis(String raw, List<String> warnings) {
        if (raw == null || isAsciiBlank(raw)) {
            return DEFAULT_AXIS;
        }
        String[] parts = whitespaceFields(raw);
        if (parts.length != 3) {
            warnings.add("invalid axis '" + raw + "'; using default");
            return DEFAULT_AXIS;
        }
        try {
            float x = parsePlainFloat(parts[0]);
            float y = parsePlainFloat(parts[1]);
            float z = parsePlainFloat(parts[2]);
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
        if (!contains(props, "weather")) {
            return Collections.unmodifiableSet(EnumSet.of(Weather.CLEAR));
        }
        EnumSet<Weather> set = EnumSet.noneOf(Weather.class);
        for (String token : tokens(props, "weather")) {
            // Match in place instead of lower-casing a copy of
            // every token; the three spellings have distinct
            // lengths, so only the candidate of the token's length
            // is compared. No spelling contains k, so the Kelvin
            // fold cannot reach them and lookalikes still miss.
            Weather weather = switch (token.length()) {
                case 5 -> equalsAsciiIgnoreCase(token, "clear") ? Weather.CLEAR : null;
                case 4 -> equalsAsciiIgnoreCase(token, "rain") ? Weather.RAIN : null;
                case 7 -> equalsAsciiIgnoreCase(token, "thunder") ? Weather.THUNDER : null;
                default -> null;
            };
            if (weather != null) {
                set.add(weather);
            } else {
                warnings.add("unknown weather token '" + token + "' ignored");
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
        if (!contains(props, "biomes")) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String token : tokens(props, "biomes")) {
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
        if (!contains(props, key)) {
            return List.of();
        }
        List<String> tokens = tokens(props, key);
        boolean parenthesisedEnds = "heights".equals(key);
        List<IntRange> out = new ArrayList<>();
        for (String token : tokens) {
            if (out.size() >= MAX_LIST_ENTRIES) {
                warnings.add(key + " list truncated at " + MAX_LIST_ENTRIES);
                return null;
            }
            IntRange range = parseRange(asciiTrim(token), parenthesisedEnds);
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
                Integer single = parseRangeEnd(token, 0, token.length(), true);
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
                Integer single = parseRangeEnd(token, 0, token.length(), parenthesisedEnds);
                return single == null ? null : new IntRange(single, single);
            }
        }
        // Scan each end by bounds in the token instead of cutting both
        // ends out with substring (and copying a parenthesised or
        // negative end again below) for every heights=/days= token in
        // every sky layer on pack load; the ends are only parsed,
        // never kept.
        Integer min = parseRangeEnd(token, 0, dash, parenthesisedEnds);
        Integer max = parseRangeEnd(token, dash + 1, token.length(), parenthesisedEnds);
        return min == null || max == null ? null : new IntRange(min, max);
    }

    private static Integer parseRangeEnd(String text, int start, int end, boolean parenthesised) {
        while (start < end && isAsciiWhitespace(text.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
            end--;
        }
        boolean wrapped = parenthesised && end - start > 2
                && text.charAt(start) == '(' && text.charAt(end - 1) == ')';
        if (wrapped) {
            start++;
            end--;
        }
        // Ends are plain digits, a negative end only as -N (or (-N)
        // for heights=): parseInt would also accept a leading '+'
        // (+64) and signed zero (-0), landing them as the plain
        // form, mirroring CTM heights= / CIT range ends.
        boolean negative = start < end && text.charAt(start) == '-';
        int digitsStart = negative ? start + 1 : start;
        if (digitsStart == end) {
            return null;
        }
        boolean allZero = true;
        for (int i = digitsStart; i < end; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            if (c != '0') {
                allZero = false;
            }
        }
        if (negative && allZero) {
            return null;
        }
        try {
            int value = Integer.parseInt(text, start, end, 10);
            // Parentheses are only the negative-end spelling ((-3)-64);
            // a parenthesised non-negative end ((64), (-0), (+64)) is
            // garbled, not the plain form, mirroring CTM heights=.
            return wrapped && value >= 0 ? null : value;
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
        if (raw == null || isAsciiBlank(raw)) {
            return true;
        }
        // Match in place on the trimmed bounds instead of
        // materialising the trimmed and lower-cased copies; the
        // trimmed string is only built for the warning.
        int spelling = booleanSpelling(raw);
        if (spelling > 0) {
            return true;
        }
        if (spelling < 0) {
            return false;
        }
        warnings.add("invalid " + key + " '" + asciiTrim(raw) + "'; using default true");
        return true;
    }

    /**
     * Plain-digits integer for the numeric blend factors and
     * {@code daysLoop=}: {@code Integer.parseInt} would also accept a
     * leading {@code +} ({@code +770}, {@code daysLoop=+8}) and signed
     * zero ({@code -0} as a 0 factor), landing them as the plain form
     * even though the grammar writes plain digits, mirroring the sky
     * range ends. Garbled forms throw like {@code parseInt} did, so
     * callers keep their existing invalid/rejected handling.
     *
     * <p>The value accumulates in the digit scan itself instead of
     * validating first and letting {@code Integer.parseInt} walk the
     * same digits a second time (throwing on overflow). Accumulation
     * stops once the value passes {@code Integer.MAX_VALUE} but the
     * scan finishes, so a garbled tail still reports as garbled and
     * only an all-digit overflow reports the {@code parseInt}
     * overflow message; long leading zeros still land on their value.
     */
    private static int parsePlainInt(String text) {
        if (text.isEmpty()) {
            throw new NumberFormatException("not plain digits: " + text);
        }
        int value = 0;
        boolean overflow = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException("not plain digits: " + text);
            }
            if (!overflow) {
                int digit = c - '0';
                if (value > (Integer.MAX_VALUE - digit) / 10) {
                    overflow = true;
                } else {
                    value = value * 10 + digit;
                }
            }
        }
        if (overflow) {
            throw new NumberFormatException("For input string: \"" + text + "\"");
        }
        return value;
    }

    /**
     * {@code Float.parseFloat} accepts Java spellings, so
     * {@code speed=+1.5}, {@code speed=1.5f}, {@code speed=1.5d} and
     * the hex float {@code speed=0x1.0p1} (likewise
     * {@code transition=} and {@code axis=} components) landed as
     * the plain form even though the grammar writes plain decimal,
     * mirroring the sky blend / daysLoop plain-digits guard. Only
     * plain decimal lands: canonical, negative, exponent
     * ({@code 1e+30}), {@code .5}/{@code 5.}, signed-zero and
     * NaN/Infinity forms keep their existing handling, and garbled
     * forms throw like {@code parseFloat} did so callers keep their
     * existing invalid/default warnings.
     */
    private static float parsePlainFloat(String text) {
        // Float.parseFloat trims controls itself, so a control-padded
        // value the asciiTrim above deliberately left in place would
        // still land through it; refuse any remaining padded edge.
        if (!text.isEmpty() && (text.charAt(0) <= ' '
                || Character.isWhitespace(text.charAt(0))
                || text.charAt(text.length() - 1) <= ' '
                || Character.isWhitespace(text.charAt(text.length() - 1)))) {
            throw new NumberFormatException("padded float: " + text);
        }
        if (text.startsWith("+")) {
            throw new NumberFormatException("plus-signed float: " + text);
        }
        if (!isPlainDecimal(text)) {
            throw new NumberFormatException("not plain decimal: " + text);
        }
        return Float.parseFloat(text);
    }

    // Plain decimal, or the NaN/Infinity spellings whose handling
    // callers already own: optional '-', digits with an optional
    // fraction (or a leading-dot fraction), optional exponent.
    // An f/d suffix and a hex float are Java spellings, not this
    // grammar, so they refuse here like other garbled values.
    private static boolean isPlainDecimal(String text) {
        String body = text.startsWith("-") ? text.substring(1) : text;
        if (body.equals("NaN") || body.equals("Infinity")) {
            return true;
        }
        int i = 0;
        int digits = 0;
        while (i < body.length() && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
            i++;
            digits++;
        }
        if (i < body.length() && body.charAt(i) == '.') {
            i++;
            while (i < body.length() && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
                i++;
                digits++;
            }
        }
        if (digits == 0) {
            return false;
        }
        if (i < body.length() && (body.charAt(i) == 'e' || body.charAt(i) == 'E')) {
            i++;
            if (i < body.length() && (body.charAt(i) == '+' || body.charAt(i) == '-')) {
                i++;
            }
            int exponentDigits = 0;
            while (i < body.length() && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
                i++;
                exponentDigits++;
            }
            if (exponentDigits == 0) {
                return false;
            }
        }
        return i == body.length();
    }

    // Properties whitespace is ASCII: String.trim also strips the
    // FS-GS-RS-US controls and every control at or below space, so a
    // blend, weather token, fade time, axis or speed padded with one
    // (a properties unicode escape decodes to it) landed as the
    // genuine value. Strip space/tab/CR/LF/VT/FF only; control
    // padding stays in the token and warns/rejects like garbage.
    private static String asciiTrim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isAsciiWhitespace(text.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
    }

    // String.isBlank also reads Unicode whitespace and the
    // FS-GS-RS-US controls as blank, so a value that is only an
    // escaped control/em-space pad (source=\\u001c, blend=\\u001c,
    // weather=\\u001c) read as absent and took the default/no-
    // condition path. Only ASCII whitespace is blank here; a
    // control-only value is present garbage and warns/rejects
    // through the existing handling.
    private static boolean isAsciiBlank(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!isAsciiWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static float parseFloat(String raw, float fallback, String key, List<String> warnings) {
        if (raw == null || isAsciiBlank(raw)) {
            return fallback;
        }
        try {
            return parsePlainFloat(asciiTrim(raw));
        } catch (NumberFormatException e) {
            warnings.add("invalid float for " + key + ": '" + raw + "'; using default " + fallback);
            return fallback;
        }
    }
}
