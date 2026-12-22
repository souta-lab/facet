package org.soutalab.facet.vulkan;

/**
 * Native fog owner shared by terrain, visibility and immediate drawing. Vanilla setters terminate here;
 * the direct-GL compatibility adapter reads and writes this same owner.
 * <p>
 * The immediate path had no fog of any kind, so every batch vanilla blends into the horizon - the sky dome, the
 * horizon plane, the water surface, the clouds - arrived as its own flat colour. The state is captured per batch
 * ({@link #snapshot()}, taken where the other per-group state is taken) rather than read at flush time, because
 * {@code RenderGlobal.renderSky} turns fog on for the dome and off again for the sun and the moon inside the same pass.
 * The backend writes the captured values into the push block at 128..207; this class owns the state and its selector.
 */
public final class ImmediateFogState {
    private static final ImmediateFogState CURRENT = new ImmediateFogState();
    public static ImmediateFogState current() { return CURRENT; }

    private final NativeRasterState boundaries;
    ImmediateFogState() { this(NativeRasterState.current()); }
    ImmediateFogState(NativeRasterState boundaries) { this.boundaries = boundaries; }
    public void enabled(boolean value) {
        if (this.enabled != value) this.boundaries.flushBeforeChange();
        this.enabled = value; this.mirrored = true;
        syncTable();
    }
    public void parameter(int pname, float value) {
        parameterInternal(pname, value, true);
    }

    /**
     * The table write-through's entry (see {@code RenderStateTable.writeFogToOwner}): the same state
     * update as {@link #parameter} but NOT a parameter feed. The table mirrors its whole fog record
     * into this owner on any fog change - including an enable toggle alone, whose record still holds
     * the table's initial tuple - so counting it as a feed made {@link #parametersFed()} true from the
     * first {@code enableFog} of a session and defeated the q-0920 guard (q-facet-v040-0924 census).
     */
    public void parameterMirrored(int pname, float value) {
        parameterInternal(pname, value, false);
    }

    /**
     * Whether a {@code glFog} parameter is one this owner stores, with a value GL accepts: mode
     * (0x0B65) one of GL_LINEAR/GL_EXP/GL_EXP2, density (0x0B62) finite and non-negative (GL makes
     * a negative density GL_INVALID_VALUE with state unchanged), start/end (0x0B63/0x0B64) as given,
     * fog-distance mode (0x855A) GL_EYE_RADIAL_NV (0x855B) or GL_EYE_PLANE_ABSOLUTE_NV (0x855C).
     * Anything else - GL_FOG_INDEX, a scalar colour pname, garbage - is refused by both fog stores
     * with no mutation and no fed flag: counting it as a feed defeated the {@link #parametersFed()}
     * black-fog guard with zero parameters stored (issue #3072). Shared so the table store and this
     * owner cannot drift on the rule.
     */
    public static boolean validParameter(int pname, float value) {
        switch (pname) {
            case 0x0B65: {
                int mode = (int) value;
                return mode == 9729 || mode == 2048 || mode == 2049;
            }
            case 0x0B62:
                return Float.isFinite(value) && value >= 0.0f;
            case 0x0B63:
            case 0x0B64:
                return true;
            case 0x855A: {
                int distanceMode = (int) value;
                return distanceMode == 0x855B || distanceMode == 0x855C;
            }
            default:
                return false;
        }
    }

    private void parameterInternal(int pname, float value, boolean genuine) {
        if (!validParameter(pname, value)) {
            return;
        }
        if (genuine) {
            this.parametersFed = true;
            this.paramArrivals++;
            if (this.firstParamCaller == null) this.firstParamCaller = callerStack();
        } else {
            this.mirrorParamArrivals++;
        }
        float old;
        switch (pname) {
            case 0x0B65: old = this.glMode; value = (int) value; break;
            case 0x0B62: old = this.density; break;
            case 0x0B63: old = this.start; break;
            case 0x0B64: old = this.end; break;
            case 0x855A: old = this.radialRequested ? 1 : 0; value = (int) value == 0x855B ? 1 : 0; break;
            default: return;
        }
        if (old != value) this.boundaries.flushBeforeChange();
        switch (pname) {
            case 0x0B65: this.glMode = (int) value; break;
            case 0x0B62: this.density = value; break;
            case 0x0B63: this.start = value; break;
            case 0x0B64: this.end = value; break;
            case 0x855A: this.radialRequested = value != 0; break;
        }
        this.mirrored = true;
        syncTable();
    }
    // GL's initial fog colour is opaque black, and the table store and
    // FogState both start at alpha 1: this owner starting at 0 made
    // colorAlpha() (and a table sync from this owner) read transparent
    // fog until the first colour arrived.
    private float alpha = 1.0f;
    private final float[] cachedFogColor = new float[] {0.0f, 0.0f, 0.0f, 1.0f};
    public void color(float r, float g, float b) { color(r, g, b, 1.0f); }
    public void color(float r, float g, float b, float a) {
        colorInternal(r, g, b, a, true);
    }

    /** The table write-through's colour entry: same update as {@link #color}, not a feed (see {@link #parameterMirrored}). */
    public void colorMirrored(float r, float g, float b, float a) {
        colorInternal(r, g, b, a, false);
    }

    /**
     * Whether a fog colour can be stored: every component finite. A
     * non-finite component is refused by both fog stores with no mutation
     * and no fed flag, the same rule {@link #validParameter} applies to the
     * scalar parameters - storing it marked the parameters fed and handed
     * NaN/Infinity to the terrain FogBlock and the immediate snapshot.
     * Finite values are stored as given. Shared so the table store and this
     * owner cannot drift on the rule.
     */
    public static boolean validColor(float r, float g, float b, float a) {
        return Float.isFinite(r) && Float.isFinite(g) && Float.isFinite(b) && Float.isFinite(a);
    }

    private void colorInternal(float r, float g, float b, float a, boolean genuine) {
        if (!validColor(r, g, b, a)) {
            return;
        }
        if (genuine) {
            this.parametersFed = true;
            this.colorArrivals++;
            if (this.firstColorCaller == null) this.firstColorCaller = callerStack();
        } else {
            this.mirrorColorArrivals++;
        }
        if (this.red != r || this.green != g || this.blue != b) this.boundaries.flushBeforeChange();
        this.red = r; this.green = g; this.blue = b; this.alpha = a; this.mirrored = true;
        this.cachedFogColor[0] = r;
        this.cachedFogColor[1] = g;
        this.cachedFogColor[2] = b;
        // The cached tuple is the whole colour: leaving [3] at its initial
        // 1.0 handed getFogColor() readers a stale opaque alpha while
        // colorAlpha() reported the stored one.
        this.cachedFogColor[3] = a;
        syncTable();
    }

    /**
     * The fog write-through's other half (see {@code RenderStateTable}'s fog setters): in
     * single-table mode the table is the GlStateManager route's fog store, so a write that
     * arrives here from the raw glFog route - the capture entry's replayed fog commands, a
     * capability toggle, an attribute pop - is mirrored into the table, whose own
     * write-through back into this owner then lands as a value-guarded no-op, so the pair
     * cannot recurse. With the probe off nothing is written and this owner stays the only
     * fog store, exactly as before the cutover.
     */
    /** Depth of {@code RenderStateTable.writeFogToOwner} write-throughs currently in flight. */
    private int tableMirrorSyncDepth;

    /**
     * Marks the start of the table's write-through into this owner: writes inside it are the
     * table's record arriving, so the owner's own mirror sync back into the table must not run -
     * it republishes this owner's whole record, and during a write-through that record is still
     * the pre-write one, so the echo rolled the table's just-written genuine values back to the
     * stale tuple on every fog call (q-facet-v040-0923: 16,218 genuine table arrivals in the
     * q-0926 leg, tuple never moved). The table is the origin of the write; there is nothing
     * for the echo to add.
     */
    public void beginTableMirrorSync() { this.tableMirrorSyncDepth++; }

    /** Marks the end of the table's write-through into this owner. */
    public void endTableMirrorSync() { this.tableMirrorSyncDepth--; }

    private void syncTable() {
        if (this.tableMirrorSyncDepth > 0) {
            return;
        }
        if (!org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            return;
        }
        org.soutalab.facet.vulkan.lane2.RenderStateTable table =
                org.soutalab.facet.vulkan.lane2.RenderStateTable.current();
        table.beginFogMirrorSync();
        try {
        table.setFogEnabled(this.enabled);
        table.setFogParameter(0x0B65, this.glMode);
        table.setFogParameter(0x0B62, this.density);
        table.setFogParameter(0x0B63, this.start);
        table.setFogParameter(0x0B64, this.end);
        table.setFogParameter(0x855A, this.radialRequested ? 0x855B : 0x855C);
        table.setFogColor(this.red, this.green, this.blue, this.alpha);
        } finally {
            table.endFogMirrorSync();
        }
    }
    public float colorAlpha() { return this.alpha; }
    public boolean enabled() { return this.enabled; }
    /**
     * Whether any fog parameter (mode, density, start, end or colour) has ever been supplied to
     * this owner, by any route. The enable toggle alone does not set it: a frame can latch
     * {@code enabled == true} while every parameter still holds this class's initial values
     * (start 0, end 1, density 1, black colour, EXP mode) because the game's {@code setupFog}
     * parameter calls never arrived - the q-facet-v040-0919 capture measured exactly that tuple
     * applied to the terrain FogBlock, where it saturates the fragment fog factor to 1.0 and
     * mixes every fragment to black. Such a tuple is not a fog the game asked for, and the
     * terrain feed treats it as no fog (mode 0). A real {@code setupFog} always supplies
     * parameters before terrain draws, so a genuine fog is never suppressed by this check.
     */
    public boolean parametersFed() { return this.parametersFed; }
    /** Whether radial fog distance was requested (GL_FOG_DISTANCE_MODE 0x855A); read by the state table's household sync. */
    public boolean radialRequested() { return this.radialRequested; }
    public int glMode() { return this.glMode; }
    public float getFogStart() { return this.start; }
    public float getFogEnd() { return this.end; }
    public float getFogDensity() { return this.density; }
    public float getFogCutoff() { return this.end; }
    public int getFogShapeIndex() { return 0; }
    public float[] getFogColor() { return this.cachedFogColor; }
    /** The GL fog mode constant in force (0x2600 linear / 0x0800 exp / 0x0801 exp2), or 0 when fog is off. */
    public int glFogMode() {
        return this.enabled ? this.glMode : 0;
    }

    /**
     * Which distance the fog coordinate uses: {@code radial} (the distance from the eye), {@code planar} (the
     * eye-space depth) or {@code auto} (whichever the game asked for with {@code GL_NV_fog_distance}).
     * <p>
     * The default is radial rather than auto because the GL-less leg cannot answer the extension query - the stub
     * returns an empty extension string, so {@code setupFog} never sets {@code GL_EYE_RADIAL_NV} there while the same
     * game code does on a driver that has the extension. Radial is also what the terrain path already uses for its own
     * fog (sodium's {@code getFragDistance} is the camera distance) and that path is accepted against the GL bridge.
     */
    static final String DISTANCE =
            org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.immediateFogDistance", "radial").trim()
                    .toLowerCase(java.util.Locale.ROOT);
    /** {@link #DISTANCE} resolved once: the selector ran two String equals per fog-enabled group. */
    private static final boolean DISTANCE_PLANAR = "planar".equals(DISTANCE);
    private static final boolean DISTANCE_AUTO = "auto".equals(DISTANCE);
    /** Bounded, like the other per-run diagnostics: the fog state changes a handful of times per frame. */
    private static final int LOG_LIMIT = org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.vulkan.immediateFogLog", 8).intValue();

    boolean enabled;
    /** Set the first time a fog parameter or colour arrives; see {@link #parametersFed()}. */
    boolean parametersFed;
    // --- q-facet-v040-0924 arrival census: who actually supplies parameters to this owner. ---
    // Genuine arrivals enter through parameter()/color() (the raw-GL route and the capture replay);
    // mirrored arrivals enter through parameterMirrored()/colorMirrored() from the table
    // write-through. The first genuine caller of each kind is kept once, as a stack line.
    int paramArrivals;
    int colorArrivals;
    int mirrorParamArrivals;
    int mirrorColorArrivals;
    private String firstParamCaller;
    private String firstColorCaller;

    public int paramArrivals() { return this.paramArrivals; }
    public int colorArrivals() { return this.colorArrivals; }
    public int mirrorParamArrivals() { return this.mirrorParamArrivals; }
    public int mirrorColorArrivals() { return this.mirrorColorArrivals; }
    public String firstParamCaller() { return this.firstParamCaller; }
    public String firstColorCaller() { return this.firstColorCaller; }
    /** The GL fog mode: 9729 LINEAR, 2048 EXP, 2049 EXP2 - the values {@code GlStateManager.FogState} carries. */
    int glMode = 2048;
    float density = 1.0f;
    float start;
    float end = 1.0f;
    float red;
    float green;
    float blue;
    /** Set when the game asks for {@code GL_EYE_RADIAL_NV}; the GL-less stub's empty extension list keeps it false. */
    boolean radialRequested;
    /**
     * Set the first time any fog state arrives from {@code GlStateManager}. This is what {@link #available()} answers
     * with: a mixin that did not apply leaves it false, and a caller that would refuse a fogged draw on the grounds that
     * the path has no fog must keep refusing in that case rather than draw the raw colour.
     */
    boolean mirrored;
    /** Groups drawn with fog on: the number the fog line reports beside the state. */
    int groups;

    private int logs;
    private int logChecks;
    /** The last line {@link #log} printed, so a change is logged rather than every frame's repeat. */
    private String lastLogged = "";
    private int periodicLines;
    private long periodicNanos;

    /** {@return whether the game's own fog state has reached this mirror at least once}. */
    boolean available() {
        return this.mirrored;
    }

    // --- R-105 feed/latch census: observation only; nothing here writes the fog state above. ---
    // The feed counters advance only from the GlStateManager mixin (noteFeedEnable/noteFeedDisable). The
    // adapter path calls enabled(...) directly and is deliberately not counted, so a leg can tell "the mixin
    // never fired" apart from "the state arrived by another route". The latch counters advance from the
    // terrain backend's per-frame fog latch with the value it actually read. Together with stateId() they
    // separate the three seats the static diagnosis could not: (a) no feed at all, (b) a disable interrupting
    // between setupFog and the latch, (c) the mixin and the backend holding different instances.
    int feedEnable;
    int feedDisable;
    int latchEnabled;
    int latchDisabled;
    /** Bounded FACET_FOG_FEED lines per instance, like the other per-run diagnostics. */
    private static final int FEED_LOG_LIMIT = 4;
    private int feedLogs;
    /** The caller stack of the first mixin-fed disable, kept once: an interrupting caller names itself here. */
    private String firstDisableCaller;

    /** One mixin-fed {@code GlStateManager.enableFog}: the feed side of the R-105 census. */
    public void noteFeedEnable() {
        this.feedEnable++;
        logFeed("enable", null);
    }

    /** One mixin-fed {@code GlStateManager.disableFog}: the feed side of the R-105 census. */
    public void noteFeedDisable() {
        this.feedDisable++;
        boolean first = this.firstDisableCaller == null;
        if (first) {
            this.firstDisableCaller = callerStack();
        }
        logFeed("disable", first ? this.firstDisableCaller : null);
    }

    /** The value the terrain backend's frame latch read, once per prepared frame. */
    public void noteLatchRead(boolean value) {
        if (value) {
            this.latchEnabled++;
        } else {
            this.latchDisabled++;
        }
    }

    public int feedEnableCount() { return this.feedEnable; }
    public int feedDisableCount() { return this.feedDisable; }
    public int latchEnabledCount() { return this.latchEnabled; }
    public int latchDisabledCount() { return this.latchDisabled; }

    // --- R-105 applied record: observation only; nothing here writes the fog state above. ---
    // The terrain frontend notes, once per prepared frame, the exact tuple it wrote into the
    // terrain FogBlock (the shader-numbered mode, start, end, density and the colour's RGB - the
    // block's fourth colour float is structurally 1.0 and the shader consumes RGB only). The
    // feed/latch census proves the game set the state and the latch read it; this record is the
    // applied end of the same chain, so a leg can put the values the game set (FACET_FOG_STATE)
    // and the values the terrain actually drew with (FACET_VERIFY) side by side and read any
    // divergence directly instead of inferring it from the picture.
    int appliedCount;
    int appliedMode;
    float appliedStart;
    float appliedEnd;
    float appliedDensity;
    float appliedRed;
    float appliedGreen;
    float appliedBlue;

    /** The fog tuple the terrain frontend wrote into the FogBlock for one prepared frame. */
    public void noteApplied(int mode, float start, float end, float density, float r, float g, float b) {
        this.appliedCount++;
        this.appliedMode = mode;
        this.appliedStart = start;
        this.appliedEnd = end;
        this.appliedDensity = density;
        this.appliedRed = r;
        this.appliedGreen = g;
        this.appliedBlue = b;
    }

    public int appliedCount() { return this.appliedCount; }
    public int appliedMode() { return this.appliedMode; }
    public float appliedStart() { return this.appliedStart; }
    public float appliedEnd() { return this.appliedEnd; }
    public float appliedDensity() { return this.appliedDensity; }
    public float appliedRed() { return this.appliedRed; }
    public float appliedGreen() { return this.appliedGreen; }
    public float appliedBlue() { return this.appliedBlue; }
    /** {@return the first mixin-fed disable's caller stack, or null when no disable was fed yet}. */
    public String firstDisableCaller() { return this.firstDisableCaller; }
    /**
     * {@return this instance's identity, printed beside both the feed-side and the latch-side lines so a leg
     * can tell mechanically whether the mixin wrote the instance the backend reads (seat (c) when they differ)}.
     */
    public int stateId() { return System.identityHashCode(this); }

    private void logFeed(String kind, String caller) {
        if (this.feedLogs >= FEED_LOG_LIMIT) {
            return;
        }
        this.feedLogs++;
        System.out.println("[Facet] FACET_FOG_FEED kind=" + kind + " stateId=" + Integer.toHexString(stateId())
                + " feedEnable=" + this.feedEnable + " feedDisable=" + this.feedDisable
                + (caller == null ? "" : " caller=" + caller));
    }

    /** The top frames above this class, as one line: who called into the fog feed. */
    private static String callerStack() {
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        StringBuilder out = new StringBuilder();
        int taken = 0;
        for (StackTraceElement frame : stack) {
            String className = frame.getClassName();
            if (className.equals(Thread.class.getName()) || className.equals(ImmediateFogState.class.getName())) {
                continue;
            }
            if (taken > 0) {
                out.append(" <- ");
            }
            out.append(className).append('.').append(frame.getMethodName());
            if (++taken >= 6) {
                break;
            }
        }
        return out.toString();
    }

    /**
     * The shader's fog selector: {@code mode + 8 * shape}, both small integers so the float is exact.
     * <p>
     * The mode numbering is the terrain block's ({@code 0 none, 1 exp2, 2 exp, 3 linear}) so the two fog paths in this
     * renderer can be read side by side, and the shape numbering is {@code FogService}'s ({@code 0 spherical}, the
     * radial distance, and {@code 2 planar}). {@code 1} (cylindrical) is never produced here: the fixed pipeline has no
     * such mode, it is sodium's.
     */
    int selector() {
        if (!this.enabled) {
            return 0;
        }
        int mode;
        if (this.glMode == 9729) {
            mode = 3; // GL_LINEAR
        } else if (this.glMode == 2049) {
            mode = 1; // GL_EXP2
        } else {
            mode = 2; // GL_EXP, which is also GlStateManager.FogState's default
        }
        return mode + (planarDistance() ? 16 : 0); // shape 2 = planar, and 2 << 3 = 16
    }

    /** {@return whether the fog coordinate is the eye-space depth instead of the distance from the eye}. */
    public boolean planarDistance() {
        return DISTANCE_PLANAR || DISTANCE_AUTO && !this.radialRequested;
    }

    /** The last array handed out; never mutated, so a group holding it keeps the values it was captured with. */
    private float[] lastSnapshot;

    /**
     * The per-batch fog payload: eight floats {@code {selector, density, start, end, r, g, b, weight}}, or {@code null}
     * when fog is off for this batch.
     */
    float[] snapshot() {
        int selector = selector();
        if (selector == 0) {
            return null;
        }
        float[] last = this.lastSnapshot;
        if (last != null && last[0] == selector && last[1] == this.density && last[2] == this.start
                && last[3] == this.end && last[4] == this.red && last[5] == this.green && last[6] == this.blue) {
            // Most groups in a frame are accepted under the same fog record; returning the identical array keeps the
            // per-group capture from allocating a fresh eight-float copy for each of them.
            return last;
        }
        float[] fresh = new float[] {
                selector, this.density, this.start, this.end, this.red, this.green, this.blue,
                // The GL fog blend uses the fog colour's RGB only. The weight is 1.0 in vanilla and is kept as its own
                // field so a mod's non-opaque fog colour cannot silently change the blend here.
                1.0f,
        };
        this.lastSnapshot = fresh;
        return fresh;
    }

    /** {@return whether the live state differs from a group's captured {@link #snapshot()}}, without allocating. */
    boolean movedFrom(float[] captured) {
        int selector = selector();
        if (selector == 0 || captured == null) {
            return (selector == 0) != (captured == null);
        }
        return captured.length != 8
                || Float.floatToIntBits(captured[0]) != Float.floatToIntBits(selector)
                || Float.floatToIntBits(captured[1]) != Float.floatToIntBits(this.density)
                || Float.floatToIntBits(captured[2]) != Float.floatToIntBits(this.start)
                || Float.floatToIntBits(captured[3]) != Float.floatToIntBits(this.end)
                || Float.floatToIntBits(captured[4]) != Float.floatToIntBits(this.red)
                || Float.floatToIntBits(captured[5]) != Float.floatToIntBits(this.green)
                || Float.floatToIntBits(captured[6]) != Float.floatToIntBits(this.blue)
                || Float.floatToIntBits(captured[7]) != Float.floatToIntBits(1.0f);
    }

    /**
     * Whether a fog line may still be written. Asked by the setters before they build their argument: the record only
     * advances when the line changes, so in a scene whose fog never changes it never reached its limit and every fog
     * call (several a frame) built two strings for nothing. The checks themselves are bounded too.
     */
    boolean logOpen() {
        return this.logs < LOG_LIMIT && this.logChecks++ < 4096;
    }

    /** A bounded record of what the game set, so a run with no fog in it can be told from a run with black fog. */
    void log(String what, long frameId) {
        if (this.logs >= LOG_LIMIT) {
            return;
        }
        String line = what + " enabled=" + this.enabled + " glMode=" + this.glMode
                + " density=" + this.density + " start=" + this.start + " end=" + this.end
                + " colour=" + this.red + "," + this.green + "," + this.blue
                + " radialRequested=" + this.radialRequested + " distance=" + DISTANCE
                + " selector=" + selector();
        if (line.equals(this.lastLogged)) {
            return;
        }
        this.lastLogged = line;
        this.logs++;
        System.out.println("[Facet] FACET_IMMEDIATE_FOG frame=" + frameId + " " + line);
    }

    /**
     * The state the world frames draw with, every five seconds and at most 24 lines a run: the bounded record above
     * only sees the first frames (loading screens), and a world whose distant terrain fades to black instead of to the
     * sky needs the later state. A periodic repeat, so the print sits behind {@link PeriodicLog} (default off) like
     * the other periodic lines; the cadence and line counters advance either way, and the bounded lines stay.
     */
    void tracePeriodically(long frameId) {
        long now = System.nanoTime();
        if (frameId > 0 && now - this.periodicNanos > 5_000_000_000L && this.periodicLines < 24) {
            this.periodicNanos = now;
            this.periodicLines++;
            if (PeriodicLog.enabled()) {
                System.out.println("[Facet] FACET_FOG_STATE frame=" + frameId + " enabled=" + this.enabled
                        + " glMode=" + this.glMode + " start=" + this.start + " end=" + this.end
                        + " density=" + this.density + " colour=" + this.red + "," + this.green + "," + this.blue
                        + " feedEnable=" + this.feedEnable + " feedDisable=" + this.feedDisable
                        + " latchEnabled=" + this.latchEnabled + " latchDisabled=" + this.latchDisabled
                        + " parametersFed=" + this.parametersFed
                        + " paramArrivals=" + this.paramArrivals + " colorArrivals=" + this.colorArrivals
                        + " mirrorParam=" + this.mirrorParamArrivals + " mirrorColor=" + this.mirrorColorArrivals
                        + " firstParamCaller=" + this.firstParamCaller
                        + " firstColorCaller=" + this.firstColorCaller
                        + " stateId=" + Integer.toHexString(stateId()));
            }
        }
    }
}
