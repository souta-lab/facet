package org.soutalab.facet.glcompat.shader;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.soutalab.facet.glcompat.GLSMPrograms;
import org.soutalab.facet.glcompat.RenderSystem;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.glcompat.threading.AngelicaWorkers;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL41;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

/**
 * Saves linked GL programs to disk and loads them back with glProgramBinary, skipping compile and link.
 */
public final class ProgramBinaryCache {
    private static final Logger LOGGER = LogManager.getLogger("ProgramBinaryCache");
    static final String LAYER = "gl-program";
    /**
     * Suffix of the layer holding the folder markers. It sits beside the pack's {@code /settings} layer
     * so {@code deleteLayer} clears it with the pack, and so {@code finishFullCompile} pruning the
     * settings layer cannot drop a folder marker.
     */
    private static final String FOLDER_MARKERS = "/folders";
    private static final int PACKS_KEPT = 3;
    /** Marker payload: the marker's presence is the signal, so the file carries no data. */
    private static final byte[] EMPTY = new byte[0];

    private static volatile boolean cacheEnabled;
    private static volatile String activePackLayer;
    private static String cachedDriverId;
    private static String sessionLayer;
    private static Set<String> sessionKeys;
    private static List<CompletableFuture<Boolean>> sessionWrites;
    private static Object sessionGeneration;
    private static volatile FolderSession folderSession;
    /**
     * Hex digests of the folder markers that were completed but may not be on disk yet, so a query right
     * after {@link #endFolderCompile()} still sees the folder as compiled. The digest is the marker's own
     * {@link ShaderDiskCache.Key#hex()}: it covers layer, driver, FFP flag, settings and folder through
     * length prefixed fields, so it cannot collide with another folder's marker, and it is the same value
     * the on-disk entry is named after. Entries are removed when the write fails, when the folder is
     * forgotten, or when the cache is cleared.
     */
    private static final Set<String> completedFolderMarkers = ConcurrentHashMap.newKeySet();
    /**
     * Hex digests of the whole-pack markers written by {@link #finishFullCompile(String)}. The marker file
     * lands on a worker thread once the run's writes settle, so a reload issued right after a finished run
     * would otherwise miss the marker and start the same run again. Entries are dropped when the marker
     * write fails and when the cache is cleared.
     */
    private static final Set<String> completedSettingsMarkers = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean rejectWarned = new AtomicBoolean();
    private static final Object WRITE_LOCK = new Object();
    private static final Map<String, Object> generationsByLayer = new HashMap<>();
    private static int deleteEpoch;

    private ProgramBinaryCache() {}

    public static void setEnabled(boolean value) {
        cacheEnabled = value;
    }

    public static boolean isEnabled() {
        return cacheEnabled && activePackLayer != null && RenderSystem.supportsProgramBinary() && ShaderDiskCache.isEnabled();
    }

    /** Whether the cache can hold entries at all, independent of which pack is active. */
    private static boolean isStorageEnabled() {
        return cacheEnabled && RenderSystem.supportsProgramBinary() && ShaderDiskCache.isEnabled();
    }

    public static void usePack(String packName) {
        activePackLayer = packName == null ? null : packLayerFor(packName);
        if (activePackLayer == null || !cacheEnabled) return;
        ShaderDiskCache.touchLayer(activePackLayer);
        AngelicaWorkers.run(() -> ShaderDiskCache.keepNewestSubLayers(LAYER, PACKS_KEPT));
    }

    /**
     * Points the cache at a pack layer without touching it, so precompiling a pack the player is not playing
     * does not reorder eviction or trim other packs.
     */
    public static void usePackForPrecompile(String packName) {
        activePackLayer = packName == null ? null : packLayerFor(packName);
    }

    private static String packLayerFor(String packName) {
        return LAYER + '/' + folderName(packName);
    }

    public static Key key() {
        return new Key(ShaderDiskCache.key(activePackLayer).str(driverId()).b(ShaderManager.isEnabled()));
    }

    public static void markRetrievable(int program) {
        GLSMPrograms.glProgramParameteri(program, GL41.GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL11.GL_TRUE);
    }

    public static int load(Key key) {
        var entry = key.diskKey;
        var blob = ShaderDiskCache.getBlob(entry);
        if (blob == null) return 0;
        final Integer format = parseFormat(blob.tag());
        if (format == null) {
            ShaderDiskCache.remove(entry);
            return 0;
        }
        int handle = GLSMPrograms.glCreateProgram();
        if (handle == 0) return 0;
        return finishLoad(handle, program -> {
            ByteBuffer bytes = ShaderCacheIO.toNative(blob.data());
            try {
                GLSMPrograms.glProgramBinary(program, format, bytes);
            } finally {
                MemoryUtilities.memFree(bytes);
            }
            if (GLSMPrograms.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_TRUE) {
                keep(entry);
                return true;
            }
            ShaderDiskCache.remove(entry);
            if (rejectWarned.compareAndSet(false, true)) {
                LOGGER.warn("Cached program rejected by the driver. Recompiling from source.");
            }
            return false;
        }, GLSMPrograms::glDeleteProgram);
    }

    /** Parses the stored binary format tag, or returns null when the tag is not a number. */
    private static @Nullable Integer parseFormat(String tag) {
        try {
            return Integer.valueOf(tag);
        } catch (NumberFormatException invalidTag) {
            return null;
        }
    }

    /** Ownership passes to the caller only after loading and cache bookkeeping succeed. */
    static int finishLoad(int handle, IntPredicate load, IntConsumer delete) {
        boolean accepted = false;
        try {
            accepted = load.test(handle);
            return accepted ? handle : 0;
        } finally {
            if (!accepted) delete.accept(handle);
        }
    }

    public static void save(Key key, int program) {
        if (!saveBinary(key, program)) trackFullWrite(CompletableFuture.completedFuture(false));
    }

    /** Records a write with the running whole-pack session, if one is open. */
    private static void trackFullWrite(CompletableFuture<Boolean> write) {
        synchronized (WRITE_LOCK) {
            if (sessionWrites != null) sessionWrites.add(write);
        }
    }

    private static boolean saveBinary(Key key, int program) {
        int capacity = GLSMPrograms.glGetProgrami(program, GL41.GL_PROGRAM_BINARY_LENGTH);
        if (capacity <= 0) return false;
        byte[] binary;
        String formatTag;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var count = stack.callocInt(1);
            var format = stack.callocInt(1);
            ByteBuffer buffer = MemoryUtilities.memAlloc(capacity);
            try {
                GLSMPrograms.glGetProgramBinary(program, count, format, buffer);
                int size = count.get(0);
                if (size < 1 || size > capacity) return false;
                binary = ShaderCacheIO.toHeap(buffer.clear().limit(size));
                formatTag = Integer.toString(format.get(0));
            } finally {
                MemoryUtilities.memFree(buffer);
            }
        }
        final ShaderDiskCache.Key diskKey = key.diskKey;
        keep(diskKey);
        final int epochAtSave = currentDeleteEpoch();
        final CompletableFuture<Boolean> write =
            AngelicaWorkers.submit(() -> writeIfCacheSurvived(epochAtSave, diskKey, formatTag, binary));
        trackFullWrite(write);
        creditFolder(diskKey, write);
        return true;
    }

    /** The cache-clear counter, read under the write lock so a save can pin the epoch it started in. */
    private static int currentDeleteEpoch() {
        synchronized (WRITE_LOCK) {
            return deleteEpoch;
        }
    }

    /**
     * The deferred write behind {@link #saveBinary}: it lands only when no {@link #deleteAll()} has
     * bumped the epoch since the save started, so a cleared cache is never repopulated by a stale save.
     */
    private static boolean writeIfCacheSurvived(int epochAtSave, ShaderDiskCache.Key diskKey, String formatTag, byte[] binary) {
        synchronized (WRITE_LOCK) {
            return epochAtSave == deleteEpoch && ShaderDiskCache.putBlob(diskKey, formatTag, binary);
        }
    }

    public static boolean isFullCompileRunning() {
        synchronized (WRITE_LOCK) {
            return sessionKeys != null;
        }
    }

    public static boolean saveRetained(Key key, int program) {
        if (ShaderDiskCache.getBlob(key.diskKey) == null) return saveBinary(key, program);
        keep(key.diskKey);
        creditFolder(key.diskKey, CompletableFuture.completedFuture(true));
        return true;
    }

    /**
     * Opens a whole-pack compile session. A session that is still open is replaced: its collected keys and
     * pending writes describe a run that will never be reported as complete, so keeping them would let a
     * later run retain programs it never compiled.
     */
    public static void beginFullCompile() {
        synchronized (WRITE_LOCK) {
            if (sessionKeys != null) {
                LOGGER.info("A new whole-pack compile replaced the unfinished one after {} programs", sessionKeys.size());
            }
            sessionLayer = activePackLayer;
            sessionKeys = new HashSet<>();
            sessionWrites = new ArrayList<>();
            sessionGeneration = new Object();
            if (sessionLayer != null) generationsByLayer.put(sessionLayer, sessionGeneration);
        }
    }

    /**
     * Ends the session. Only a run that reached the end and had every program written gets the marker that
     * lets a later load skip it; a cancelled or failed run writes none and leaves the cache entries alone.
     *
     * @param completedSettings fingerprint of the pack whose every folder compiled, or null when the run did
     *                          not finish
     */
    public static void finishFullCompile(@Nullable String completedSettings) {
        final String layer;
        final Set<String> used;
        final List<CompletableFuture<Boolean>> writes;
        final Object generation;
        final ShaderDiskCache.Key marker;
        synchronized (WRITE_LOCK) {
            layer = sessionLayer;
            used = sessionKeys;
            writes = sessionWrites;
            generation = sessionGeneration;
            clearSessionLocked();
            if (used == null || writes == null || layer == null) return;
            if (completedSettings == null) {
                LOGGER.info("Whole-pack compile did not finish; {} programs were written without a completion marker", used.size());
                return;
            }
            // A cache clear drops the generation, so this run's writes were discarded and its marker must not
            // reappear in memory after deleteAll() removed the layer it describes.
            if (generationsByLayer.get(layer) != generation) {
                LOGGER.info("Shader cache was cleared during the whole-pack compile; no completion marker written");
                return;
            }
            marker = compiledSettingsKey(layer, completedSettings);
            completedSettingsMarkers.add(marker.hex());
        }

        final String markerHex = marker.hex();
        CompletableFuture.allOf(writes.toArray(new CompletableFuture<?>[0])).whenComplete((ignored, failure) -> {
            synchronized (WRITE_LOCK) {
                if (generationsByLayer.get(layer) != generation) return;
                if (failure != null) {
                    completedSettingsMarkers.remove(markerHex);
                    return;
                }
                for (CompletableFuture<Boolean> write : writes) {
                    if (!write.join()) {
                        completedSettingsMarkers.remove(markerHex);
                        return;
                    }
                }
                ShaderDiskCache.retainLayer(layer, used);
                ShaderDiskCache.retainLayer(layer + "/settings", Collections.singleton(markerHex));
                if (!ShaderDiskCache.put(marker, EMPTY)) completedSettingsMarkers.remove(markerHex);
            }
        });
    }

    public static void deleteAll() {
        synchronized (WRITE_LOCK) {
            deleteEpoch++;
            clearMarkerStateLocked();
            ShaderDiskCache.deleteLayer(LAYER);
        }
    }

    /**
     * Pins the driver identity and drops every piece of in-memory state so a test can drive the marker layer
     * without a GL context. The driver strings are read from GL, which the test JVM cannot provide.
     */
    public static void resetForTesting() {
        synchronized (WRITE_LOCK) {
            cacheEnabled = false;
            activePackLayer = null;
            cachedDriverId = null;
            clearSessionLocked();
            folderSession = null;
            clearMarkerStateLocked();
            rejectWarned.set(false);
        }
    }

    /** Caller holds WRITE_LOCK. Session fields stay live so stale sessions self-detect. */
    private static void clearMarkerStateLocked() {
        generationsByLayer.clear();
        completedFolderMarkers.clear();
        completedSettingsMarkers.clear();
    }

    /** Caller holds WRITE_LOCK. Drops the whole-pack session fields without touching marker state. */
    private static void clearSessionLocked() {
        sessionLayer = null;
        sessionKeys = null;
        sessionWrites = null;
        sessionGeneration = null;
    }

    /** Sets the driver identity the cache keys are salted with, so tests do not need GL. */
    public static void useDriverIdForTesting(String id) {
        cachedDriverId = id;
    }

    /** True when the pack, its options and this driver were fully compiled before. */
    public static boolean wasCompiledFor(String settings) {
        final String layer = activePackLayer;
        return layer != null && markerExists(completedSettingsMarkers, compiledSettingsKey(layer, settings));
    }

    /** Whether a direct precompile session is active, so nested world tracking must not replace it. */
    public static boolean isFolderCompileRunning() {
        return folderSession != null;
    }

    /**
     * Starts a per-folder session; every program saved until {@link #endFolderCompile()} is credited to
     * this folder. Runs alongside {@link #beginFullCompile()} without sharing its state.
     */
    public static void beginFolderCompile(String settings, String folder) {
        final String layer = activePackLayer;
        if (layer == null) {
            LOGGER.warn("Folder compile for {} ignored: no shader pack layer is active", folder);
            return;
        }
        synchronized (WRITE_LOCK) {
            if (folderSession != null) {
                LOGGER.warn("Folder compile for {} replaced the unfinished session for {}", folder, folderSession.folder);
            }
            folderSession = new FolderSession(layer, settings, folder);
        }
    }

    /**
     * Writes the folder marker that lists every key saved since {@link #beginFolderCompile()}, then ends
     * the session. The folder is reported as compiled as soon as this returns; the marker file itself is
     * written on a worker thread once the session's writes settle, and the in-memory flag is dropped
     * again if that write fails. A folder that produced no programs gets an empty marker; a folder with
     * a failed program write gets none, so the caller retries it.
     */
    public static void endFolderCompile() {
        final FolderSession session;
        final Map<String, CompletableFuture<Boolean>> writes;
        final int deletesBefore;
        synchronized (WRITE_LOCK) {
            session = folderSession;
            folderSession = null;
            if (session == null) return;
            writes = new LinkedHashMap<>(session.writes);
            deletesBefore = deleteEpoch;
        }
        final ShaderDiskCache.Key marker = folderMarkerKey(session.layer, session.settings, session.folder);
        final String markerHex = marker.hex();
        completedFolderMarkers.add(markerHex);
        CompletableFuture.allOf(writes.values().toArray(new CompletableFuture<?>[0])).whenComplete((ignored, failure) -> {
            final StringBuilder body = new StringBuilder();
            boolean failed = false;
            for (Map.Entry<String, CompletableFuture<Boolean>> entry : writes.entrySet()) {
                if (!entry.getValue().handle((written, error) -> error == null && Boolean.TRUE.equals(written)).join()) {
                    LOGGER.warn("Program {} was not written; the {} folder stays uncompiled", entry.getKey(), session.folder);
                    failed = true;
                    continue;
                }
                if (body.length() > 0) body.append('\n');
                body.append(entry.getKey());
            }
            synchronized (WRITE_LOCK) {
                if (failed) {
                    completedFolderMarkers.remove(markerHex);
                    return;
                }
                if (deletesBefore != deleteEpoch) {
                    completedFolderMarkers.remove(markerHex);
                    LOGGER.warn("Cache was cleared during the {} folder compile; no marker written", session.folder);
                    return;
                }
                if (!ShaderDiskCache.isEnabled()) {
                    completedFolderMarkers.remove(markerHex);
                    LOGGER.warn("Shader disk cache was disabled during the {} folder compile; no marker written", session.folder);
                    return;
                }
                if (!ShaderDiskCache.put(marker, body.toString().getBytes(StandardCharsets.UTF_8))) {
                    completedFolderMarkers.remove(markerHex);
                    LOGGER.warn("Could not write the {} folder marker", session.folder);
                }
            }
        });
    }

    /** Aborts the session without writing a marker. Entries already written stay in the cache. */
    public static void abortFolderCompile() {
        final FolderSession session;
        synchronized (WRITE_LOCK) {
            session = folderSession;
            folderSession = null;
        }
        if (session != null) LOGGER.debug("Folder compile for {} aborted with {} writes pending", session.folder, session.writes.size());
    }

    /** True when a folder marker exists for this settings hash and folder, in memory or on disk. */
    public static boolean isFolderCompiled(String settings, String folder) {
        final String layer = activePackLayer;
        return layer != null && isFolderCompiledIn(layer, settings, folder);
    }

    /** Same check for a pack the player is not currently playing. */
    public static boolean isFolderCompiledFor(String packName, String settings, String folder) {
        return isFolderCompiledIn(packLayerFor(packName), settings, folder);
    }

    private static boolean isFolderCompiledIn(String layer, String settings, String folder) {
        if (!isStorageEnabled()) return false;
        final ShaderDiskCache.Key marker = folderMarkerKey(layer, settings, folder);
        return markerExists(completedFolderMarkers, marker);
    }

    /** Deletes every cache entry the folder marker lists, then the marker itself. */
    public static void forgetFolder(String settings, String folder) {
        final String layer = activePackLayer;
        if (layer != null) forgetFolderIn(layer, settings, folder);
    }

    /** Same removal for a pack the player is not currently playing. */
    public static void forgetFolderFor(String packName, String settings, String folder) {
        forgetFolderIn(packLayerFor(packName), settings, folder);
    }

    private static void forgetFolderIn(String layer, String settings, String folder) {
        if (!isStorageEnabled()) return;
        final ShaderDiskCache.Key marker = folderMarkerKey(layer, settings, folder);
        synchronized (WRITE_LOCK) {
            completedFolderMarkers.remove(marker.hex());
            final String body = ShaderDiskCache.getString(marker);
            if (body == null) {
                LOGGER.warn("No folder marker for {} in {}; nothing to forget", folder, layer);
                return;
            }
            for (String line : body.split("\n")) {
                if (line.isEmpty()) continue;
                final ShaderDiskCache.Key entry;
                try {
                    entry = ShaderDiskCache.Key.fromHex(layer, line);
                } catch (IllegalArgumentException e) {
                    LOGGER.warn("Folder marker for {} lists a malformed digest {}", folder, line, e);
                    continue;
                }
                ShaderDiskCache.remove(entry);
            }
            ShaderDiskCache.remove(marker);
        }
    }

    /**
     * Credits a submitted write to the running folder session. The caller is the thread that issued the
     * write, so the session map is guarded by {@link #WRITE_LOCK}; the future decides whether the key
     * ends up in the marker.
     */
    private static void creditFolder(ShaderDiskCache.Key diskKey, CompletableFuture<Boolean> write) {
        synchronized (WRITE_LOCK) {
            final FolderSession session = folderSession;
            if (session != null) session.writes.put(diskKey.hex(), write);
        }
    }

    private static boolean markerExists(Set<String> completed, ShaderDiskCache.Key marker) {
        return completed.contains(marker.hex()) || ShaderDiskCache.getString(marker) != null;
    }

    /** Marker key base: layer suffix, then driver and FFP flag, then the caller's fields. */
    private static ShaderDiskCache.Key markerKey(String layer, String suffix, String settings) {
        return ShaderDiskCache.key(layer + suffix).str(driverId()).b(ShaderManager.isEnabled()).str(settings);
    }

    private static ShaderDiskCache.Key compiledSettingsKey(String layer, String settings) {
        return markerKey(layer, "/settings", settings);
    }

    private static ShaderDiskCache.Key folderMarkerKey(String layer, String settings, String folder) {
        return markerKey(layer, FOLDER_MARKERS, settings).str(folder);
    }

    private static final class FolderSession {
        private final String layer;
        private final String settings;
        private final String folder;
        private final Map<String, CompletableFuture<Boolean>> writes = new LinkedHashMap<>();

        private FolderSession(String layer, String settings, String folder) {
            this.layer = layer;
            this.settings = settings;
            this.folder = folder;
        }
    }

    private static String folderName(String packName) {
        final int limit = Math.min(packName.length(), 64);
        final char[] sanitized = new char[limit];
        for (int i = 0; i < limit; i++) sanitized[i] = sanitizedChar(packName.charAt(i));
        return new String(sanitized);
    }

    /** Keeps ASCII letters, digits and {@code . - _}; every other character becomes an underscore. */
    private static char sanitizedChar(char c) {
        if (c >= 128) return '_';
        final boolean letter = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
        final boolean digit = c >= '0' && c <= '9';
        return letter || digit || c == '.' || c == '-' || c == '_' ? c : '_';
    }

    private static void keep(ShaderDiskCache.Key diskKey) {
        synchronized (WRITE_LOCK) {
            if (sessionKeys != null) sessionKeys.add(diskKey.hex());
        }
    }

    private static String driverId() {
        String id = cachedDriverId;
        if (id != null) return id;
        final String[] components = {
            EXECUTOR.getString(GL11.GL_VENDOR),
            EXECUTOR.getString(GL11.GL_RENDERER),
            EXECUTOR.getString(GL11.GL_VERSION),
            EXECUTOR.getString(GL20.GL_SHADING_LANGUAGE_VERSION),
            Boolean.toString(RenderSystem.isGLES()),
            Integer.toString(EXECUTOR.getMinGLSLVersion())
        };
        id = String.join("|", components);
        cachedDriverId = id;
        return id;
    }

    public static final class Key {
        private final ShaderDiskCache.Key diskKey;

        private Key(ShaderDiskCache.Key diskKey) {
            this.diskKey = diskKey;
        }

        public Key stage(int shaderType, String source) {
            return extend("stage", shaderType, source);
        }

        public Key attribute(String name, int index) {
            return extend("attribute", name, index);
        }

        /** Appends one tagged field pair: the tag, then its string and int parts in caller order. */
        private Key extend(String tag, int number, String text) {
            diskKey.str(tag);
            diskKey.i(number);
            diskKey.str(text);
            return this;
        }

        private Key extend(String tag, String text, int number) {
            diskKey.str(tag);
            diskKey.str(text);
            diskKey.i(number);
            return this;
        }

        /** The disk entry this key resolves to; tests seed and read it without a GL program. */
        ShaderDiskCache.Key diskKey() {
            return diskKey;
        }
    }
}
