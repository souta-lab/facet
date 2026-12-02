package org.soutalab.facet.vulkan;

import java.util.LinkedHashMap;
import java.util.Map;
import org.soutalab.facet.core.DebugProps;

/**
 * Counts the display-list replays the game performs, which is the drawing this renderer cannot see.
 * <p>
 * Entity, player, item and TESR models are compiled into GL display lists by {@code ModelRenderer} and replayed with
 * {@code GlStateManager.callList}; the sky and the stars are three more such lists built by {@code RenderGlobal}. None of
 * that passes through {@code WorldVertexBufferUploader}, so the immediate funnel never sees it - measured: the entity
 * layout (format 8) has zero arrivals in every scene, including third person where the player model is drawn.
 * <p>
 * This is a measurement, not a renderer: it records how often each list is replayed so the size of the missing path is
 * known before anything is moved. The holder is MC-free on purpose - the mixin lives in the Forge module and only writes
 * these numbers.
 * <p>
 * An id that is not a list - 0, or the -1 the game passes for a list it never built - is not a list identity and is
 * counted as unknown rather than filed under a key of its own; the same rule applies to a compile site whose list could
 * not be read. What the per-list maps hold is only what carries an identity a replay can be matched against.
 */
public final class VulkanDisplayListCensus {

    /**
     * Per-list replay counts.
     * <p>
     * Primitive-keyed: this is written on every display-list replay - a tile entity renderer replays dozens per part -
     * and the boxed {@code LinkedHashMap} it replaced was measured at 4.4% of the block-entity path in the warm
     * profile, between the {@code Integer} allocations and the tree-binned buckets the boxed keys produced.
     */
    private static final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap REPLAYS =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();

    /**
     * The always-on tier of this census: per-list replay and native-cancel counts in flat primitive arrays.
     * <p>
     * The full census is gated ({@link #enabled()}) because its per-replay work - synchronization, matrix and texture
     * reads - was measured at 2.9% of the client thread on a tile-entity-heavy scene. That gate left the 2026-11-29
     * entity/TE photo leg with no per-list replay record at all: the run proved capture complete (358 quads), every
     * captured list meshed (60/60) and aggregate native draws clean (35,436 draws, 0 refusals), while the book, chest
     * and sign never presented - and no record could say which lists were replayed or taken over, so the compile side
     * and the replay side could not be joined. Two array increments per replay carry no such cost, so this tier never
     * sleeps: any run, shipped configuration included, answers "was this list replayed, and did the native path draw
     * it" through {@link #summary()} alone.
     * <p>
     * Written on the render thread (the {@code callList} hook), read by the summary on whatever thread prints it; the
     * race is benign for a census - a count can lag a frame, never invent one. Non-positive ids are counted as
     * unknown and ids at or beyond the array size as overflow rather than filed, the same identity rule as the gated
     * tier: neither is an identity a draw can use.
     */
    private static final int FLAT_LIST_LIMIT = 1 << 16;
    private static final int[] FLAT_REPLAYS = new int[FLAT_LIST_LIMIT];
    private static final int[] FLAT_CANCELLED = new int[FLAT_LIST_LIMIT];
    private static long flatTotal;
    private static long flatUnknown;
    private static long flatOverflow;

    private static void countFlatReplay(int list) {
        flatTotal++;
        if (list <= 0) {
            flatUnknown++;
        } else if (list < FLAT_LIST_LIMIT) {
            FLAT_REPLAYS[list]++;
        } else {
            flatOverflow++;
        }
    }

    private static void countFlatCancelled(int list) {
        if (list > 0 && list < FLAT_LIST_LIMIT) {
            FLAT_CANCELLED[list]++;
        }
    }

    /** {@return the always-on replay count of one list}. */
    static int flatReplaysFor(int list) {
        return list > 0 && list < FLAT_LIST_LIMIT ? FLAT_REPLAYS[list] : 0;
    }

    /** {@return the always-on native-cancel count of one list}. */
    static int flatCancelledFor(int list) {
        return list > 0 && list < FLAT_LIST_LIMIT ? FLAT_CANCELLED[list] : 0;
    }

    /** {@return replays the always-on tier counted under no list identity}. */
    static long flatUnknownReplays() {
        return flatUnknown;
    }

    /** {@return every replay the always-on tier has counted}. */
    static long flatTotalReplays() {
        return flatTotal;
    }

    private static long total;
    private static int distinctLists;
    private static boolean reportedFirst;
    /** The value a GL query that did not answer returns. Zero is a real answer, so it cannot mean "unknown". */
    private static final int UNKNOWN = Integer.MIN_VALUE;

    private VulkanDisplayListCensus() {
    }

    /**
     * Replays whose id was not a display list at all, and compile sites whose list never could be established.
     * <p>
     * GL's {@code glGenLists} hands out positive names, 0 means "nothing is being compiled" and the game passes -1 for
     * a list it never built ({@code ModelRenderer.displayList} starts at -1 and is replayed that way until the part is
     * compiled). Filing those under their own key made -1 the busiest entry in the per-list table, which is an identity
     * no draw can ever use; they are counted as unknown instead, which is also why {@code summary()} reports them.
     */
    private static long replaysWithUnknownList;
    private static long originsWithUnknownList;
    private static final Map<String, Integer> UNKNOWN_ORIGIN_REASONS = new LinkedHashMap<String, Integer>();

    /** The texture bound when a list was compiled and when it was replayed, plus the lists whose read found none. */
    private static final it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap COMPILE_TEXTURES =
            new it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap();
    private static final it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap REPLAY_TEXTURES =
            new it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap();
    private static final it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap REPLAY_TEXTURE_UNITS =
            new it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap();
    private static final it.unimi.dsi.fastutil.ints.IntOpenHashSet UNKNOWN_TEXTURE_LISTS =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

    private static final it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<String> ORIGINS =
            new it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<String>();

    /**
     * Records where a display list's geometry came from, the first time that list is compiled into.
     * <p>
     * The id alone cannot decide whether a list may be cancelled - a mod that allocates a list first shifts every id -
     * but the call site can: a list compiled from {@code RenderGlobal.renderSky} is the sky, which the immediate path
     * already draws as {@code POSITION_TEX}, while a list compiled from {@code ModelRenderer} is a model part, which
     * does not have a native pipeline yet. This is the identity the cancellation rule needs.
     */
    public static synchronized void originIfAbsent(int list, String origin) {
        if (list <= 0) {
            // A compile site with no list id. The uploader only calls this while it believes a list is being compiled,
            // so a non-positive id here is an identity that could not be established: counted as unknown and kept out of
            // the per-list map rather than dropped silently or filed under 0, which is a real answer and not an id.
            originUnknown(list, "no-list-identity");
            return;
        }
        if (ORIGINS.putIfAbsent(list, origin) != null) {
            return;
        }
        // The cancellation rule's predicate, decided where the origin arrives rather than re-searched on every cancel.
        if (origin != null && (origin.contains("ItemRenderer") || origin.contains("ModelPlayer")
                || origin.contains("ModelBiped"))) {
            ITEM_LIKE.add(list);
        }
        if (ORIGINS.size() <= 6) {
            System.out.println("[Facet] FACET_DISPLAY_LIST_ORIGIN list=" + list + " origin=" + origin);
        }
    }

    /**
     * Records a compile site that could not be attributed to a list id, with the reason it could not.
     * <p>
     * This is the counterpart of {@link #originIfAbsent}: the identity census has to be able to say "unknown" rather
     * than let a missing answer look like list 0, which is what a replay of list 0 can never find.
     */
    public static synchronized void originUnknown(int list, String reason) {
        String key = reason == null || reason.isEmpty() ? "unknown" : reason;
        originsWithUnknownList++;
        Integer seen = UNKNOWN_ORIGIN_REASONS.get(key);
        UNKNOWN_ORIGIN_REASONS.put(key, Integer.valueOf(seen == null ? 1 : seen.intValue() + 1));
        if (originsWithUnknownList == 1) {
            System.out.println("[Facet] FACET_DISPLAY_LIST_ORIGIN_UNKNOWN list=" + list + " reason=" + key
                    + " (no identity: kept out of the per-list census)");
        }
    }

    /** {@return whether this list's compile-time texture has been recorded already}. */
    public static synchronized boolean compileTextureKnown(int list) {
        return COMPILE_TEXTURES.containsKey(list);
    }

    /**
     * Records the texture a list is being compiled under, once per list.
     * <p>
     * Read by the uploader while it is inside {@code glNewList}, from the same GL state the capture reads per quad: a
     * display list does not bake the texture in, so the replay-time binding is the one that draws, but the compile-time
     * one is what says the geometry was compiled with a texture at all. Under the stub both are the single
     * {@code glBindTexture} record; the value is stored as read, so a failed read is visible as "unknown" rather than
     * as a plausible name.
     */
    public static synchronized void compileTexture(int list, int texture, int unit) {
        if (list <= 0 || COMPILE_TEXTURES.containsKey(list) || COMPILE_TEXTURES.size() >= 32) {
            return;
        }
        COMPILE_TEXTURES.put(list, texture);
        if (COMPILE_TEXTURES.size() <= 4) {
            System.out.println("[Facet] FACET_DISPLAY_LIST_COMPILE_TEXTURE list=" + list + " texture="
                    + value(texture) + " unit=" + value(unit));
        }
    }

    /** {@return the textures recorded per list and the lists whose texture could not be read}. */
    public static synchronized String textures() {
        StringBuilder text = new StringBuilder();
        appendTextures(text, "compile", COMPILE_TEXTURES, null);
        // The unit is part of the answer for a replay-time read: the stub records the binding per unit, so a read on the
        // wrong unit finds 0 rather than a wrong name.
        appendTextures(text, "replay", REPLAY_TEXTURES, REPLAY_TEXTURE_UNITS);
        if (!UNKNOWN_TEXTURE_LISTS.isEmpty()) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append("unknownLists=").append(UNKNOWN_TEXTURE_LISTS.size());
        }
        return text.length() == 0 ? "none" : text.toString();
    }

    private static void appendTextures(StringBuilder text, String phase,
            it.unimi.dsi.fastutil.ints.Int2IntMap textures,
            it.unimi.dsi.fastutil.ints.Int2IntMap units) {
        for (it.unimi.dsi.fastutil.ints.Int2IntMap.Entry entry : textures.int2IntEntrySet()) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(phase).append(':').append(entry.getIntKey()).append('=')
                    .append(value(entry.getIntValue()));
            if (units != null && units.containsKey(entry.getIntKey())) {
                text.append("@unit").append(units.get(entry.getIntKey()));
            }
        }
    }

    /** {@return an int as text, with the sentinel spelled out rather than printed as a number}. */
    private static String value(int number) {
        return number == UNKNOWN ? "unknown" : String.valueOf(number);
    }

    /** {@return the GL integer for {@code pname}, or {@link #UNKNOWN} when GL could not answer}. */
    private static int glInt(int pname) {
        try {
            return org.lwjgl.opengl.GL11.glGetInteger(pname);
        } catch (RuntimeException | LinkageError error) {
            return UNKNOWN;
        }
    }

    /**
     * {@return the texture the model path is drawing with, or {@link #UNKNOWN}}.
     * <p>
     * Asked of the stub first for the same reason the quad capture is: {@code GL_TEXTURE_BINDING_2D} has no context
     * to answer from under GL-less, and the game only issues the GL bind when its own per-unit cache misses, so the
     * name is recorded where the bind is visible. Without this the replay half of the compile/replay texture pair
     * reads 0 while the compile half reads the real name.
     */
    private static int modelTexture() {
        return NativeTextureBindings.current().texture2d(0);
    }

    /** {@return the recorded origins, for the run summary}. */
    public static synchronized String origins() {
        StringBuilder text = new StringBuilder();
        for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<String> entry : ORIGINS.int2ObjectEntrySet()) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(entry.getIntKey()).append('=').append(entry.getValue());
        }
        if (originsWithUnknownList > 0) {
            if (text.length() > 0) {
                text.append(" | ");
            }
            // "unknown" is spelled out rather than left implicit: a compile site with no list id must not read as list 0.
            text.append("unknown=").append(originsWithUnknownList).append(UNKNOWN_ORIGIN_REASONS);
        }
        if (!COMPILE_TEXTURES.isEmpty() || !REPLAY_TEXTURES.isEmpty() || !UNKNOWN_TEXTURE_LISTS.isEmpty()) {
            if (text.length() > 0) {
                text.append(" | ");
            }
            text.append("textures=").append(textures());
        }
        return text.length() == 0 ? "none" : text.toString();
    }

    /** Records one replay of {@code list}, called from the {@code GlStateManager.callList} hook. */
    private static volatile boolean frameOpen;
    private static long replaysWithFrameOpen;
    private static long replaysWithFrameClosed;

    private static volatile boolean renderPassOpen;
    private static long replaysWithPassOpen;
    private static long replaysWithPassClosed;

    /**
     * Called by the renderer whenever a Vulkan render pass opens or closes.
     * <p>
     * Whether a display list can be drawn natively where it is replayed depends on this: recording into an open pass is
     * the same thing the immediate path does, while a closed one needs a pass of its own. Measured rather than assumed,
     * because the answer decides how the model draw has to be built.
     */
    public static void setRenderPassOpen(boolean open) {
        renderPassOpen = open;
    }

    /** {@return replays that happened while a render pass was open}. */
    public static synchronized long replaysWithPassOpen() {
        return replaysWithPassOpen;
    }

    /** {@return replays that happened while no render pass was open}. */
    public static synchronized long replaysWithPassClosed() {
        return replaysWithPassClosed;
    }

    /** {@return replays that happened while a frame was open}. */
    public static synchronized long replaysWithFrameOpen() {
        return replaysWithFrameOpen;
    }

    /** {@return replays that happened while no frame was open}. */
    public static synchronized long replaysWithFrameClosed() {
        return replaysWithFrameClosed;
    }



    private static long cancelled;
    /** Per-list cancelled replay counts; primitive for the same reason as {@link #REPLAYS}. */
    private static final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap CANCELLED_PER_LIST =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();

    /**
     * Lists whose origin names a renderer the cancellation rule treats alike.
     * <p>
     * Recorded once when the origin arrives, so {@link #cancelled(int)} does not run three {@code String.contains}
     * searches per cancelled replay - the shape the profile showed as 2.1% of the block-entity path.
     */
    private static final it.unimi.dsi.fastutil.ints.IntOpenHashSet ITEM_LIKE =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
    /** How many new lists have printed their first replay, so the line cannot flood the log. */
    private static final java.util.Set<Integer> REPLAY_TRACED = new java.util.HashSet<Integer>();
    private static int replayTraces;




    private static long originCancels;

    /** {@return how many replays were cancelled because the list's origin says the native path already draws it}. */
    public static synchronized long originCancels() {
        return originCancels;
    }

    /** Records one cancelled replay. */
    public static void cancelled(int list) {
        countFlatCancelled(list);
        if (enabled()) {
            cancelledCensus(list);
        }
    }

    private static synchronized void cancelledCensus(int list) {
        cancelled++;
        if (list > 0) {
            // Per list as well as in total: whether a list's replay was taken over by the native path is the difference
            // between a draw that happened and one that reached a GL body with no context, and only the pair
            // (replays, cancels) says which lists those are.
            CANCELLED_PER_LIST.addTo(list, 1);
        }
        if (ITEM_LIKE.contains(list)) {
            originCancels++;
        }
        if (cancelled <= 3) {
            System.out.println("[Facet] FACET_DISPLAY_LIST_CANCELLED list=" + list);
        }
    }

    /** {@return how many replays were cancelled}. */
    public static synchronized long cancelled() {
        return cancelled;
    }

    /**
     * Whether the full per-replay census runs. It is diagnostic only (nothing draws from it), and it ran on every
     * {@code callList} - synchronized, boxing, two map lookups - which was 2.9% of the client thread on the qmagnet
     * scene. {@code -Dfacet.debug.displayListCensus=true} or periodic logs turn it on. Evaluated per call so
     * the settings screen's periodic-logs switch reaches it like every other periodic line.
     * <p>
     * The flat per-list counters beside it ({@link #countFlatReplay}) are not behind this gate: two array increments
     * are not the cost this gate exists to avoid, and a census that sleeps through the run that exhibits the defect
     * is how the 2026-11-29 photo leg ended with proof of capture and no proof of replay.
     */
    static boolean enabled() {
        return org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.displayListCensus") || PeriodicLog.enabled();
    }

    public static void replay(int list) {
        countFlatReplay(list);
        if (enabled()) {
            replayCensus(list);
        }
    }

    private static synchronized void replayCensus(int list) {
        total++;
        if (frameOpen) {
            replaysWithFrameOpen++;
        } else {
            replaysWithFrameClosed++;
        }
        if (renderPassOpen) {
            replaysWithPassOpen++;
        } else {
            replaysWithPassClosed++;
        }
        if (list <= 0) {
            // Not a display list: 0 is what GL answers when nothing is being compiled and -1 is what the game passes for
            // a list it never built (measured: callList(-1) was the busiest entry in the per-list table). Counted as
            // unknown - the totals still add up because total() counts it - and kept out of the per-list map, so no
            // replay matrix or texture is filed under an id that no draw can use.
            replaysWithUnknownList++;
            if (replaysWithUnknownList == 1) {
                System.out.println("[Facet] FACET_DISPLAY_LIST_UNKNOWN replay list=" + list
                        + " (no list identity: kept out of the per-list census)");
            }
            return;
        }
        // The matrix in effect at replay, next to the one captured while the list was compiled. Whether a display list
        // bakes the transform or is replayed under the current matrix decides how a native replacement has to combine
        // them, and this pair is what answers it instead of an argument about the specification.
        if (!MATRICES.containsKey(list) && matricesTaken < 24) {
            try {
                java.nio.FloatBuffer matrix = org.lwjgl.BufferUtils.createFloatBuffer(16);
                org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, matrix);
                float[] values = new float[16];
                matrix.get(values);
                MATRICES.put(list, values);
                matricesTaken++;
            } catch (RuntimeException | LinkageError ignored) {
                // Measurement only.
            }
        }
        noteReplayTexture(list);
        boolean first = !REPLAYS.containsKey(list);
        if (first) {
            distinctLists++;
            if (!reportedFirst) {
                reportedFirst = true;
                System.out.println("[Facet] FACET_DISPLAY_LIST first replay: list=" + list);
            }
            facet$traceFirstReplay(list);
        }
        REPLAYS.addTo(list, 1);
    }

    /**
     * Records the texture bound when a list is replayed, the first time the read finds one.
     * <p>
     * The model path binds its own texture - a player model samples its skin, not the block atlas the immediate path last
     * used - and the same read the {@code callList} hook performs decides which texture a native draw would use. Doing it
     * here keeps the answer in the run summary even when the hook's one-shot print has already been used up, and a read
     * that finds nothing is counted and named instead of being recorded as a name of 0.
     */
    private static void noteReplayTexture(int list) {
        if (REPLAY_TEXTURES.containsKey(list) || REPLAY_TEXTURES.size() >= 32) {
            return;
        }
        int unit = glInt(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE);
        int texture = modelTexture();
        if (texture > 0) {
            REPLAY_TEXTURES.put(list, texture);
            REPLAY_TEXTURE_UNITS.put(list, unit);
            return;
        }
        if (UNKNOWN_TEXTURE_LISTS.add(list)) {
            if (UNKNOWN_TEXTURE_LISTS.size() == 1) {
                System.out.println("[Facet] FACET_DISPLAY_LIST_TEXTURE_UNKNOWN list=" + list + " unit=" + value(unit)
                        + " texture=" + value(texture)
                        + " (the stub records glBindTexture per unit; 0 means none was bound when the list was replayed)");
            }
        }
    }

    private static final it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<float[]> MATRICES =
            new it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<float[]>();
    private static int matricesTaken;

    /**
     * Prints what a list that is being replayed for the first time holds, and whether it was ever captured.
     * <p>
     * This is the line that separates the two ways a display list can be missing from the frame. {@code captured=no} says
     * the geometry never reached the capture - nothing was compiled through {@code TexturedQuad.draw} under this id - so
     * the GL body is replaying geometry no native draw can be built from, while {@code captured=yes} with a replay that
     * is never cancelled says the geometry is in hand and the draw is being refused. The texture pair does the same for
     * the image: a replay-time binding the compile never saw would draw the model with someone else's texture.
     */
    private static void facet$traceFirstReplay(int list) {
        if (replayTraces >= 8 || !REPLAY_TRACED.add(Integer.valueOf(list))) {
            return;
        }
        replayTraces++;
        int texture = modelTexture();
        int captured = VulkanModelQuadCapture.quadsForList(list);
        int submitted = VulkanModelQuadCapture.submittedForList(list);
        System.out.println("[Facet] FACET_DISPLAY_LIST_REPLAY list=" + list
                + " captured=" + (captured > 0 ? "yes" : "no") + " quads=" + captured + " submitted=" + submitted
                + " owner=" + VulkanModelQuadCapture.ownerForList(list)
                + " replayTexture=" + value(texture)
                + " compileTexture=" + value(VulkanModelQuadCapture.textureForList(list))
                + facet$transformPair(list)
                + (captured > 0 ? "" : " (this list has no captured geometry: without a context nothing draws it)"));
    }

    /**
     * {@return the live modelview's translation next to the one the list was compiled under, as text}.
     * <p>
     * The pair is how "the model is drawn at the camera" is read from a log instead of from the picture: a display list
     * is replayed under the matrix current at replay, so a list whose live and compile-time translations are both zero
     * while its owner is a tile entity renderer - which translates to its block before drawing - is a list whose
     * transform never reached the mirror. Both come from the same {@code glGetFloatv} the capture uses, so the line
     * measures the mirror, not an assumption about it.
     */
    private static String facet$transformPair(int list) {
        float[] compile = VulkanModelQuadCapture.compileMatrixForList(list);
        float[] live = null;
        try {
            java.nio.FloatBuffer matrix = org.lwjgl.BufferUtils.createFloatBuffer(16);
            org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, matrix);
            live = new float[16];
            matrix.get(live);
        } catch (RuntimeException | LinkageError ignored) {
            // A missing read is not a wrong draw; the pair is simply not reported.
        }
        if (compile == null && live == null) {
            return "";
        }
        return " compileT=" + translation(compile) + " liveT=" + translation(live);
    }

    /** {@return the translation of a column-major matrix as text}, or {@code unknown}. */
    private static String translation(float[] matrix) {
        if (matrix == null) {
            return "unknown";
        }
        return "(" + round3(matrix[12]) + "," + round3(matrix[13]) + "," + round3(matrix[14]) + ")";
    }

    /** {@return a float with three decimals}. */
    private static String round3(float value) {
        return String.valueOf(Math.round(value * 1000.0f) / 1000.0f);
    }

    /** {@return the replay-time modelview matrix of a list, or null when it has not been replayed yet}. */
    public static synchronized float[] replayMatrix(int list) {
        return MATRICES.get(list);
    }

    /** {@return the number of replays seen so far}. */
    public static synchronized long total() {
        return total;
    }

    /** {@return how many distinct lists have been replayed}. */
    public static synchronized int distinctLists() {
        return distinctLists;
    }

    /** {@return the per-list counts, largest first, capped so the summary stays one line}. */
    public static synchronized String summary() {
        if (REPLAYS.isEmpty() && replaysWithUnknownList == 0) {
            // The gated tier slept through this run; the always-on tier still counted, and its join is the one a
            // leg without the census switch gets. Only a run with no replays at all reports "none".
            return flatTotal == 0 ? "none" : flatSummary();
        }
        java.util.List<it.unimi.dsi.fastutil.ints.Int2IntMap.Entry> entries =
                new java.util.ArrayList<it.unimi.dsi.fastutil.ints.Int2IntMap.Entry>(REPLAYS.int2IntEntrySet());
        entries.sort((a, b) -> b.getIntValue() - a.getIntValue());
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < Math.min(entries.size(), 8); i++) {
            if (i > 0) {
                text.append(' ');
            }
            text.append(entries.get(i).getIntKey()).append(':').append(entries.get(i).getIntValue());
        }
        if (entries.size() > 8) {
            text.append(" +").append(entries.size() - 8).append(" more");
        }
        if (replaysWithUnknownList > 0 || !UNKNOWN_TEXTURE_LISTS.isEmpty()) {
            // Counted here as well as in origins(), because the per-list table alone cannot explain the replay total once
            // some replays have no list to be counted under.
            text.append(" unknown[list=").append(replaysWithUnknownList)
                    .append(" textureLists=").append(UNKNOWN_TEXTURE_LISTS.size()).append(']');
        }
        // Replays no native draw took over: replays minus cancels, per list. Under a context these are the lists GL drew
        // itself; without one they are the pieces of the scene nothing drew, and naming them is what turns "the model is
        // missing" into a list id and its capture state.
        StringBuilder notDrawn = new StringBuilder();
        int shown = 0;
        for (it.unimi.dsi.fastutil.ints.Int2IntMap.Entry entry : REPLAYS.int2IntEntrySet()) {
            int list = entry.getIntKey();
            int missing = entry.getIntValue() - CANCELLED_PER_LIST.get(list);
            if (missing <= 0) {
                continue;
            }
            if (shown >= 8) {
                notDrawn.append(" +more");
                break;
            }
            shown++;
            if (notDrawn.length() > 0) {
                notDrawn.append(' ');
            }
            notDrawn.append(list).append(':').append(missing)
                    .append('/').append(VulkanModelQuadCapture.quadsForList(list) > 0 ? "captured" : "uncaptured");
        }
        if (notDrawn.length() > 0) {
            text.append(" notDrawn[").append(notDrawn).append(']');
        }
        return text.length() == 0 ? "none" : text.toString();
    }

    /**
     * {@return the always-on tier's summary, in the gated tier's shape so a reader needs one grammar}.
     * <p>
     * Each busy list is {@code list:replays/cancelled}: the pair is the join the gated tier's {@code notDrawn}
     * computes, stated per list because a TESR part that is replayed thousands of times and cancelled none of them
     * is a different finding from one cancelled every time. The not-drawn lists are annotated with their capture
     * state from the quad capture, the same annotation the gated summary uses.
     */
    private static String flatSummary() {
        java.util.List<int[]> busy = new java.util.ArrayList<int[]>();
        for (int list = 1; list < FLAT_LIST_LIMIT; list++) {
            if (FLAT_REPLAYS[list] > 0) {
                busy.add(new int[] {list, FLAT_REPLAYS[list], FLAT_CANCELLED[list]});
            }
        }
        busy.sort((a, b) -> b[1] - a[1]);
        StringBuilder text = new StringBuilder("flat total=").append(flatTotal).append(" top[");
        for (int i = 0; i < Math.min(busy.size(), 8); i++) {
            if (i > 0) {
                text.append(' ');
            }
            int[] entry = busy.get(i);
            text.append(entry[0]).append(':').append(entry[1]).append('/').append(entry[2]);
        }
        if (busy.size() > 8) {
            text.append(" +").append(busy.size() - 8).append(" more");
        }
        text.append(']');
        StringBuilder notDrawn = new StringBuilder();
        int shown = 0;
        for (int[] entry : busy) {
            int missing = entry[1] - entry[2];
            if (missing <= 0) {
                continue;
            }
            if (shown >= 8) {
                notDrawn.append(" +more");
                break;
            }
            shown++;
            if (notDrawn.length() > 0) {
                notDrawn.append(' ');
            }
            notDrawn.append(entry[0]).append(':').append(missing)
                    .append('/').append(VulkanModelQuadCapture.quadsForList(entry[0]) > 0 ? "captured" : "uncaptured");
        }
        if (notDrawn.length() > 0) {
            text.append(" notDrawn[").append(notDrawn).append(']');
        }
        if (flatUnknown > 0 || flatOverflow > 0) {
            text.append(" unknown[list=").append(flatUnknown).append(" overflow=").append(flatOverflow).append(']');
        }
        return text.toString();
    }
}
