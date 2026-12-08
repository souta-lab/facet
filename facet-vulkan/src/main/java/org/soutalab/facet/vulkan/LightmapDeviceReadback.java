package org.soutalab.facet.vulkan;

import java.nio.ByteBuffer;

import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

/**
 * Device-content readback for the Lane1 binding-7 light map mirror, for
 * q-facet-v040-0904 (the pack-off all-black terrain that survived PR #865):
 * the CPU side is fully proven - the owner's array and every announcement are
 * 256/256 nonzero (FACET_LIGHTMAP_CENSUS, q-facet-v040-0889), the corner-light
 * slab is healthy (FACET_CORNERLIGHT, q-facet-v040-0885), the descriptor's view
 * is the registry mirror itself (identity line, same=true), and the #865
 * refresh re-supply changed nothing (blackFraction 0.813 unchanged,
 * q-facet-v040-0898). The one link nobody has measured is the DEVICE content
 * of the very image the binding-7 descriptor samples. This instrument reads
 * level 0 of the funnel's light map mirror back from the device at the
 * per-frame refresh seat (after the refresh's own re-supply ran) and prints
 * <pre>FACET_BINDING7_READBACK calls=N size=WxH layout=L read=ok texels=T nonzeroTexels=K nonzeroBytes=B fnv=H</pre>
 * Interpretation: nonzeroTexels near 0 while the CPU census reads 256/256
 * pins the seat inside the upload path (the device image never receives the
 * pixels the bookkeeping claims); nonzeroTexels near 256 with a still-black
 * frame clears the image content entirely and moves the seat downstream of
 * the texture (descriptor set actually bound at draw time / sampling state).
 * Levels not resting in the sampling layout are reported, not transitioned -
 * the same rule as the atlas establishment readback. Opt-in only, through
 * the consolidated probes switch:
 * {@code -Dfacet.debug.probes=facet.debug.binding7Readback}. The readback is
 * throttled (one read per 120 refresh calls) and diagnostic-only; it never
 * throws into the frame it measures.
 */
public final class LightmapDeviceReadback {

    private static final boolean ENABLED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.binding7Readback");

    private static final int READ_EVERY = 120;

    private static long calls;

    private LightmapDeviceReadback() {
    }

    /** Whether the probe is on; the seat asks once per refresh. */
    public static boolean enabled() {
        return ENABLED;
    }

    /**
     * Reads the mirror the binding-7 descriptor names back from the device,
     * throttled. Called from the refresh seat with the funnel's own mirror
     * object - the same object whose view the terrain pass is handed.
     */
    public static void noteRefresh(VulkanGlTexture mirror) {
        if (!ENABLED || mirror == null) {
            return;
        }
        calls++;
        if (calls % READ_EVERY != 0) {
            return;
        }
        try {
            read(mirror);
        } catch (Throwable failure) {
            System.out.println("[Facet] FACET_BINDING7_READBACK calls=" + calls + " failed: " + failure);
        }
    }

    private static void read(VulkanGlTexture mirror) {
        int width = mirror.width();
        int height = mirror.height();
        int layout = mirror.facet$levelLayout(0);
        long writes = mirror.facet$levelWrites(0);
        if (layout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            System.out.println("[Facet] FACET_BINDING7_READBACK calls=" + calls
                    + " size=" + width + "x" + height
                    + " layout=" + VulkanGlTexture.facet$layoutName(layout)
                    + " writes=" + writes + " read=skipped-layout texels=-1 nonzeroTexels=-1");
            return;
        }
        ByteBuffer device = mirror.facet$readLevel(0);
        if (device == null) {
            System.out.println("[Facet] FACET_BINDING7_READBACK calls=" + calls
                    + " size=" + width + "x" + height
                    + " layout=" + VulkanGlTexture.facet$layoutName(layout)
                    + " writes=" + writes + " read=unreadable texels=-1 nonzeroTexels=-1");
            return;
        }
        try {
            long texels = (long) width * height;
            long expectedBytes = texels * 4L;
            long available = Math.min(expectedBytes, device.remaining());
            long nonzeroTexels = 0;
            long nonzeroBytes = 0;
            long fnv = 0xcbf29ce484222325L;
            for (long texel = 0; texel * 4L + 3L < available; texel++) {
                int base = (int) (texel * 4L);
                boolean any = false;
                for (int channel = 0; channel < 4; channel++) {
                    byte value = device.get(base + channel);
                    if (value != 0) {
                        nonzeroBytes++;
                        any = true;
                    }
                    fnv ^= value & 0xFFL;
                    fnv *= 0x100000001b3L;
                }
                if (any) {
                    nonzeroTexels++;
                }
            }
            System.out.println("[Facet] FACET_BINDING7_READBACK calls=" + calls
                    + " size=" + width + "x" + height
                    + " layout=" + VulkanGlTexture.facet$layoutName(layout)
                    + " writes=" + writes + " read=ok"
                    + " texels=" + texels + " nonzeroTexels=" + nonzeroTexels
                    + " nonzeroBytes=" + nonzeroBytes
                    + " fnv=" + Long.toHexString(fnv));
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(device);
        }
    }
}
