package org.soutalab.facet.core.frame;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The {@link StaticBlockEntityBake.GeometrySource} the bake producer writes into and the
 * router reads from (#429 section 2, PERF-BUG-HUNT C-3 / q-facet-v040-0146).
 *
 * <p>The store <em>is</em> the geometry source, and that is the safety property: {@link
 * #hasBakedGeometry} answers {@code true} only for an entry whose quad count is positive,
 * and an entry with a positive count is written only after the producer has actually
 * harvested the block entity's quads into the owning section's mesh records. A producer
 * that declines (or a kind nobody produces yet) records a zero-count <em>decline entry</em>
 * carrying the signature it declined under, so the fallback to the TESR is a recorded fact
 * rather than an absence - and a later state change under a different signature is
 * detectable against it.
 *
 * <p>Each entry carries a <em>signature</em>: the producer's summary of every input the
 * baked shape depends on (facing, variant, texture choice, settled/animating pose). The
 * render-side freshness check compares the signature a block entity would bake under now
 * against the stored one; a mismatch means the baked quads no longer describe the block
 * entity, so the section is remeshed (the {@link StaticBlockEntityBake.InvalidationAction
 * #REMESH_SECTION} arm for structural changes) and the TESR covers the gap. Animation
 * transitions of two-layer kinds ride the same mechanism - the router switches the draw
 * route to the TESR immediately, and the signature flip schedules the remesh that removes
 * the stale pose from the section mesh.
 *
 * <p>Writes happen on the client main thread (the section scan), reads on the render
 * thread - the same thread in 1.12.2's client, but the map is concurrent so an async
 * reader can never observe a torn entry.
 */
public final class BakedGeometryStore implements StaticBlockEntityBake.GeometrySource {

    /** One block entity's bake record: its kind key, how many quads the section mesh carries
     * for it (zero for a decline), and the signature those quads (or the decline) were
     * produced under. */
    public record Entry(String kind, int quadCount, String signature) {
        public Entry {
            // A null kind or signature stored here poisons the table: the
            // freshness check dereferences the stored signature on every
            // call, so one bad write would throw per frame instead of
            // failing at the write, and the entry would stay. Refuse
            // before either map changes, like the quad-count check.
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(signature, "signature");
            // The only writers are putBaked (a positive count under the
            // renderer's class name and a kind|... signature) and
            // putDecline (zero, same naming), so a negative count is
            // neither baked nor a decline and a blank kind/signature
            // names no kind or state the freshness check can match.
            // Refuse both here, where the entry freezes, instead of
            // letting a directly built entry (or a blank put) file a
            // record no reader can interpret.
            if (kind.isBlank()) {
                throw new IllegalArgumentException("kind must not be blank");
            }
            if (quadCount < 0) {
                throw new IllegalArgumentException(
                        "quadCount must not be negative: " + quadCount);
            }
            if (signature.isBlank()) {
                throw new IllegalArgumentException("signature must not be blank");
            }
        }

        /** Whether this entry represents real baked geometry (versus a recorded decline). */
        public boolean baked() {
            return quadCount > 0;
        }
    }

    private record Key(long pos, String kind) {
    }

    private final Map<Key, Entry> entries = new ConcurrentHashMap<>();
    /** The last signature a remesh was requested for per key with no entry, so an absent
     * entry (a kind the producer has not visited yet) requests one remesh per signature,
     * not one per frame. Cleared whenever an entry is written for the key. */
    private final Map<Key, String> absentRequests = new ConcurrentHashMap<>();

    /** Vanilla {@code BlockPos.toLong()} packing, kept game-free for the core module. */
    public static long packPos(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (y & 0xFFF) << 26) | (z & 0x3FFFFFFL);
    }

    /** Records baked geometry: {@code quadCount} quads for this block entity now ride its
     * section mesh, produced under {@code signature}. */
    public void putBaked(int x, int y, int z, String kind, int quadCount, String signature) {
        if (quadCount <= 0) {
            throw new IllegalArgumentException("putBaked requires a positive quad count");
        }
        Key key = new Key(packPos(x, y, z), kind);
        entries.put(key, new Entry(kind, quadCount, signature));
        absentRequests.remove(key);
    }

    /** Records a decline: the producer visited this block entity under {@code signature}
     * and baked nothing (the TESR keeps drawing it). */
    public void putDecline(int x, int y, int z, String kind, String signature) {
        Key key = new Key(packPos(x, y, z), kind);
        entries.put(key, new Entry(kind, 0, signature));
        absentRequests.remove(key);
    }

    /** The entry recorded for one block entity, or null when the producer has not visited
     * it in the current section fill. */
    public Entry entry(int x, int y, int z, String kind) {
        return entries.get(new Key(packPos(x, y, z), kind));
    }

    @Override
    public boolean hasBakedGeometry(int blockX, int blockY, int blockZ, String blockEntityKind) {
        Entry entry = entry(blockX, blockY, blockZ, blockEntityKind);
        return entry != null && entry.baked();
    }

    /**
     * Whether the stored record for one block entity is stale against {@code
     * currentSignature} and a remesh should be scheduled for it. Returns {@code true} at
     * most once per (entry, signature) pair: the caller marks the section dirty on {@code
     * true}, and the producer's rewrite of the entry (bake or decline under the new
     * signature) re-arms the check. With no entry at all, returns {@code true} once per
     * signature so a bakeable block entity the producer has not reached yet still gets its
     * first bake scheduled.
     */
    public boolean noteStale(int x, int y, int z, String kind, String currentSignature) {
        // A null kind would file an absent-request under a key no real
        // kind can ever match or clear, and a null signature cannot be
        // compared or recorded; refuse both before either map changes.
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(currentSignature, "currentSignature");
        Key key = new Key(packPos(x, y, z), kind);
        Entry entry = entries.get(key);
        if (entry == null) {
            String previous = absentRequests.put(key, currentSignature);
            return !currentSignature.equals(previous);
        }
        if (entry.signature().equals(currentSignature)) {
            return false;
        }
        // One remesh per stale signature: remember the request against the entry itself by
        // folding it into the absent-request map under the same key (the entry rewrite on
        // the next fill clears it).
        String previous = absentRequests.put(key, currentSignature);
        return !currentSignature.equals(previous);
    }

    /** Drops every entry inside one terrain section (section coordinates, 16-block units).
     * The scan calls this before re-capturing a section so block entities removed since
     * the previous fill leave no phantom geometry claims behind. */
    public void clearSection(int sectionX, int sectionY, int sectionZ) {
        int minX = sectionX << 4;
        int minY = sectionY << 4;
        int minZ = sectionZ << 4;
        entries.keySet().removeIf(key -> inside(key.pos(), minX, minY, minZ));
        absentRequests.keySet().removeIf(key -> inside(key.pos(), minX, minY, minZ));
    }

    private static boolean inside(long packed, int minX, int minY, int minZ) {
        int x = (int) (packed >> 38);
        int y = (int) (packed << 26 >> 52);
        int z = (int) (packed << 38 >> 38);
        return x >= minX && x < minX + 16 && y >= minY && y < minY + 16
                && z >= minZ && z < minZ + 16;
    }

    /** Drops all entries (called on world unload so baked BE records do not leak across worlds). */
    public void clear() {
        entries.clear();
        absentRequests.clear();
    }

    /** How many entries the store currently holds (census and tests). */
    public int size() {
        return entries.size();
    }
}
