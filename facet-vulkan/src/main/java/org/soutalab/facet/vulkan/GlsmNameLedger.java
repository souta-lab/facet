package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * GLSM stage 3, GAP-ST-10 (covers census S-2 and S-22): the live-name ledger.
 * <p>
 * {@code RenderObjectIds} stays the monotonic counter only (its 19 lines are the invariant:
 * names are never reused). This ledger is the separate owner the superset proof calls for:
 * the live set behind SEM_GEN / SEM_DELETE / SEM_IS_OBJECT and the Q-6 existence answers,
 * the sync ledger, and the null-allocated set (names a gen call handed out whose storage
 * allocation was a no-op, which the stub must still answer as existing).
 * <p>
 * The sync ledger is the SINGLE window every sync issuer draws from - the capture entry's
 * SEM_GEN seat, the converter executor's state tracker and the GL-less hint all call
 * {@link #newSync()}. Three private windows all starting at 1 (the tracker's and the hint's
 * were the other two) handed the same number to different objects while the existence
 * answers consulted only this set, so a fence could answer {@code glIsSync} false for
 * itself, true for another path's same-numbered sync, and be deleted by another path's
 * {@code glDeleteSync}. The sync methods are synchronized because the hint's window was
 * an {@code AtomicLong}: issuance stays atomic with registration here instead.
 * <p>
 * Names may also carry a {@link NameKind} tag, recorded at the generation seat that
 * issued them. The tag is a SECOND axis next to existence, never a replacement for
 * it: {@link #isLive(int)} stays the flat union answer the Q-6 existence consumers
 * rely on, and only the glIs* answer seats (the capture entry's SEM_IS_OBJECT and
 * the GL-less hint) consult {@link #kindOf(int)}. A live name with no tag reads as
 * {@link NameKind#UNKNOWN} and its glIs* answers fall back to the flat existence
 * form, so classification can land seat by seat without ever flipping an
 * unclassified name's answer from true to false (ruling 2026-11-30 on the typed
 * ledger design). A family's claim falls in {@link #removeName(int, NameKind)} when its delete seat runs.
 */
public final class GlsmNameLedger {

    /** The object family a generated name belongs to, as its glIs* query spells it. */
    public enum NameKind {
        TEXTURE,
        BUFFER,
        FRAMEBUFFER,
        RENDERBUFFER,
        VERTEX_ARRAY,
        SHADER,
        PROGRAM,
        QUERY,
        SAMPLER,
        LIST,
        PROGRAM_PIPELINE,
        TRANSFORM_FEEDBACK,
        UNKNOWN
    }

    private static final boolean LEASE_TRACE = DebugProps.bool("facet.debug.leaseTrace", false);

    private static final GlsmNameLedger CURRENT = new GlsmNameLedger();

    public static GlsmNameLedger current() { return CURRENT; }

    // Primitive ledgers: every key is a GL name (minted past the Integer cache
    // within a session) or a 64-bit sync id, so the boxed sets paid a boxing on
    // every gen/delete/glIs* dispatch for no semantic gain.
    private final IntOpenHashSet liveNames = new IntOpenHashSet();
    /**
     * The families claiming each live name, one bit per {@link NameKind} (the UNKNOWN bit is
     * an unclassified generation seat's claim). Two different families can claim one number
     * while both are live (a shader drawing a live texture's number, per the SHADER/PROGRAM
     * seat below): one tag slot cannot answer for both, and last-wins would flip the first
     * family's glIs* answer to false while its object is still live, so a claimed-by-two
     * name carries no tag at all - kindOf reads UNKNOWN and the glIs* seats fall back to
     * the flat existence answer for both families. The claims also decide retirement:
     * {@link #removeName(int, NameKind)} drops only the deleting family's claim, so
     * glDeleteTextures on a number a shader still holds cannot retire the shader's
     * existence (or the reverse), and the surviving family tags the name again once it
     * is the only claimant left.
     */
    private final Int2IntOpenHashMap kindClaims = new Int2IntOpenHashMap();
    private final LongOpenHashSet liveSync = new LongOpenHashSet();
    /**
     * The lease generation of each name: how many times the name has passed from not-live to
     * live. A GL name is a lease, not an identity - the same integer comes back for a different
     * object once it is deleted and generated again - so a cache that can outlive the lease
     * (a retained announcement, a pending pre-backend upload, a lookup memo) stamps its entry
     * with the generation it was filed under and refuses the entry once the name's generation
     * has moved. The generation survives {@link #removeName(int)} on purpose: the game's
     * delete-and-reallocate sequence (TextureUtil deletes the id inside the call that announced
     * its image, then reuses the same id for the same logical texture without a gen call) is
     * still the same lease for this purpose, and only a fresh generation seat handing the name
     * out again starts a new one. Indexed by name like the registry's generation arrays, so
     * the memo's per-lookup check is an array read, not a boxed map get.
     */
    private int[] leaseGenerations = new int[4096];
    /**
     * Lease generations for names past {@link #LEASE_ARRAY_LIMIT}: a stray huge name (a mod
     * handing back a name no gen seat issued) must not size the array, so those few ride a map.
     */
    private static final int LEASE_ARRAY_LIMIT = 1 << 20;
    private final Int2IntOpenHashMap leaseGenerationsOverflow = new Int2IntOpenHashMap();
    private final IntOpenHashSet nullAllocatedNames = new IntOpenHashSet();
    private long nextSync = 1L;

    private GlsmNameLedger() {
    }

    public void addName(int name) {
        // 0 is GL's reserved null name and a negative name is never issued (names are
        // GLuint): registering either would make the existence answers true for a name
        // no generation seat handed out. The GL-less hint guards 0 at its query seats,
        // the capture entry's isObject does not, so the refusal belongs here, at the
        // single owner both seats consult - the lease side already reads a negative
        // name as never-issued. A failed creation handing back 0 stays a no-op here,
        // as it is in GL, instead of becoming a live object.
        if (name <= 0) {
            return;
        }
        if (this.liveNames.add(name)) {
            bumpLeaseGeneration(name);
        }
    }

    /**
     * {@return the lease generation the name is currently in}, 0 for a name no generation seat
     * has ever handed out. Two stamps with the same value describe the same lease of the name;
     * a stamp that no longer matches was filed under a previous owner of the integer.
     */
    public int leaseGeneration(int name) {
        if (name < 0) {
            return 0;
        }
        if (name >= LEASE_ARRAY_LIMIT) {
            // Absent reads as 0, which is exactly the primitive map's default.
            return this.leaseGenerationsOverflow.get(name);
        }
        if (name >= this.leaseGenerations.length) {
            return 0;
        }
        return this.leaseGenerations[name];
    }

    private void bumpLeaseGeneration(int name) {
        if (name < 0) {
            return;
        }
        if (name >= LEASE_ARRAY_LIMIT) {
            this.leaseGenerationsOverflow.put(name, this.leaseGenerationsOverflow.get(name) + 1);
            return;
        }
        if (name >= this.leaseGenerations.length) {
            this.leaseGenerations = java.util.Arrays.copyOf(this.leaseGenerations,
                    Math.min(LEASE_ARRAY_LIMIT,
                            Math.max(name + 1, this.leaseGenerations.length * 2)));
        }
        this.leaseGenerations[name]++;
    }

    /** Registers a name with its object kind; a null or UNKNOWN kind leaves the name untagged. */
    public void addName(int name, NameKind kind) {
        if (name <= 0) {
            // Reserved/never-issued name (see addName(int)): no existence entry and
            // no kind tag, so kindOf(0) stays UNKNOWN instead of answering a family.
            return;
        }
        if (kind == NameKind.SHADER || kind == NameKind.PROGRAM) {
            // Shader and program names come from the program executor's own counter, not the
            // shared window textures are issued from, so the same integer can be a live texture
            // too. Their lease must not move a texture's: a mod compiling a shader that drew the
            // block atlas's number made the atlas mirror read as a previous owner's and dropped
            // it, and the atlas, uploaded once, could not be rebuilt (black terrain). No lease
            // reader serves those families, so they enter the existence set without a new lease.
            if (this.liveNames.add(name) && LEASE_TRACE) {
                System.out.println("[Facet] FACET_LEASE_KEPT name=" + name + " kind=" + kind
                        + " lease=" + leaseGeneration(name));
            }
        } else {
            addName(name);
        }
        // Every classified or unclassified generation seat records its claim; a second
        // family claiming a live name adds its bit rather than overwriting the tag, so
        // neither family's glIs* answer flips to false (see kindClaims). An unclassified
        // seat claims the UNKNOWN bit instead of stripping a live tag outright: the tag
        // still reads UNKNOWN while both hold the number, and the classified family
        // tags it again if the unclassified claim is the one retired.
        NameKind claim = kind != null ? kind : NameKind.UNKNOWN;
        this.kindClaims.put(name, this.kindClaims.get(name) | (1 << claim.ordinal()));
    }

    public void addNames(int first, int count) {
        for (int i = 0; i < count; i++) addName(first + i);
    }

    public void addNames(int first, int count, NameKind kind) {
        for (int i = 0; i < count; i++) this.addName(first + i, kind);
    }

    /** @return true when the name was live (a delete of an unknown name is a GL no-op). */
    public boolean removeName(int name) {
        this.nullAllocatedNames.remove(name);
        this.kindClaims.remove(name);
        return this.liveNames.remove(name);
    }

    /**
     * Retires one family's claim on a name, for the kind-specific delete seats
     * (glDeleteTextures, glDeleteShader and kin). The name itself retires only when no
     * claim is left: deleting the texture half of a number a shader still holds must
     * not flip glIsShader to false, and the surviving family tags the name again.
     * A name with no recorded claim, or only the unclassified UNKNOWN claim, retires
     * outright - the delete seat is retiring the one object that number held, however
     * its generation seat classified it. A null kind retires the name outright, as
     * {@link #removeName(int)} does.
     *
     * @return true when the name was live before this call
     */
    public boolean removeName(int name, NameKind kind) {
        if (kind == null) {
            return removeName(name);
        }
        boolean wasLive = this.liveNames.contains(name);
        int claims = this.kindClaims.get(name);
        int remaining = claims & ~(1 << kind.ordinal());
        // Retire outright when nothing is left, or when the unclassified claim was
        // the only one there was. An UNKNOWN claim left behind by another family's
        // delete is a live unclassified object, not a sole claim: it stays until a
        // delete seat retires it in its turn.
        if (remaining == 0 || claims == (1 << NameKind.UNKNOWN.ordinal())) {
            removeName(name);
            return wasLive;
        }
        this.kindClaims.put(name, remaining);
        if (kind == NameKind.TEXTURE) {
            // The null-allocated classification is the texture half's record; it must
            // not outlive that half on a number another family still holds.
            this.nullAllocatedNames.remove(name);
        }
        return wasLive;
    }

    public boolean isLive(int name) { return this.liveNames.contains(name); }

    /**
     * The kind tag recorded for a name, or {@link NameKind#UNKNOWN} when the name
     * carries none (never issued through a classified seat, or already retired).
     */
    public NameKind kindOf(int name) {
        int claims = this.kindClaims.get(name);
        // Exactly one claimant tags the name; none, an unclassified claim, or two
        // families sharing the number all read UNKNOWN (see kindClaims).
        if (claims == 0 || (claims & (claims - 1)) != 0) {
            return NameKind.UNKNOWN;
        }
        return NameKind.values()[Integer.numberOfTrailingZeros(claims)];
    }

    /**
     * The kind a generation function's name implies, or null when the function is
     * not a classified generation seat. One table serves every generate form -
     * array (glGenTextures / glCreateTextures), DSA create and scalar alike -
     * because the capture entry's generate() holds the function name at every seat.
     * Extension suffixes (ARB / EXT / OES) are stripped before the lookup.
     * Display lists are absent on purpose: glGenLists names live in the GLSM
     * allocator's space (C3) and never enter this ledger.
     */
    public static NameKind kindForGenerateName(String functionName) {
        String base = stripExtensionSuffix(functionName);
        switch (base) {
            case "glGenTextures":
            case "glCreateTextures":
                return NameKind.TEXTURE;
            case "glGenBuffers":
            case "glCreateBuffers":
                return NameKind.BUFFER;
            case "glGenFramebuffers":
            case "glCreateFramebuffers":
                return NameKind.FRAMEBUFFER;
            case "glGenRenderbuffers":
            case "glCreateRenderbuffers":
                return NameKind.RENDERBUFFER;
            case "glGenVertexArrays":
            case "glCreateVertexArrays":
                return NameKind.VERTEX_ARRAY;
            case "glGenQueries":
            case "glCreateQueries":
                return NameKind.QUERY;
            case "glGenSamplers":
            case "glCreateSamplers":
                return NameKind.SAMPLER;
            case "glGenProgramPipelines":
            case "glCreateProgramPipelines":
                return NameKind.PROGRAM_PIPELINE;
            case "glGenTransformFeedbacks":
            case "glCreateTransformFeedbacks":
                return NameKind.TRANSFORM_FEEDBACK;
            default:
                return null;
        }
    }

    /**
     * The kind a glIs* query's name asks about, or null when the query has no
     * ledger kind (glIsList answers from the GLSM allocator's space, glIsSync
     * from the 64-bit sync set). The PROGRAM_PIPELINE and TRANSFORM_FEEDBACK
     * entries let the GL-less transformer's route classify those queries too;
     * no capture-table row consults them yet (ruling 2026-11-30: answer rows
     * are added when a consumer appears).
     */
    public static NameKind kindForQueryName(String functionName) {
        String base = stripExtensionSuffix(functionName);
        switch (base) {
            case "glIsTexture":
                return NameKind.TEXTURE;
            case "glIsBuffer":
                return NameKind.BUFFER;
            case "glIsFramebuffer":
                return NameKind.FRAMEBUFFER;
            case "glIsRenderbuffer":
                return NameKind.RENDERBUFFER;
            case "glIsVertexArray":
                return NameKind.VERTEX_ARRAY;
            case "glIsShader":
                return NameKind.SHADER;
            case "glIsProgram":
                return NameKind.PROGRAM;
            case "glIsQuery":
                return NameKind.QUERY;
            case "glIsSampler":
                return NameKind.SAMPLER;
            case "glIsProgramPipeline":
                return NameKind.PROGRAM_PIPELINE;
            case "glIsTransformFeedback":
                return NameKind.TRANSFORM_FEEDBACK;
            default:
                return null;
        }
    }

    /**
     * The kind a delete function's name retires, or null when the delete has no ledger
     * kind (glDeleteLists retires its allocator range outright, glDeleteSync the 64-bit
     * sync set). Mirrors {@link #kindForGenerateName} so a generation seat and its
     * delete seat always agree on the family whose claim they file and drop.
     */
    public static NameKind kindForDeleteName(String functionName) {
        String base = stripExtensionSuffix(functionName);
        switch (base) {
            case "glDeleteTextures":
                return NameKind.TEXTURE;
            case "glDeleteBuffers":
                return NameKind.BUFFER;
            case "glDeleteFramebuffers":
                return NameKind.FRAMEBUFFER;
            case "glDeleteRenderbuffers":
                return NameKind.RENDERBUFFER;
            case "glDeleteVertexArrays":
                return NameKind.VERTEX_ARRAY;
            case "glDeleteQueries":
                return NameKind.QUERY;
            case "glDeleteSamplers":
                return NameKind.SAMPLER;
            case "glDeleteProgramPipelines":
                return NameKind.PROGRAM_PIPELINE;
            case "glDeleteTransformFeedbacks":
                return NameKind.TRANSFORM_FEEDBACK;
            case "glDeleteShader":
                return NameKind.SHADER;
            case "glDeleteProgram":
                return NameKind.PROGRAM;
            default:
                return null;
        }
    }

    private static String stripExtensionSuffix(String functionName) {
        if (functionName == null) {
            return "";
        }
        if (functionName.endsWith("ARB") || functionName.endsWith("EXT")
                || functionName.endsWith("OES")) {
            return functionName.substring(0, functionName.length() - 3);
        }
        return functionName;
    }

    public void markNullAllocated(int name) {
        if (name <= 0) {
            // Reserved/never-issued name (see addName(int)): addName already refuses
            // it, so the classification must refuse it too - otherwise a texImage
            // against the reserved 0 name files a null-allocated record the
            // allocated-without-data answer then reports true for a name no
            // generation seat handed out.
            return;
        }
        addName(name);
        this.nullAllocatedNames.add(name);
    }

    public boolean isNullAllocated(int name) { return this.nullAllocatedNames.contains(name); }

    /** Adds only the null-allocated classification (the name's liveness is recorded separately). */
    public void addNullAllocated(int name) {
        if (name > 0) {
            this.nullAllocatedNames.add(name);
        }
    }

    public void removeNullAllocated(int name) { this.nullAllocatedNames.remove(name); }

    public int liveCount() { return this.liveNames.size(); }

    /** Sync objects live in a 64-bit namespace the int name ledger cannot hold. */
    public synchronized long newSync() {
        long sync = this.nextSync++;
        this.liveSync.add(sync);
        return sync;
    }

    public synchronized void addSync(long sync) {
        // 0 is the null sync and ids issue from 1 up: registering a non-positive
        // sync would answer glIsSync (and, through isLiveSync, the flat glIs*
        // fallback) true for a sync no fence call handed out.
        if (sync > 0L) {
            this.liveSync.add(sync);
        }
    }

    public synchronized boolean removeSync(long sync) { return this.liveSync.remove(sync); }

    public synchronized boolean isLiveSync(long sync) { return this.liveSync.contains(sync); }
}
