package org.soutalab.facet.forge.light;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.soutalab.facet.core.FacetDebugFlags;

/**
 * Server-side skylight supply probe for the R-287 residual discrimination
 * (DIAG-R287-BAKER-INPUT section 4): the FP2 exact baker packs, per surface
 * column, the sky nibble its chunk copy holds at surface height + 1, and the
 * measured defect is that a large share of those nibbles are zero on properly
 * selected surface tiles. The baker's code path was eliminated statically -
 * it reads {@code Chunk.getLightFor} on either the live chunk or a copy
 * restored from the chunk NBT by the vanilla {@code AnvilChunkLoader}, and
 * Facet code sits nowhere on that path. What static reading cannot settle is
 * the runtime STATE of those arrays: whether the skylight arrays of the
 * chunks FP2 consumed actually hold zero at the surface, and whether the
 * live array and the NBT-restored copy agree.
 *
 * <p>This probe answers exactly that, once per run, on the server thread.
 * For every chunk in a square around a centre it reads two states through
 * the same vanilla seats the baker's supply chain uses:
 * <ul>
 *   <li><b>live</b> - {@code ChunkProviderServer.getLoadedChunk}, the chunk
 *       object the server currently holds (absent when not loaded);</li>
 *   <li><b>nbt</b> - {@code IChunkLoader.loadChunk}, a detached copy restored
 *       from the pending-save compound or the region file, i.e. the same
 *       restore core ({@code readChunkFromNBT}) FP2's disk path returns.
 *       This read never registers the chunk with the provider and never
 *       generates: a chunk with no saved data reads as absent.</li>
 * </ul>
 * Per chunk and state it records the surface sky zeros (columns whose sky
 * nibble at the heightmap height - the first air cell above the surface,
 * where the baker reads - is zero, and the same at height - 1), the total
 * zero nibbles over all present sections, and the present-section count.
 * A surface sample whose section is absent counts as lit, matching
 * {@code Chunk.getLightFor}'s null-storage rule (sky defaults to 15); the
 * all-zero count covers present sections only, so the two numbers never
 * mix semantics.
 *
 * <p>Output is a file, {@code facet-skylight-probe.txt} in the game
 * directory (one {@code SKYPROBE} line per chunk, written incrementally in
 * centre-out order so a run cut short still yields the inner area), plus
 * bounded {@code FACET_SKYLIGHT_PROBE_*} summary lines in the log. The work
 * is spread over server ticks with a per-tick chunk budget, so the probe
 * never stalls the server thread on region-file IO.
 *
 * <p>Armed through the consolidated probe switch (R-352):
 * {@code -Dfacet.debug.probes=skylightProbe} with optional
 * {@code skylightProbeTick} (first server tick, default
 * {@value #DEFAULT_START_TICK}), {@code skylightProbeRadius} (chunk radius,
 * default {@value #DEFAULT_RADIUS}), {@code skylightProbePerTick} (chunk
 * budget per tick, default {@value #DEFAULT_PER_TICK}) and
 * {@code skylightProbeCenterX} / {@code skylightProbeCenterZ} (centre chunk,
 * default 0,0). Default off; when not armed nothing is registered and the
 * probe costs one static read at mod construction.
 */
public final class SkylightSupplyProbe {

    private static final Logger LOGGER = LogManager.getLogger("Facet");

    public static final int DEFAULT_START_TICK = 900;
    public static final int DEFAULT_RADIUS = 40;
    public static final int DEFAULT_PER_TICK = 96;

    private final int startTick;
    private final int radius;
    private final int perTick;
    private final int centerX;
    private final int centerZ;

    private int serverTicks;
    private boolean started;
    private boolean finished;
    private List<int[]> queue;
    private int cursor;
    private BufferedWriter out;

    // Running aggregates for the summary line.
    private int chunksDone;
    private int livePresent;
    private int nbtPresent;
    private int bothPresent;
    private int nbtErrors;
    private long liveSurfZeros;
    private long nbtSurfZeros;
    private long liveSurfDarkChunks;
    private long nbtSurfDarkChunks;

    private SkylightSupplyProbe() {
        this.startTick = FacetDebugFlags.probeInt("skylightProbeTick", DEFAULT_START_TICK);
        this.radius = Math.max(0, FacetDebugFlags.probeInt("skylightProbeRadius", DEFAULT_RADIUS));
        this.perTick = Math.max(1, FacetDebugFlags.probeInt("skylightProbePerTick", DEFAULT_PER_TICK));
        this.centerX = FacetDebugFlags.probeInt("skylightProbeCenterX", 0);
        this.centerZ = FacetDebugFlags.probeInt("skylightProbeCenterZ", 0);
    }

    /** Registers the probe on the Forge event bus iff armed via the probes switch. */
    public static void registerIfArmed() {
        if (FacetDebugFlags.probeBool("skylightProbe")) {
            MinecraftForge.EVENT_BUS.register(new SkylightSupplyProbe());
            LOGGER.info("[Facet] FACET_SKYLIGHT_PROBE_ARMED");
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (finished || event.phase != TickEvent.Phase.END) {
            return;
        }
        serverTicks++;
        if (!started) {
            if (serverTicks < startTick) {
                return;
            }
            WorldServer world = overworld();
            if (world == null) {
                return;
            }
            begin(world);
        }
        WorldServer world = overworld();
        if (world == null) {
            finish("world-gone");
            return;
        }
        process(world);
    }

    private static WorldServer overworld() {
        if (FMLCommonHandler.instance().getMinecraftServerInstance() == null) {
            return null;
        }
        return FMLCommonHandler.instance().getMinecraftServerInstance().getWorld(0);
    }

    private void begin(WorldServer world) {
        started = true;
        queue = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                queue.add(new int[]{centerX + dx, centerZ + dz});
            }
        }
        queue.sort(Comparator
                .comparingInt((int[] c) -> Math.max(Math.abs(c[0] - centerX), Math.abs(c[1] - centerZ)))
                .thenComparingInt(c -> c[0])
                .thenComparingInt(c -> c[1]));
        try {
            File gameDir = Loader.instance().getConfigDir().getParentFile();
            File file = new File(gameDir, "facet-skylight-probe.txt");
            out = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8);
            out.write("SKYPROBE_HEADER centerChunk=" + centerX + "," + centerZ
                    + " radius=" + radius + " startServerTick=" + serverTicks
                    + " dayTime=" + world.getWorldTime() + "\n");
            out.flush();
            LOGGER.info("[Facet] FACET_SKYLIGHT_PROBE_START chunks={} file={}",
                    queue.size(), file.getAbsolutePath());
        } catch (IOException e) {
            LOGGER.error("[Facet] FACET_SKYLIGHT_PROBE_ERROR cannot open output file", e);
            finished = true;
        }
    }

    private void process(WorldServer world) {
        if (!(world.getChunkProvider() instanceof ChunkProviderServer)) {
            finish("provider-not-server");
            return;
        }
        ChunkProviderServer provider = (ChunkProviderServer) world.getChunkProvider();
        IChunkLoader loader = provider.chunkLoader;
        int budget = perTick;
        try {
            while (budget-- > 0 && cursor < queue.size()) {
                int[] c = queue.get(cursor++);
                probeChunk(world, loader, provider, c[0], c[1]);
            }
            out.flush();
        } catch (IOException e) {
            LOGGER.error("[Facet] FACET_SKYLIGHT_PROBE_ERROR write failed", e);
            finish("io-error");
            return;
        }
        if (cursor >= queue.size()) {
            finish("complete");
        }
    }

    private void probeChunk(WorldServer world, IChunkLoader loader, ChunkProviderServer provider,
                            int cx, int cz) throws IOException {
        Chunk live = provider.getLoadedChunk(cx, cz);
        Chunk nbt = null;
        boolean nbtError = false;
        try {
            nbt = loader.loadChunk(world, cx, cz);
        } catch (IOException | RuntimeException e) {
            nbtError = true;
        }
        Stats liveStats = live == null ? null : statsOf(live);
        Stats nbtStats = nbt == null ? null : statsOf(nbt);
        chunksDone++;
        if (liveStats != null) {
            livePresent++;
            liveSurfZeros += liveStats.surfZeros;
            if (liveStats.surfZeros * 2 >= 256) {
                liveSurfDarkChunks++;
            }
        }
        if (nbtStats != null) {
            nbtPresent++;
            nbtSurfZeros += nbtStats.surfZeros;
            if (nbtStats.surfZeros * 2 >= 256) {
                nbtSurfDarkChunks++;
            }
        }
        if (liveStats != null && nbtStats != null) {
            bothPresent++;
        }
        if (nbtError) {
            nbtErrors++;
        }
        out.write("SKYPROBE cx=" + cx + " cz=" + cz
                + " live=" + (liveStats == null ? "A" : "P")
                + " nbt=" + (nbtError ? "E" : nbtStats == null ? "A" : "P")
                + " liveSurf0=" + (liveStats == null ? -1 : liveStats.surfZeros)
                + " nbtSurf0=" + (nbtStats == null ? -1 : nbtStats.surfZeros)
                + " liveSurfB0=" + (liveStats == null ? -1 : liveStats.surfBelowZeros)
                + " nbtSurfB0=" + (nbtStats == null ? -1 : nbtStats.surfBelowZeros)
                + " liveAll0=" + (liveStats == null ? -1 : liveStats.allZeros)
                + " nbtAll0=" + (nbtStats == null ? -1 : nbtStats.allZeros)
                + " liveSecs=" + (liveStats == null ? -1 : liveStats.sections)
                + " nbtSecs=" + (nbtStats == null ? -1 : nbtStats.sections)
                + "\n");
    }

    private void finish(String reason) {
        finished = true;
        try {
            if (out != null) {
                out.write("SKYPROBE_FOOTER reason=" + reason + " chunksDone=" + chunksDone + "\n");
                out.close();
            }
        } catch (IOException ignored) {
            // The summary line below is the fallback record.
        }
        LOGGER.info("[Facet] FACET_SKYLIGHT_PROBE_SUMMARY reason={} chunks={} livePresent={} "
                        + "nbtPresent={} bothPresent={} nbtErrors={} liveSurfZeros={} nbtSurfZeros={} "
                        + "liveSurfDarkChunks={} nbtSurfDarkChunks={}",
                reason, chunksDone, livePresent, nbtPresent, bothPresent, nbtErrors,
                liveSurfZeros, nbtSurfZeros, liveSurfDarkChunks, nbtSurfDarkChunks);
    }

    /** Extracts the probe's per-chunk statistics from a chunk object. */
    static Stats statsOf(Chunk chunk) {
        ExtendedBlockStorage[] storage = chunk.getBlockStorageArray();
        byte[][] skyBySection = new byte[storage.length][];
        int sections = 0;
        for (int i = 0; i < storage.length; i++) {
            if (storage[i] != null && storage[i].getSkyLight() != null) {
                skyBySection[i] = storage[i].getSkyLight().getData();
                sections++;
            }
        }
        int[] heightMap = new int[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                heightMap[z * 16 + x] = chunk.getHeightValue(x, z);
            }
        }
        return count(skyBySection, sections, heightMap);
    }

    /**
     * Pure counting core. {@code skyBySection[y >> 4]} is the section's raw
     * skylight nibble data (2048 bytes, vanilla packing: index
     * {@code y' << 8 | z << 4 | x} with {@code y'} the in-section height, even
     * indices in the low nibble), or {@code null} for an absent section.
     * Surface samples follow {@code Chunk.getLightFor}'s null-storage rule:
     * an absent section reads as fully lit (15), never as zero. The surface
     * height per column is the heightmap value (the first air cell above the
     * surface block - the height the FP2 baker reads at); the below sample
     * reads one cell lower, at the surface block itself.
     */
    static Stats count(byte[][] skyBySection, int sections, int[] heightMap) {
        int surfZeros = 0;
        int surfBelowZeros = 0;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int h = heightMap[z * 16 + x];
                if (skyAt(skyBySection, x, h, z) == 0) {
                    surfZeros++;
                }
                if (skyAt(skyBySection, x, h - 1, z) == 0) {
                    surfBelowZeros++;
                }
            }
        }
        long allZeros = 0;
        for (byte[] data : skyBySection) {
            if (data == null) {
                continue;
            }
            for (byte b : data) {
                if ((b & 0x0F) == 0) {
                    allZeros++;
                }
                if ((b & 0xF0) == 0) {
                    allZeros++;
                }
            }
        }
        return new Stats(surfZeros, surfBelowZeros, allZeros, sections);
    }

    /** Semantic sky value at a world cell; absent sections and out-of-range heights read as 15. */
    static int skyAt(byte[][] skyBySection, int x, int y, int z) {
        if (y < 0 || y > 255) {
            return 15;
        }
        byte[] data = skyBySection[y >> 4];
        if (data == null) {
            return 15;
        }
        int index = (y & 15) << 8 | z << 4 | x;
        int b = data[index >> 1];
        return (index & 1) == 0 ? b & 0x0F : (b >> 4) & 0x0F;
    }

    static final class Stats {
        final int surfZeros;
        final int surfBelowZeros;
        final long allZeros;
        final int sections;

        Stats(int surfZeros, int surfBelowZeros, long allZeros, int sections) {
            this.surfZeros = surfZeros;
            this.surfBelowZeros = surfBelowZeros;
            this.allZeros = allZeros;
            this.sections = sections;
        }
    }
}
